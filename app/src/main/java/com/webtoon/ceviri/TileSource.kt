package com.webtoon.ceviri

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Görselin bir parçası: okunan aralık ve balonlar. */
/** Atlanan bölge (tanılama modu için): görsel koordinatları ve atlanma nedeni. */
class Rej(val x: Int, val y: Int, val w: Int, val h: Int, val why: String)

class Tile(
    val w: Int, val h: Int, val ry0: Int, val ry1: Int,
    val blocks: List<Block>, val rejected: List<Rej> = emptyList()
)

/** Büyük webtoon görselini belleğe tamamen yüklemeden bölge bölge okumak için sarmalayıcı. */
class Src(file: File) : Closeable {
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

/** Kesme noktasını en yakın düz renkli satıra kaydırır (balonu ortadan bölmemek için). */
fun snap(src: Src, b: Int): Int {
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
