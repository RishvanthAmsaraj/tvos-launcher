package dev.tvos.launcher

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock

/**
 * TV OS's interface sounds: original and synthesised (tools\make-sounds.ps1) in a modern games-console style,
 * not any console's own audio: soft glassy taps with a breath of air for moving and choosing, an airy swell for
 * panels, long crystalline chords for power on and off. Preloaded into a SoundPool, so a tick costs nothing at the
 * moment it plays. Switched off in TV OS settings > Sounds.
 */
object Sounds {
    var enabled = true
    private var pool: SoundPool? = null
    private val ids = IntArray(6)
    private var lastTick = 0L
    private const val TICK = 0
    private const val SELECT = 1
    private const val BACK = 2
    private const val MENU = 3
    private const val HELLO = 4
    private const val GOODBYE = 5

    fun init(ctx: Context) {
        if (pool != null) return
        val p = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
        val c = ctx.applicationContext
        ids[TICK] = p.load(c, R.raw.tick, 1)
        ids[SELECT] = p.load(c, R.raw.select, 1)
        ids[BACK] = p.load(c, R.raw.back, 1)
        ids[MENU] = p.load(c, R.raw.menu, 1)
        ids[HELLO] = p.load(c, R.raw.hello, 1)
        ids[GOODBYE] = p.load(c, R.raw.goodbye, 1)
        pool = p
    }

    /** Focus moved. Rate-limited, so holding the D-pad gives a steady patter rather than a buzz. */
    fun tick() {
        val now = SystemClock.uptimeMillis()
        if (now - lastTick < 45) return
        lastTick = now
        play(TICK, 0.24f)
    }

    fun select() = play(SELECT, 0.34f)
    fun back() = play(BACK, 0.32f)
    fun menu() = play(MENU, 0.30f)
    fun hello() = play(HELLO, 0.58f)
    fun goodbye() = play(GOODBYE, 0.58f)

    private fun play(i: Int, v: Float) {
        if (enabled) pool?.play(ids[i], v, v, 1, 0, 1f)
    }
}
