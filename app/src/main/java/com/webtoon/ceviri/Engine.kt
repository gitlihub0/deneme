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
import kotlinx.coroutines.CancellationException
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

/** İki resmin birleşim yerinde bulunan, resim sınırını aşan cümlenin bir resme düşen parçası. */
private class SeamOut(
    val side: Int, val x: Int, val y: Int, val w: Int, val h: Int,
    val bg: String, val fg: String, val tr: String, val cover: List<IntArray>
)

/** Sınır analizi sonucu (side 0 = üstteki resmin altı, side 1 = alttaki resmin üstü). */
private class Seam(val outs: List<SeamOut>)

private class SItem(val side: Int, val orig: Block, val sh: Block)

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

    private val EDGE = 700 // resim sınırında okunan şerit yüksekliği (görsel pikseli)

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
        val prevUrl = msg.optString("prev", "").takeIf { it.startsWith("http") }
        val nextUrl = msg.optString("next", "").takeIf { it.startsWith("http") }
        val join = prefs.getBoolean("join_sentences", true) && prefs.getString("engine", "google") != "ai"
        val key = "$url|$y0|$y1|$join|$prevUrl|$nextUrl"
        synchronized(results) { results[key] }?.let { return JSONObject(it) }

        val file = fileFor(url, referer)
        val tile = gate.withPermit { withContext(Dispatchers.Default) { readTile(file, y0, y1) } }

        // Resim sınırı: önceki resmin altından / sonraki resmin üstüne uzanan cümleler birlikte çevrilir.
        val seamOuts = ArrayList<SeamOut>()
        if (join) {
            try {
                if (prevUrl != null && tile.ry0 == 0) {
                    seamFor(prevUrl, url, referer)?.outs?.forEach { if (it.side == 1) seamOuts.add(it) }
                }
                if (nextUrl != null && tile.ry1 >= tile.h) {
                    seamFor(url, nextUrl, referer)?.outs?.forEach { if (it.side == 0) seamOuts.add(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // sınır birleştirme başarısız: normal akış
            }
        }
        val mine = seamOuts.filter { val cy = it.y + it.h / 2; cy >= tile.ry0 && cy < tile.ry1 }
        val rest = tile.blocks.filter { b -> mine.none { o -> o.cover.any { c -> overlaps(b, c) } } }

        // Cümle birleştirme: . ! ? görene kadar balonlar tek parça çevrilir, sonra balonlara dağıtılır.
        // (Yapay zekâ motoru zaten bütün balonları sırayla ve bağlamıyla aldığı için birleştirilmez.)
        val chains = if (join) SentenceJoin.chains(rest) else rest.indices.map { listOf(it) }
        val tr = translateAll(chains.map { c -> Vision.joinText(c.map { rest[it].text }) })
        val arr = JSONArray()
        fun emit(x: Int, y: Int, w: Int, h: Int, bg: String, fg: String, text: String, s: String) {
            arr.put(
                JSONObject().put("text", text).put("x", x).put("y", y)
                    .put("w", w).put("h", h).put("bg", bg).put("fg", fg).put("tr", s)
            )
        }
        fun emitB(b: Block, s: String) = emit(b.x, b.y, b.w, b.h, b.bg, b.fg, b.text, s)
        chains.forEachIndexed { ci, c ->
            val members = c.map { rest[it] }
            val full = tr[ci].trim()
            if (SentenceJoin.onePanel(members)) {
                // Koyu panel: satırlara dağıtmadan tek kutuya tam cümle.
                if (full.isNotEmpty()) emitB(SentenceJoin.union(members), full)
            } else {
                val parts = SentenceJoin.split(full, members.map { it.text })
                members.forEachIndexed { k, b -> parts[k]?.let { emitB(b, it) } }
            }
        }
        for (o in mine) emit(o.x, o.y, o.w, o.h, o.bg, o.fg, "", o.tr)
        val out = JSONObject().put("W", tile.w).put("H", tile.h)
            .put("covered", JSONArray(listOf(tile.ry0, tile.ry1))).put("blocks", arr)
        synchronized(results) { results[key] = out.toString() }
        return out
    }

    private fun overlaps(b: Block, c: IntArray): Boolean {
        val ix = max(0, min(b.x + b.w, c[0] + c[2]) - max(b.x, c[0]))
        val iy = max(0, min(b.y + b.h, c[1] + c[3]) - max(b.y, c[1]))
        return ix.toLong() * iy > 0.3 * min(b.w.toLong() * b.h, c[2].toLong() * c[3])
    }

    // ---------- resim sınırında cümle birleştirme ----------

    private val seams = LinkedHashMap<String, Deferred<Seam?>>()

    /** Aynı sınırı iki resim de ister; analiz ve çeviri bir kez yapılır, ikisi aynı sonucu kullanır. */
    private suspend fun seamFor(aUrl: String, bUrl: String, referer: String): Seam? {
        val k = "$aUrl|$bUrl"
        val d = synchronized(seams) {
            seams[k] ?: run {
                while (seams.size >= 24) seams.remove(seams.keys.first())
                val nd = scope.async {
                    try {
                        computeSeam(aUrl, bUrl, referer)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
                seams[k] = nd
                nd
            }
        }
        val r = d.await()
        if (r == null) synchronized(seams) { if (seams[k] === d) seams.remove(k) }
        return r
    }

    private suspend fun readEdge(file: File, bottom: Boolean): Tile {
        val h = Src(file).use { it.h }
        return if (bottom) readTile(file, max(0, h - EDGE), h) else readTile(file, 0, min(h, EDGE))
    }

    private suspend fun computeSeam(aUrl: String, bUrl: String, referer: String): Seam {
        val fa = fileFor(aUrl, referer)
        val fb = fileFor(bUrl, referer)
        val ta = gate.withPermit { withContext(Dispatchers.Default) { readEdge(fa, true) } }
        val tb = gate.withPermit { withContext(Dispatchers.Default) { readEdge(fb, false) } }
        if (abs(ta.w - tb.w) > 0.02 * max(ta.w, tb.w)) return Seam(emptyList())

        // Üstteki resmin altı, alttaki resmin üstüne dikilir: üstteki resim bir yükseklik kadar yukarı kaydırılır.
        val items = ArrayList<SItem>()
        for (b in ta.blocks) items.add(SItem(0, b, Block(b.text, b.x, b.y - ta.h, b.w, b.h, b.bg, b.fg, b.lh)))
        for (b in tb.blocks) items.add(SItem(1, b, b))
        items.sortWith(compareBy({ it.sh.y }, { it.sh.x }))
        val chains = SentenceJoin.chains(items.map { it.sh })
        val cross = chains.filter { c -> c.any { items[it].side == 0 } && c.any { items[it].side == 1 } }
        if (cross.isEmpty()) return Seam(emptyList())

        val tr = translateAll(cross.map { c -> Vision.joinText(c.map { items[it].sh.text }) })
        val outs = ArrayList<SeamOut>()
        cross.forEachIndexed { ci, c ->
            val full = tr[ci].trim()
            if (full.isEmpty()) return@forEachIndexed
            val parts = SentenceJoin.split(full, c.map { items[it].sh.text })
            for (side in 0..1) {
                val idx = c.indices.filter { items[c[it]].side == side }
                if (idx.isEmpty()) continue
                val mem = idx.map { items[c[it]].orig }
                if (mem.size > 1 && SentenceJoin.onePanel(mem)) {
                    // Aynı resimdeki koyu panel satırları tek kutuda.
                    val u = SentenceJoin.union(mem)
                    val txt = idx.mapNotNull { parts[it] }.joinToString(" ").trim()
                    outs.add(SeamOut(side, u.x, u.y, u.w, u.h, u.bg, u.fg, txt,
                        mem.map { intArrayOf(it.x, it.y, it.w, it.h) }))
                } else {
                    for (k in idx) {
                        val b = items[c[k]].orig
                        parts[k]?.let {
                            outs.add(SeamOut(side, b.x, b.y, b.w, b.h, b.bg, b.fg, it,
                                listOf(intArrayOf(b.x, b.y, b.w, b.h))))
                        }
                    }
                }
            }
        }
        return Seam(outs)
    }

    // ---------- görsel indirme (WebView çerezleri + Referer ile) ----------

    private fun md5(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun cacheFile(url: String) = File(ctx.cacheDir, "wt_" + md5(url))

    private suspend fun fileFor(url: String, referer: String): File {
        val d = synchronized(downloads) {
            downloads[url] ?: run {
                while (downloads.size >= 8) {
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
        val lo = max(1, b - 400)
        val hi = min(src.h - 1, b + 400)
        if (hi - lo < 2) return b
        val bmp = src.region(lo, hi)
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        // En GENİŞ düz bandın ortasından kes: altyazı satırları arasındaki dar boşluk cümleyi bölmesin.
        // Eşit genişlikte olanlardan hedefe en yakın olan seçilir.
        var best = -1
        var bestLen = 0
        var start = -1
        for (row in 0..h) {
            var flat = false
            if (row < h) {
                var sum = 0.0
                var sq = 0.0
                for (x in 0 until w) {
                    val c = px[row * w + x]
                    val v = 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
                    sum += v
                    sq += v * v
                }
                val mean = sum / w
                flat = Math.sqrt(max(0.0, sq / w - mean * mean)) < 3.0
            }
            if (flat) {
                if (start < 0) start = row
            } else if (start >= 0) {
                val len = row - start
                val mid = lo + start + len / 2
                if (len > bestLen || (len == bestLen && abs(mid - b) < abs(best - b))) {
                    bestLen = len
                    best = mid
                }
                start = -1
            }
        }
        return if (best < 0) b else best
    }

    /**
     * Görseli okur; kutuları scale ile asıl boyuta çevirir.
     * Mevcut bir satırla çakışan okuma, yalnızca açıkça daha iyiyse (güven + bozukluk puanı) onun yerine geçer.
     * gate verilirse (sadeleştirilmiş görüntü) yalnız çerçeveli yazı gibi görünen kutular kabul edilir.
     */
    private suspend fun addLines(
        lines: MutableList<Ln>, img: Bitmap, scale: Float, w: Int, h: Int,
        gate: ((Int, Int, Int, Int) -> Boolean)? = null
    ) {
        val text = recognizer.process(InputImage.fromBitmap(img, 0)).await()
        val earlier = lines.toList()
        for (tb in text.textBlocks) for (l in tb.lines) {
            val r = l.boundingBox ?: continue
            val t = l.text.trim()
            if (t.isEmpty()) continue
            val c = l.confidence
            if (c > 0f && c < 0.25f) continue
            val weak = c > 0f && c < 0.5f // orta güven: yalnız düz zeminde kabul edilir
            val x0 = max(0, (r.left * scale).toInt())
            val y0 = max(0, (r.top * scale).toInt())
            val x1 = min(w, (r.right * scale).toInt())
            val y1 = min(h, (r.bottom * scale).toInt())
            if (x1 <= x0 || y1 <= y0) continue
            if (gate != null && !gate(x0, y0, x1, y1)) continue
            val hit = ArrayList<Int>()
            for (k in earlier.indices) {
                val e = earlier[k]
                val ix = max(0, min(x1, e.x1) - max(x0, e.x0))
                val iy = max(0, min(y1, e.y1) - max(y0, e.y0))
                if (ix * iy > 0.3 * min((x1 - x0) * (y1 - y0), (e.x1 - e.x0) * (e.y1 - e.y0))) hit.add(k)
            }
            val nl = Ln(x0, y0, x1, y1, t, weak, max(0f, c))
            val qn = OcrAssist.quality(t, c)
            if (hit.isEmpty()) {
                if (gate == null || qn >= 0.45) lines.add(nl)
            } else if (hit.size == 1) {
                val k = hit[0]
                val old = earlier[k]
                if (lines[k] === old && qn > OcrAssist.quality(old.text, old.conf) + 0.08) lines[k] = nl
            }
        }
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
            // İki okuma: önce asıl boyut, sonra yarı boyut. Çok iri yazılar ilk okumada kaçabiliyor;
            // ikinci okumadan yalnız ilkinde bulunmayan satırlar eklenir.
            val lines = ArrayList<Ln>()
            try {
                addLines(lines, bmp, 1f, w, h)
                if (w >= 64 && h >= 64) {
                    val small = Bitmap.createScaledBitmap(bmp, w / 2, h / 2, true)
                    try {
                        addLines(lines, small, 2f, w, h)
                    } finally {
                        small.recycle()
                    }
                }
                // Üçüncü okuma: çerçeveli yazı varsa dolguyu siyaha çevirip tekrar oku.
                val o = OcrAssist.analyse(px, w, h)
                if (o != null && OcrAssist.worthReading(o)) {
                    val sb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    try {
                        sb.setPixels(OcrAssist.render(o), 0, w, 0, 0, w, h)
                        addLines(lines, sb, 1f, w, h) { gx0, gy0, gx1, gy1 -> OcrAssist.outlinedBox(o, gx0, gy0, gx1, gy1) }
                    } finally {
                        sb.recycle()
                    }
                }
            } finally {
                bmp.recycle()
            }
            // OCR'ın nokta okuduğu virgülleri piksellerden düzelt.
            for (i in lines.indices) lines[i] = OcrAssist.fixComma(px, w, h, lines[i])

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
                if (members.all { it.weak } && std >= 20) continue
                val lh = members.map { it.y1 - it.y0 }.sorted()[members.size / 2] // tipik satır yüksekliği (punto)
                blocks.add(Block(t, x0, yy0 + ry0, x1 - x0, yy1 - yy0, bg, fg, lh))
            }
            blocks.sortWith(compareBy({ it.y }, { it.x })) // okuma sırası: yukarıdan aşağı
            Tile(src.w, src.h, ry0, ry1, blocks)
        }
    }

    // ---------- çeviri ----------

    private suspend fun translateAll(texts: List<String>): List<String> = coroutineScope {
        if (texts.isEmpty()) return@coroutineScope emptyList<String>()
        val items = texts.map { t ->
            val caps = t == t.uppercase() && Regex("[A-Z]").containsMatchIn(t)
            caps to (if (caps) sentenceCase(t) else t).replace(Regex("\\bi\\b"), "I")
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
        val res = out ?: items.map { async { googleTr(it.second) } }.awaitAll()
        if (res.all { it.isEmpty() }) throw IOException("Çeviri servisine ulaşılamadı (internet var mı?)")
        res.mapIndexed { k, s -> if (items[k].first) s.uppercase(Locale("tr")) else s }
    }

    private fun sentenceCase(t: String): String =
        Regex("(^|[.!?…]\\s+)(\\p{Ll})").replace(t.lowercase(Locale.ROOT)) { m ->
            m.groupValues[1] + m.groupValues[2].uppercase(Locale.ROOT)
        }

    private val aiSystem = "Sen bir webtoon ve çizgi roman çevirmenisin. Kullanıcı, aynı sayfadan okuma sırasına göre " +
        "dizilmiş İngilizce konuşma balonlarını JSON dizisi olarak verir. Her balonu doğal, akıcı günlük Türkçeye çevir; " +
        "balonlar birbirinin devamı olabilir, bağlamı kullan. Hiçbir İngilizce sözcüğü çevirmeden bırakma. Metinde OCR hataları olabilir, anlamı tahmin ederek düzelt. " +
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
