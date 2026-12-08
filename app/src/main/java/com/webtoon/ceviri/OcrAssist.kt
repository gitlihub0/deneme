package com.webtoon.ceviri

import kotlin.math.max
import kotlin.math.min

/**
 * OCR'a yardımcı piksel işlemleri (internet gerektirmez, ucuzdur):
 *  1. Çerçeveli (konturlu) yazıyı sadeleştirme: harflerin iç dolgusunu düz siyah, her şeyi beyaz yapar.
 *     Çerçeve kelime aralarını kapattığı için ML Kit bu yazıda sözcükleri birleştiriyor / harfleri yanlış okuyor.
 *  2. OCR'ın nokta okuduğu virgülü piksellerden ayırt etme (virgül aşağı sarkar, nokta sarkmaz).
 *  3. Aynı satırın iki farklı okumasından daha makul olanı seçmek için basit bir kalite puanı.
 */
object OcrAssist {

    /** Çerçeve analizi sonucu: dolgu ve dış çerçeve maskeleri. */
    class Outlined(val w: Int, val h: Int, val fill: BooleanArray, val rim: BooleanArray)

    private fun lumOf(c: Int): Double =
        0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)

    /**
     * Dıştan içe: açık zemin (dış) -> koyu çerçeve (zemine değen) -> açık dolgu (çerçevenin içinde).
     * Harf içindeki delikler (O, A, B...) bir kat daha içte olduğu için dolguya girmez.
     */
    fun analyse(px: IntArray, w: Int, h: Int, thr: Double = 190.0): Outlined? {
        val n = w * h
        if (n <= 0 || px.size < n) return null
        val dark = BooleanArray(n) { lumOf(px[it]) < thr }
        val st = ByteArray(n) // 0 görülmedi, 1 dış zemin, 2 çerçeve, 3 dolgu
        val q = IntArray(n)
        var head = 0
        var tail = 0

        fun push(i: Int, s: Byte) {
            st[i] = s
            q[tail++] = i
        }

        fun spread(s: Byte, wantDark: Boolean) {
            while (head < tail) {
                val i = q[head++]
                val x = i % w
                val y = i / w
                if (x > 0) { val j = i - 1; if (st[j].toInt() == 0 && dark[j] == wantDark) push(j, s) }
                if (x < w - 1) { val j = i + 1; if (st[j].toInt() == 0 && dark[j] == wantDark) push(j, s) }
                if (y > 0) { val j = i - w; if (st[j].toInt() == 0 && dark[j] == wantDark) push(j, s) }
                if (y < h - 1) { val j = i + w; if (st[j].toInt() == 0 && dark[j] == wantDark) push(j, s) }
            }
        }

        fun touches(i: Int, s: Int): Boolean {
            val x = i % w
            val y = i / w
            return (x > 0 && st[i - 1].toInt() == s) || (x < w - 1 && st[i + 1].toInt() == s) ||
                (y > 0 && st[i - w].toInt() == s) || (y < h - 1 && st[i + w].toInt() == s)
        }

        // 1) kenardan başlayan açık bölge = dış zemin
        for (x in 0 until w) {
            if (!dark[x] && st[x].toInt() == 0) push(x, 1)
            val b = (h - 1) * w + x
            if (!dark[b] && st[b].toInt() == 0) push(b, 1)
        }
        for (y in 0 until h) {
            val l = y * w
            if (!dark[l] && st[l].toInt() == 0) push(l, 1)
            val r = y * w + w - 1
            if (!dark[r] && st[r].toInt() == 0) push(r, 1)
        }
        spread(1, false)

        // 2) dış zemine değen koyu bölge = çerçeve
        for (i in 0 until n) if (dark[i] && st[i].toInt() == 0 && touches(i, 1)) push(i, 2)
        spread(2, true)

        // 3) çerçeveye değen, dışta kalmamış açık bölge = dolgu
        for (i in 0 until n) if (!dark[i] && st[i].toInt() == 0 && touches(i, 2)) push(i, 3)
        spread(3, false)

        val fill = BooleanArray(n) { st[it].toInt() == 3 }
        val rim = BooleanArray(n) { st[it].toInt() == 2 }
        return Outlined(w, h, fill, rim)
    }

    /** Kutunun içinde çerçeveli yazı gibi mi? Dolgu yoğun ve çerçeveyle kıyaslanabilir olmalı. */
    fun outlinedBox(o: Outlined, x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        val ax0 = max(0, x0)
        val ay0 = max(0, y0)
        val ax1 = min(o.w, x1)
        val ay1 = min(o.h, y1)
        if (ax1 <= ax0 || ay1 <= ay0) return false
        var f = 0
        var d = 0
        for (y in ay0 until ay1) {
            val row = y * o.w
            for (x in ax0 until ax1) {
                if (o.fill[row + x]) f++
                if (o.rim[row + x]) d++
            }
        }
        val area = (ax1 - ax0) * (ay1 - ay0)
        // Normal koyu yazı: yoğunluk ~0.02, oran ~0.14. Çerçeveli yazı: yoğunluk ~0.2, oran ~0.45+.
        return f >= 0.10 * area && f >= 0.30 * max(1, d)
    }

    /** Görselde çerçeveli yazı olma ihtimali var mı? (Boşuna fazladan OCR yapmamak için kaba kontrol.) */
    fun worthReading(o: Outlined): Boolean {
        val cell = 24
        var strong = 0
        var cy = 0
        while (cy < o.h) {
            var cx = 0
            while (cx < o.w) {
                if (outlinedBox(o, cx, cy, cx + cell, cy + cell)) strong++
                if (strong >= 8) return true
                cx += cell
            }
            cy += cell
        }
        return false
    }

    /** OCR için: dolgu siyah, geri kalan (zemin + çerçeve) beyaz. */
    fun render(o: Outlined): IntArray {
        val out = IntArray(o.w * o.h)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        for (i in out.indices) out[i] = if (o.fill[i]) black else white
        return out
    }

    // ---------- virgül / nokta ----------

    private fun parseHex(hex: String): IntArray {
        val v = hex.removePrefix("#").toIntOrNull(16) ?: return intArrayOf(255, 255, 255)
        return intArrayOf((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
    }

    /**
     * Satır tek bir "." ile bitiyorsa son lekeye bakar: genişliğinden belirgin uzunsa ve önceki harfin
     * tabanının altına sarkıyorsa bu bir virgüldür. Emin olamazsa metne dokunmaz.
     */
    fun fixComma(px: IntArray, w: Int, h: Int, l: Ln): Ln {
        val t = l.text.trimEnd()
        if (!t.endsWith(".") || t.endsWith("..") || t.endsWith("…")) return l
        val bg = parseHex(Vision.sampleColors(px, w, h, l).first)
        val x0 = max(0, l.x0)
        val x1 = min(w - 1, l.x1 + 2)
        val y0 = max(0, l.y0)
        val y1 = min(h - 1, l.y1 - 1)
        if (x1 - x0 < 8 || y1 - y0 < 6) return l

        fun ink(x: Int, y: Int): Boolean {
            val c = px[y * w + x]
            val d = Math.abs(((c shr 16) and 0xFF) - bg[0]) + Math.abs(((c shr 8) and 0xFF) - bg[1]) +
                Math.abs((c and 0xFF) - bg[2])
            return d > 140
        }

        val cols = BooleanArray(x1 - x0 + 1)
        for (x in x0..x1) for (y in y0..y1) if (ink(x, y)) { cols[x - x0] = true; break }

        var xr = cols.size - 1
        while (xr >= 0 && !cols[xr]) xr--
        if (xr < 0) return l
        var xl = xr
        while (xl > 0 && cols[xl - 1]) xl--

        var top = Int.MAX_VALUE
        var bot = -1
        for (x in xl..xr) for (y in y0..y1) if (ink(x + x0, y)) {
            top = min(top, y); bot = max(bot, y)
        }
        if (bot < 0) return l
        val bw = xr - xl + 1
        val bh = bot - top + 1

        // önceki harf (lekeden bir boşlukla ayrılmış)
        var gx = xl - 1
        while (gx >= 0 && !cols[gx]) gx--
        if (gx < 0) return l
        var gl = gx
        while (gl > 0 && cols[gl - 1]) gl--
        var prevBot = -1
        for (x in gl..gx) for (y in y0..y1) if (ink(x + x0, y)) prevBot = max(prevBot, y)
        if (prevBot < 0) return l

        val lineH = l.y1 - l.y0
        val isComma = bw >= 3 && bh >= 1.4 * bw && bot > prevBot + 0.2 * bh && bh < 0.9 * lineH
        if (!isComma) return l
        return Ln(l.x0, l.y0, l.x1, l.y1, t.dropLast(1) + ",", l.weak, l.conf)
    }

    // ---------- okuma kalitesi ----------

    /** Aynı satırın iki okumasını karşılaştırmak için puan: ML Kit güveni eksi bariz bozukluk cezaları. */
    fun quality(text: String, conf: Float): Double {
        var q = if (conf > 0f) conf.toDouble() else 0.5
        for (wd in text.split(' ').filter { it.isNotEmpty() }) {
            if (wd.length > 13) q -= 0.15 // boşlukları yutulmuş: IFONLYICOULDREWIND...
            if (wd.any { it == '|' || it == '\\' || it == '_' || it == '~' || it == '{' || it == '}' }) q -= 0.15
        }
        val odd = text.count { !(it.isLetterOrDigit() || it == ' ' || it in ".,!?'’-–—…:;\"”“()/") }
        return q - 0.05 * odd
    }
}
