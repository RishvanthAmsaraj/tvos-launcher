package dev.tvos.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * The weather line under the date. The forecast comes from Open-Meteo (free, no key, no account). The place is the
 * one chosen in TV OS settings, or else the approximate city of the home's internet connection (ipinfo.io, looked
 * up once and remembered for a month). Plain HTTPS requests while Home is on screen, at most every 30 minutes; coordinates are
 * rounded to about a kilometre, and nothing about the TV or its user is sent.
 */
object Weather {
    class Now(val tempC: Double, val code: Int, val day: Boolean, val hiC: Double, val loC: Double, val at: Long)

    var enabled = true

    /** The latest weather, or null when there is none worth showing. */
    var now: Now? = null
        private set

    /** Home, while it exists: told whenever [now] changes. */
    var listener: ((Now?) -> Unit)? = null

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    private fun prefs(c: Context) = c.getSharedPreferences("weather", Context.MODE_PRIVATE)

    /** The place the weather is for (a city, or "city, region" when chosen), if known. */
    fun place(c: Context): String? = prefs(c).getString("place", null)

    /** Whether the place was chosen by hand rather than found automatically. */
    fun chosen(c: Context) = prefs(c).getBoolean("manual", false)

    /** Temperatures in Fahrenheit where that is the everyday scale. */
    val fahrenheit get() = Locale.getDefault().country in setOf("US", "LR", "MM", "BS", "BZ", "KY", "PW", "FM", "MH")

    /** The last weather saved on the TV, so the line is there at once after a restart (if still recent). */
    fun load(c: Context) {
        val p = prefs(c)
        val at = p.getLong("at", 0L)
        if (at == 0L || System.currentTimeMillis() - at > MAX_AGE_MS) return
        now = Now(
            p.getFloat("temp", 0f).toDouble(), p.getInt("code", 0), p.getBoolean("day", true),
            p.getFloat("hi", 0f).toDouble(), p.getFloat("lo", 0f).toDouble(), at,
        )
    }

    /** Fetch new weather if what is shown is older than half an hour (or [force]). */
    fun refresh(c: Context, force: Boolean = false) {
        if (!enabled || busy) return
        val shown = now
        if (!force && shown != null && System.currentTimeMillis() - shown.at < STALE_MS) return
        busy = true
        val app = c.applicationContext
        io.execute {
            val got = try { fetch(app) } catch (e: Exception) { null }
            main.post {
                busy = false
                if (got != null) {
                    now = got
                    save(app, got)
                } else if (shown != null && System.currentTimeMillis() - shown.at > MAX_AGE_MS) {
                    now = null
                }
                if (enabled) listener?.invoke(now)
            }
        }
    }

    /**
     * Use [query] (a city or a ZIP / postal code) as the place, or go back to finding it automatically when it is
     * blank. [done] gets the place's name, or null when nothing matched (the old place is then kept).
     */
    fun choose(c: Context, query: String, done: (String?) -> Unit) {
        val app = c.applicationContext
        val q = query.trim()
        if (q.isEmpty()) {
            prefs(app).edit().putBoolean("manual", false).remove("placeAt").apply()
            refresh(app, force = true)
            done("")
            return
        }
        io.execute {
            val found = try {
                var url = "https://geocoding-api.open-meteo.com/v1/search?count=1&language=en&format=json&name=" +
                    URLEncoder.encode(q, "UTF-8")
                // a bare number is a postal code: look in this TV's own country
                if (q.all { it.isDigit() }) url += "&countryCode=" + Locale.getDefault().country
                JSONObject(get(url)).optJSONArray("results")?.optJSONObject(0)
            } catch (e: Exception) {
                null
            }
            val name = found?.let { r ->
                listOf(r.optString("name"), r.optString("admin1")).filter { it.isNotBlank() }.distinct().joinToString(", ")
            }
            main.post {
                if (found != null && !name.isNullOrBlank()) {
                    prefs(app).edit()
                        .putBoolean("manual", true)
                        .putFloat("lat", round2(found.optDouble("latitude")).toFloat())
                        .putFloat("lon", round2(found.optDouble("longitude")).toFloat())
                        .putString("place", name)
                        .apply()
                    refresh(app, force = true)
                    done(name)
                } else {
                    done(null)
                }
            }
        }
    }

    /** "72°  Partly cloudy  ·  H 78°  L 61°" */
    fun line(c: Context, n: Now): String {
        fun t(v: Double) = (if (fahrenheit) v * 9.0 / 5.0 + 32.0 else v).roundToInt()
        return c.getString(R.string.weather_line, t(n.tempC), c.getString(condition(n.code, n.day)), t(n.hiC), t(n.loC))
    }

    /** WMO weather code to words. */
    private fun condition(code: Int, day: Boolean) = when (code) {
        0 -> if (day) R.string.wx_sunny else R.string.wx_clear
        1 -> if (day) R.string.wx_mostly_sunny else R.string.wx_mostly_clear
        2 -> R.string.wx_partly
        3 -> R.string.wx_cloudy
        45, 48 -> R.string.wx_fog
        51, 53, 55 -> R.string.wx_drizzle
        56, 57, 66, 67 -> R.string.wx_freezing
        61, 63 -> R.string.wx_rain
        65 -> R.string.wx_heavy_rain
        71, 73, 77 -> R.string.wx_snow
        75 -> R.string.wx_heavy_snow
        80, 81, 82 -> R.string.wx_showers
        85, 86 -> R.string.wx_snow_showers
        95, 96, 99 -> R.string.wx_storm
        else -> R.string.wx_cloudy
    }

    /** WMO weather code to an icon. */
    fun icon(n: Now) = when (n.code) {
        0, 1 -> if (n.day) R.drawable.ic_wx_clear_day else R.drawable.ic_wx_clear_night
        2 -> if (n.day) R.drawable.ic_wx_partly_day else R.drawable.ic_wx_partly_night
        45, 48 -> R.drawable.ic_wx_fog
        in 51..67, 80, 81, 82 -> R.drawable.ic_wx_rain
        in 71..77, 85, 86 -> R.drawable.ic_wx_snow
        95, 96, 99 -> R.drawable.ic_wx_storm
        else -> R.drawable.ic_wx_cloud
    }

    // --- network (on [io] only) -------------------------------------------------------------------

    private fun fetch(c: Context): Now? {
        val p = prefs(c)
        var lat = p.getFloat("lat", Float.NaN).toDouble()
        var lon = p.getFloat("lon", Float.NaN).toDouble()
        val manual = p.getBoolean("manual", false)
        val placeAt = p.getLong("placeAt", 0L)
        if (!manual && (lat.isNaN() || System.currentTimeMillis() - placeAt > PLACE_MS)) {
            // where the home's internet connection is, roughly (city level)
            val j = JSONObject(get("https://ipinfo.io/json"))
            val loc = j.optString("loc").split(",")
            if (loc.size == 2) {
                lat = round2(loc[0].trim().toDouble())
                lon = round2(loc[1].trim().toDouble())
                p.edit()
                    .putFloat("lat", lat.toFloat())
                    .putFloat("lon", lon.toFloat())
                    .putString("place", j.optString("city").ifBlank { null })
                    .putLong("placeAt", System.currentTimeMillis())
                    .apply()
            }
        }
        if (lat.isNaN() || lon.isNaN()) return null
        val j = JSONObject(
            get(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min" +
                    "&timezone=auto&forecast_days=1",
            ),
        )
        val cur = j.getJSONObject("current")
        val daily = j.getJSONObject("daily")
        return Now(
            cur.getDouble("temperature_2m"), cur.getInt("weather_code"), cur.optInt("is_day", 1) == 1,
            daily.getJSONArray("temperature_2m_max").getDouble(0), daily.getJSONArray("temperature_2m_min").getDouble(0),
            System.currentTimeMillis(),
        )
    }

    /** A small HTTPS GET: short timeouts, no cookies, a generic client name, at most 64 KB read. */
    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.useCaches = false
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "TV-OS-launcher")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            val buf = CharArray(64 * 1024)
            var n = 0
            c.inputStream.bufferedReader().use { r ->
                while (n < buf.size) {
                    val k = r.read(buf, n, buf.size - n)
                    if (k < 0) break
                    n += k
                }
            }
            return String(buf, 0, n)
        } finally {
            c.disconnect()
        }
    }

    private fun save(c: Context, n: Now) {
        prefs(c).edit()
            .putFloat("temp", n.tempC.toFloat())
            .putInt("code", n.code)
            .putBoolean("day", n.day)
            .putFloat("hi", n.hiC.toFloat())
            .putFloat("lo", n.loC.toFloat())
            .putLong("at", n.at)
            .apply()
    }

    private fun round2(v: Double) = (v * 100.0).roundToInt() / 100.0

    private const val STALE_MS = 30 * 60 * 1000L
    private const val MAX_AGE_MS = 3 * 60 * 60 * 1000L
    private const val PLACE_MS = 30 * 24 * 60 * 60 * 1000L
}
