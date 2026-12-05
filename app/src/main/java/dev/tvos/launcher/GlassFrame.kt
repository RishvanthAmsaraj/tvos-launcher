package dev.tvos.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Smoked glass over the live background: a translucent deep-blue body the moving light shows through, a soft sheen
 * from the top, an optional deeper [shade] for panels carrying a lot of text (menus), and a light-catching rim,
 * brighter top-left. No blur and no sampling of what is behind it, so it costs a few flat fills, and in a cached
 * hardware layer nothing at all while the background moves. Panels are squircles (the tile shape), pills are true
 * capsules. With [frostOnly] it is one frosted end of the dock instead, fading the outer apps into the glass.
 */
class GlassFrame @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    private val density = resources.displayMetrics.density

    /** Corner of a panel. A frame shorter than twice this becomes a capsule. */
    var cornerRadius = 22f * density
        set(v) { field = v; rebuild(width, height); invalidate() }

    /** Extra darkening over the glass, for panels carrying a lot of text (menus). */
    var shade = 0
        set(v) { field = v; invalidate() }

    /** Draw only a frosted end of the dock, as an overlay above its apps (see [frostSide]). */
    var frostOnly = false
        set(v) { field = v; rebuild(width, height); invalidate() }

    /**
     * For a [frostOnly] overlay: -1 or 1 makes this view the left or right frosted end of the glass its parent
     * shows, as wide as the frost, so its cached layer is only as big as the frost.
     */
    var frostSide = 0
        set(v) { field = v; rebuild(width, height); invalidate() }

    private var flat = false
    private val path = Path()
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frost = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }

    init { setWillNotDraw(false) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = rebuild(w, h)

    private fun rebuild(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        // a full-width surface is square and has no edge to catch light
        flat = w >= resources.displayMetrics.widthPixels
        val i = rim.strokeWidth / 2
        // one end of a wider glass: lay the whole glass's shape out around this view (it clips to itself)
        val side = if (frostOnly) frostSide else 0
        val full = if (side != 0) maxOf(w, (parent as? View)?.width ?: w) else w
        val ox = if (side > 0) (w - full).toFloat() else 0f
        path.reset()
        when {
            flat -> path.addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
            cornerRadius * 2 >= h -> path.addRoundRect(RectF(ox + i, i, ox + full - i, h - i), (h - 2 * i) / 2f, (h - 2 * i) / 2f, Path.Direction.CW)
            else -> Squircle.path(path, ox + i, i, ox + full - i, h - i, cornerRadius)
        }
        body.color = if (Fx.reduced) SOLID else BODY
        sheen.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0x2EFFFFFF, 0x0DFFFFFF, 0x05FFFFFF), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xB3FFFFFF.toInt(), 0x1FFFFFFF, 0x4DFFFFFF), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        // the frost: denser glass toward the dock's end, clear where it meets the middle
        val clear = FROST and 0x00FFFFFF
        frost.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, if (side < 0) FROST else clear, if (side < 0) clear else FROST, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (frostOnly) {
            if (frostSide == 0 || Fx.reduced) return
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawPath(path, frost)
            canvas.restore()
            return
        }
        canvas.drawPath(path, body)
        canvas.drawPath(path, sheen)
        if (shade != 0) {
            shadePaint.color = shade
            canvas.drawPath(path, shadePaint)
        }
        if (!flat) canvas.drawPath(path, rim)
    }

    companion object {
        private const val BODY = 0x6B0B1C3E
        private const val SOLID = 0xF01C2030.toInt()
        private const val FROST = 0xE6081733.toInt()
    }
}
