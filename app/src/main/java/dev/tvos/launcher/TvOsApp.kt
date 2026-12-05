package dev.tvos.launcher

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock

/**
 * Watches the screen turning on and off for the whole life of the process: Home itself is stopped while the box
 * sleeps, so it can't be the one listening for the wake.
 */
class TvOsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // the remote's buttons have a process of their own (":keys", see Bridge.kt): Home's sounds and its watch on
        // the screen belong to Home's process only
        if (!isHomeProcess()) return
        Sounds.init(this)
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_ON -> Power.screenOn()
                    Intent.ACTION_SCREEN_OFF -> Power.screenOff()
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
    }

    private fun isHomeProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else try {
            java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        } catch (e: Exception) {
            packageName
        }
        return name == packageName
    }
}

/**
 * Screen power as TV OS sees it. A screen-off arms the greeting for the next time Home shows. It is armed on the
 * way down, not on the way up, because Home is often resumed a moment *before* the screen-on broadcast arrives.
 */
object Power {
    /** Armed by a screen-off (and by a fresh boot); consumed by Home. */
    private var wakePending = SystemClock.elapsedRealtime() < 3 * 60 * 1000L

    /** When the screen last came on (elapsed time); 0 until it does after a screen-off. */
    private var screenOnAt = 0L

    /** Home, while it exists: told when the screen goes off so it can get ready to greet. */
    var listener: ((on: Boolean) -> Unit)? = null

    fun screenOn() {
        screenOnAt = SystemClock.elapsedRealtime()
        listener?.invoke(true)
    }

    fun screenOff() {
        wakePending = true
        screenOnAt = 0L
        listener?.invoke(false)
    }

    /**
     * Whether Home should greet now: the milliseconds since the screen came on (0 if that broadcast hasn't come
     * yet), or -1. A wake only counts while it is fresh: Home shown again an hour later, after the box woke
     * straight into an app, is not a power-on.
     */
    fun consumeWake(): Long {
        if (!wakePending) return -1L
        wakePending = false
        if (screenOnAt == 0L) return 0L
        val since = SystemClock.elapsedRealtime() - screenOnAt
        return if (since < WAKE_FRESH_MS) since else -1L
    }

    /** How long the screen has been on (a long time when it came on before this process started). */
    fun awakeFor(): Long = if (screenOnAt == 0L) Long.MAX_VALUE else SystemClock.elapsedRealtime() - screenOnAt

    private const val WAKE_FRESH_MS = 20_000L
}
