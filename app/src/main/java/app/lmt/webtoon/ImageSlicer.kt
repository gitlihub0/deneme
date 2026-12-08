package app.lmt.webtoon

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Çok uzun webtoon şeritlerini Gemini'nin rahat okuyabileceği, birbiriyle hafif örtüşen
 * parçalara böler. BitmapRegionDecoder kullanıldığı için tüm görsel belleğe yüklenmez.
 */
object ImageSlicer {

    class Slice(val jpeg: ByteArray, val top: Int, val bottom: Int)

    class Result(val width: Int, val height: Int, val slices: List<Slice>)

    fun slice(bytes: ByteArray): Result? {
        @Suppress("DEPRECATION")
        val decoder = try {
            BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        } catch (e: Exception) {
            null
        } ?: return null

        try {
            val w = decoder.width
            val h = decoder.height
            if (w < 50 || h < 50) return null

            val sliceH = max(900, (w * 1.6).toInt())
            val ranges = ArrayList<IntArray>()
            if (h <= (sliceH * 1.3).toInt()) {
                ranges.add(intArrayOf(0, h))
            } else {
                val overlap = (sliceH * 0.12).toInt()
                var top = 0
                while (true) {
                    var bottom = min(top + sliceH, h)
                    if (h - bottom < sliceH * 0.3) bottom = h
                    ranges.add(intArrayOf(top, bottom))
                    if (bottom >= h) break
                    top = bottom - overlap
                }
            }

            var sample = 1
            while (w / (sample * 2) >= 1000) sample *= 2

            val slices = ArrayList<Slice>()
            for (r in ranges) {
                val opts = BitmapFactory.Options()
                opts.inSampleSize = sample
                val bmp = decoder.decodeRegion(Rect(0, r[0], w, r[1]), opts) ?: return null
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                bmp.recycle()
                slices.add(Slice(out.toByteArray(), r[0], r[1]))
            }
            return Result(w, h, slices)
        } finally {
            decoder.recycle()
        }
    }
}
