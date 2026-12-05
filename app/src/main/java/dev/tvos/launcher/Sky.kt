package dev.tvos.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * The sky over the live background: a still, translucent layer that gives the moving blue waves the time of day and
 * the weather. A sunrise warms the horizon and puts a low sun on the right; day lightens the sky with a high sun; a
 * sunset burns orange and rose from the horizon with the sun low on the left; night deepens to indigo with a moon
 * and stars. Clouds soften the sun and grey the sky, rain cools and darkens it, snow brightens it with a few flakes,
 * fog veils it, storms darken it. It is drawn once (on the CPU, off the main thread) and then only composited by the
 * display over the video plane, so it costs nothing while the waves move.
 */
object SkyScene {
    class Scene(val key: String, val bitmap: Bitmap)

    // half of 1080p: everything in it is soft, so the display's scaling loses nothing
    private const val W = 960
    private const val H = 540
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var current: Scene? = null
        private set

    /** The sky for now, from cache when nothing changed; [done] on the main thread. */
    fun prepare(done: (Scene) -> Unit) {
        val key = key()
        current?.takeIf { it.key == key }?.let { done(it); return }
        worker.execute {
            val c = current
            val s = if (c != null && c.key == key) c else Scene(key, render(period(), kind()))
            current = s
            main.post { done(s) }
        }
    }

    fun key() = period() + "-" + kind()

    private fun period(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..7 -> "dawn"
        in 8..16 -> "day"
        in 17..19 -> "dusk"
        else -> "night"
    }

    private fun kind(): String {
        val n = Weather.now ?: return "clear"
        if (!Weather.enabled) return "clear"
        return when (n.code) {
            0, 1 -> "clear"
            2 -> "partly"
            3 -> "cloud"
            45, 48 -> "fog"
            in 51..67, 80, 81, 82 -> "rain"
            in 71..77, 85, 86 -> "snow"
            95, 96, 99 -> "storm"
            else -> "cloud"
        }
    }

    // --- rendering ---------------------------------------------------------------------------------------

    private class Layers {
        var washTop = 0; var washTopA = 0f; var washBot = 0; var washBotA = 0f
        var horizon = 0; var horizonA = 0f; var horizonH = 0.3f
        var band = 0; var bandA = 0f; var bandH = 0.5f
        var sunX = 0f; var sunY = 0f; var sunR = 0f; var sun = 0; var sunA = 0f
        var moon = false
        var stars = 0
        var clouds = 0; var cloudCol = 0; var cloudA = 0f
        var haze = 0; var hazeTopA = 0f; var hazeBotA = 0f
        var flakes = 0
    }

    private fun c(hex: Long) = hex.toInt()

    private fun layers(period: String, kind: String): Layers {
        val l = Layers()
        when (period) {
            "dawn" -> {
                l.washTop = c(0xFF3A2A6A); l.washTopA = 0.20f; l.washBot = c(0xFFFF9A6A); l.washBotA = 0.10f
                l.horizon = c(0xFFFF8A5B); l.horizonA = 0.46f; l.horizonH = 0.34f
                l.band = c(0xFFE07AA0); l.bandA = 0.16f; l.bandH = 0.55f
                l.sunX = 0.78f; l.sunY = 0.88f; l.sunR = 0.30f; l.sun = c(0xFFFFD3A0); l.sunA = 0.46f
            }
            "day" -> {
                l.washTop = c(0xFF6CC0F5); l.washTopA = 0.30f; l.washBot = c(0xFF3E8FD8); l.washBotA = 0.10f
                l.sunX = 0.80f; l.sunY = 0.10f; l.sunR = 0.34f; l.sun = c(0xFFFFF4D6); l.sunA = 0.34f
            }
            "dusk" -> {
                l.washTop = c(0xFF1A1040); l.washTopA = 0.32f; l.washBot = c(0xFFE0603A); l.washBotA = 0.12f
                l.horizon = c(0xFFFF5A2E); l.horizonA = 0.52f; l.horizonH = 0.30f
                l.band = c(0xFFC03A80); l.bandA = 0.26f; l.bandH = 0.56f
                l.sunX = 0.22f; l.sunY = 0.90f; l.sunR = 0.28f; l.sun = c(0xFFFFB070); l.sunA = 0.52f
            }
            else -> {
                l.washTop = c(0xFF02040E); l.washTopA = 0.52f; l.washBot = c(0xFF050A1E); l.washBotA = 0.36f
                l.moon = true
            }
        }
        val night = period == "night"
        when (kind) {
            "clear" -> if (night) l.stars = 90
            "partly" -> {
                l.sunA *= 0.75f
                l.clouds = 4; l.cloudCol = if (night) c(0xFF5A6070) else c(0xFFEEF2F6); l.cloudA = if (night) 0.14f else 0.18f
                if (night) l.stars = 40
            }
            "cloud" -> {
                l.sunA *= 0.35f; l.moon = false
                l.clouds = 7; l.cloudCol = if (night) c(0xFF5A6070) else c(0xFFE6ECF2); l.cloudA = if (night) 0.18f else 0.24f
                l.haze = if (night) c(0xFF2A303C) else c(0xFF9AA6B4); l.hazeTopA = 0.14f; l.hazeBotA = 0.08f
                l.horizonA *= 0.6f; l.bandA *= 0.5f
            }
            "fog" -> {
                l.sunA *= 0.25f; l.moon = false
                l.haze = if (night) c(0xFF4A5260) else c(0xFFC8D0D8); l.hazeTopA = 0.28f; l.hazeBotA = 0.42f
                l.horizonA *= 0.5f; l.bandA *= 0.4f
            }
            "rain" -> {
                l.sunA = 0f; l.moon = false
                l.washTop = c(0xFF2A3A4A); l.washTopA = max(l.washTopA, 0.36f); l.washBot = c(0xFF1E2C38); l.washBotA = max(l.washBotA, 0.24f)
                l.clouds = 7; l.cloudCol = c(0xFF5A6878); l.cloudA = 0.26f
                l.horizonA *= 0.35f; l.bandA *= 0.3f
            }
            "snow" -> {
                l.sunA *= 0.4f; l.moon = false
                l.haze = if (night) c(0xFF8090A8) else c(0xFFDCEAF7); l.hazeTopA = 0.20f; l.hazeBotA = 0.26f
                l.clouds = 5; l.cloudCol = if (night) c(0xFF7080A0) else c(0xFFF2F6FA); l.cloudA = 0.20f
                l.flakes = 140
                l.horizonA *= 0.5f; l.bandA *= 0.5f
            }
            "storm" -> {
                l.sunA = 0f; l.moon = false
                l.washTop = c(0xFF10121E); l.washTopA = max(l.washTopA, 0.50f); l.washBot = c(0xFF181A28); l.washBotA = max(l.washBotA, 0.34f)
                l.clouds = 8; l.cloudCol = c(0xFF3A3F55); l.cloudA = 0.34f
                l.horizonA *= 0.2f; l.bandA = 0f
            }
        }
        return l
    }

    private fun render(period: String, kind: String): Bitmap {
        val l = layers(period, kind)
        val r = Random((period + kind).hashCode())
        // clouds: soft ellipses across the upper sky
        val cx = FloatArray(l.clouds) { W * (0.05f + 0.9f * r.nextFloat()) }
        val cy = FloatArray(l.clouds) { H * (0.02f + 0.38f * r.nextFloat()) }
        val crx = FloatArray(l.clouds) { 1f / (W * (0.16f + 0.16f * r.nextFloat())) }
        val cry = FloatArray(l.clouds) { 1f / (H * (0.08f + 0.08f * r.nextFloat())) }
        val px = IntArray(W * H)
        var seed = (period + kind).hashCode() or 1
        val acc = FloatArray(4)
        for (y in 0 until H) {
            val v = y / H.toFloat()
            for (x in 0 until W) {
                val u = x / W.toFloat()
                // premultiplied colour and alpha, layers composited "over" one another, back to front
                acc.fill(0f)
                // the wash: one colour at the top easing to another at the bottom
                val t = v * v * (3 - 2 * v)
                val wa = l.washTopA + (l.washBotA - l.washTopA) * t
                over(acc, mixc(l.washTop, l.washBot, t), wa)
                // haze (fog, cloud cover, snow light)
                if (l.haze != 0) over(acc, l.haze, l.hazeTopA + (l.hazeBotA - l.hazeTopA) * v)
                // the horizon's glow, and a softer band of colour above it
                if (l.horizonA > 0f) {
                    val hz = exp(-((1 - v) / l.horizonH).let { it * it })
                    val toward = 0.6f + 0.4f * exp(-((u - l.sunX) / 0.45f).let { it * it })
                    over(acc, l.horizon, l.horizonA * hz * toward)
                }
                if (l.bandA > 0f) {
                    val d = (1 - v - l.bandH * 0.55f) / (l.bandH * 0.45f)
                    over(acc, l.band, l.bandA * exp(-d * d))
                }
                // the sun's (or moon's) bloom
                if (l.sunA > 0f) {
                    val dx = (u - l.sunX) * 1.78f
                    val dy = v - l.sunY
                    over(acc, l.sun, l.sunA * exp(-(dx * dx + dy * dy) / (l.sunR * l.sunR)))
                }
                if (l.moon) {
                    val dx = (u - 0.15f) * 1.78f
                    val dy = v - 0.14f
                    val d2 = dx * dx + dy * dy
                    over(acc, c(0xFFDDE6FF), 0.13f * exp(-d2 / 0.03f) + 0.55f * exp(-d2 / 0.00045f))
                }
                // clouds
                for (k in 0 until l.clouds) {
                    val dx = (x - cx[k]) * crx[k]
                    val dy = (y - cy[k]) * cry[k]
                    val d2 = dx * dx + dy * dy
                    if (d2 < 1f) over(acc, l.cloudCol, l.cloudA * (1 - d2) * (1 - d2))
                }
                // dither the alpha and colour by half a step, so the gradients don't band
                seed = seed xor (seed shl 13); seed = seed xor (seed ushr 17); seed = seed xor (seed shl 5)
                val n = ((seed and 0xFF) / 255f - 0.5f) / 255f
                val pr = acc[0]; val pg = acc[1]; val pb = acc[2]; val pa = acc[3]
                val a8 = ((pa + n) * 255f + 0.5f).toInt().coerceIn(0, 255)
                px[y * W + x] = if (a8 == 0) 0 else Color.argb(
                    a8,
                    ((pr / max(pa, 1e-4f) + n) * 255f + 0.5f).toInt().coerceIn(0, 255),
                    ((pg / max(pa, 1e-4f) + n) * 255f + 0.5f).toInt().coerceIn(0, 255),
                    ((pb / max(pa, 1e-4f) + n) * 255f + 0.5f).toInt().coerceIn(0, 255),
                )
            }
        }
        // stars and snowflakes: small soft points
        fun dot(x: Int, y: Int, col: Int, a: Float, soft: Boolean) {
            for (oy in -1..1) for (ox in -1..1) {
                val xx = x + ox; val yy = y + oy
                if (xx !in 0 until W || yy !in 0 until H) continue
                val k = if (ox == 0 && oy == 0) a else if (soft) a * 0.35f else a * 0.18f
                val old = px[yy * W + xx]
                val oa = Color.alpha(old) / 255f
                val na = k + oa * (1 - k)
                fun ch(cc: Int, oc: Int) = (((cc / 255f) * k + (oc / 255f) * oa * (1 - k)) / max(na, 1e-4f) * 255f).toInt().coerceIn(0, 255)
                px[yy * W + xx] = Color.argb((na * 255f).toInt().coerceIn(0, 255), ch(Color.red(col), Color.red(old)), ch(Color.green(col), Color.green(old)), ch(Color.blue(col), Color.blue(old)))
            }
        }
        val sr = Random((period + kind).hashCode() xor 0x5bd1e995)
        repeat(l.stars) { dot(sr.nextInt(W), sr.nextInt((H * 0.62f).toInt()), Color.WHITE, 0.45f + 0.5f * sr.nextFloat(), false) }
        repeat(l.flakes) { dot(sr.nextInt(W), sr.nextInt(H), Color.WHITE, 0.35f + 0.4f * sr.nextFloat(), true) }
        return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888).gpuOnly()
    }

    /** Composite colour [col] at alpha [a] over the premultiplied pixel in [acc] (r, g, b, a). */
    private fun over(acc: FloatArray, col: Int, a: Float) {
        if (a <= 0.0008f) return
        val k = min(a, 1f)
        acc[0] = Color.red(col) / 255f * k + acc[0] * (1 - k)
        acc[1] = Color.green(col) / 255f * k + acc[1] * (1 - k)
        acc[2] = Color.blue(col) / 255f * k + acc[2] * (1 - k)
        acc[3] = k + acc[3] * (1 - k)
    }

    private fun mixc(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt(),
    )
}

/** The sky's view, full screen over the live background: one still bitmap, crossfaded (2.5 s) when the sky changes. */
class SkyView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()
    private var cur: Bitmap? = null
    private var prev: Bitmap? = null
    private var fade = 1f
    private var anim: ValueAnimator? = null
    private var shownKey: String? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun hasOverlappingRendering() = false
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = dst.set(0, 0, w, h)

    /** Bring the sky up to date (time of day, weather): no change, no work. */
    fun update(animate: Boolean) {
        SkyScene.prepare { s -> show(s, animate) }
    }

    private fun show(s: SkyScene.Scene, animate: Boolean) {
        if (s.key == shownKey) return
        shownKey = s.key
        anim?.cancel()
        prev = if (animate && !Fx.reduced) cur else null
        cur = s.bitmap
        if (prev == null) { fade = 1f; invalidate(); return }
        fade = 0f
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2500
            interpolator = Motion.decelerate
            addUpdateListener { fade = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { prev = null; invalidate() }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        prev?.let { paint.alpha = ((1f - fade) * 255).toInt(); c.drawBitmap(it, null, dst, paint) }
        cur?.let { paint.alpha = (fade * 255).toInt(); c.drawBitmap(it, null, dst, paint) }
        paint.alpha = 255
    }
}

/**
 * The screensaver's frost: a deep translucent veil with a faint light haze and a fine grain, laid over the live
 * background so the moving light glows softly through it and the text on top reads clearly. Baked once.
 */
class FrostVeil @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun hasOverlappingRendering() = false
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = dst.set(0, 0, w, h)

    override fun onDraw(c: Canvas) = c.drawBitmap(veil, null, dst, paint)

    companion object {
        private val veil: Bitmap by lazy {
            val w = 640
            val h = 360
            val px = IntArray(w * h)
            var s = 0x2545F491
            for (y in 0 until h) {
                val v = y / h.toFloat()
                for (x in 0 until w) {
                    val u = x / w.toFloat() - 0.5f
                    s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5)
                    val grain = ((s and 0xFF) / 255f - 0.5f) * 0.035f
                    // darker toward the edges, a touch lighter (frosted) through the middle
                    val a = (0.50f + 0.10f * (u * u * 2f + (v - 0.5f) * (v - 0.5f) * 2f) + grain).coerceIn(0f, 1f)
                    val lift = (0.10f * (1f - (u * u + (v - 0.48f) * (v - 0.48f)) * 2.2f)).coerceIn(0f, 0.10f)
                    px[y * w + x] = Color.argb(
                        (a * 255f).toInt(),
                        ((0.02f + lift * 0.9f) * 255f).toInt().coerceIn(0, 255),
                        ((0.04f + lift) * 255f).toInt().coerceIn(0, 255),
                        ((0.10f + lift * 1.2f) * 255f).toInt().coerceIn(0, 255),
                    )
                }
            }
            Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).gpuOnly()
        }
    }
}
