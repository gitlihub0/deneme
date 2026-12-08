package app.lmt.webtoon

import android.util.Base64
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Bir görseli indirir, parçalara böler, Gemini'ye gönderir, sonuçları görselin tamamına göre
 * normalize edilmiş (0..1) koordinatlara çevirip JS katmanına verilecek JSON'u üretir.
 * Sonuçlar diskte önbelleklenir (aynı görsel + model + dil için tekrar istek atılmaz).
 */
class TranslationEngine(cacheRoot: File, private val settings: Settings) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // Yönlendirmeler dahil her adımda yerel/özel ağ adreslerini engelle (SSRF koruması).
        .addNetworkInterceptor { chain ->
            guardHost(chain.request().url.host)
            chain.proceed(chain.request())
        }
        .build()
    private val gemini = GeminiClient(http)
    private val gate = Semaphore(2)
    private val history = ArrayList<String>()
    private val cacheDir = File(cacheRoot, "translations").apply { mkdirs() }

    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
        synchronized(history) { history.clear() }
    }

    suspend fun translateUrl(url: String, pageUrl: String, userAgent: String): String {
        requireKey()
        val bytes = fetch(url, pageUrl, userAgent)
        return translateBytes(bytes)
    }

    suspend fun translateBase64(b64: String): String {
        requireKey()
        val bytes = try {
            Base64.decode(b64, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw TranslationException("Görsel verisi çözülemedi.")
        }
        if (bytes.size > MAX_BYTES) throw TranslationException("Görsel çok büyük.")
        return translateBytes(bytes)
    }

    suspend fun translateBytes(bytes: ByteArray): String {
        val key = requireKey()
        val model = settings.model
        val lang = settings.targetLang
        val cacheKey = sha1(bytes) + "_" + sha1("$VERSION|$model|$lang".toByteArray()).take(8)
        val cacheFile = File(cacheDir, "$cacheKey.json")
        if (cacheFile.exists()) {
            try {
                return cacheFile.readText()
            } catch (_: Exception) {
            }
        }

        return gate.withPermit {
            val sliced = withContext(Dispatchers.Default) { ImageSlicer.slice(bytes) }
                ?: throw TranslationException("Görsel çözülemedi (desteklenmeyen biçim veya çok küçük).")

            val total = sliced.height.toDouble()
            val out = JSONArray()
            val slices = sliced.slices

            for ((i, s) in slices.withIndex()) {
                val ctx = synchronized(history) { history.takeLast(10) }
                val regions = gemini.translate(key, model, lang, s.jpeg, ctx)

                // Örtüşme bölgesinde aynı balon iki parçada da görünebilir:
                // her parça yalnızca kendi "sahip olduğu" aralıktaki balonları tutar.
                val ownTop = if (i == 0) 0.0 else (s.top + slices[i - 1].bottom) / 2.0
                val ownBottom = if (i == slices.size - 1) total else (s.bottom + slices[i + 1].top) / 2.0
                val sh = (s.bottom - s.top).toDouble()

                for (r in regions) {
                    val absTop = s.top + r.ymin / 1000.0 * sh
                    val absBottom = s.top + r.ymax / 1000.0 * sh
                    val mid = (absTop + absBottom) / 2.0
                    if (mid < ownTop || mid >= ownBottom) continue

                    out.put(
                        JSONObject()
                            .put("x", r.xmin / 1000.0)
                            .put("y", absTop / total)
                            .put("w", (r.xmax - r.xmin) / 1000.0)
                            .put("h", (absBottom - absTop) / total)
                            .put("text", r.text)
                            .put("bg", r.bg)
                    )
                    synchronized(history) {
                        history.add(r.text)
                        while (history.size > 60) history.removeAt(0)
                    }
                }
            }

            val json = out.toString()
            try {
                cacheFile.writeText(json)
            } catch (_: Exception) {
            }
            json
        }
    }

    private fun requireKey(): String =
        settings.apiKey.ifEmpty {
            throw TranslationException("API anahtarı girilmemiş. Menü → Ayarlar bölümünden Gemini anahtarını gir.", true)
        }

    private suspend fun fetch(url: String, pageUrl: String, userAgent: String): ByteArray =
        withContext(Dispatchers.IO) {
            val httpUrl = url.toHttpUrlOrNull()
                ?: throw TranslationException("Geçersiz görsel adresi.")
            if (httpUrl.scheme != "http" && httpUrl.scheme != "https") {
                throw TranslationException("Desteklenmeyen adres türü.")
            }
            val b = Request.Builder()
                .url(httpUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            if (pageUrl.startsWith("http")) b.header("Referer", pageUrl)
            CookieManager.getInstance().getCookie(url)?.let { if (it.isNotBlank()) b.header("Cookie", it) }

            try {
                http.newCall(b.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw TranslationException("Görsel indirilemedi (HTTP ${resp.code}).")
                    val body = resp.body ?: throw TranslationException("Görsel yanıtı boş.")
                    if (body.contentLength() > MAX_BYTES) throw TranslationException("Görsel çok büyük.")
                    val bytes = body.bytes()
                    if (bytes.size > MAX_BYTES) throw TranslationException("Görsel çok büyük.")
                    bytes
                }
            } catch (e: IOException) {
                throw TranslationException("Görsel indirilemedi: ${e.message}")
            }
        }

    private fun guardHost(host: String) {
        val addrs = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            throw IOException("Adres çözülemedi: $host")
        }
        if (addrs.any { it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isSiteLocalAddress }) {
            throw IOException("Yerel ağ adreslerine erişim engellendi.")
        }
    }

    private fun sha1(b: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_BYTES = 30 * 1024 * 1024
        private const val VERSION = "1"
    }
}
