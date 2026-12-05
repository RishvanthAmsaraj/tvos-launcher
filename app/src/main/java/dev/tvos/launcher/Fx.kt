package dev.tvos.launcher

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.graphics.Color
import android.view.View

/** Whether the heavy visuals are on. Flipped from TV OS settings, or by system "animations off". */
object Fx {
    var reduced = false
}

/** [c] with its alpha replaced by [a] (0..1). */
fun withAlpha(c: Int, a: Float): Int = (c and 0x00FFFFFF) or ((a * 255f).toInt().coerceIn(0, 255) shl 24)

/** The selected app's colour, eased (450 ms), for the selection frame's glow (immediate, unlike [Glow]). */
object Accent {
    var color = 0
        private set
    private var target = 0
    private var anim: ValueAnimator? = null
    private val views = HashSet<View>()

    fun attach(v: View) { views.add(v) }
    fun detach(v: View) { views.remove(v) }

    fun to(c: Int?) {
        if (c == null || Fx.reduced || c == target) return
        target = c
        anim?.cancel()
        // from nothing, fade the new hue in rather than sweeping through black
        val from = if (Color.alpha(color) == 0) c and 0x00FFFFFF else color
        anim = ValueAnimator.ofObject(ArgbEvaluator(), from, c).apply {
            duration = 450
            interpolator = Motion.decelerate
            addUpdateListener { color = it.animatedValue as Int; views.forEach { v -> v.invalidate() } }
            start()
        }
    }
}
