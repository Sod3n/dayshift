package app.dayshift.update

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub Releases for a newer APK version.
 * Uses the public github.com /releases/latest 302 redirect first to avoid
 * api.github.com's 60 req/hr unauthenticated IP rate limit (HTTP 403 on shared VPN IPs).
 */
object AppUpdate {
    const val REPO = "Sod3n/dayshift"
    const val LATEST_WEB = "https://github.com/$REPO/releases/latest"
    const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(
        val version: String,
        val page: String,
        val apk: String? = null,
        val size: Long = 0,
        val notes: String = "",
    )

    fun fetchLatest(installed: String): Release? {
        // Primary: github.com redirect (no API rate limit)
        val viaRedirect = runCatching { fetchViaRedirect(installed) }
        if (viaRedirect.isSuccess) return viaRedirect.getOrNull()

        // Fallback: GitHub REST API
        val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "DayShift-Android/$installed")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) error("GitHub HTTP $code")
            val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            return newer(installed, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchViaRedirect(installed: String): Release? {
        val conn = (URL(LATEST_WEB).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "DayShift-Android/$installed")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 300..399) error("Unexpected redirect status $code")
            val location = conn.getHeaderField("Location") ?: error("Missing Location header")
            return newerFromRedirect(installed, location)
        } finally {
            conn.disconnect()
        }
    }

    /** Parses https://github.com/Sod3n/dayshift/releases/tag/v1.0.2 into a Release if newer than [installed]. */
    fun newerFromRedirect(installed: String, locationUrl: String): Release? {
        val marker = "/releases/tag/"
        val idx = locationUrl.indexOf(marker)
        if (idx < 0) return null
        val tag = locationUrl.substring(idx + marker.length).substringBefore('?').substringBefore('#').trim()
        val version = tag.removePrefix("v")
        if (version.isBlank() || compare(version, installed) <= 0) return null
        val apkUrl = "https://github.com/$REPO/releases/download/$tag/DayShift-$version.apk"
        return Release(
            version = version,
            page = locationUrl,
            apk = apkUrl,
            size = 0L,
        )
    }

    /** Returns the latest release when it's strictly newer than [installed] ("1.0.0"); tags are "v1.0.1". */
    fun newer(installed: String, latestJson: String): Release? {
        val j = JSONObject(latestJson)
        if (j.optBoolean("draft") || j.optBoolean("prerelease")) return null
        val version = j.getString("tag_name").removePrefix("v")
        if (compare(version, installed) <= 0) return null
        val assets = j.optJSONArray("assets")
        val apkAsset = (0 until (assets?.length() ?: 0))
            .map { assets!!.getJSONObject(it) }
            .firstOrNull { it.getString("name").endsWith(".apk") }
        return Release(
            version = version,
            page = j.getString("html_url"),
            apk = apkAsset?.getString("browser_download_url"),
            size = apkAsset?.optLong("size") ?: 0L,
            notes = j.optString("body", "").trim(),
        )
    }

    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }
}
