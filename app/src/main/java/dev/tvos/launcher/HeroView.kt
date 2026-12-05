package dev.tvos.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import kotlin.math.ceil

/**
 * A picture of text or views, rendered once and then only moved, scaled and faded. Big moves of text (the power-on
 * greeting, the goodbye, the screensaver's info) are smooth this way: animating a TextView's scale makes the GPU
 * redraw its glyphs at a new size every frame. The bitmap is mipmapped, so it stays clean when shown smaller than
 * it was drawn. Its natural size is the bitmap's size divided by [density].
 */
class HeroView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()
    var bitmap: Bitmap? = null
        private set
    private var density = 1f

    /** The margin around the picture's content (room for text shadows), in this view's pixels. */
    var inset = 0f
        private set

    /** The content's width, without the margin: what to scale against. */
    val contentWidth get() = (width - 2 * inset).coerceAtLeast(1f)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun set(b: Bitmap?, pixelsPerDp: Float = 1f, margin: Float = 0f) {
        bitmap = b
        density = pixelsPerDp
        inset = margin / pixelsPerDp
        requestLayout()
        invalidate()
    }

    override fun hasOverlappingRendering() = false

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val b = bitmap
        if (b == null) setMeasuredDimension(0, 0)
        else setMeasuredDimension(ceil(b.width / density).toInt(), ceil(b.height / density).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = dst.set(0, 0, w, h)

    override fun onDraw(c: Canvas) {
        bitmap?.let { c.drawBitmap(it, null, dst, paint) }
    }

    companion object {
        /** The margin a text picture needs for its shadow, in its own pixels. */
        fun textPad(style: TextView, scale: Float) = style.shadowRadius * scale + 4f

        /**
         * [v] as it is laid out now, drawn [scale] times larger with a margin of [pad] (in [v]'s pixels) all round
         * for shadows (its own alpha and transforms left out).
         */
        fun snapshot(v: View, scale: Float, pad: Float = 0f): Bitmap {
            val b = Bitmap.createBitmap(
                maxOf(1, ceil((v.width + 2 * pad) * scale).toInt()), maxOf(1, ceil((v.height + 2 * pad) * scale).toInt()), Bitmap.Config.ARGB_8888,
            )
            val c = Canvas(b)
            c.scale(scale, scale)
            c.translate(pad, pad)
            v.draw(c)
            b.setHasMipMap(true)
            b.prepareToDraw()
            return b
        }

        /** [text] set like [style] (font, spacing, shadow) at [scale] times its size: crisp at that size. */
        fun text(style: TextView, text: String, scale: Float): Bitmap {
            val t = TextView(style.context).apply {
                typeface = style.typeface
                letterSpacing = style.letterSpacing
                setTextColor(style.currentTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, style.textSize * scale)
                setShadowLayer(style.shadowRadius * scale, style.shadowDx * scale, style.shadowDy * scale, style.shadowColor)
                setSingleLine()
                includeFontPadding = style.includeFontPadding
                this.text = text
            }
            val spec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            t.measure(spec, spec)
            t.layout(0, 0, t.measuredWidth, t.measuredHeight)
            return snapshot(t, 1f, textPad(style, scale))
        }
    }
}
