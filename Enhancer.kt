package com.thambling.pococam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.pow

/** Software "photo look": HDR tone curve, local clarity, detail sharpening, colour boost. */
object Enhancer {

    private fun blurredPixels(src: Bitmap, factor: Int): IntArray {
        val w = src.width
        val h = src.height
        var b = src
        var f = 1
        while (f < factor) {
            b = Bitmap.createScaledBitmap(b, max(1, b.width / 2), max(1, b.height / 2), true)
            f *= 2
        }
        val up = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h)
        up.getPixels(px, 0, w, 0, 0, w, h)
        return px
    }

    fun enhance(
        src: Bitmap, hdr: Boolean,
        detail: Float = 0.55f, clarity: Float = 0.28f, sat: Float = 1.10f
    ): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val fine = blurredPixels(src, 2)
        val coarse = blurredPixels(src, 16)

        val lut = IntArray(256) { i ->
            if (!hdr) i else {
                var y = (i / 255f).pow(0.88f)
                y = (y - 0.12f * y * y * y) / 0.88f
                (y.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            }
        }

        for (i in px.indices) {
            val c = px[i]
            val f = fine[i]
            val k = coarse[i]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            var rr = r + detail * (r - ((f shr 16) and 255)) + clarity * (r - ((k shr 16) and 255))
            var gg = g + detail * (g - ((f shr 8) and 255)) + clarity * (g - ((k shr 8) and 255))
            var bb = b + detail * (b - (f and 255)) + clarity * (b - (k and 255))
            val gray = 0.299f * rr + 0.587f * gg + 0.114f * bb
            rr = gray + (rr - gray) * sat
            gg = gray + (gg - gray) * sat
            bb = gray + (bb - gray) * sat
            val ri = lut[rr.toInt().coerceIn(0, 255)]
            val gi = lut[gg.toInt().coerceIn(0, 255)]
            val bi = lut[bb.toInt().coerceIn(0, 255)]
            px[i] = (255 shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Scanned-paper look. */
    fun document(src: Bitmap): Bitmap {
        val e = enhance(src, false, detail = 0.9f, clarity = 0.2f, sat = 1f)
        val out = Bitmap.createBitmap(e.width, e.height, Bitmap.Config.ARGB_8888)
        val s = 1.9f
        val t = (-0.5f * s + 0.5f) * 255f + 30f
        val cm = android.graphics.ColorMatrix()
        cm.setSaturation(0f)
        cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
            s, 0f, 0f, 0f, t,
            0f, s, 0f, 0f, t,
            0f, 0f, s, 0f, t,
            0f, 0f, 0f, 1f, 0f)))
        val p = Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(cm) }
        Canvas(out).drawBitmap(e, 0f, 0f, p)
        return out
    }

    /** Night look: brighten shadows after multi-frame averaging. */
    fun nightCurve(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val lut = IntArray(256) { ((it / 255f).pow(0.62f) * 255f + 0.5f).toInt().coerceIn(0, 255) }
        for (i in px.indices) {
            val c = px[i]
            px[i] = (255 shl 24) or (lut[(c shr 16) and 255] shl 16) or (lut[(c shr 8) and 255] shl 8) or lut[c and 255]
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun watermark(src: Bitmap, text: String): Bitmap {
        val b = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = b.width * 0.032f
            setShadowLayer(5f, 0f, 2f, Color.BLACK)
        }
        c.drawText(text, b.width * 0.04f, b.height - b.width * 0.05f, p)
        return b
    }
}
