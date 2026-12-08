package com.webtoon.ceviri

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.max
import kotlin.math.min

/**
 * OCR motoru arayüzü. Sonraki aşamalarda PaddleOCR, manga-ocr ve Pororo da bu arayüzle eklenecek.
 * Dönen satırların koordinatları verilen bitmap'e görelidir.
 */
interface OcrEngine {
    val id: String
    val title: String

    /** Bu motor verilen kaynak dili okuyabilir mi? */
    fun supports(lang: String): Boolean

    suspend fun recognize(bmp: Bitmap, lang: String): List<Ln>
}

/** Android'in cihaz üstü OCR'ı: Google ML Kit (Latin alfabesi). Çevrimdışı çalışır. */
class MlKitOcr : OcrEngine {
    override val id = "mlkit"
    override val title = "Google ML Kit (cihaz üstü, Latin harfleri)"

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun supports(lang: String) = lang in Languages.latinCodes

    override suspend fun recognize(bmp: Bitmap, lang: String): List<Ln> {
        val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        val w = bmp.width
        val h = bmp.height
        val lines = ArrayList<Ln>()
        for (tb in text.textBlocks) for (l in tb.lines) {
            val r = l.boundingBox ?: continue
            val t = l.text.trim()
            if (t.isEmpty()) continue
            val c = l.confidence
            if (c > 0f && c < 0.5f) continue
            val x0 = max(0, r.left)
            val y0 = max(0, r.top)
            val x1 = min(w, r.right)
            val y1 = min(h, r.bottom)
            if (x1 <= x0 || y1 <= y0) continue
            lines.add(Ln(x0, y0, x1, y1, t))
        }
        return lines
    }
}
