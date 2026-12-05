package dev.tvos.launcher

import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.os.Build
import android.service.dreams.DreamService
import android.view.LayoutInflater
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.ImageView
import java.util.Calendar

/**
 * TV OS's screensaver for the whole box (set as the system screensaver by the setup script), for when another app
 * is in front: the same live background and sky as Home, frosted over, with the time, greeting, date and weather in
 * the middle. On Home, TV OS shows this itself (and keeps the system one from starting), so its info can glide in
 * from the corner. Fades in and out.
 */
class AmbientDream : DreamService() {
    private var root: View? = null
    private var panel: AmbientPanel? = null
    private var player: LivePlayer? = null
    private var surface: Surface? = null
    private var still: ImageView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        // the same 960dp-wide layout as Home, whatever the TV's resolution
        val cfg = Configuration(resources.configuration).apply { densityDpi = resources.displayMetrics.widthPixels * 160 / 960 }
        val ctx = createConfigurationContext(cfg)
        val v = LayoutInflater.from(ctx).inflate(R.layout.dream_screen, null)
        setContentView(v)
        root = v
        val p = AmbientPanel(v.findViewById(R.id.dreamAmbient))
        panel = p
        p.bind(greeting())
        p.place()
        // a background photo on the TV: the same photo here, still, with no video or sky (as on Home)
        val photo = Live.decodePhoto(this)
        still = v.findViewById<ImageView>(R.id.dreamStill).also { iv ->
            val f = Live.still(this)
            when {
                photo != null -> iv.setImageBitmap(photo)
                f.length() > 0 -> BitmapFactory.decodeFile(f.path, gpuOnly())?.let { iv.setImageBitmap(it) }
            }
        }
        if (photo != null) {
            v.findViewById<View>(R.id.dreamSky).visibility = View.GONE
        } else {
            v.findViewById<SkyView>(R.id.dreamSky).update(animate = false)
        }
        v.findViewById<SurfaceView>(R.id.dreamLive).holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { surface = h.surface; startLive() }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { stopLive(); surface = null }
        })
        if (!Fx.reduced) v.alpha = 0f
    }

    private fun startLive() {
        val s = surface ?: return
        if (player != null || Fx.reduced || !Live.ready(this)) return
        player = LivePlayer(Live.video(this), s) { if (player != null) still?.visibility = View.INVISIBLE }.also { it.start() }
    }

    private fun stopLive() {
        player?.stop()
        player = null
        still?.visibility = View.VISIBLE
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        current = this
        panel?.drift(true)
        root?.let { if (it.alpha < 1f) it.animate().alpha(1f).setDuration(1200).setInterpolator(Motion.decelerate).withLayer().start() }
    }

    override fun onDreamingStopped() {
        if (current === this) current = null
        panel?.drift(false)
        stopLive()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        if (current === this) current = null
        super.onDetachedFromWindow()
    }

    companion object {
        /** The screensaver while it's showing, so a remote button that opens something can wake it first. */
        @Volatile var current: AmbientDream? = null
    }

    /** A short fade first, then the app underneath. */
    override fun onWakeUp() {
        val r = root
        if (r == null || Fx.reduced || Build.VERSION.SDK_INT < 31) { finish(); return }
        r.animate().alpha(0f).setDuration(450).setInterpolator(Motion.accelerate).withLayer().withEndAction { finish() }.start()
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val hello = getString(
            when (h) {
                in 4..11 -> R.string.good_morning
                in 12..16 -> R.string.good_afternoon
                in 17..20 -> R.string.good_evening
                else -> R.string.good_night
            },
        )
        return "$hello, ${Profile.name(this).uppercase()}"
    }
}

/** What Home is showing, for the screensaver (same process). */
object HomeState {
    @Volatile var ambientShowing = false
    /** Home is the app in front (so the remote's settings button is TV OS's to answer). */
    @Volatile var homeInFront = false
}
