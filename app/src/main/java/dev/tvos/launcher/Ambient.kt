package dev.tvos.launcher

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView

/** Shared timing for the screensaver's slow drift, from the wall clock, so every view of it agrees. */
object AmbientClock {
    /** The centre's drift: a slow ellipse, a full turn every six minutes. */
    fun drift(density: Float): FloatArray {
        val a = (System.currentTimeMillis() % 360_000L) / 360_000.0 * 2 * Math.PI
        return floatArrayOf((kotlin.math.cos(a) * 28 * density).toFloat(), (kotlin.math.sin(2 * a) * 12 * density).toFloat())
    }
}

/**
 * The screensaver's layer (ambient_panel.xml): a frosted veil over the live background, then the time and the same
 * greeting, date and weather as Home's top left, larger and centred. Used by Home's own screensaver and by the
 * system screensaver ([AmbientDream]), so the two look identical.
 */
class AmbientPanel(private val root: View) {
    val veil: View = root.findViewById(R.id.ambVeil)
    val center: View = root.findViewById(R.id.ambCenter)
    val time: View = root.findViewById(R.id.ambTime)
    val greeting: TextView = root.findViewById(R.id.ambGreeting)
    val date: View = root.findViewById(R.id.ambDate)
    val weather: View = root.findViewById(R.id.ambWeather)
    /** The lines that Home's corner lines turn into, in order: greeting, date, weather. */
    val lines get() = listOf(greeting, date, weather)
    private val wxIcon: ImageView = root.findViewById(R.id.ambWxIcon)
    private val wxText: TextView = root.findViewById(R.id.ambWxText)
    private val handler = Handler(Looper.getMainLooper())
    private val driftStep = object : Runnable {
        override fun run() {
            // moved every two seconds: well under a pixel a step
            place()
            handler.postDelayed(this, 2000)
        }
    }

    /** Fill in the greeting and weather for now. */
    fun bind(greetingText: String) {
        greeting.text = greetingText
        val n = Weather.now
        if (n == null || !Weather.enabled) {
            weather.visibility = View.GONE
        } else {
            wxIcon.setImageResource(Weather.icon(n))
            wxText.text = Weather.line(root.context, n)
            weather.visibility = View.VISIBLE
        }
    }

    /** Where the drift has the centre now. */
    fun place() {
        if (Fx.reduced) { center.translationX = 0f; center.translationY = 0f; return }
        val d = AmbientClock.drift(root.resources.displayMetrics.density)
        center.translationX = d[0]
        center.translationY = d[1]
    }

    /** Drift the centre slowly, so nothing sits on the same pixels for hours. */
    fun drift(on: Boolean) {
        handler.removeCallbacks(driftStep)
        if (on) { place(); handler.postDelayed(driftStep, 2000) }
    }
}
