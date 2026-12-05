package dev.tvos.launcher

import android.graphics.Bitmap

/**
 * Exact small blurs on the CPU, for bitmaps baked once: the glass source and each tile's soft copy. Three box
 * passes approximate a Gaussian. Colours are blurred premultiplied, so see-through edges (the
 * tile corners) don't pick up dark fringes.
 */
object Blur {
    fun box(src: Bitmap, radius: Int, passes: Int = 3): Bitmap {
        val w = src.width
        val h = src.height
        val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val a = IntArray(n)
        val r = IntArray(n)
        val g = IntArray(n)
        val b = IntArray(n)
        for (i in 0 until n) {
            val c = px[i]
            val al = c ushr 24
            a[i] = al
            r[i] = ((c shr 16) and 0xFF) * al / 255
            g[i] = ((c shr 8) and 0xFF) * al / 255
            b[i] = (c and 0xFF) * al / 255
        }
        val tmp = IntArray(n)
        for (ch in arrayOf(a, r, g, b)) {
            repeat(passes) {
                pass(ch, tmp, w, h, radius, horizontal = true)
                pass(tmp, ch, w, h, radius, horizontal = false)
            }
        }
        for (i in 0 until n) {
            val al = a[i]
            px[i] = if (al <= 0) 0 else (al shl 24) or
                (minOf(255, r[i] * 255 / al) shl 16) or
                (minOf(255, g[i] * 255 / al) shl 8) or
                minOf(255, b[i] * 255 / al)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** One running-sum box blur along rows (or columns), edges clamped. */
    private fun pass(src: IntArray, out: IntArray, w: Int, h: Int, rad: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val step = if (horizontal) 1 else w
        val div = 2 * rad + 1
        for (line in 0 until lines) {
            val base = if (horizontal) line * w else line
            var sum = 0
            for (k in -rad..rad) sum += src[base + k.coerceIn(0, len - 1) * step]
            for (k in 0 until len) {
                out[base + k * step] = sum / div
                val add = minOf(len - 1, k + rad + 1)
                val sub = maxOf(0, k - rad)
                sum += src[base + add * step] - src[base + sub * step]
            }
        }
    }
}
