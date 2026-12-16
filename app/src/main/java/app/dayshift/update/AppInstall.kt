package app.dayshift.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Self-update: downloads a release APK, verifies package/signature/version, and opens Android's installer. */
object AppInstall {
    private const val AUTHORITY = "app.dayshift.updates"

    fun file(ctx: Context, version: String) =
        File(File(ctx.cacheDir, "updates"), "DayShift-$version.apk")

    /** Returns refusal reason or null when [apk] is valid (same package, same signer, newer versionCode). */
    @Suppress("DEPRECATION")
    fun refusal(ctx: Context, apk: File): String? {
        val pm = ctx.packageManager
        val newPkg = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "Downloaded file is not a valid APK"
        val ownPkg = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        fun signers(p: PackageInfo) =
            p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        return when {
            newPkg.packageName != ctx.packageName -> "Different app (${newPkg.packageName})"
            signers(newPkg).isEmpty() || signers(newPkg) != signers(ownPkg) -> "APK is not signed with this app's release key"
            newPkg.longVersionCode <= ownPkg.longVersionCode -> "APK is not newer than the installed version"
            else -> null
        }
    }

    /** Downloads [url] to [to] following redirects explicitly, with resume support and progress in [0f..1f]. */
    fun download(url: String, to: File, size: Long, progress: (Float) -> Unit) {
        to.parentFile!!.mkdirs()
        val part = File(to.path + ".part")
        var currentUrl = url
        var conn: HttpURLConnection? = null
        try {
            var hops = 0
            while (true) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "DayShift-Android")
                    if (part.length() > 0) setRequestProperty("Range", "bytes=${part.length()}-")
                }
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location") ?: error("Redirect without Location")
                    c.disconnect()
                    if (++hops > 6) error("Too many redirects")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                conn = c
                val append = code == 206
                if (code != 200 && code != 206) {
                    if (code == 416 && part.exists()) {
                        part.delete()
                        c.disconnect()
                        continue
                    }
                    error("HTTP $code")
                }
                val total = if (size > 0) size else (if (append) part.length() else 0L) + c.contentLengthLong
                var done = if (append) part.length() else 0L
                c.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                break
            }
            if (size > 0 && part.length() != size) {
                part.delete()
                error("Incomplete download (${part.length()} of $size bytes)")
            }
            if (to.exists()) to.delete()
            if (!part.renameTo(to)) error("Could not save update APK")
        } finally {
            conn?.disconnect()
        }
    }

    fun clean(ctx: Context, installed: String) {
        File(ctx.cacheDir, "updates").listFiles()?.forEach {
            val ver = it.name.removePrefix("DayShift-").substringBefore(".apk")
            if (AppUpdate.compare(ver, installed) <= 0) it.delete()
        }
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, AUTHORITY, apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }
}
