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

/** Credentials live only as long as the transfer. Never include them in log messages or intents. */
internal class NasDestination(val address: String, val user: String, val password: String) {
    val share = "ActionDrop"
}

/** Blocking operations: create and close on the transfer worker, not the UI thread. */
internal class NasReceiver private constructor(
    val destination: NasDestination,
    val inbox: File,
    private val server: Process,
) : Closeable {
    val running get() = server.isAlive

    override fun close() {
        stop(server)
        removeInbox(inbox)
    }

    companion object {
        private const val START_SECONDS = 5L
        private var stagingChecked = false

        // A killed process cannot run close(). Only sweep before this process creates its first inbox.
        @Synchronized
        fun clearAbandoned(context: Context) {
            if (stagingChecked) return
            Files.newDirectoryStream(context.noBackupFilesDir.toPath(), "nas-*").use { paths ->
                for (path in paths) {
                    if (path.fileName.toString().removePrefix("nas-").toULongOrNull() != null) {
                        removeInbox(path.toFile())
                    }
                }
            }
            stagingChecked = true
        }

        // Do not follow links in a directory a network peer could write to.
        private fun removeInbox(inbox: File) {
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
            val dest = NasDestination(requireNotNull(address.hostAddress), "oa${token(9)}", token(24))
            val hash = passwordHash(binary, dest.password)
            clearAbandoned(context)
            val inbox = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "nas-").toFile()
            var process: Process? = null
            try {
                val child = ProcessBuilder(binary.path, "-c", "/dev/stdin").redirectErrorStream(true).start()
                process = child
                // Never put the username, password or NT hash on the command line or disk.
                child.outputStream.bufferedWriter().use { out ->
                    out.write("""
                        [server]
                        listen = "${dest.address}:445"
                        signing = "required"
                        encryption = "preferred"
                        mdns = false
                        [log]
                        level = "info"
                        format = "json"
                        [[share]]
                        name = "${dest.share}"
                        path = "${inbox.path}"
                        guest_ok = false
                        read_only = false
                        [[user]]
                        name = "${dest.user}"
                        nt_hash = "$hash"
                        allow_shares = ["${dest.share}"]
                    """.trimIndent())
                }
                val ready = CountDownLatch(1)
                thread(name = "nas-status", isDaemon = true) {
                    try {
                        child.inputStream.bufferedReader().useLines { lines ->
                            for (line in lines) {
                                // Only the post-bind event means this child owns the port.
                                if (line.contains("\"msg\":\"listening\"")) ready.countDown()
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
                return NasReceiver(dest, inbox, child)
            } catch (failure: Exception) {
                process?.let(::stop)
                removeInbox(inbox)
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
