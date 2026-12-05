package dev.tvos.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sign

/** One app in the carousel: its baked art, crossfaded into a pre-blurred copy as it moves away from the centre. */
class TileView(ctx: Context) : View(ctx) {
    var item: AppItem? = null
    private var art: TileArt.Result? = null
    var blurMix = 0f
        set(v) {
            if (field != v) { field = v; invalidate() }
        }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()
    private val placeholder = SquircleDrawable(resources.getDimension(R.dimen.tile_corner), fill = 0xFF262B3B.toInt())

    init {
        isFocusable = true
        isClickable = true
        isSoundEffectsEnabled = false
    }

    fun setArt(r: TileArt.Result?) {
        art = r
        invalidate()
    }

    /**
     * Side tiles are drawn at partial alpha every frame of a turn. Left at the default, Android would render each
     * of them into its own offscreen buffer first to apply that alpha (several render-target switches per frame,
     * very slow on a tiling mobile GPU); applying it straight to the one or two bitmaps instead looks the same here.
     */
    override fun hasOverlappingRendering() = false

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
        placeholder.setBounds(0, 0, w, h)
    }

    override fun onDraw(c: Canvas) {
        val a = art ?: run { placeholder.draw(c); return }
        val m = if (Fx.reduced) 0f else blurMix
        // the soft copy underneath at full strength, the sharp art fading out over it: never see-through midway
        if (m > 0.01f) {
            paint.alpha = 255
            c.drawBitmap(a.blurred, null, dst, paint)
        }
        if (m < 0.99f) {
            paint.alpha = ((1f - m) * 255).toInt()
            c.drawBitmap(a.bitmap, null, dst, paint)
        }
        paint.alpha = 255
    }
}

/** The dock's apps, endlessly: positions wrap around the real list, so the carousel turns forever both ways. */
class CarouselAdapter(
    apps: List<AppItem>,
    private val onFocus: (AppItem) -> Unit,
    private val onClick: (AppItem) -> Unit,
    private val onLongClick: (AppItem) -> Unit,
) : RecyclerView.Adapter<CarouselAdapter.VH>() {
    class VH(val tile: TileView) : RecyclerView.ViewHolder(tile)

    private val items = apps.toMutableList()

    val size get() = items.size

    /** The apps in their current order. */
    val apps: List<AppItem> get() = items.toList()

    /** Two apps trade places (moving one along the dock); the caller redraws the tiles that show them. */
    fun swap(i: Int, j: Int) {
        items[i] = items[j].also { items[j] = items[i] }
    }

    /** The apps go round in an endless circle (a plain row with ends was tried for a handful of apps; the loop won). */
    val endless = items.size >= ENDLESS_MIN

    override fun getItemCount() = if (items.isEmpty()) 0 else if (endless) Int.MAX_VALUE else items.size

    fun itemAt(position: Int) = items[position % items.size]

    /** The position showing item [index]: near the middle of the endless range (room both ways), or the index itself. */
    fun startFor(index: Int): Int {
        if (!endless) return index
        val mid = Int.MAX_VALUE / 2
        return mid - mid % items.size + index
    }

    private companion object {
        const val ENDLESS_MIN = 1
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val res = parent.resources
        val gap = res.getDimensionPixelSize(R.dimen.tile_gap)
        val tile = TileView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(res.getDimensionPixelSize(R.dimen.tile_w), res.getDimensionPixelSize(R.dimen.tile_h)).apply {
                leftMargin = gap
                rightMargin = gap
            }
        }
        return VH(tile).also { vh ->
            tile.setOnFocusChangeListener { _, focused -> if (focused) vh.tile.item?.let(onFocus) }
            tile.setOnClickListener { vh.tile.item?.let(onClick) }
            tile.setOnLongClickListener { vh.tile.item?.let(onLongClick); true }
        }
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = itemAt(position)
        h.tile.item = item
        h.tile.contentDescription = item.label
        h.tile.setArt(null)
        TileArt.load(h.tile.context, item) { r ->
            if (h.tile.item?.pkg != item.pkg) return@load
            h.tile.setArt(r)
            // selected before its art was ready: its colours are known only now
            if (h.tile.isFocused) onFocus(item)
        }
    }
}

/**
 * Keeps the selected tile in the middle of the dock (over the fixed selection frame) and shapes the rest by their
 * distance from it: smaller, dimmer and blurred toward both ends, so the neighbours peek in. Only view transforms
 * change as it turns, so the carousel never re-lays anything out while moving.
 */
class CarouselLayoutManager(ctx: Context) : LinearLayoutManager(ctx, HORIZONTAL, false) {
    /** Clear space between neighbouring tiles as drawn (after scaling), the same all along the row. */
    private val gapPx = GAP_DP * ctx.resources.displayMetrics.density

    /** A screen of neighbours stays attached both ways: focus always finds the next tile and nothing pops in. */
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        extraLayoutSpace[0] = width
        extraLayoutSpace[1] = width
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean,
    ): Boolean {
        val dx = (child.left + child.right) / 2 - parent.width / 2
        if (dx == 0) return false
        // a curve that starts at full speed: quick presses each carry on at pace instead of starting slow again
        if (immediate) parent.scrollBy(dx, 0) else parent.smoothScrollBy(dx, 0, Motion.decelerate, SCROLL_MS)
        return true
    }

    override fun scrollHorizontallyBy(dx: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        val used = super.scrollHorizontallyBy(dx, recycler, state)
        shape()
        return used
    }

    override fun onLayoutCompleted(state: RecyclerView.State) {
        super.onLayoutCompleted(state)
        shape()
    }

    /** Extra size for the tile in the middle, as a share of its own. */
    var lift = 0f

    /**
     * Moving an app: its own tile at this adapter position isn't drawn (the app floats above the middle of the dock
     * instead), and the others are drawn as one row with a place left open for it in the middle, wherever the row
     * is in its glide (see [shape]).
     */
    var hiddenPos = -1

    /** Moving an app: the others dim a little, so the one in hand stands out. */
    var dimOthers = false

    /** Shape the tiles again (after [lift] changes): only their transforms change. */
    fun reshape() = shape()

    private fun shape() {
        val mid = width / 2f
        for (i in 0 until childCount) {
            val v = getChildAt(i) ?: continue
            val lp = v.layoutParams as RecyclerView.LayoutParams
            val w = v.width.toFloat()
            val pitch = (w + lp.leftMargin + lp.rightMargin).coerceAtLeast(1f)
            val d = ((v.left + v.right) / 2f - mid) / pitch
            val pos = getPosition(v)
            // where it is drawn, in places from the middle: where it is laid out, unless an app is being moved. Then
            // the other apps are one row with a place open in the middle for it: q is where a tile sits in that row
            // (laid out on this side of the moving app's own tile, so half a place nearer), and the tile passing
            // behind the moving app crosses the middle half place at double speed. It depends only on the row's
            // position and on which side of the moving tile each one is, so the moving app swapping with a
            // neighbour (its tile and the neighbour's trade places) changes nothing on screen, mid-glide or not
            val shown = if (hiddenPos < 0 || pos == hiddenPos) d else {
                val q = if (pos > hiddenPos) d - 0.5f else d + 0.5f
                q + q.coerceIn(-0.5f, 0.5f)
            }
            val ad = abs(shown)
            // the curve that spaces the row, plus a bump only the tile in the middle gets: the selected app stands
            // clearly above its neighbours even mid-turn
            val s = (BASE_SCALE + (EDGE_SCALE - BASE_SCALE) * smooth(ad / SPREAD) + FOCUS_BUMP * (1f - smooth(ad / BUMP_SPREAD))) *
                (1f + lift * (1f - smooth(ad / 0.5f)))
            v.scaleX = s
            v.scaleY = s
            v.alpha = if (pos == hiddenPos) 0f else (1f - 0.55f * smooth((ad - 0.7f) / 2.2f)) * (if (dimOthers) 0.55f else 1f)
            // drawn where the scaled tiles between it and the centre put it, not on the layout grid: the same clear
            // gap everywhere, and the selected tile never crowds its neighbours (or the frame's glow)
            v.translationX = sign(shown) * reach(ad, w) - d * pitch
            (v as? TileView)?.blurMix = smooth((ad - 0.6f) / 1.3f)
        }
    }

    /**
     * How far from the middle the centre of a tile [ad] places out is drawn: the running sum of scaled width plus
     * [gapPx] over the tiles in between, i.e. the integral of (w * scale(u) + gap) from 0 to [ad]. The smoothstep
     * in the scale integrates in closed form (t^3 - t^4 / 2).
     */
    private fun reach(ad: Float, w: Float): Float {
        val t = ad / SPREAD
        val eased = if (t <= 1f) SPREAD * (t * t * t - t * t * t * t / 2f) else SPREAD / 2f + (ad - SPREAD)
        // and the bump's share: the integral of (1 - smoothstep(u / BUMP_SPREAD)), all of it once past BUMP_SPREAD
        val b = ad / BUMP_SPREAD
        val bump = if (b <= 1f) ad - BUMP_SPREAD * (b * b * b - b * b * b * b / 2f) else BUMP_SPREAD / 2f
        return (w * BASE_SCALE + gapPx) * ad + w * (EDGE_SCALE - BASE_SCALE) * eased + w * FOCUS_BUMP * bump
    }

    private fun smooth(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    companion object {
        /** The tile in the middle: the row's curve ([BASE_SCALE]) plus [FOCUS_BUMP]. Art is baked at this size. */
        const val CENTER_SCALE = 1.38f
        const val EDGE_SCALE = 0.82f
        private const val BASE_SCALE = 1.26f
        private const val FOCUS_BUMP = CENTER_SCALE - BASE_SCALE
        /** The bump fades out over this many places from the middle, so only the tile there has all of it. */
        private const val BUMP_SPREAD = 0.6f
        /** Tiles shrink from the centre scale to the edge scale over this many places. */
        private const val SPREAD = 2.0f
        private const val GAP_DP = 16f
        private const val SCROLL_MS = 260
    }
}

/**
 * The selection frame, fixed in the middle of the dock and drawn *behind* the apps. When an app comes to rest in the
 * middle (larger than its neighbours) it covers the frame's inside exactly: what shows is a fine white rim hugging
 * its edge (tucked 1dp under it, so there is never a gap) and a soft shadow beneath, lifting it off the glass. No
 * colour, no glow. This view has the carousel's exact bounds, so its middle is the carousel's middle. Rim and
 * shadow are rendered once into one bitmap, so each frame of a turn costs a single bitmap draw.
 */
class HighlightView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val dp = resources.displayMetrics.density
    private val tileW = resources.getDimension(R.dimen.tile_w) * CarouselLayoutManager.CENTER_SCALE
    private val tileH = resources.getDimension(R.dimen.tile_h) * CarouselLayoutManager.CENTER_SCALE
    private val corner = resources.getDimension(R.dimen.tile_corner) * CarouselLayoutManager.CENTER_SCALE
    private val rimWidth = 3f * dp
    private val tuck = 1f * dp
    private val reach = 16f * dp
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val plainRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = rimWidth; color = 0xF2FFFFFF.toInt() }
    private var art: Bitmap? = null
    private val rimPath = Path()
    private var ox = 0f
    private var oy = 0f

    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun hasOverlappingRendering() = false

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0 || h == 0) return
        val bw = ceil(tileW + 2 * reach).toInt()
        val bh = ceil(tileH + 2 * reach).toInt()
        // drawn with the selected tile's rectangle exactly in the middle of this view
        ox = (w - bw) / 2f
        oy = (h - bh) / 2f
        val l = (bw - tileW) / 2f
        val t = (bh - tileH) / 2f
        val r = l + tileW
        val b = t + tileH
        fun grown(by: Float, out: Path = Path()) = Squircle.path(out, l - by, t - by, r + by, b + by, corner + by / 1.53f)
        // the rim is centred just outside the edge, its inner 1dp tucked under the tile
        val off = rimWidth / 2f - tuck
        grown(off, rimPath)
        rimPath.offset(ox, oy)
        art = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { bmp ->
            val c = Canvas(bmp)
            // a soft shadow a little below the tile (the tile hides all but its lower edge)
            c.save()
            c.translate(0f, 5f * dp)
            c.drawPath(grown(-2f * dp), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x73000000
                maskFilter = BlurMaskFilter(9f * dp, BlurMaskFilter.Blur.NORMAL)
            })
            c.restore()
            c.drawPath(grown(off), Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = rimWidth
                color = 0xF2FFFFFF.toInt()
            })
        }
    }

    override fun onDraw(c: Canvas) {
        if (Fx.reduced) { c.drawPath(rimPath, plainRim); return }
        art?.let { c.drawBitmap(it, ox, oy, paint) }
    }
}
