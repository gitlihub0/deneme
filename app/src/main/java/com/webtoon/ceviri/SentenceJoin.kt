package com.webtoon.ceviri

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Cümle birleştirme: okuma sırasındaki balonlar, bir cümle bitirici (. ! ?) görene kadar
 * tek parça olarak çevrilir. Böylece "MAY 16," / "YEAR 2167" ya da "THE DEMONS CRUSHED
 * HUMANITY'S" / "LAST STRONGHOLD." gibi ayrı okunmuş parçalar bağlamıyla çevrilir.
 */
object SentenceJoin {
    /** Bir zincirde en fazla kaç balon birleşir (kaçak birleşmeye karşı emniyet). */
    private const val MAX_BLOCKS = 6

    /** İki balon arasındaki en büyük dikey boşluk (küçük balonun yüksekliğinin katı). */
    private const val MAX_GAP = 2.0

    // Son noktalama . ! ? … ; ardından kapanış tırnağı / parantezi gelebilir.
    private val terminal = Regex("[.!?…][\"'”’»)\\]]*\\z")

    fun endsSentence(t: String) = terminal.containsMatchIn(t.trimEnd())

    private fun rgb(hex: String): IntArray {
        val v = hex.removePrefix("#").toIntOrNull(16) ?: return intArrayOf(255, 255, 255)
        return intArrayOf((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
    }

    private fun colorDist(a: String, b: String): Int {
        val x = rgb(a)
        val y = rgb(b)
        return abs(x[0] - y[0]) + abs(x[1] - y[1]) + abs(x[2] - y[2])
    }

    /** b, a'nın hemen altında devam eden bir balon mu? */
    private fun near(a: Block, b: Block): Boolean {
        if (b.y <= a.y) return false
        val href = min(a.h, b.h).toDouble()
        val gap = (b.y - (a.y + a.h)).toDouble()
        // Koyu / renkli altyazı panelinde ortalanmış satırlar arasındaki boşluk daha büyük olabilir.
        val panel = colorDist(a.bg, "#ffffff") > 150 && colorDist(a.bg, b.bg) <= 30 &&
            abs((a.x + a.w / 2.0) - (b.x + b.w / 2.0)) <= 0.15 * max(a.w, b.w)
        val maxGap = if (panel) 4.5 else MAX_GAP
        if (gap > maxGap * href || gap < -0.3 * href) return false
        val ovX = (min(a.x + a.w, b.x + b.w) - max(a.x, b.x)).toDouble()
        val cxDist = abs((a.x + a.w / 2.0) - (b.x + b.w / 2.0))
        if (!(ovX >= 0.25 * min(a.w, b.w) || cxDist <= 0.6 * max(a.w, b.w))) return false
        return colorDist(a.bg, b.bg) <= 90
    }

    /** Okuma sırasındaki balon indekslerini zincirlere böler (her indeks tek zincirde). */
    fun chains(blocks: List<Block>): List<List<Int>> {
        val used = BooleanArray(blocks.size)
        val out = ArrayList<List<Int>>()
        for (i in blocks.indices) {
            if (used[i]) continue
            used[i] = true
            val c = arrayListOf(i)
            while (c.size < MAX_BLOCKS && !endsSentence(blocks[c.last()].text)) {
                val a = blocks[c.last()]
                var best = -1
                var bestGap = Double.MAX_VALUE
                for (j in blocks.indices) {
                    if (used[j] || !near(a, blocks[j])) continue
                    val g = (blocks[j].y - (a.y + a.h)).toDouble()
                    if (g < bestGap) { bestGap = g; best = j }
                }
                if (best < 0) break
                used[best] = true
                c.add(best)
            }
            out.add(c)
        }
        return out
    }

    /**
     * Zincirin tek parça çevirisini balonlara geri dağıtır: sözcükler, her balonun kaynak
     * metnindeki harf sayısıyla orantılı paylaştırılır. Boş pay "" olur (balon yine örtülür).
     * Bütün çeviri boşsa null döner (balon atlanır).
     */
    fun split(tr: String, sources: List<String>): List<String?> {
        val k = sources.size
        if (tr.isBlank()) return List(k) { null }
        if (k == 1) return listOf(tr)
        val words = tr.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val n = words.size
        val wt = sources.map { max(1, it.count { ch -> ch.isLetterOrDigit() }) }
        val total = wt.sum().toDouble()
        val res = ArrayList<String?>()
        var cum = 0.0
        var from = 0
        for (m in 0 until k) {
            cum += wt[m]
            val remaining = k - 1 - m
            var to = if (m == k - 1) n else Math.round(cum / total * n).toInt()
            to = to.coerceAtLeast(min(n, from + 1)).coerceAtMost(max(from, n - remaining))
            if (m == k - 1) to = n
            res.add(words.subList(from, to).joinToString(" "))
            from = to
        }
        return res
    }
}
