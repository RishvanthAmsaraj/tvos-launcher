package dev.tvos.launcher

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Continuous-curvature rounded rectangles ("squircles"). Each corner is a superellipse quadrant, so the curvature
 * eases in from the straight edge instead of jumping to a circle (no visible kink where edge meets arc). A radius r
 * matches a circular corner of radius r at the 45 degree point but blends over 1.53 r of each edge, the
 * continuous-corner look of tvOS / iOS. Tiles, focus rings, menu rows and glass panels all use this one shape, so
 * their edges line up exactly.
 */
object Squircle {
    private const val REACH = 1.52866f
    private const val EXPONENT = 3.28 // superellipse n; 2.0 would be a plain circular corner
    private const val STEPS = 18

    fun path(out: Path, l: Float, t: Float, r: Float, b: Float, radius: Float): Path {
        out.reset()
        val a = minOf(radius * REACH, (r - l) / 2f, (b - t) / 2f)
        if (a < 1f) {
            out.addRect(l, t, r, b, Path.Direction.CW)
            return out
        }
        var first = true
        fun corner(cx: Float, cy: Float, sx: Float, sy: Float, reverse: Boolean) {
            for (i in 0..STEPS) {
                val th = (if (reverse) STEPS - i else i) * (PI / 2 / STEPS)
                val x = cx + sx * a * cos(th).coerceAtLeast(0.0).pow(2 / EXPONENT).toFloat()
                val y = cy + sy * a * sin(th).coerceAtLeast(0.0).pow(2 / EXPONENT).toFloat()
                if (first) { out.moveTo(x, y); first = false } else out.lineTo(x, y)
            }
        }
        corner(l + a, t + a, -1f, -1f, reverse = false) // up the left edge, round onto the top
        corner(r - a, t + a, 1f, -1f, reverse = true) // along the top, down onto the right
        corner(r - a, b - a, 1f, 1f, reverse = false) // down the right, onto the bottom
        corner(l + a, b - a, -1f, 1f, reverse = true) // along the bottom, up onto the left
        out.close()
        return out
    }

    fun outline(o: Outline, path: Path, w: Int, h: Int, radius: Float) {
        try {
            if (Build.VERSION.SDK_INT >= 30) o.setPath(path) else @Suppress("DEPRECATION") o.setConvexPath(path)
        } catch (e: IllegalArgumentException) {
            o.setRoundRect(0, 0, w, h, radius)
        }
    }

    /**
     * The lift shadow under a tile. A round rect with the same radius meets the squircle at the 45 degree point and
     * differs only by a hair near the edges, invisible once blurred into a shadow, and the GPU draws round-rect
     * shadows analytically instead of tessellating a path every frame of the focus spring.
     */
    class OutlineProvider(private val radius: Float) : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
    }
}

/** A filled and/or stroked squircle: tile placeholders, focus rings, menu rows. */
class SquircleDrawable(
    private val radius: Float,
    fill: Int = 0,
    stroke: Int = 0,
    private val strokeWidth: Float = 0f,
) : Drawable() {
    private val path = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = stroke
        this.strokeWidth = strokeWidth
    }

    override fun onBoundsChange(b: Rect) {
        // the stroke is centred on the path: inset by half of it so the ring stays inside the tile edge
        val i = strokeWidth / 2f
        Squircle.path(path, b.left + i, b.top + i, b.right - i, b.bottom - i, (radius - i).coerceAtLeast(0f))
    }

    override fun draw(c: Canvas) {
        if (fillPaint.alpha > 0) c.drawPath(path, fillPaint)
        if (strokeWidth > 0f && strokePaint.alpha > 0) c.drawPath(path, strokePaint)
    }

    override fun getOutline(o: Outline) = Squircle.outline(o, path, bounds.width(), bounds.height(), radius)
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: ColorFilter?) { fillPaint.colorFilter = cf; strokePaint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
