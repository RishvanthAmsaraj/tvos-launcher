package dev.tvos.launcher

import android.view.animation.PathInterpolator

/**
 * One set of curves for every move in TV OS (carousel, menus, launches, the greeting), so it all feels like one
 * system instead of each piece animating its own way.
 */
object Motion {
    /** Fast start, long gentle settle: things travelling to a new place. */
    val emphasized = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Things appearing in place (fades, pops). */
    val decelerate = PathInterpolator(0f, 0f, 0.2f, 1f)

    /** Things leaving. */
    val accelerate = PathInterpolator(0.3f, 0f, 1f, 1f)
}
