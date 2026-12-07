package com.webtoon.ceviri

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.webkit.CookieManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Görselin bir parçası: okunan aralık ve (çevrilmemiş) balonlar. */
private class Tile(val w: Int, val h: Int, val ry0: Int, val ry1: Int, val blocks: List<Block>)

/** Büyük webtoon görselini belleğe tamamen yüklemeden bölge bölge okumak için sarmalayıcı. */
private class Src(file: File) : Closeable {
    val w: Int
    val h: Int
    private val dec: BitmapRegionDecoder?
    private val full: Bitmap?

    init {
        @Suppress("DEPRECATION")
        val d = try {
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        } catch (e: Exception) {
            null
        }
        if (d != null) {
            dec = d; full = null; w = d.width; h = d.height
        } else {
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: throw IOException("Görsel çözülemedi")
            dec = null; full = bmp; w = bmp.width; h = bmp.height
        }
    }

    fun region(y0: Int, y1: Int): Bitmap {
        val d = dec
        if (d != null) {
            val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            return d.decodeRegion(Rect(0, y0, w, y1), o) ?: throw IOException("Bölge çözülemedi")
        }
        return Bitmap.createBitmap(full!!, 0, y0, w, y1 - y0)
    }

    override fun close() {
        dec?.recycle()
        full?.recycle()
    }
}

class Engine(
    private val ctx: Context,
    private val prefs: SharedPreferences,
    private val userAgent: String
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(2)
    private val results = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 300
    }
    private val downloads = LinkedHashMap<String, Deferred<File>>()

    /** Kullanıcıya kısa uyarı göstermek için (ör. seçilen çeviri motoru çalışmadı). */
    var notice: ((String) -> Unit)? = null
    private var lastSay = 0L

    private fun say(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastSay > 20_000) {
            lastSay = now
            notice?.invoke(msg)
        }
    }

    init {
        ctx.cacheDir.listFiles()?.filter { it.name.startsWith("wt_") }?.forEach { it.delete() }
    }

    suspend fun handle(msg: JSONObject): JSONObject {
        val url = msg.getString("url")
        if (!url.startsWith("http")) throw IOException("Desteklenmeyen adres")
        val referer = msg.optString("referer", "")
        val y0 = if (msg.has("y0") && !msg.isNull("y0")) msg.getDouble("y0").toInt() else null
        val y1 = if (msg.has("y1") && !msg.isNull("y1")) msg.getDouble("y1").toInt() else null
        val key = "$url|$y0|$y1"
        synchronized(results) { results[key] }?.let { return JSONObject(it) }

        val file = fileFor(url, referer)
        val tile = gate.withPermit { withContext(Dispatchers.Default) { readTile(file, y0, y1) } }
        val tr = translateAll(tile.blocks)

        val arr = JSONArray()
        tile.blocks.forEachIndexed { k, b ->
            val s = tr[k].trim()
            if (s.isNotEmpty()) {
                arr.put(
                    JSONObject().put("text", b.text).put("x", b.x).put("y", b.y)
                        .put("w", b.w).put("h", b.h).put("bg", b.bg).put("fg", b.fg).put("tr", s)
                )
            }
        }
        val out = JSONObject().put("W", tile.w).put("H", tile.h)
            .put("covered", JSONArray(listOf(tile.ry0, tile.ry1))).put("blocks", arr)
        synchronized(results) { results[key] = out.toString() }
        return out
    }

    // ---------- görsel indirme (WebView çerezleri + Referer ile) ----------

    private fun md5(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun cacheFile(url: String) = File(ctx.cacheDir, "wt_" + md5(url))

    private suspend fun fileFor(url: String, referer: String): File {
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

    // ---------- OCR ----------

    /** Kesme noktasını en yakın düz renkli satıra kaydırır (balonu ortadan bölmemek için). */
    private fun snap(src: Src, b: Int): Int {
        if (b <= 0) return 0
        if (b >= src.h) return src.h
        val lo = max(1, b - 250)
        val hi = min(src.h - 1, b + 250)
        if (hi - lo < 2) return b
        val bmp = src.region(lo, hi)
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        var best = -1
        var bd = Int.MAX_VALUE
        for (row in 0 until h) {
            var sum = 0.0
            var sq = 0.0
            for (x in 0 until w) {
                val c = px[row * w + x]
                val v = 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
                sum += v
                sq += v * v
            }
            val mean = sum / w
            val sd = Math.sqrt(max(0.0, sq / w - mean * mean))
            if (sd < 3.0) {
                val y = row + lo
                val dd = abs(y - b)
                if (dd < bd) { bd = dd; best = y }
            }
        }
        return if (best < 0) b else best
    }

    private suspend fun readTile(file: File, y0: Int?, y1: Int?): Tile {
        return Src(file).use { src ->
            val ry0 = if (y0 == null || y1 == null) 0 else snap(src, y0)
            val ry1 = if (y0 == null || y1 == null) src.h else snap(src, y1)
            if (ry1 - ry0 < 8) return@use Tile(src.w, src.h, ry0, ry1, emptyList())

            val bmp = src.region(ry0, ry1)
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val text = try {
                recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
            } finally {
                bmp.recycle()
            }

            val lines = ArrayList<Ln>()
            for (tb in text.textBlocks) for (l in tb.lines) {
                val r = l.boundingBox ?: continue
                val t = l.text.trim()
                if (t.isEmpty()) continue
                val c = l.confidence
                if (c > 0f && c < 0.5f) continue
                val x0 = max(0, r.left)
                val yy0 = max(0, r.top)
                val x1 = min(w, r.right)
                val yy1 = min(h, r.bottom)
                if (x1 <= x0 || yy1 <= yy0) continue
                lines.add(Ln(x0, yy0, x1, yy1, t))
            }

            val blocks = ArrayList<Block>()
            for (g in Vision.groupLines(px, w, h, lines)) {
                val members = g.map { lines[it] }
                    .sortedWith(compareBy({ Math.round(it.y0 / 8.0) }, { it.x0 }))
                val t = TextCleanup.clean(Vision.joinText(members.map { it.text }))
                if (t.isEmpty() || TextCleanup.looksGarbled(t)) continue
                var letters = 0
                for (ch in t) if (ch in 'A'..'Z' || ch in 'a'..'z') letters++
                val nonspace = t.count { it != ' ' }
                if (t.length < 2 || nonspace == 0 || letters.toDouble() / nonspace < 0.5) continue
                val x0 = members.minOf { it.x0 }
                val yy0 = members.minOf { it.y0 }
                val x1 = members.maxOf { it.x1 }
                val yy1 = members.maxOf { it.y1 }
                val (bg, fg, std) = Vision.sampleColors(px, w, h, Ln(x0, yy0, x1, yy1, ""))
                if (std >= 50) continue // arka planı karışık: resim üstü efekt yazısı
                blocks.add(Block(t, x0, yy0 + ry0, x1 - x0, yy1 - yy0, bg, fg))
            }
            blocks.sortWith(compareBy({ it.y }, { it.x })) // okuma sırası: yukarıdan aşağı
            Tile(src.w, src.h, ry0, ry1, blocks)
        }
    }

    // ---------- çeviri ----------

    private suspend fun translateAll(blocks: List<Block>): List<String> = coroutineScope {
        if (blocks.isEmpty()) return@coroutineScope emptyList<String>()
        val items = blocks.map { it.text }.map { t ->
            val caps = t == t.uppercase() && Regex("[A-Z]").containsMatchIn(t)
            caps to (if (caps) t.lowercase() else t).replace(Regex("\\bi\\b"), "I")
        }
        val queries = items.map { it.second }
        var out: List<String>? = null
        try {
            out = when (prefs.getString("engine", "google")) {
                "deepl" -> {
                    val key = prefs.getString("deepl", "")?.trim().orEmpty()
                    if (key.isEmpty()) throw IOException("DeepL anahtarı girilmemiş")
                    deepl(queries, key)
                }
                "ai" -> ai(queries)
                else -> null
            }
        } catch (e: Exception) {
            say("Seçilen çeviri motoru çalışmadı (${e.message}); Google kullanıldı.")
        }
        val res = out ?: googleWithContext(blocks, items)
        if (res.all { it.isEmpty() }) throw IOException("Çeviri servisine ulaşılamadı (internet var mı?)")
        res.mapIndexed { k, s -> if (items[k].first) s.uppercase(Locale("tr")) else s }
    }

    // ---------- Google için bağlam: ',' / '...' ile biten balonu sıradakiyle birlikte çevir ----------

    private val ctxMaxGroup = 3          // en fazla kaç balon tek cümle gibi çevrilir
    private val ctxMaxGap = 2.0          // dikey boşluk <= bu sayı x balon yüksekliği
    private val ctxMaxCenterDist = 1.5   // yatay merkez farkı <= bu sayı x geniş balonun genişliği
    private val ctxMaxBgDiff = 90        // balon arka plan renkleri en fazla bu kadar farklı olabilir
    private val dotsRe = Regex("""\.{2,}|…""")
    private val commaRe = Regex(",")

    private fun bgDiff(a: String, b: String): Int = try {
        var d = 0
        for (i in 0 until 3) {
            val x = Integer.parseInt(a.substring(1 + 2 * i, 3 + 2 * i), 16)
            val y = Integer.parseInt(b.substring(1 + 2 * i, 3 + 2 * i), 16)
            d += abs(x - y)
        }
        d
    } catch (e: Exception) {
        Int.MAX_VALUE
    }

    /** Birlikte çevrilecek balon grupları (indeks listeleri). Her balon tam bir grupta yer alır. */
    private fun mergeGroups(blocks: List<Block>, items: List<Pair<Boolean, String>>): List<List<Int>> {
        val n = blocks.size
        val next = IntArray(n) { -1 }
        val taken = BooleanArray(n)
        // blocks (y, x) sırasında: aday her zaman a'dan sonra gelir, döngü oluşmaz.
        for (a in 0 until n) {
            val ta = items[a].second.trimEnd()
            val comma = ta.endsWith(",")
            val dots = !comma && (ta.endsWith("...") || ta.endsWith("…"))
            if (!comma && !dots) continue
            if (ta.none { it.isLetter() }) continue
            val A = blocks[a]
            var best = -1
            var bestScore = Double.MAX_VALUE
            for (j in a + 1 until n) {
                if (taken[j] || items[j].first != items[a].first) continue
                val B = blocks[j]
                val hm = max(A.h, B.h).toDouble()
                val gap = max(0, B.y - (A.y + A.h)).toDouble()
                if (gap > ctxMaxGap * hm) continue
                val cxd = abs((A.x + A.w / 2.0) - (B.x + B.w / 2.0))
                if (cxd > ctxMaxCenterDist * max(A.w, B.w)) continue
                if (bgDiff(A.bg, B.bg) > ctxMaxBgDiff) continue
                // "..." sonrası büyük harfle başlıyorsa yeni cümledir; birleştirme
                if (dots && !items[a].first) {
                    val c = items[j].second.firstOrNull { it.isLetter() }
                    if (c != null && c.isUpperCase()) continue
                }
                val score = gap + cxd * 0.3
                if (score < bestScore) { bestScore = score; best = j }
            }
            if (best >= 0) { next[a] = best; taken[best] = true }
        }
        val covered = BooleanArray(n)
        val groups = ArrayList<List<Int>>()
        for (i in 0 until n) {
            if (covered[i]) continue
            val g = arrayListOf(i)
            covered[i] = true
            var cur = i
            while (next[cur] >= 0 && g.size < ctxMaxGroup && !covered[next[cur]]) {
                cur = next[cur]
                g.add(cur)
                covered[cur] = true
            }
            groups.add(g)
        }
        return groups
    }

    /**
     * Birleşik çeviriyi, kaynaktaki ',' / '...' konumuna karşılık gelen noktalamadan böler.
     * Güvenilir bir bölme noktası bulunamazsa null döner (çağıran balonları ayrı çevirir).
     */
    private fun splitTranslation(parts: List<String>, tr: String): List<String>? {
        val joined = parts.joinToString(" ")
        val cuts = ArrayList<Int>()
        var lastCut = 0
        var end = 0 // kaynakta bu parçanın bittiği konum (son harften sonra)
        for (k in 0 until parts.size - 1) {
            end = if (k == 0) parts[0].length else end + 1 + parts[k].length
            val re = if (parts[k].endsWith(",")) commaRe else dotsRe
            val src = re.findAll(joined).map { it.range.last }.toList()
            val ord = src.indexOf(end - 1)
            if (ord < 0) return null
            val dst = re.findAll(tr).map { it.range.last + 1 }.toList()
            val pos: Int = if (dst.size == src.size) {
                dst[ord] // işaret sayısı aynı: aynı sıradakini seç
            } else {
                // sayı tutmuyor: kaynaktaki göreli konuma en yakın işareti seç
                val exp = end.toDouble() / joined.length * tr.length
                val c = dst.minByOrNull { abs(it - exp) } ?: return null
                if (abs(c - exp) > 0.3 * tr.length) return null
                c
            }
            if (pos <= lastCut) return null
            cuts.add(pos)
            lastCut = pos
        }
        val out = ArrayList<String>()
        var from = 0
        for (c in cuts + tr.length) {
            val seg = tr.substring(from, c).trim()
            if (seg.none { it.isLetter() }) return null
            out.add(seg)
            from = c
        }
        return out
    }

    private suspend fun googleWithContext(blocks: List<Block>, items: List<Pair<Boolean, String>>): List<String> =
        coroutineScope {
            val res = arrayOfNulls<String>(items.size)
            mergeGroups(blocks, items).map { g ->
                async {
                    if (g.size == 1) {
                        res[g[0]] = googleTr(items[g[0]].second)
                    } else {
                        val parts = g.map { items[it].second.trim() }
                        val tr = googleTr(parts.joinToString(" "))
                        val split = if (tr.isEmpty()) null else splitTranslation(parts, tr)
                        if (split != null) {
                            g.forEachIndexed { k, idx -> res[idx] = split[k] }
                        } else {
                            // bölünemedi: eski davranış, her balon ayrı
                            g.map { idx -> async { googleTr(items[idx].second) } }
                                .awaitAll().forEachIndexed { k, t -> res[g[k]] = t }
                        }
                    }
                }
            }.awaitAll()
            res.map { it ?: "" }
        }

    private val aiSystem = "Sen bir webtoon ve çizgi roman çevirmenisin. Kullanıcı, aynı sayfadan okuma sırasına göre " +
        "dizilmiş İngilizce konuşma balonlarını JSON dizisi olarak verir. Her balonu doğal, akıcı günlük Türkçeye çevir; " +
        "balonlar birbirinin devamı olabilir, bağlamı kullan. Metinde OCR hataları olabilir, anlamı tahmin ederek düzelt. " +
        "Çeviriyi kısa tut, balona sığmalı. Özel adları koru, ses efektlerini kısaca karşılığıyla yaz. " +
        "Çıktı yalnızca girişle aynı uzunlukta bir JSON dizisi olsun: her öğe ilgili balonun çevirisi. Başka hiçbir şey yazma."

    /** Bir parçadaki bütün balonlar tek istekte, bağlamıyla çevrilir. */
    private suspend fun ai(texts: List<String>): List<String> = withContext(Dispatchers.IO) {
        val provider = prefs.getString("ai_provider", "claude") ?: "claude"
        val key = prefs.getString("ai_key", "")?.trim().orEmpty()
        if (key.isEmpty()) throw IOException("Yapay zekâ anahtarı girilmemiş")
        val model = prefs.getString("ai_model", "")?.trim().orEmpty()
            .ifEmpty { if (provider == "gemini") "gemini-2.5-flash" else "claude-haiku-5-5" }
        val user = JSONArray(texts).toString()
        val json = "application/json".toMediaType()
        val reply: String
        if (provider == "gemini") {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", aiSystem))))
                .put("contents", JSONArray().put(JSONObject().put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", user)))))
                .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                .header("x-goog-api-key", key)
                .post(body.toString().toRequestBody(json)).build()
            reply = http.newCall(req).execute().use { r ->
                val s = r.body!!.string()
                if (!r.isSuccessful) throw IOException("Gemini HTTP ${r.code}")
                JSONObject(s).getJSONArray("candidates").getJSONObject(0).getJSONObject("content")
                    .getJSONArray("parts").getJSONObject(0).getString("text")
            }
        } else {
            val body = JSONObject()
                .put("model", model)
                .put("max_tokens", min(4000, 300 + texts.size * 150))
                .put("system", aiSystem)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
            val req = Request.Builder().url("https://api.anthropic.com/v1/messages")
                .header("x-api-key", key)
                .header("anthropic-version", "2023-06-01")
                .post(body.toString().toRequestBody(json)).build()
            reply = http.newCall(req).execute().use { r ->
                val s = r.body!!.string()
                if (!r.isSuccessful) throw IOException("Claude HTTP ${r.code}")
                JSONObject(s).getJSONArray("content").getJSONObject(0).getString("text")
            }
        }
        parseList(reply, texts.size)
    }

    private fun parseList(reply: String, n: Int): List<String> {
        val a = reply.indexOf('[')
        val b = reply.lastIndexOf(']')
        if (a < 0 || b <= a) throw IOException("Yapay zekâ yanıtı anlaşılamadı")
        val arr = JSONArray(reply.substring(a, b + 1))
        if (arr.length() != n) throw IOException("${arr.length()} çeviri geldi, $n bekleniyordu")
        return List(n) { arr.optString(it, "") }
    }

    private suspend fun googleTr(q: String): String = withContext(Dispatchers.IO) {
        try {
            val u = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=tr&dt=t&q=" +
                URLEncoder.encode(q, "UTF-8")
            http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                if (!r.isSuccessful) return@use ""
                val a = JSONArray(r.body!!.string()).getJSONArray(0)
                val sb = StringBuilder()
                for (i in 0 until a.length()) sb.append(a.getJSONArray(i).optString(0, ""))
                sb.toString()
            }
        } catch (e: Exception) {
            ""
        }
    }

    private suspend fun deepl(texts: List<String>, key: String): List<String> = withContext(Dispatchers.IO) {
        val host = if (key.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val out = ArrayList<String>()
        var i = 0
        while (i < texts.size) {
            val part = texts.subList(i, min(texts.size, i + 50))
            val body = JSONObject().put("text", JSONArray(part)).put("source_lang", "EN")
                .put("target_lang", "TR").toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("https://$host/v2/translate")
                .header("Authorization", "DeepL-Auth-Key $key").post(body).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("DeepL HTTP ${r.code}")
                val tr = JSONObject(r.body!!.string()).getJSONArray("translations")
                for (k in 0 until tr.length()) out.add(tr.getJSONObject(k).getString("text"))
            }
            i += 50
        }
        out
    }
}
