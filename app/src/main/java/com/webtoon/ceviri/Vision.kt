package com.webtoon.ceviri

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Tek bir OCR satırı (parça içi piksel koordinatları). */
class Ln(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val text: String, val conf: Float = 1f)

/** Balon: birleşmiş metin + konum + renkler. y, görselin tamamına göre. */
class Block(
    val text: String, val x: Int, val y: Int, val w: Int, val h: Int,
    val bg: String, val fg: String,
    /** Balonsuz, karışık arka plan üstündeki yazı. */
    val free: Boolean = false
)

/** server.py'deki balon gruplama / renk örnekleme mantığının Kotlin portu. */
object Vision {

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF

    private fun median(a: IntArray): Int {
        val s = a.copyOf()
        s.sort()
        return s[s.size / 2]
    }

    /** Kutunun çevresindeki pad kalınlığındaki halka: [R[], G[], B[]]. */
    private fun ring(px: IntArray, w: Int, h: Int, l: Ln, pad: Int): Array<IntArray> {
        val ox0 = max(0, l.x0 - pad)
        val oy0 = max(0, l.y0 - pad)
        val ox1 = min(w, l.x1 + pad)
        val oy1 = min(h, l.y1 + pad)
        val total = max(0, (ox1 - ox0) * (oy1 - oy0))
        val rr = IntArray(total)
        val gg = IntArray(total)
        val bb = IntArray(total)
        var n = 0
        for (y in oy0 until oy1) {
            val inY = y >= l.y0 && y < l.y1
            for (x in ox0 until ox1) {
                if (inY && x >= l.x0 && x < l.x1) continue
                val c = px[y * w + x]
                rr[n] = r(c); gg[n] = g(c); bb[n] = b(c)
                n++
            }
        }
        return arrayOf(rr.copyOf(n), gg.copyOf(n), bb.copyOf(n))
    }

    private fun regionBg(px: IntArray, w: Int, h: Int, l: Ln, pad: Int = 5): IntArray {
        val rg = ring(px, w, h, l, pad)
        if (rg[0].isEmpty()) return intArrayOf(255, 255, 255)
        return intArrayOf(median(rg[0]), median(rg[1]), median(rg[2]))
    }

    /** İki satır arasında balon kenarlığı gibi sürekli bir çizgi var mı? */
    private fun hasDivider(px: IntArray, w: Int, a: Ln, b2: Ln, bg: IntArray): Boolean {
        val top = if (a.y0 <= b2.y0) a else b2
        val bot = if (a.y0 <= b2.y0) b2 else a
        val ya = top.y1
        val yb = bot.y0
        val xs = max(top.x0, bot.x0)
        val xe = min(top.x1, bot.x1)
        if (yb - ya < 2 || xe - xs < 4) return false
        for (y in ya until yb) {
            var cnt = 0
            for (x in xs until xe) {
                val c = px[y * w + x]
                if (abs(r(c) - bg[0]) + abs(g(c) - bg[1]) + abs(b(c) - bg[2]) > 150) cnt++
            }
            if (cnt.toDouble() / (xe - xs) > 0.75) return true
        }
        return false
    }

    /** Aynı balona ait satırları birleştirir; her grup satır indekslerinin listesidir. */
    fun groupLines(px: IntArray, w: Int, h: Int, lines: List<Ln>): List<List<Int>> {
        val n = lines.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }

        val bgs = lines.map { regionBg(px, w, h, it) }
        for (i in 0 until n) {
            val a = lines[i]
            val ah = (a.y1 - a.y0).toDouble()
            val aw = (a.x1 - a.x0).toDouble()
            for (j in i + 1 until n) {
                val b2 = lines[j]
                val bh = (b2.y1 - b2.y0).toDouble()
                val bw = (b2.x1 - b2.x0).toDouble()
                if (ah <= 0 || bh <= 0) continue
                val ratio = ah / bh
                if (ratio < 0.55 || ratio > 1.8) continue
                if (abs(bgs[i][0] - bgs[j][0]) + abs(bgs[i][1] - bgs[j][1]) + abs(bgs[i][2] - bgs[j][2]) > 90) continue
                val href = max(ah, bh)
                val gapY = max(0.0, (max(a.y0, b2.y0) - min(a.y1, b2.y1)).toDouble())
                val ovX = (min(a.x1, b2.x1) - max(a.x0, b2.x0)).toDouble()
                val cxDist = abs((a.x0 + a.x1) / 2.0 - (b2.x0 + b2.x1) / 2.0)
                val stacked = gapY <= 0.9 * href &&
                    (ovX >= 0.25 * min(aw, bw) || cxDist <= 0.6 * max(aw, bw))
                val ovY = (min(a.y1, b2.y1) - max(a.y0, b2.y0)).toDouble()
                val gapX = max(0.0, (max(a.x0, b2.x0) - min(a.x1, b2.x1)).toDouble())
                val side = ovY >= 0.5 * min(ah, bh) && gapX <= 1.0 * href
                if (!(stacked || side)) continue
                if (stacked && gapY > 2 && hasDivider(px, w, a, b2, bgs[i])) continue
                parent[find(i)] = find(j)
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { mutableListOf() }.add(i)
        return groups.values.toList()
    }

    private fun lum(r: Int, g: Int, b: Int) = 0.299 * r + 0.587 * g + 0.114 * b

    private fun hex(r: Int, g: Int, b: Int) = String.format("#%02x%02x%02x", r, g, b)

    /** Balon arka plan rengi, yazı rengi ve arka planın düzgünsüzlüğü (std). */
    fun sampleColors(px: IntArray, w: Int, h: Int, l: Ln, pad: Int = 6): Triple<String, String, Double> {
        val rg = ring(px, w, h, l, pad)
        val iw = l.x1 - l.x0
        val ih = l.y1 - l.y0
        if (rg[0].isEmpty() || iw <= 0 || ih <= 0) return Triple("#ffffff", "#000000", 0.0)

        val bgR = median(rg[0])
        val bgG = median(rg[1])
        val bgB = median(rg[2])
        var dev = 0L
        for (k in rg[0].indices) {
            dev += abs(rg[0][k] - bgR) + abs(rg[1][k] - bgG) + abs(rg[2][k] - bgB)
        }
        val std = dev.toDouble() / rg[0].size / 3.0

        val m = iw * ih
        val dist = IntArray(m)
        val cols = IntArray(m)
        var q = 0
        for (y in l.y0 until l.y1) {
            for (x in l.x0 until l.x1) {
                val c = px[y * w + x]
                cols[q] = c
                dist[q] = abs(r(c) - bgR) + abs(g(c) - bgG) + abs(b(c) - bgB)
                q++
            }
        }
        val sorted = dist.copyOf()
        sorted.sort()
        val k = max(1, (m * 0.08).toInt())
        val thr = sorted[m - k]
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var cnt = 0
        for (t in 0 until m) {
            if (dist[t] >= thr) {
                sr += r(cols[t]); sg += g(cols[t]); sb += b(cols[t]); cnt++
            }
        }
        var fr = Math.round(sr.toDouble() / cnt).toInt()
        var fg = Math.round(sg.toDouble() / cnt).toInt()
        var fb = Math.round(sb.toDouble() / cnt).toInt()
        if (abs(lum(fr, fg, fb) - lum(bgR, bgG, bgB)) < 70) {
            val v = if (lum(bgR, bgG, bgB) > 128) 0 else 255
            fr = v; fg = v; fb = v
        }
        return Triple(hex(bgR, bgG, bgB), hex(fr, fg, fb), std)
    }

    /** Satırları tek metne çevirir; satır sonu tirelerini birleştirir. */
    fun joinText(parts: List<String>): String {
        var text = ""
        for (raw in parts) {
            val p = raw.trim()
            if (p.isEmpty()) continue
            text = if (text.endsWith("-") && !text.endsWith(" -")) {
                text.dropLast(1) + p
            } else if (text.isNotEmpty()) {
                "$text $p"
            } else p
        }
        return text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }
}
