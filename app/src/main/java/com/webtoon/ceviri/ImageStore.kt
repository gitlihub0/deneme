package com.webtoon.ceviri

import android.content.Context
import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Sayfadaki görselleri WebView çerezleri ve Referer ile indirip önbelleğe alır (en fazla 6 dosya). */
class ImageStore(private val ctx: Context, private val userAgent: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = LinkedHashMap<String, Deferred<File>>()

    init {
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("wt_") }?.forEach { it.delete() }
    }

    private fun md5(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun cacheFile(url: String) = File(ctx.cacheDir, "wt_" + md5(url))

    suspend fun fileFor(url: String, referer: String): File {
        val d = synchronized(downloads) {
            downloads[url] ?: run {
                while (downloads.size >= 6) {
                    val old = downloads.keys.first()
                    downloads.remove(old)
                    cacheFile(old).delete()
                }
                val nd = scope.async { download(url, referer) }
                downloads[url] = nd
                nd
            }
        }
        return try {
            d.await()
        } catch (e: Exception) {
            synchronized(downloads) { if (downloads[url] === d) downloads.remove(url) }
            throw e
        }
    }

    private fun download(url: String, referer: String): File {
        val f = cacheFile(url)
        val rb = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "image/*,*/*;q=0.8")
        if (referer.isNotEmpty()) rb.header("Referer", referer)
        CookieManager.getInstance().getCookie(url)?.let { rb.header("Cookie", it) }
        http.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Görsel indirilemedi: ${r.code}")
            val tmp = File(f.path + ".tmp")
            r.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(f)
        }
        return f
    }
}
