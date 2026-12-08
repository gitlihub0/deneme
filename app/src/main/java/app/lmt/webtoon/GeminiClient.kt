package app.lmt.webtoon

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/** Çeviri sırasında oluşan, kullanıcıya gösterilecek hata. [fatal] = ayar düzelmeden devam etmesin. */
class TranslationException(message: String, val fatal: Boolean = false) : Exception(message)

/**
 * Gemini REST API istemcisi. Tek istekte hem metin bölgelerinin konumunu (box_2d, 0-1000)
 * hem de hedef dile çeviriyi alır; böylece eklentideki detect + OCR + LLM zinciri tek çağrıya iner.
 */
class GeminiClient(private val http: OkHttpClient) {

    class Region(
        val ymin: Double,
        val xmin: Double,
        val ymax: Double,
        val xmax: Double,
        val text: String,
        val bg: String,
    )

    suspend fun translate(
        apiKey: String,
        model: String,
        lang: String,
        jpeg: ByteArray,
        context: List<String>,
    ): List<Region> = withContext(Dispatchers.IO) { call(apiKey, model, lang, jpeg, context) }

    private suspend fun call(
        apiKey: String,
        model: String,
        lang: String,
        jpeg: ByteArray,
        context: List<String>,
    ): List<Region> {
        val payload = buildBody(lang, jpeg, context).toRequestBody("application/json".toMediaType())
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent"
        var attempt = 0
        while (true) {
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(payload)
                .build()

            var code = 0
            var retryAfter: String? = null
            var text = ""
            try {
                http.newCall(req).execute().use { resp ->
                    code = resp.code
                    retryAfter = resp.header("Retry-After")
                    text = resp.body?.string().orEmpty()
                }
            } catch (e: IOException) {
                if (attempt >= MAX_RETRY) throw TranslationException("Ağ hatası: ${e.message}")
                delay(backoff(attempt, null))
                attempt++
                continue
            }

            if (code in 200..299) return parse(text)

            val msg = errorMessage(text) ?: "HTTP $code"
            when {
                code == 429 || code >= 500 -> {
                    if (attempt >= MAX_RETRY) {
                        throw TranslationException("Gemini meşgul veya kota doldu (HTTP $code): $msg")
                    }
                    delay(backoff(attempt, retryAfter))
                    attempt++
                }
                code == 404 -> throw TranslationException(
                    "Model bulunamadı: $model. Ayarlar'dan model adını kontrol et.", true
                )
                code == 401 || code == 403 -> throw TranslationException("API anahtarı reddedildi: $msg", true)
                code == 400 && msg.contains("API key", ignoreCase = true) ->
                    throw TranslationException("API anahtarı geçersiz: $msg", true)
                else -> throw TranslationException("Gemini hatası (HTTP $code): $msg")
            }
        }
    }

    private fun buildBody(lang: String, jpeg: ByteArray, context: List<String>): String {
        val system = """
            You are a professional webtoon / manga / comic translator.
            Find every piece of readable text in the image: speech bubbles, thought bubbles, narration boxes,
            captions and meaningful sound effects. Translate each into $lang in a natural, conversational tone
            that fits the character and scene. Ignore watermarks, site logos, credits and ads.
            Merge all lines of the same bubble or box into ONE region.
            Return ONLY a JSON array. Each item: {"box_2d":[ymin,xmin,ymax,xmax],"text":"<translation>","bg":"<#rrggbb dominant background color behind the original text>"}.
            box_2d is normalized to 0-1000 relative to the image and must tightly cover the ORIGINAL text area.
            If there is no text, return [].
        """.trimIndent()

        val prompt = buildString {
            append("Translate all text in this image into $lang.")
            if (context.isNotEmpty()) {
                append("\nPreviously translated lines (keep names and terms consistent): ")
                append(context.joinToString(" | "))
            }
        }

        val inline = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", inline))

        val safety = JSONArray()
        for (c in listOf(
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_DANGEROUS_CONTENT",
        )) safety.put(JSONObject().put("category", c).put("threshold", "BLOCK_NONE"))

        return JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.3).put("responseMimeType", "application/json"),
            )
            .put("safetySettings", safety)
            .toString()
    }

    private fun parse(body: String): List<Region> {
        val root = JSONObject(body)
        val cand = root.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw TranslationException("Gemini boş yanıt döndürdü (içerik filtresi olabilir).")
        val parts = cand.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
        }
        var raw = sb.toString().trim()
        if (raw.isEmpty()) {
            val reason = cand.optString("finishReason", "?")
            throw TranslationException("Gemini metin döndürmedi (finishReason=$reason).")
        }
        raw = raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        val arr: JSONArray = try {
            if (raw.startsWith("[")) {
                JSONArray(raw)
            } else {
                val o = JSONObject(raw)
                o.optJSONArray("regions") ?: o.optJSONArray("texts") ?: JSONArray()
            }
        } catch (e: Exception) {
            throw TranslationException("Gemini geçersiz JSON döndürdü.")
        }

        val out = ArrayList<Region>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val box = o.optJSONArray("box_2d") ?: continue
            if (box.length() < 4) continue
            val text = o.optString("text").trim()
            if (text.isEmpty()) continue
            val ymin = box.optDouble(0).coerceIn(0.0, 1000.0)
            val xmin = box.optDouble(1).coerceIn(0.0, 1000.0)
            val ymax = box.optDouble(2).coerceIn(0.0, 1000.0)
            val xmax = box.optDouble(3).coerceIn(0.0, 1000.0)
            if (ymax <= ymin || xmax <= xmin) continue
            var bg = o.optString("bg", "#ffffff").trim()
            if (!HEX.matches(bg)) bg = "#ffffff"
            out.add(Region(ymin, xmin, ymax, xmax, text, bg))
        }
        return out
    }

    private fun errorMessage(body: String): String? = try {
        JSONObject(body).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    private fun backoff(attempt: Int, retryAfter: String?): Long {
        val ra = retryAfter?.trim()?.toLongOrNull()
        if (ra != null) return min(max(ra, 1L) * 1000L, 60_000L)
        return min(1000L * (1L shl attempt), 16_000L) + (0..500).random()
    }

    companion object {
        private const val MAX_RETRY = 4
        private val HEX = Regex("^#[0-9a-fA-F]{6}$")
    }
}
