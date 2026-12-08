package com.mangaceviri.browser

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class UpdateChecker(
    private val activity: Activity,
    private val owner: String,
    private val repo: String
) {
    fun checkForUpdates() {
        Thread {
            try {
                val url = URL("https://api.github.com/repos/$owner/$repo/releases/latest")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    setRequestProperty("User-Agent", "LibreMangaBrowser")
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                if (conn.responseCode != 200) return@Thread

                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val latestTag = json.optString("tag_name", "").removePrefix("v").trim()
                val currentVersion = activity.packageManager
                    .getPackageInfo(activity.packageName, 0).versionName ?: "0.0.0"

                if (!isNewerVersion(latestTag, currentVersion)) return@Thread

                val assets = json.optJSONArray("assets") ?: return@Thread
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                val downloadUrl = apkUrl ?: return@Thread
                val releaseNotes = json.optString("body", "").ifBlank { "Yeni sürüm hazır." }

                activity.runOnUiThread {
                    if (!activity.isFinishing) {
                        AlertDialog.Builder(activity)
                            .setTitle("Yeni Güncelleme (v$latestTag)")
                            .setMessage("Mevcut sürüm: v$currentVersion\n\n$releaseNotes")
                            .setPositiveButton("Güncelle") { _, _ -> downloadAndInstall(downloadUrl) }
                            .setNegativeButton("Sonra", null)
                            .show()
                    }
                }
            } catch (_: Exception) {
                // İnternet yoksa veya API limiti doluysa sessizce geç
            }
        }.start()
    }

    private fun downloadAndInstall(apkUrl: String) {
        Toast.makeText(activity, "Güncelleme indiriliyor...", Toast.LENGTH_LONG).show()
        Thread {
            try {
                val apkFile = File(activity.cacheDir, "update.apk")
                if (apkFile.exists()) apkFile.delete()

                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                }
                conn.inputStream.use { input ->
                    apkFile.outputStream().use { output -> input.copyTo(output) }
                }

                val uri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.runOnUiThread { activity.startActivity(installIntent) }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "İndirme hatası: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val lParts = latest.split(".").mapNotNull { it.toIntOrNull() }
        val cParts = current.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(lParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val l = lParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }
}
