package com.phantom.ghostpush.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

data class AppRelease(
    val tag: String,
    val version: String,
    val notes: String,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val expectedSha256: String?
)

object AppUpdater {
    const val REPO = "surakiatforwork-art/GhostPush"
    private const val MAX_BYTES = 300L * 1024 * 1024 // GeckoView arm64 APK (~175 MB)
    private val versionPattern = Regex("v?([0-9]+(?:\\.[0-9]+){0,3})(?:-beta\\.([0-9]+))?")
    private val sha256Pattern = Regex("^sha256:([0-9a-f]{64})$")

    fun installedVersion(context: Context): String {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    fun compareVersions(remote: String, local: String): Int {
        fun parse(v: String): Pair<List<Int>, Int?>? {
            val m = versionPattern.matchEntire(v.trim()) ?: return null
            val parts = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
            val beta = m.groups[2]?.value?.let { it.toIntOrNull() ?: return null }
            return parts to beta
        }
        val r = parse(remote) ?: return 0
        val l = parse(local) ?: return 0
        val len = maxOf(r.first.size, l.first.size)
        for (i in 0 until len) {
            val a = r.first.getOrElse(i) { 0 }
            val b = l.first.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return when {
            r.second == null && l.second != null -> 1
            r.second != null && l.second == null -> -1
            else -> (r.second ?: 0).compareTo(l.second ?: 0)
        }
    }

    fun isNewer(remote: String, local: String): Boolean = compareVersions(remote, local) > 0

    internal fun parseReleaseJson(json: JSONObject, installed: String): AppRelease? {
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.optString("tag_name").trim()
        if (versionPattern.matchEntire(tag) == null) return null
        if (!isNewer(tag, installed)) return null

        val assets = json.optJSONArray("assets") ?: return null
        val apks = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }

        val asset = apks.firstOrNull { it.optString("name") == "app-release.apk" }
            ?: apks.firstOrNull { it.optString("name").startsWith("GhostPush", ignoreCase = true) }
            ?: apks.firstOrNull()
            ?: error("ไม่พบไฟล์ APK ใน Release $tag")

        val assetName = asset.getString("name")
        val downloadUrl = asset.getString("browser_download_url")
        val expectedPrefix = "https://github.com/$REPO/releases/download/$tag/"
        require(downloadUrl.startsWith(expectedPrefix)) { "ลิงก์ดาวน์โหลดไม่ตรงกับ repo ที่กำหนด" }

        val size = asset.optLong("size", 0L)
        require(size in 1024..MAX_BYTES) { "ขนาดไฟล์อัปเดตไม่ถูกต้อง ($size bytes)" }

        val digestRaw = asset.optString("digest", "").lowercase().trim()
        val sha256 = sha256Pattern.matchEntire(digestRaw)?.groupValues?.get(1)

        return AppRelease(
            tag = tag,
            version = tag.removePrefix("v"),
            notes = json.optString("body", "").trim(),
            assetName = assetName,
            downloadUrl = downloadUrl,
            sizeBytes = size,
            expectedSha256 = sha256
        )
    }

    suspend fun checkLatest(context: Context): AppRelease? = withContext(Dispatchers.IO) {
        val url = URL("https://api.github.com/repos/$REPO/releases/latest")
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "GhostPush-Updater")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return@withContext null
            if (code != 200) error("GitHub HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseReleaseJson(JSONObject(body), installedVersion(context))
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadAndVerify(
        context: Context,
        release: AppRelease,
        onProgress: (percent: Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "update_install").apply { mkdirs() }
        // Clean previous APKs
        dir.listFiles()?.forEach { it.delete() }
        val tmpFile = File(dir, "ghostpush-${release.version}.apk.part")
        val finalFile = File(dir, "ghostpush-${release.version}.apk")

        val conn = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "GhostPush-Updater")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("ดาวน์โหลดไม่สำเร็จ (HTTP ${conn.responseCode})")
            }
            val total = if (conn.contentLengthLong > 0) conn.contentLengthLong else release.sizeBytes
            val md = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                tmpFile.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_BYTES) error("ขนาดไฟล์เกินกำหนด")
                        md.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }

            val actualSha256 = md.digest().joinToString("") { "%02x".format(it) }
            if (release.expectedSha256 != null && actualSha256 != release.expectedSha256) {
                tmpFile.delete()
                error("ตรวจสอบ SHA-256 ไม่ตรงกับไฟล์ต้นฉบับ")
            }

            if (!tmpFile.renameTo(finalFile)) {
                tmpFile.copyTo(finalFile, overwrite = true)
                tmpFile.delete()
            }
            finalFile
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    fun launchInstaller(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
