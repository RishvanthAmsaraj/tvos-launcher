package dev.tvos.launcher

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors

/**
 * TV OS's one system privilege, in a process of its own (":keys", see Bridge.kt). Turn off: after the goodbye it
 * asks Android to sleep the box (the lock-screen action, which on a TV turns the screen off and, over HDMI-CEC, the
 * TV with it). And the remote's own buttons that Android hands to Google TV's home screen, which is switched off (so
 * on their own they do nothing): only an accessibility service can catch them (see [onKeyEvent]). It subscribes to
 * no events and cannot read the screen (res/xml/power_service.xml); every other key passes straight through.
 *
 * Every key press on the box comes here first and waits for the answer, so [onKeyEvent] only looks at the key code
 * and does anything slower (asking Home, opening an app, Kodi) on [worker], after answering.
 */
class PowerService : AccessibilityService() {
    /** The screen is off: a press now wakes the box, and that's all it should do. */
    private var asleep = false
    private var wokeAt = 0L
    /** The star press under way is the one that woke the box (so it doesn't turn it straight back off). */
    private var starWoke = false
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "tvos-buttons") }
    private val lag = KeyLag("TV OS's button filter")

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> asleep = true
                Intent.ACTION_SCREEN_ON -> { asleep = false; wokeAt = SystemClock.uptimeMillis() }
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        asleep = !getSystemService(PowerManager::class.java).isInteractive
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(screen, f)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        try { unregisterReceiver(screen) } catch (e: IllegalArgumentException) { }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        try { unregisterReceiver(screen) } catch (e: IllegalArgumentException) { }
        worker.shutdown()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    fun sleep(): Boolean = Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    /**
     * The remote's buttons that Android sends to Google TV's home screen (switched off for TV OS), so that on their
     * own they do nothing; an accessibility service gets each key first. This one acts on these and passes every
     * other key straight on, untouched and unrecorded:
     * - star: the goodbye and off, from anywhere (not when the press is what woke the box)
     * - settings: on Home, the app in the middle's options or TV OS settings; in an app, Android's settings
     * - YouTube: YouTube
     * - Free TV: Kodi, opened into its Sasta TV add-on (Google's own Free TV lives in the switched-off home screen)
     * - TV (next to Home): Prime Video
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        lag.note(event)
        val code = event.keyCode
        val what = when {
            code in STAR -> OFF
            // a remote without a star button: its source (input) button turns off instead
            code == KeyEvent.KEYCODE_TV_INPUT && starless(event) -> OFF
            code in SETTINGS -> SETTINGS_BUTTON
            code in APP_BUTTONS && !fromGamepad(event) -> when (code) {
                in YOUTUBE -> YOUTUBE_APP
                in TV -> PRIME_APP
                else -> FREE_TV_APP
            }
            else -> null
        }
        if (what == null) {
            // the name of an unusual button (not D-pad, Back, Home, volume or media), so a remote's buttons can be mapped
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && code !in COMMON) Log.i(TAG, "remote button ${KeyEvent.keyCodeToString(code)}")
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0 && what == OFF) starWoke = asleep || event.downTime - wokeAt < WAKE_GRACE_MS
            return true
        }
        if (event.action != KeyEvent.ACTION_UP) return true
        if (what == OFF && starWoke) return true
        Log.i(TAG, "remote button ${KeyEvent.keyCodeToString(code)}")
        worker.execute { act(what) }
        return true
    }

    private fun act(what: Int) {
        // asks Home whether it is in front, and wakes TV OS's screensaver if it's showing
        val homeInFront = HomeBridge.button(this)
        when (what) {
            OFF -> toHome("off")
            SETTINGS_BUTTON -> if (homeInFront) toHome("settings") else open(Intent(Settings.ACTION_SETTINGS))
            YOUTUBE_APP -> openApp(YOUTUBE_PKG) || openStore(YOUTUBE_PKG)
            PRIME_APP -> openApp(PRIME_PKG) || openStore(PRIME_PKG)
            // Kodi up first (its Play Store page if it isn't installed, and no add-on then)
            FREE_TV_APP -> Kodi.openAddon(SASTA_TV) { openApp(Kodi.PKG) || run { openStore(Kodi.PKG); false } }
        }
    }

    private fun toHome(what: String) = open(
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.REMOTE_EXTRA, what),
    )

    private fun fromGamepad(e: KeyEvent) = e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)

    private fun starless(e: KeyEvent): Boolean {
        val d = InputDevice.getDevice(e.deviceId) ?: return false
        return (d.vendorId to d.productId) in STARLESS_REMOTES
    }

    private fun openApp(pkg: String): Boolean {
        val i = packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return open(i.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    /** Not installed: its page in the Play Store, as Google TV does for an app button (nothing installs by itself). */
    private fun openStore(pkg: String) = open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))

    private fun open(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        Log.w(TAG, "remote button: can't open ${i.component ?: i.data ?: i.action}")
        false
    }

    companion object {
        var instance: PowerService? = null
            private set

        private const val TAG = "TvOs"
        private const val OFF = 1
        private const val SETTINGS_BUTTON = 2
        private const val YOUTUBE_APP = 3
        private const val FREE_TV_APP = 4
        private const val PRIME_APP = 5

        /** A star press this soon after the screen came on is the one that woke the box. */
        private const val WAKE_GRACE_MS = 1500L

        private fun key(name: String) = KeyEvent.keyCodeFromString(name).takeIf { it > 0 }

        /** The star button: MACRO_1 on the onn 4K Pro's remote (an older remote's name for it: BOOKMARK). */
        private val STAR = setOfNotNull(KeyEvent.KEYCODE_BOOKMARK, key("KEYCODE_MACRO_1"))
        /**
         * Remotes with no star button, as (vendor, product): the onn Full HD's ("Onn-Remote", 0957:0005). On these the
         * source button (TV_INPUT) does the star's job; every other remote keeps its source button as it is.
         */
        private val STARLESS_REMOTES = setOf(0x0957 to 0x0005)
        /** The settings (gear) button: NOTIFICATION on the onn 4K Pro's remote, SETTINGS on others. */
        private val SETTINGS = setOf(KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SETTINGS)
        /** YouTube: BUTTON_3 on Google's remotes. */
        private val YOUTUBE = setOf(KeyEvent.KEYCODE_BUTTON_3)
        /** Free TV: FEATURED_APP_1. */
        private val FREE_TV = setOfNotNull(key("KEYCODE_FEATURED_APP_1"))
        /** The TV button next to Home: GUIDE (the onn 4K Pro's key layout marks it "TV"). */
        private val TV = setOf(KeyEvent.KEYCODE_GUIDE)
        private val APP_BUTTONS = YOUTUBE + FREE_TV + TV

        private const val YOUTUBE_PKG = "com.google.android.youtube.tv"
        private const val PRIME_PKG = "com.amazon.amazonvideo.livingroom"
        /** Sasta TV, the add-on the Free TV button opens in Kodi. */
        private const val SASTA_TV = "plugin.video.sastatv"

        private val COMMON = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_SHIFT_LEFT,
        )
    }
}

/**
 * How long remote presses take to reach a part of TV OS (from the moment the remote's press reached the box), in
 * the log every 40 presses, for checking responsiveness. Keys typed in over adb count as instant.
 */
class KeyLag(private val where: String) {
    private var n = 0
    private var sum = 0L
    private var max = 0L

    fun note(e: KeyEvent) {
        if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount != 0) return
        val ms = (SystemClock.uptimeMillis() - e.eventTime).coerceAtLeast(0L)
        n++
        sum += ms
        if (ms > max) max = ms
        if (n < 40) return
        Log.i("TvOs", "keys: 40 presses reached $where ${sum / n} ms after the remote on average, $max ms at most")
        n = 0
        sum = 0L
        max = 0L
    }
}
