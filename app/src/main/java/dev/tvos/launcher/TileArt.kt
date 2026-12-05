package dev.tvos.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import java.util.concurrent.Executors

/**
 * Every app is baked once, off the main thread, into two bitmaps at the exact tile size:
 *  - [Result.bitmap]: its art cut to the squircle with anti-aliased edges (banners fill the tile; apps without one
 *    get their adaptive-icon background or a backdrop in their own colour, the icon at one fixed size and the name
 *    baked in, so every tile has the same container);
 *  - [Result.blurred]: the same art softly blurred and cut to the very same squircle, which the carousel crossfades
 *    to toward its ends. Only the picture blurs, never the outline: the tile stays a rounded tile however soft.
 * Drawing then costs one or two plain bitmaps per tile: no per-frame clipping or blurring.
 */
object TileArt {
    class Result(val bitmap: Bitmap, val blurred: Bitmap, val accent: Int)

    private val cache = object : LruCache<String, Result>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Result) =
            (value.bitmap.width * value.bitmap.height + value.blurred.width * value.blurred.height) * 4
    }
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** The baked art for [pkg], if it is ready. */
    fun peek(pkg: String): Result? = cache.get(pkg)
    fun forget(pkg: String) { cache.remove(pkg) }

    fun load(ctx: Context, item: AppItem, done: (Result) -> Unit) {
        cache.get(item.pkg)?.let { done(it); return }
        pool.execute {
            val r = try { bake(ctx, item) } catch (e: Exception) { null } ?: return@execute
            cache.put(item.pkg, r)
            main.post { done(r) }
        }
    }

    private fun bake(ctx: Context, item: AppItem): Result {
        val res = ctx.resources
        // baked at the size the app has in the spotlight, so the middle tile is pixel-sharp (its smaller
        // neighbours are drawn scaled down, which stays clean)
        val k = CarouselLayoutManager.CENTER_SCALE
        val w = Math.round(res.getDimensionPixelSize(R.dimen.tile_w) * k)
        val h = Math.round(res.getDimensionPixelSize(R.dimen.tile_h) * k)
        val pm = ctx.packageManager
        val info = pm.getActivityInfo(item.launch.component!!, 0)
        val banner = info.loadBanner(pm) ?: info.applicationInfo.loadBanner(pm)
        val art: Bitmap
        val accent: Int
        if (banner != null) {
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            cover(Canvas(raw), banner, w.toFloat(), h.toFloat())
            accent = Palette.accent(raw)
            // some banners ship with see-through margins: back them with their own colour so no tile has holes
            art = if (Palette.hasHoles(raw)) backed(raw, Palette.backdrop(accent)) else raw
        } else {
            val icon = info.loadIcon(pm)
            val sample = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, 64, 64)
            icon.draw(Canvas(sample))
            accent = Palette.accent(sample)
            sample.recycle()
            art = iconTile(ctx, icon, item.label, accent, w, h, k)
        }
        val corner = res.getDimension(R.dimen.tile_corner) * k
        val out = mask(art, w, h, corner)
        // the soft copy: blur the full rectangle of art (edges clamped, so nothing dark bleeds in), scale it up to
        // half size, then cut it to the same squircle (at half size: a quarter of the texture to read each frame,
        // and a soft tile can have a soft edge)
        val small = Bitmap.createScaledBitmap(art, maxOf(1, w / 4), maxOf(1, h / 4), true)
        val soft = Blur.box(small, 3)
        small.recycle()
        val hw = maxOf(1, w / 2)
        val hh = maxOf(1, h / 2)
        val softHalf = Bitmap.createScaledBitmap(soft, hw, hh, true)
        soft.recycle()
        val blurred = mask(softHalf, hw, hh, corner / 2f)
        softHalf.recycle()
        art.recycle()
        return Result(out.gpuOnly(), blurred.gpuOnly(), accent)
    }

    /** Centre-crop [d] into a w x h canvas, like ImageView's CENTER_CROP. */
    private fun cover(c: Canvas, d: Drawable, w: Float, h: Float) {
        val iw = d.intrinsicWidth.takeIf { it > 0 } ?: w.toInt()
        val ih = d.intrinsicHeight.takeIf { it > 0 } ?: h.toInt()
        val k = maxOf(w / iw, h / ih)
        c.save()
        c.translate((w - iw * k) / 2f, (h - ih * k) / 2f)
        c.scale(k, k)
        d.setBounds(0, 0, iw, ih)
        d.draw(c)
        c.restore()
    }

    private fun backed(src: Bitmap, color: Int): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply { drawColor(color); drawBitmap(src, 0f, 0f, null) }
        src.recycle()
        return out
    }

    private fun iconTile(ctx: Context, icon: Drawable, label: String, accent: Int, w: Int, h: Int, k: Float): Bitmap {
        val dm = ctx.resources.displayMetrics
        val d = dm.density * k
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val size = 46 * d
        val cx = w / 2f
        val cy = (h - 18 * d) / 2f + d
        val adaptive = if (Build.VERSION.SDK_INT >= 26) icon as? AdaptiveIconDrawable else null
        if (adaptive?.background != null) {
            // the app's own adaptive background becomes the tile; its foreground sits on it like the system draws it
            cover(c, adaptive.background, w.toFloat(), h.toFloat())
            adaptive.foreground?.let { fg ->
                val s = size * 108f / 72f // the 72dp safe zone of the 108dp layer ends up [size] wide
                c.save()
                c.translate(cx - s / 2f, cy - s / 2f)
                fg.setBounds(0, 0, s.toInt(), s.toInt())
                fg.draw(c)
                c.restore()
            }
        } else {
            c.drawPaint(Paint(Paint.DITHER_FLAG).apply {
                shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Palette.backdrop(accent, light = true), Palette.backdrop(accent), Shader.TileMode.CLAMP)
            })
            icon.setBounds((cx - size / 2f).toInt(), (cy - size / 2f).toInt(), (cx + size / 2f).toInt(), (cy + size / 2f).toInt())
            icon.draw(c)
        }
        // the name, baked in over a soft scrim so it reads on any backdrop
        val scrimTop = h - 30 * d
        c.drawRect(0f, scrimTop, w.toFloat(), h.toFloat(), Paint().apply {
            shader = LinearGradient(0f, scrimTop, 0f, h.toFloat(), 0x00000000, 0x80000000.toInt(), Shader.TileMode.CLAMP)
        })
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, dm) * k
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setShadowLayer(4 * d, 0f, d, 0x66000000)
        }
        val text = TextUtils.ellipsize(label, tp, w - 20 * d, TextUtils.TruncateAt.END).toString()
        c.drawText(text, (w - tp.measureText(text)) / 2f, h - 8 * d, tp)
        return bmp
    }

    /** Cut [src] to the squircle; drawing through an anti-aliased path (not clipPath) keeps the edge smooth. */
    private fun mask(src: Bitmap, w: Int, h: Int, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawPath(Squircle.path(Path(), 0f, 0f, w.toFloat(), h.toFloat(), radius), p)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(src, 0f, 0f, p)
        return out
    }
}

/**
 * A GPU-only copy of a finished, never-changing bitmap: no second copy in the app's memory (this box has 1.5 GB for
 * everything), and nothing to upload again when Home comes back from an app. It can only be drawn, not read.
 */
fun Bitmap.gpuOnly(): Bitmap {
    if (Build.VERSION.SDK_INT < 26) return this
    val h = copy(Bitmap.Config.HARDWARE, false) ?: return this
    recycle()
    return h
}

/** Decode straight into a GPU-only bitmap (see [gpuOnly]). */
fun gpuOnly(): android.graphics.BitmapFactory.Options = android.graphics.BitmapFactory.Options().apply {
    if (Build.VERSION.SDK_INT >= 26) inPreferredConfig = Bitmap.Config.HARDWARE
}

/** Colour picking for tile backdrops and the app's glow (selection frame and the light from below). */
object Palette {
    /**
     * The colour an app "is": the strongest hue in its art, weighted by area and saturation (so Netflix is red, not
     * the white of its banner), or its neutral tone when it has no real colour. Returned bright, for glows and tints.
     */
    fun accent(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 32, 18, true)
        val hsv = FloatArray(3)
        val hueW = DoubleArray(12)
        val hueR = DoubleArray(12)
        val hueG = DoubleArray(12)
        val hueB = DoubleArray(12)
        var nW = 0.0
        var nR = 0.0
        var nG = 0.0
        var nB = 0.0
        var px = 0
        for (y in 0 until s.height) for (x in 0 until s.width) {
            val c = s.getPixel(x, y)
            if (Color.alpha(c) < 128) continue
            px++
            Color.colorToHSV(c, hsv)
            if (hsv[1] < 0.22f || hsv[2] < 0.18f) {
                nW += 1.0; nR += Color.red(c).toDouble(); nG += Color.green(c).toDouble(); nB += Color.blue(c).toDouble()
            } else {
                val k = (hsv[0] / 30f).toInt().coerceIn(0, 11)
                val wgt = (hsv[1] * hsv[2]).toDouble()
                hueW[k] += wgt; hueR[k] += Color.red(c) * wgt; hueG[k] += Color.green(c) * wgt; hueB[k] += Color.blue(c) * wgt
            }
        }
        if (s !== b) s.recycle()
        val best = hueW.indices.maxByOrNull { hueW[it] } ?: 0
        val out = FloatArray(3)
        if (px > 0 && hueW[best] >= px * 0.04) {
            val wb = hueW[best]
            Color.colorToHSV(Color.rgb((hueR[best] / wb).toInt(), (hueG[best] / wb).toInt(), (hueB[best] / wb).toInt()), out)
            out[1] = out[1].coerceIn(0.45f, 0.85f)
            out[2] = 0.82f
        } else {
            if (nW > 0) Color.colorToHSV(Color.rgb((nR / nW).toInt(), (nG / nW).toInt(), (nB / nW).toInt()), out) else out[0] = 220f
            out[1] = out[1].coerceAtMost(0.14f)
            out[2] = 0.66f
        }
        return Color.HSVToColor(out)
    }

    /** A deep version of [c] for tile backdrops, so white text and most icons read on it. */
    fun backdrop(c: Int, light: Boolean = false): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = (hsv[1] * 0.9f).coerceAtMost(0.75f)
        hsv[2] = if (light) 0.46f else 0.30f
        return Color.HSVToColor(hsv)
    }

    /** Rich but dark: [saturation] applied, then pulled down to a mean luminance of about [luma] (never lifted). */
    fun grade(src: Bitmap, luma: Float, saturation: Float): Bitmap {
        val s = Bitmap.createScaledBitmap(src, 16, 9, true)
        var sum = 0.0
        for (y in 0 until s.height) for (x in 0 until s.width) {
            val c = s.getPixel(x, y)
            sum += (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0
        }
        if (s !== src) s.recycle()
        val mean = sum / (16 * 9)
        val k = (luma / mean.coerceAtLeast(0.01)).coerceIn(0.25, 1.0).toFloat()
        val m = ColorMatrix().apply { setSaturation(saturation) }
        m.postConcat(ColorMatrix().apply { setScale(k, k, k, 1f) })
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(m) })
        src.recycle()
        return out
    }

    /** Whether a banner left see-through margins. */
    fun hasHoles(b: Bitmap): Boolean {
        val w = b.width
        val h = b.height
        val pts = arrayOf(2 to 2, w - 3 to 2, 2 to h - 3, w - 3 to h - 3, w / 2 to 1, w / 2 to h - 2, 1 to h / 2, w - 2 to h / 2)
        return pts.any { (x, y) -> Color.alpha(b.getPixel(x, y)) < 250 }
    }
}
