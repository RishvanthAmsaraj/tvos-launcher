package dev.tvos.launcher

import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Kodi, opened straight into one of its add-ons. It goes through Kodi's own remote control for apps on the same box:
 * JSON-RPC on 127.0.0.1:9090, there while Kodi's "Allow remote control from applications on this system"
 * (Settings > Services > Control) is on, which it is out of the box. That port is local only, and TV OS only ever
 * asks it which screen is showing and to open the add-on. Without it Kodi still opens, at its own home screen.
 */
object Kodi {
    const val PKG = "org.xbmc.kodi"
    private const val TAG = "TvOs"
    private const val PORT = 9090
    private const val HOME_WINDOW = 10000
    /** Kodi's screens while it starts: none yet, the splash, the startup animation. */
    private val STARTING = setOf(0, 9997, 12999)
    private const val START_WAIT_MS = 30_000L

    @Volatile private var busy = false
    private var nextId = 1

    /**
     * On a thread of its own: [open] brings Kodi up or to the front (false if it isn't there), then [addon] opens in
     * it. Kodi already running takes the add-on at once; a cold start takes a few seconds, and the add-on waits for
     * Kodi's home screen (asked for earlier, it would be swept away when Kodi finishes starting).
     */
    fun openAddon(addon: String, open: () -> Boolean) {
        if (busy) return
        busy = true
        Thread({
            try {
                run(addon, open)
            } finally {
                busy = false
            }
        }, "tvos-kodi").start()
    }

    private fun run(addon: String, open: () -> Boolean) {
        val running = window(400) != null
        if (!open()) return
        if (running) {
            SystemClock.sleep(300)
            execute(addon)
            return
        }
        val until = SystemClock.uptimeMillis() + START_WAIT_MS
        var last = -1
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(500)
            val w = window(800) ?: continue
            // started: its home screen is up, or whatever screen it was set to start on (the same one twice)
            if (w == HOME_WINDOW || (w !in STARTING && w == last)) {
                SystemClock.sleep(400)
                execute(addon)
                return
            }
            last = w
        }
        Log.i(TAG, "kodi: no answer from its remote control (Settings > Services > Control)")
    }

    /** The id of Kodi's current screen, or null when Kodi doesn't answer. */
    private fun window(timeoutMs: Int): Int? =
        rpc("GUI.GetProperties", JSONObject().put("properties", org.json.JSONArray().put("currentwindow")), timeoutMs)
            ?.optJSONObject("result")?.optJSONObject("currentwindow")?.optInt("id", -1)?.takeIf { it >= 0 }

    private fun execute(addon: String) {
        val r = rpc("Addons.ExecuteAddon", JSONObject().put("addonid", addon), 3000)
        Log.i(TAG, "kodi: open $addon: ${r?.opt("result") ?: r?.opt("error") ?: "no answer"}")
    }

    private fun rpc(method: String, params: JSONObject, timeoutMs: Int): JSONObject? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", PORT), timeoutMs)
            s.soTimeout = timeoutMs
            val id = synchronized(this) { nextId++ }
            val req = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
            s.getOutputStream().apply {
                write(req.toString().toByteArray())
                flush()
            }
            // Kodi may send a notification down the same line first: the answer is the object carrying our id
            val input = BufferedInputStream(s.getInputStream())
            var answer: JSONObject? = null
            while (answer == null) {
                val o = JSONObject(readObject(input) ?: break)
                if (o.optInt("id", -1) == id) answer = o
            }
            answer
        }
    } catch (e: Exception) {
        null
    }

    /** One JSON object off the stream: braces counted, except inside strings. */
    private fun readObject(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var depth = 0
        var inString = false
        var escaped = false
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (depth == 0 && b != '{'.code) continue
            out.write(b)
            if (inString) {
                when {
                    escaped -> escaped = false
                    b == '\\'.code -> escaped = true
                    b == '"'.code -> inString = false
                }
            } else when (b) {
                '"'.code -> inString = true
                '{'.code -> depth++
                '}'.code -> if (--depth == 0) return out.toString("UTF-8")
            }
        }
    }
}
