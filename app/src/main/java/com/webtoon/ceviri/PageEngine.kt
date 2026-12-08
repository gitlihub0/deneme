package com.webtoon.ceviri

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Okuma hassasiyetine bağlı eşikler. */
private class Opts(val minConf: Float, val maxStd: Double, val debug: Boolean, val free: Boolean) {
    companion object {
        // 0 sıkı, 1 normal (eski sabitler), 2 gevşek, 3 çok gevşek
        private val conf = floatArrayOf(0.6f, 0.5f, 0.3f, 0f)
        private val std = doubleArrayOf(40.0, 50.0, 70.0, 100.0)
        fun from(p: AppPrefs) = Opts(conf[p.sensitivity], std[p.sensitivity], p.debug, p.freeText)
    }
}

/**
 * Sayfa katmanından (content.js) gelen "şu görselin şu aralığını oku" isteklerini karşılar:
 * görseli indirir, OCR ile satırları okur, balonlara gruplar, renkleri örnekler.
 * Çeviri aşaması (4. aşama) buraya eklenecek.
 */
class PageEngine(ctx: Context, private val prefs: AppPrefs, userAgent: String) {
    private val store = ImageStore(ctx, userAgent)
    private val ocr: OcrEngine = MlKitOcr()
    private val gate = Semaphore(2)
    private val results = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 300
    }

    /** Kullanıcıya kısa uyarı göstermek için. */
    var notice: ((String) -> Unit)? = null
    private var lastSay = 0L

    private fun say(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastSay > 20_000) {
            lastSay = now
            notice?.invoke(msg)
        }
    }

    suspend fun handle(msg: JSONObject): JSONObject {
        val url = msg.getString("url")
        if (!url.startsWith("http")) throw IOException("Desteklenmeyen adres")
        val lang = prefs.sourceLang
        if (!ocr.supports(lang)) {
            say("${Languages.name(lang)} dili için ${ocr.title} yetersiz. Şimdilik yalnızca Latin harfli diller okunur.")
            throw IOException("Kaynak dil desteklenmiyor: $lang")
        }
        val o = Opts.from(prefs)
        val referer = msg.optString("referer", "")
        val y0 = if (msg.has("y0") && !msg.isNull("y0")) msg.getDouble("y0").toInt() else null
        val y1 = if (msg.has("y1") && !msg.isNull("y1")) msg.getDouble("y1").toInt() else null
        val key = "$lang|${prefs.sensitivity}|${o.debug}|${o.free}|$url|$y0|$y1"
        synchronized(results) { results[key] }?.let { return JSONObject(it) }

        val file = store.fileFor(url, referer)
        val tile = gate.withPermit { withContext(Dispatchers.Default) { readTile(file, y0, y1, lang, o) } }

        val arr = JSONArray()
        for (b in tile.blocks) {
            arr.put(
                JSONObject().put("text", b.text).put("x", b.x).put("y", b.y)
                    .put("w", b.w).put("h", b.h).put("bg", b.bg).put("fg", b.fg).put("free", b.free)
            )
        }
        val out = JSONObject().put("W", tile.w).put("H", tile.h)
            .put("covered", JSONArray(listOf(tile.ry0, tile.ry1))).put("blocks", arr)
        if (o.debug) {
            val rj = JSONArray()
            for (r in tile.rejected) {
                rj.put(JSONObject().put("x", r.x).put("y", r.y).put("w", r.w).put("h", r.h).put("why", r.why))
            }
            out.put("debug", true).put("rejected", rj)
        }
        synchronized(results) { results[key] = out.toString() }
        return out
    }

    private suspend fun readTile(file: File, y0: Int?, y1: Int?, lang: String, o: Opts): Tile {
        val english = lang == "en"
        return Src(file).use { src ->
            val ry0 = if (y0 == null || y1 == null) 0 else snap(src, y0)
            val ry1 = if (y0 == null || y1 == null) src.h else snap(src, y1)
            if (ry1 - ry0 < 8) return@use Tile(src.w, src.h, ry0, ry1, emptyList())

            val bmp = src.region(ry0, ry1)
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val raw = try {
                ocr.recognize(bmp, lang)
            } finally {
                bmp.recycle()
            }

            val rej = ArrayList<Rej>()
            fun reject(x0: Int, yy0: Int, x1: Int, yy1: Int, why: String) {
                rej.add(Rej(x0, yy0 + ry0, x1 - x0, yy1 - yy0, why))
            }

            // 1) Düşük güvenli satırlar
            val lines = ArrayList<Ln>()
            for (l in raw) {
                if (l.conf > 0f && l.conf < o.minConf) {
                    reject(l.x0, l.y0, l.x1, l.y1, "güven %.2f".format(l.conf))
                } else {
                    lines.add(l)
                }
            }

            // 2) Balonlara grupla ve süz
            val blocks = ArrayList<Block>()
            for (g in Vision.groupLines(px, w, h, lines)) {
                val members = g.map { lines[it] }
                    .sortedWith(compareBy({ Math.round(it.y0 / 8.0) }, { it.x0 }))
                val x0 = members.minOf { it.x0 }
                val yy0 = members.minOf { it.y0 }
                val x1 = members.maxOf { it.x1 }
                val yy1 = members.maxOf { it.y1 }

                val t = TextCleanup.clean(Vision.joinText(members.map { it.text }), english)
                if (t.isEmpty()) { reject(x0, yy0, x1, yy1, "temizlikte boşaldı"); continue }
                if (TextCleanup.looksGarbled(t, english)) { reject(x0, yy0, x1, yy1, "çöp metin: $t"); continue }
                val letters = t.count { it.isLetter() }
                val nonspace = t.count { it != ' ' }
                if (t.length < 2 || nonspace == 0 || letters.toDouble() / nonspace < 0.5) {
                    reject(x0, yy0, x1, yy1, "harf oranı düşük: $t")
                    continue
                }
                val (bg, fg, std) = Vision.sampleColors(px, w, h, Ln(x0, yy0, x1, yy1, ""))
                val busy = std >= o.maxStd
                if (busy && !o.free) {
                    reject(x0, yy0, x1, yy1, "arka plan karışık (${"%.0f".format(std)}): $t")
                    continue // resim üstü efekt yazısı
                }
                blocks.add(Block(t, x0, yy0 + ry0, x1 - x0, yy1 - yy0, bg, fg, busy))
            }
            blocks.sortWith(compareBy({ it.y }, { it.x })) // okuma sırası: yukarıdan aşağı
            Tile(src.w, src.h, ry0, ry1, blocks, rej)
        }
    }
}
