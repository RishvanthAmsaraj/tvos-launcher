package dev.tvos.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * TV OS runs in two processes: Home (everything on screen) and a small one for the remote's buttons
 * ([PowerService], ":keys"). Every key press on the box passes through the buttons' service first, so it lives
 * where nothing else runs: a busy moment on Home's main thread used to hold up each press, on Home and in every app.
 * These two providers are how the processes talk. Both are private to TV OS (not exported), and each answers on a
 * binder thread, never waiting for the other side's main thread.
 */
abstract class BridgeProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** In Home's process: what the buttons' process needs to know about Home. */
class HomeBridge : BridgeProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        BUTTON -> Bundle().apply {
            putBoolean(FRONT, HomeState.homeInFront)
            // TV OS's screensaver over an app goes first, gently, so what the button opens is in view
            AmbientDream.current?.let { d -> main.post { if (Build.VERSION.SDK_INT >= 31) d.wakeUp() else d.finish() } }
        }
        else -> null
    }

    companion object {
        private const val BUTTON = "button"
        private const val FRONT = "front"
        private val main = Handler(Looper.getMainLooper())

        /**
         * From the buttons' process, when a button is about to act: whether Home is the app in front (for the
         * settings button). Wakes TV OS's screensaver if it is showing.
         */
        fun button(c: Context): Boolean = try {
            c.contentResolver.call(Uri.parse("content://${c.packageName}.home"), BUTTON, null, null)?.getBoolean(FRONT) ?: false
        } catch (e: Exception) {
            false
        }
    }
}

/** In the buttons' process: what Home needs from the accessibility service. */
class KeysBridge : BridgeProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        SLEEP -> Bundle().apply { putBoolean(OK, PowerService.instance?.sleep() == true) }
        else -> null
    }

    companion object {
        private const val SLEEP = "sleep"
        private const val OK = "ok"

        /** From Home: sleep the box (screen off, and the TV with it over HDMI-CEC). False if TV OS isn't allowed to. */
        fun sleep(c: Context): Boolean = try {
            c.contentResolver.call(Uri.parse("content://${c.packageName}.keys"), SLEEP, null, null)?.getBoolean(OK) ?: false
        } catch (e: Exception) {
            false
        }
    }
}
