package io.longday.openaction.nas

import android.content.Context
import android.util.Base64
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.FileVisitResult
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One account per session. Never include credentials in log messages or intents. */
internal class NasDestination(val address: String, val user: String, val password: String) {
    val share = "ActionDrop"
}

/** Blocking operations: use a worker, not the UI thread. */
internal class NasReceiver private constructor(
    val destination: NasDestination,
    val inbox: File,
    private val binary: File,
    private val hash: String,
) : Closeable {
    private var server: Process? = null
    val running get() = server?.isAlive == true

    /** The last host that connected, which is normally the camera. A connection alone proves nothing. */
    @Volatile var peer: String? = null
        private set

    /** Stops listening but keeps the account and files, so the camera can continue after [resume]. */
    fun pause() {
        server?.let(::stop)
        server = null
    }

    fun resume() {
        if (running) return
        val child = ProcessBuilder(binary.path, "-c", "/dev/stdin").redirectErrorStream(true).start()
        server = child
        try {
            // Never put the username, password or NT hash on the command line or disk.
            child.outputStream.bufferedWriter().use { out ->
                out.write("""
                    [server]
                    listen = "${destination.address}:445"
                    signing = "required"
                    encryption = "preferred"
                    mdns = false
                    [log]
                    level = "info"
                    format = "json"
                    [[share]]
                    name = "${destination.share}"
                    path = "${inbox.path}"
                    guest_ok = false
                    read_only = false
                    [[user]]
                    name = "${destination.user}"
                    nt_hash = "$hash"
                    allow_shares = ["${destination.share}"]
                """.trimIndent())
            }
            val ready = CountDownLatch(1)
            thread(name = "nas-status", isDaemon = true) {
                try {
                    child.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            // Only the post-bind event means this child owns the port.
                            if (line.contains("\"msg\":\"listening\"")) ready.countDown()
                            PEER.find(line)?.let { peer = it.groupValues[1] }
                        }
                    }
                } catch (_: IOException) {
                    // Destroying a child closes its pipes. Never forward server diagnostics.
                } finally {
                    if (!child.isAlive) ready.countDown()
                }
            }
            if (!ready.await(START_SECONDS, TimeUnit.SECONDS) || !child.isAlive) {
                throw IOException("SMB receiver failed to start")
            }
        } catch (failure: Exception) {
            pause()
            throw failure
        }
    }

    override fun close() {
        pause()
        removeInbox(inbox)
    }

    companion object {
        private const val START_SECONDS = 5L
        private val PEER = Regex("\"remote\":\"(\\d+\\.\\d+\\.\\d+\\.\\d+):\\d+\"")

        /** A killed process cannot run [close]. Call only while no receiver exists. */
        fun abandoned(context: Context): List<File> =
            Files.newDirectoryStream(context.noBackupFilesDir.toPath(), "nas-*").use { paths ->
                paths.filter { it.fileName.toString().removePrefix("nas-").toULongOrNull() != null }.map { it.toFile() }
            }

        // Do not follow links in a directory a network peer could write to.
        fun removeInbox(inbox: File) {
            if (!inbox.exists()) return
            Files.walkFileTree(inbox.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                    if (error != null) throw error
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        }

        private fun stop(process: Process) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        }

        fun start(context: Context, address: Inet4Address): NasReceiver {
            require(address.isSiteLocalAddress)
            val binary = File(context.applicationInfo.nativeLibraryDir, "libgosamba.so")
            val random = SecureRandom()
            fun token(bytes: Int) = Base64.encodeToString(
                ByteArray(bytes).also(random::nextBytes), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )
            val destination = NasDestination(requireNotNull(address.hostAddress), "oa${token(9)}", token(24))
            val hash = passwordHash(binary, destination.password)
            val inbox = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "nas-").toFile()
            val receiver = NasReceiver(destination, inbox, binary, hash)
            try {
                receiver.resume()
                return receiver
            } catch (failure: Exception) {
                receiver.close()
                throw failure
            }
        }

        private fun passwordHash(binary: File, password: String): String {
            val child = ProcessBuilder(binary.path, "hash").start()
            try {
                child.outputStream.bufferedWriter().use { it.write(password) }
                if (!child.waitFor(START_SECONDS, TimeUnit.SECONDS) || child.exitValue() != 0) {
                    throw IOException("SMB credential setup failed")
                }
                val hash = child.inputStream.bufferedReader().use { it.readLine() }
                if (hash == null || !hash.matches(Regex("[a-f0-9]{32}"))) {
                    throw IOException("Invalid SMB credential response")
                }
                return hash
            } finally {
                if (child.isAlive) stop(child)
                child.errorStream.close()
            }
        }
    }
}
