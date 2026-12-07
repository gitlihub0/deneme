package com.webtoon.ceviri

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** GitHub'daki en son sürümün özeti. */
class ReleaseInfo(
    val tag: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val size: Long,
    val sha256: String?,
)

/**
 * Uygulama içi güncelleme: GitHub "latest release" kaydına bakar, APK'yı indirir,
 * sistem kurucusunu açar. Depo adı derleme sırasında BuildConfig.GITHUB_REPO olarak gömülür.
 */
class Updater(private val ctx: Context) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val dir get() = File(ctx.cacheDir, "updates").apply { mkdirs() }

    /** Yeni sürüm varsa döner, güncelse null. Ağ/GitHub hatalarında IOException fırlatır. */
    suspend fun check(): ReleaseInfo? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "webtoon-ceviri-updater")
            .build()
        http.newCall(req).execute().use { r ->
            if (r.code == 404) throw IOException("Yayınlanmış sürüm bulunamadı (${BuildConfig.GITHUB_REPO})")
            if (!r.isSuccessful) throw IOException("GitHub yanıtı: ${r.code}")
            val j = JSONObject(r.body?.string() ?: throw IOException("Boş yanıt"))
            val tag = j.optString("tag_name")
            if (!isNewer(tag, BuildConfig.VERSION_NAME)) return@use null

            val assets = j.optJSONArray("assets") ?: throw IOException("Sürümde dosya yok")
            var apk: JSONObject? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk", ignoreCase = true)) { apk = a; break }
            }
            if (apk == null) throw IOException("Sürümde APK dosyası yok")
            val digest = apk.optString("digest")
            ReleaseInfo(
                tag = tag,
                notes = j.optString("body").trim(),
                apkUrl = apk.getString("browser_download_url"),
                apkName = apk.getString("name"),
                size = apk.optLong("size", -1),
                sha256 = if (digest.startsWith("sha256:")) digest.removePrefix("sha256:") else null,
            )
        }
    }

    /** APK'yı indirir; ilerleme 0..100 olarak bildirilir. İptal edilebilir. */
    suspend fun download(info: ReleaseInfo, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val out = File(dir, info.apkName)
        if (out.exists() && info.size > 0 && out.length() == info.size && sha256Ok(out, info.sha256)) {
            onProgress(100)
            return@withContext out
        }
        cleanup()
        val tmp = File(dir, info.apkName + ".part")
        val req = Request.Builder().url(info.apkUrl).header("User-Agent", "webtoon-ceviri-updater").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("İndirme hatası: ${r.code}")
            val body = r.body ?: throw IOException("Boş yanıt")
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L
            var last = -1
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (p != last) { last = p; onProgress(p) }
                        }
                    }
                }
            }
        }
        if (!sha256Ok(tmp, info.sha256)) { tmp.delete(); throw IOException("Dosya bozuk (sha256 uyuşmuyor)") }
        if (!tmp.renameTo(out)) { tmp.delete(); throw IOException("Dosya kaydedilemedi") }

        // İndirilen dosya gerçekten bu uygulamanın daha yeni bir sürümü mü?
        @Suppress("DEPRECATION")
        val pi = ctx.packageManager.getPackageArchiveInfo(out.absolutePath, 0)
        if (pi == null || pi.packageName != ctx.packageName) {
            out.delete(); throw IOException("İndirilen dosya geçerli bir uygulama paketi değil")
        }
        out
    }

    /**
     * Sistem kurucusunu açar. "Bilinmeyen kaynaklar" izni yoksa ayar ekranını açar ve false döner;
     * kullanıcı izni verip geri dönünce Güncelle'ye yeniden basmalıdır (APK zaten inmiş olur).
     */
    fun install(activity: Activity, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            )
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        return true
    }

    /** Eski indirmeleri siler. */
    fun cleanup() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun sha256Ok(f: File, expected: String?): Boolean {
        if (expected == null) return true
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }

    companion object {
        private fun parts(v: String): List<Int> =
            Regex("\\d+").findAll(v.substringBefore('-')).map { it.value.toIntOrNull() ?: 0 }.toList()

        /** "v1.2.0" > "1.1.9" gibi karşılaştırma. */
        fun isNewer(remote: String, local: String): Boolean {
            val a = parts(remote)
            val b = parts(local)
            if (a.isEmpty()) return false
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
