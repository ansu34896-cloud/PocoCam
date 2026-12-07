package com.thambling.pococam

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Person segmentation + guided-filter edge refinement (hair strands) + background blur. */
object Portrait {

    private val segmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .enableRawSizeMask()
                .build()
        )
    }

    /** blur: 0..1. Returns null when no person is found. */
    fun apply(src: Bitmap, blur: Float): Bitmap? {
        val w = src.width
        val h = src.height

        // 1) segmentation on a ~1280px copy
        val sc = 1280f / max(w, h)
        val sw = max(1, (w * sc).roundToInt())
        val sh = max(1, (h * sc).roundToInt())
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(small, 0)))
        val mw = mask.width
        val mh = mask.height
        val m = FloatArray(mw * mh)
        val buf = mask.buffer
        buf.rewind()
        buf.asFloatBuffer().get(m)

        var cover = 0
        for (v in m) if (v > 0.5f) cover++
        if (cover < m.size * 0.01f) return null

        // 2) guided filter: snap the mask to real edges (hair) of the photo
        val guideBmp = if (mw == sw && mh == sh) small else Bitmap.createScaledBitmap(small, mw, mh, true)
        val gp = IntArray(mw * mh)
        guideBmp.getPixels(gp, 0, mw, 0, 0, mw, mh)
        val guide = FloatArray(mw * mh) {
            val c = gp[it]
            (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f
        }
        val r = max(4, mw / 160)
        val refined = guidedFilter(guide, m, mw, mh, r, 0.0006f)

        // 3) tighten edge ramp so strands look crisp, not smeared
        val alphaPx = IntArray(mw * mh)
        for (i in alphaPx.indices) {
            var a = (refined[i] - 0.35f) / 0.30f
            a = if (a < 0f) 0f else if (a > 1f) 1f else a
            a = a * a * (3f - 2f * a)
            val v = (a * 255f).roundToInt()
            alphaPx[i] = (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val alphaSmall = Bitmap.createBitmap(alphaPx, mw, mh, Bitmap.Config.ARGB_8888)
        val alphaFull = Bitmap.createScaledBitmap(alphaSmall, w, h, true)
        val ap = IntArray(w * h)
        alphaFull.getPixels(ap, 0, w, 0, 0, w, h)

        // 4) blurred background (1/4 res, 3x box blur, upscale)
        var bs = src
        var f = 1
        while (f < 4) {
            bs = Bitmap.createScaledBitmap(bs, max(1, bs.width / 2), max(1, bs.height / 2), true)
            f *= 2
        }
        val bw = bs.width
        val bh = bs.height
        val bp = IntArray(bw * bh)
        bs.getPixels(bp, 0, bw, 0, 0, bw, bh)
        val rad = max(1, (4 + blur * 22f).roundToInt())
        repeat(3) { boxBlurRgb(bp, bw, bh, rad) }
        val bgSmall = Bitmap.createBitmap(bp, bw, bh, Bitmap.Config.ARGB_8888)
        val bgFull = Bitmap.createScaledBitmap(bgSmall, w, h, true)
        val bgp = IntArray(w * h)
        bgFull.getPixels(bgp, 0, w, 0, 0, w, h)

        // 5) composite
        val fp = IntArray(w * h)
        src.getPixels(fp, 0, w, 0, 0, w, h)
        for (i in fp.indices) {
            val a = ap[i] and 255
            if (a == 255) continue
            if (a == 0) { fp[i] = bgp[i]; continue }
            val ia = 255 - a
            val c = fp[i]
            val b = bgp[i]
            val rr = (((c shr 16) and 255) * a + ((b shr 16) and 255) * ia) / 255
            val gg = (((c shr 8) and 255) * a + ((b shr 8) and 255) * ia) / 255
            val bb = ((c and 255) * a + (b and 255) * ia) / 255
            fp[i] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return Bitmap.createBitmap(fp, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun box(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (x in 0..min(r, w - 1)) sum += src[row + x]
            for (x in 0 until w) {
                if (x > 0) {
                    val hi = x + r
                    val lo = x - r - 1
                    if (hi < w) sum += src[row + hi]
                    if (lo >= 0) sum -= src[row + lo]
                }
                tmp[row + x] = sum / (min(w - 1, x + r) - max(0, x - r) + 1)
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (y in 0..min(r, h - 1)) sum += tmp[y * w + x]
            for (y in 0 until h) {
                if (y > 0) {
                    val hi = y + r
                    val lo = y - r - 1
                    if (hi < h) sum += tmp[hi * w + x]
                    if (lo >= 0) sum -= tmp[lo * w + x]
                }
                out[y * w + x] = sum / (min(h - 1, y + r) - max(0, y - r) + 1)
            }
        }
        return out
    }

    private fun guidedFilter(I: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = w * h
        val meanI = box(I, w, h, r)
        val meanP = box(p, w, h, r)
        val ii = FloatArray(n) { I[it] * I[it] }
        val ip = FloatArray(n) { I[it] * p[it] }
        val corrI = box(ii, w, h, r)
        val corrIp = box(ip, w, h, r)
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val varI = corrI[i] - meanI[i] * meanI[i]
            val cov = corrIp[i] - meanI[i] * meanP[i]
            a[i] = cov / (varI + eps)
            b[i] = meanP[i] - a[i] * meanI[i]
        }
        val ma = box(a, w, h, r)
        val mb = box(b, w, h, r)
        return FloatArray(n) {
            val q = ma[it] * I[it] + mb[it]
            if (q < 0f) 0f else if (q > 1f) 1f else q
        }
    }

    private fun boxBlurRgb(px: IntArray, w: Int, h: Int, r: Int) {
        val tmp = IntArray(px.size)
        // horizontal
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (x in 0..min(r, w - 1)) {
                val c = px[row + x]; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (x in 0 until w) {
                if (x > 0) {
                    val hi = x + r
                    val lo = x - r - 1
                    if (hi < w) { val c = px[row + hi]; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
                    if (lo >= 0) { val c = px[row + lo]; sr -= (c shr 16) and 255; sg -= (c shr 8) and 255; sb -= c and 255 }
                }
                val cnt = min(w - 1, x + r) - max(0, x - r) + 1
                tmp[row + x] = (255 shl 24) or ((sr / cnt) shl 16) or ((sg / cnt) shl 8) or (sb / cnt)
            }
        }
        // vertical
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (y in 0..min(r, h - 1)) {
                val c = tmp[y * w + x]; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (y in 0 until h) {
                if (y > 0) {
                    val hi = y + r
                    val lo = y - r - 1
                    if (hi < h) { val c = tmp[hi * w + x]; sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
                    if (lo >= 0) { val c = tmp[lo * w + x]; sr -= (c shr 16) and 255; sg -= (c shr 8) and 255; sb -= c and 255 }
                }
                val cnt = min(h - 1, y + r) - max(0, y - r) + 1
                px[y * w + x] = (255 shl 24) or ((sr / cnt) shl 16) or ((sg / cnt) shl 8) or (sb / cnt)
            }
        }
    }
}
