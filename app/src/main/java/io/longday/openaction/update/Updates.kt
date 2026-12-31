package io.longday.openaction.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONException
import org.json.JSONObject

/** A published version. [notes] are shown to the owner as written. */
internal class Release(val version: String, val notes: String, val url: String, val bytes: Long)

/** The downloaded file is a different app or has a different signature, so Android would refuse it. */
internal class ForeignPackage : IOException("The package cannot update this app")

/** New versions from the project's GitHub releases. Only for copies that no store updates. */
internal class Updates(private val context: Context) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val packages = context.packageManager
    private val folder = File(context.cacheDir, "update")
    private val apk = File(folder, "update.apk")
    private val installed get() = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    val version: String get() = installed.versionName.orEmpty()

    var checks: Boolean
        get() = prefs.getBoolean("check", true)
        set(value) = prefs.edit { putBoolean("check", value) }

    var downloads: Boolean
        get() = prefs.getBoolean("download", false)
        set(value) = prefs.edit { putBoolean("download", value) }

    /** Null when the installed version is the latest. */
    fun latest(): Release? {
        val connection = open(LATEST)
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            // The project has no published releases.
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            val release = JSONObject(connection.inputStream.use { it.readBytes() }.decodeToString())
            val tag = release.getString("tag_name")
            val published = AppVersion.parse(tag) ?: throw IOException("Unknown version")
            val current = AppVersion.parse(version)
            if (current != null && published <= current) return null
            val assets = release.getJSONArray("assets")
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                if (asset.getString("name").endsWith(".apk")) return Release(
                    tag.removePrefix("v"), release.optString("body").trim(),
                    asset.getString("browser_download_url"), asset.getLong("size"),
                )
            }
            throw IOException("The release has no APK")
        } catch (e: JSONException) {
            throw IOException(e)
        } finally {
            connection.disconnect()
        }
    }

    /** Leaves a checked package for [ready]. Uses only [network] if it is given. [progress] gets percents and may throw to cancel. */
    fun download(release: Release, network: Network?, progress: (Int) -> Unit) {
        folder.mkdirs()
        val part = File(folder, "update.part")
        val connection = open(release.url, network)
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        progress((done * 100 / release.bytes.coerceAtLeast(1)).toInt())
                        val count = input.read(buffer)
                        if (count < 0) break
                        done += count
                        if (done > release.bytes) break
                        output.write(buffer, 0, count)
                    }
                    if (done != release.bytes) throw IOException("Incomplete download")
                }
            }
            if (!updates(archive(part))) throw ForeignPackage()
            prefs.edit { putString("notes", release.notes) }
            if (!part.renameTo(apk)) throw IOException("Cannot keep the download")
        } finally {
            part.delete()
            connection.disconnect()
        }
    }

    /** Version and notes of a downloaded update that is not installed yet. */
    fun ready(): Pair<String, String>? {
        if (!apk.exists()) return null
        val info = archive(apk)
        if (info == null || !updates(info)) {
            // Usually the version that is running now.
            apk.delete()
            return null
        }
        return info.versionName.orEmpty() to prefs.getString("notes", "").orEmpty()
    }

    /** Android asks the owner to confirm, and once to allow installs from this app. */
    fun installIntent() = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    /** The current network if it has no data limit. */
    fun unmetered(): Network? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.activeNetwork?.takeIf {
            manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        }
    }

    private fun archive(file: File) = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)

    private fun updates(info: PackageInfo?): Boolean {
        val current = installed
        return info != null && info.packageName == current.packageName && info.longVersionCode > current.longVersionCode &&
            signers(info).let { it.isNotEmpty() && it == signers(current) }
    }

    private fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().toSet()

    /** The app's own traffic may be bound to the camera's Wi-Fi, which has no internet. */
    private fun open(address: String, chosen: Network? = null): HttpURLConnection {
        val network = chosen ?: context.getSystemService(ConnectivityManager::class.java).activeNetwork ?: throw IOException("No network")
        return (network.openConnection(URL(address)) as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
        }
    }

    companion object {
        const val PROJECT = "https://github.com/longday/open-action"
        const val PAGE = "$PROJECT/releases"
        private const val LATEST = "https://api.github.com/repos/longday/open-action/releases/latest"

        fun available(context: Context): Boolean {
            val packages = context.packageManager
            if (Build.VERSION.SDK_INT < 30) {
                @Suppress("DEPRECATION")
                return sideloaded(packages.getInstallerPackageName(context.packageName), false)
            }
            val source = packages.getInstallSourceInfo(context.packageName)
            return sideloaded(source.installingPackageName,
                Build.VERSION.SDK_INT >= 33 && source.packageSource == PackageInstaller.PACKAGE_SOURCE_STORE)
        }

        /**
         * True for ADB and for APK files opened by the owner, which Android's own installer handles.
         * Any other installer counts as a store that updates the app itself.
         */
        fun sideloaded(installer: String?, store: Boolean) =
            !store && (installer == null || installer == "com.android.shell" || installer.endsWith(".packageinstaller"))
    }
}
