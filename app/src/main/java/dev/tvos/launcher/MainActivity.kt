package dev.tvos.launcher

import android.app.Activity
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.Calendar

class MainActivity : Activity() {
    private lateinit var home: ViewGroup
    private lateinit var rvDock: RecyclerView
    private lateinit var dockLm: CarouselLayoutManager
    private lateinit var appName: TextView
    private lateinit var greeting: TextView
    private lateinit var date: View
    private lateinit var topRight: View
    private lateinit var blackout: View
    private lateinit var onboarding: Onboarding
    private lateinit var info: View
    private lateinit var hero: HeroView
    private lateinit var heroLayer: View
    private lateinit var ambRoot: View
    private lateinit var amb: AmbientPanel
    private val liveStill by lazy { findViewById<ImageView>(R.id.liveStill) }
    private val sky by lazy { findViewById<SkyView>(R.id.sky) }
    private val dateText by lazy { findViewById<View>(R.id.dateText) }
    private val hero2 by lazy { findViewById<HeroView>(R.id.hero2) }
    private val heroes by lazy { listOf(hero, hero2, findViewById<HeroView>(R.id.hero3)) }
    private var player: LivePlayer? = null
    /** The screen just came back on: the first start of the live video waits a little (see [startLive]). */
    private var liveAfterWake = false
    private val liveLater = Runnable { startLive() }
    private var liveSurface: Surface? = null
    private var started = false
    private var resumed = false
    /** Home's own screensaver is showing (see [enterAmbient]). */
    private var ambientOn = false
    private var lastInputAt = 0L
    /** The app picked up to move (hold OK > Move): Left and Right carry it along the dock, OK or Back puts it down. */
    private var moving: AppItem? = null
    /** The app focus is on its way to (see [focusDock]); focus landing on others meanwhile is ignored. */
    private var focusTarget: String? = null
    private var moveSince = 0L
    /** The picked-up app, floating in the middle of the dock while the row glides under it. */
    private var moveFloat: TileView? = null
    /** Where the picked-up app's own (hidden) tile is in the row, as an adapter position. */
    private var movePos = -1
    /** OK pressed while the row was still gliding: the app is put down once it comes to rest (see [endMove]). */
    private var moveLanding = false
    private val landMove = Runnable { putDown() }
    /** The background's still fades into the video a moment after the video's first frame (see [startLive]). */
    private val hideStill = Runnable { fadeStill() }
    /** When Home last came into view, for the live background's timing in the log. */
    private var startedAt = 0L
    /** A background photo is on the TV and shown instead of the moving loop and the sky (see [loadStill]). */
    private var photoBackground = false
    /** The background photo's size and time when last loaded, so a new one shows up when Home comes back. */
    private var backgroundStamp = ""
    /** How long remote presses take to reach Home, in the log now and then (see [KeyLag]). */
    private val keyLag = KeyLag("Home")
    /** A restart under way (its fade to black): the signed-in line to the box's shell it will restart through. */
    private var restartLink: BoxShell.Link? = null
    /** Home was stopped (an app was in front, or the box slept): coming back, its parts ease in (see [enterFromApp]). */
    private var wasStopped = false
    /** A box with memory to spare (2.5 GB or more): there Home can move as it comes back without stuttering. */
    private val roomy by lazy {
        ActivityManager.MemoryInfo().also { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }.totalMem >= 2_500_000_000L
    }
    /** The TV at the end of the HDMI cable, as its EDID names it, learned while Home is on screen (see [tvNow]). */
    private var tvKnown: String? = null
    /** When the TV last came (back) onto the HDMI link, in elapsed time; 0 while it isn't linked. */
    private var tvLinkedAt = 0L
    /** A wake greeting is waiting for the TV to answer on HDMI (see [wakeWait]). */
    private var waitingForTv = false
    private var wokeAt = 0L
    private val displays by lazy { getSystemService(DisplayManager::class.java) }
    private val displayWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) onTvLink() }
    }
    /** The profile photo last shown (its size and time), so it is only decoded again when it changes. */
    private var photoStamp = ""

    private var dockItems = emptyList<AppItem>()
    private var systemItems = emptyList<AppItem>()
    private var carousel: CarouselAdapter? = null
    private var selected: AppItem? = null
    private var lastNavAt = 0L
    /** The open glass menu, drawn in Home's own window (see [showMenu]). */
    private var menu: OpenMenu? = null
    private var moment = Moment.NONE
    private val dp by lazy { resources.displayMetrics.density }
    private val bottom by lazy { findViewById<View>(R.id.bottom) }
    private val handler = Handler(Looper.getMainLooper())
    private val rotate = object : Runnable {
        override fun run() {
            updateGreeting()
            Weather.refresh(this@MainActivity)
            updateSky(animate = true)
            handler.postDelayed(this, ROTATE_MS)
        }
    }

    private val helloMove = Runnable { settle(1f) }
    private val helloChime = Runnable { Sounds.hello() }
    /** Held Back on Home: the goodbye, then off. */
    private val holdBack = Runnable { backHeld = true; playGoodbye() }
    private var backHeld = false
    /** The greeting in progress follows a power-on (longer, its chime later: the TV is still waking up). */
    private var wakeHello = false
    private val weatherRow by lazy { findViewById<View>(R.id.weather) }
    private val weatherListener: (Weather.Now?) -> Unit = { showWeather(it) }
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            i.data?.schemeSpecificPart?.let { TileArt.forget(it) } // an update may bring new art
            reload()
        }
    }
    private val powerListener: (Boolean) -> Unit = { on -> if (!on) onScreenOff() }
    private val ambientCheck = object : Runnable {
        override fun run() {
            val idle = SystemClock.uptimeMillis() - lastInputAt
            val after = ambientAfterMs()
            if (idle >= after && canAmbient()) enterAmbient()
            else if (!ambientOn) handler.postDelayed(this, maxOf(5_000L, after - idle))
        }
    }

    /** The power-on greeting and the goodbye: while one plays, keys are handled by it. */
    private enum class Moment { NONE, HELLO, GOODBYE }

    /** Lay out as if the screen were 960dp wide on every TV resolution (720p, 1080p, 4K). */
    override fun attachBaseContext(base: Context) {
        val cfg = Configuration(base.resources.configuration)
        cfg.densityDpi = base.resources.displayMetrics.widthPixels * 160 / 960
        super.attachBaseContext(base.createConfigurationContext(cfg))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)

        // Effects reduce automatically when the system animations are off (opaque panels, no motion).
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val animationsOff = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        Fx.reduced = prefs.getBoolean("reduced", animationsOff)
        Weather.enabled = prefs.getBoolean("weather", true)
        Sounds.enabled = prefs.getBoolean("sounds", true)
        Sounds.init(this)

        home = findViewById(R.id.home)
        rvDock = findViewById(R.id.rvDock)
        appName = findViewById(R.id.appName)
        greeting = findViewById(R.id.greeting)
        date = findViewById(R.id.date)
        topRight = findViewById(R.id.topRight)
        blackout = findViewById(R.id.blackout)
        info = findViewById(R.id.info)
        hero = findViewById(R.id.hero)
        heroLayer = findViewById(R.id.heroLayer)
        ambRoot = findViewById(R.id.ambient)
        amb = AmbientPanel(ambRoot)
        for (v in listOf(amb.veil, amb.time) + amb.lines) v.alpha = 0f

        // Static glass lives in cached hardware layers: drawn once, then only composited, so turning the carousel
        // costs the GPU the moving tiles and little else.
        val shelfCorner = resources.getDimension(R.dimen.shelf_corner)
        findViewById<GlassFrame>(R.id.shelfGlass).apply {
            cornerRadius = shelfCorner
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        for ((id, side) in listOf(R.id.frostL to -1, R.id.frostR to 1)) {
            findViewById<GlassFrame>(id).apply {
                cornerRadius = shelfCorner
                frostOnly = true
                frostSide = side
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
        }
        for (id in intArrayOf(R.id.clockGlass, R.id.assistantGlass)) findViewById<View>(id).setLayerType(View.LAYER_TYPE_HARDWARE, null)
        // No working assistant on Fire TV (no Google Assistant; Alexa closes the moment an app opens it).
        if (!assistantWorks()) findViewById<View>(R.id.assistantGlass).visibility = View.GONE

        dockLm = CarouselLayoutManager(this)
        rvDock.layoutManager = dockLm
        rvDock.itemAnimator = null
        rvDock.setHasFixedSize(true)
        rvDock.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_IDLE && moveLanding) putDown()
            }
        })

        for (id in intArrayOf(R.id.btnProfile, R.id.btnAssistant)) {
            findViewById<View>(id).setOnFocusChangeListener { _, f -> if (f && navigating()) Sounds.tick() }
        }
        findViewById<View>(R.id.btnProfile).setOnClickListener { Sounds.select(); settingsPanel() }
        findViewById<View>(R.id.btnAssistant).setOnClickListener { Sounds.select(); open(Intent(Intent.ACTION_ASSIST)) }
        onboarding = Onboarding(this) { loadProfile(); updateGreeting(); lockHome(false); focusDock() }
        loadProfile()
        // the live background: its first frame as a stand-in, the loop itself on the video plane once it exists
        findViewById<SurfaceView>(R.id.live).holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { liveSurface = h.surface; startLive() }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { stopLive(); liveSurface = null }
        })
        Live.tidy(this)
        loadStill()
        Live.ensure(this, onStill = { loadStill() }, onVideo = { startLive() })
        updateGreeting()
        Weather.load(this)
        Weather.listener = weatherListener
        showWeather(Weather.now)
        reload()
        // apps installed or removed while Home is out of sight (from the Play Store, say) must show up too, so the
        // dock listens for as long as Home exists, not only while it is on screen
        val pf = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, pf)
        Power.listener = powerListener
        tvKnown = prefs.getString("tv", null)
        if (tvKnown != null && tvNow() == tvKnown) tvLinkedAt = SystemClock.elapsedRealtime() - 60_000L
        displays.registerDisplayListener(displayWatch, handler)
        if (!Profile.done(this)) beginOnboarding(tour = false)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        HomeState.homeInFront = true
        lastInputAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(ambientCheck)
        handler.postDelayed(ambientCheck, ambientAfterMs())
        if (onboarding.showing) {
            blackout.alpha = 0f
            return
        }
        val sinceWake = Power.consumeWake()
        if (sinceWake >= 0) {
            playHello(sinceWake)
            Weather.refresh(this)
        } else if (moment == Moment.HELLO) {
            // a greeting is under way: Android sometimes pauses and resumes Home again a moment after a wake, and
            // starting over then would skip the wait for the TV (it greeted a TV that was still dark)
            Log.i(TAG, "resumed again during the greeting: it carries on")
        } else if (blackout.alpha > 0.5f) {
            playHello()
        } else if (ambientOn) {
            // back from the system screensaver, which took over this same view: glide home
            exitAmbient()
        }
        if (moment == Moment.NONE && Power.awakeFor() > 10_000L) rememberTv()
    }

    override fun onPause() {
        resumed = false
        HomeState.homeInFront = false
        handler.removeCallbacks(ambientCheck)
        super.onPause()
    }

    override fun onDestroy() {
        stopLive()
        try { unregisterReceiver(packageReceiver) } catch (e: IllegalArgumentException) { }
        displays.unregisterDisplayListener(displayWatch)
        if (Power.listener === powerListener) Power.listener = null
        if (Weather.listener === weatherListener) Weather.listener = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun assistantWorks() =
        !FireOs.isFireTv(this) && Intent(Intent.ACTION_ASSIST).resolveActivity(packageManager) != null

    private fun beginOnboarding(tour: Boolean) {
        lockHome(true)
        onboarding.start(tour)
    }

    /** While the welcome flow is up, Home must not take focus or key presses. */
    private fun lockHome(on: Boolean) {
        home.descendantFocusability = if (on) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    /**
     * The profile circle: a photo when one has been put on the TV (profile.jpg in TV OS's files folder, pushed by the
     * setup script, never part of the app), otherwise the saved initial and colour.
     */
    private fun loadProfile() {
        Profile.importName(this)
        val name = Profile.name(this)
        findViewById<TextView>(R.id.avatarInitial).apply {
            text = name.take(1).uppercase().ifEmpty { getString(R.string.profile_initial) }
            if (Profile.done(this@MainActivity)) {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Profile.COLORS[Profile.colorIndex(this@MainActivity)])
                }
            }
        }
        val avatar = findViewById<ImageView>(R.id.avatar)
        val photo = File(getExternalFilesDir(null), "profile.jpg")
        val stamp = "${photo.length()}:${photo.lastModified()}"
        if (stamp == photoStamp) return
        photoStamp = stamp
        val bmp = if (photo.length() > 0) try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photo.path, bounds)
            BitmapFactory.decodeFile(photo.path, BitmapFactory.Options().apply { inSampleSize = maxOf(1, bounds.outWidth / 192) })
        } catch (e: Exception) { null } else null
        if (bmp == null) { avatar.visibility = View.GONE; return }
        avatar.apply {
            setImageBitmap(bmp)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height)
            }
            clipToOutline = true
            visibility = View.VISIBLE
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        lastInputAt = SystemClock.uptimeMillis()
        keyLag.note(e)
        // moving an app: Left and Right carry it along, OK or Back puts it down (not the press that picked it up;
        // nothing while it is being put down)
        moving?.let { app ->
            if (e.downTime < moveSince || moveLanding) return true
            if (e.action == KeyEvent.ACTION_DOWN) {
                when (e.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> moveApp(app, -1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> moveApp(app, 1)
                }
            } else if (e.action == KeyEvent.ACTION_UP) {
                when (e.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK -> endMove()
                }
            }
            return true
        }
        // a menu open: Back closes it (with its own motion); everything else goes to its rows
        menu?.let { m ->
            if (e.keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.action == KeyEvent.ACTION_UP && !m.closing) m.back()
                return true
            }
            return super.dispatchKeyEvent(e)
        }
        // any key wakes the screensaver (and does nothing else)
        if (ambientOn) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) exitAmbient()
            return true
        }
        when (moment) {
            // Back during the goodbye keeps the TV on (not the release of the Back that was held to start it)
            Moment.GOODBYE -> {
                // Back during a restart's fade keeps the box on
                if (restartLink != null) {
                    if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) cancelRestart()
                    return true
                }
                if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) {
                    if (backHeld) backHeld = false else cancelGoodbye()
                }
                return true
            }
            // any key during the greeting skips straight to Home
            Moment.HELLO -> if (e.action == KeyEvent.ACTION_DOWN) {
                finishHello()
                return true
            }
            Moment.NONE -> Unit
        }
        // hold Back on Home to turn off with the goodbye (the remote's power button can't wait for it)
        if (e.keyCode == KeyEvent.KEYCODE_BACK && !onboarding.showing) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                backHeld = false
                handler.postDelayed(holdBack, HOLD_OFF_MS)
            } else if (e.action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(holdBack)
            }
        }
        if (e.action == KeyEvent.ACTION_DOWN) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> {
                    lastNavAt = SystemClock.uptimeMillis()
                    focusTarget = null // you moved on: wherever focus goes now is the selection
                }
                // down from the clock comes back to the selected app, not whichever tile happens to be underneath
                KeyEvent.KEYCODE_DPAD_DOWN -> if (topRight.hasFocus()) {
                    lastNavAt = SystemClock.uptimeMillis()
                    focusDock()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun navigating() = SystemClock.uptimeMillis() - lastNavAt < 500

    // --- the greeting ----------------------------------------------------------------------------------

    private fun greetingText(): String {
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

    private fun goodbyeText() = "${getString(R.string.goodbye)}, ${Profile.name(this).uppercase()}"

    private fun updateGreeting() {
        if (moment == Moment.NONE) greeting.text = greetingText()
    }

    /** [v]'s top-left on screen, and its centre. */
    private fun screenPos(v: View): FloatArray {
        val p = IntArray(2)
        v.getLocationOnScreen(p)
        return floatArrayOf(p[0].toFloat(), p[1].toFloat())
    }

    /** Where [v]'s centre is on screen, at its resting place (ignoring its own transforms). */
    private fun restingCenter(v: View): FloatArray {
        val p = IntArray(2)
        (v.parent as View).getLocationOnScreen(p)
        return floatArrayOf(p[0] + v.left + v.width / 2f, p[1] + v.top + v.height / 2f)
    }

    /**
     * Put the hero (a picture of [text] at the hero size) with its centre at ([cx], [cy]) on screen, scaled [s].
     * The hero keeps its pivot in its middle, so moving it is only ever translation and scale.
     */
    private fun placeHero(cx: Float, cy: Float, s: Float) = place(hero, cx, cy, s)

    private fun heroTo(cx: Float, cy: Float, s: Float) = moveTo(hero, cx, cy, s)

    /** Put picture [h] with its centre at ([cx], [cy]) on screen, scaled [s] (its pivot stays in its middle). */
    private fun place(h: HeroView, cx: Float, cy: Float, s: Float) {
        val lp = screenPos(heroLayer)
        h.pivotX = h.width / 2f
        h.pivotY = h.height / 2f
        h.translationX = cx - lp[0] - h.width / 2f
        h.translationY = cy - lp[1] - h.height / 2f
        h.scaleX = s
        h.scaleY = s
    }

    private fun moveTo(h: HeroView, cx: Float, cy: Float, s: Float): android.view.ViewPropertyAnimator {
        val lp = screenPos(heroLayer)
        return h.animate().translationX(cx - lp[0] - h.width / 2f).translationY(cy - lp[1] - h.height / 2f).scaleX(s).scaleY(s)
    }

    private fun hideHero() {
        for (h in heroes) {
            h.animate().cancel()
            h.visibility = View.GONE
            h.set(null)
        }
    }

    /**
     * Power on: out of black, the greeting fades up large in the middle of the screen, holds, then glides into its
     * place top left while the date, clock and dock settle in around it. The greeting moves as a picture (a
     * [HeroView]), so the glide is only transforms. After a wake ([sinceWakeMs] since the screen came on) the TV
     * itself is still switching on: this Samsung shows a picture some four seconds after the box wakes it over
     * HDMI-CEC. So the black holds until then, the greeting rises slowly, stays longer, and its chime comes once
     * the sound system is up. Any key skips straight to Home.
     */
    private fun playHello(sinceWakeMs: Long = -1L) {
        handler.removeCallbacks(helloMove)
        handler.removeCallbacks(helloStart)
        handler.removeCallbacks(helloChime)
        wakeHello = sinceWakeMs >= 0
        if (wakeHello && !Fx.reduced) {
            moment = Moment.HELLO
            blackout.animate().cancel()
            blackout.visibility = View.VISIBLE
            blackout.alpha = 1f
            wokeAt = SystemClock.elapsedRealtime() - sinceWakeMs
            handler.postDelayed(helloStart, wakeWait(sinceWakeMs))
            return
        }
        startHello()
    }

    /**
     * How long the black holds after a wake before the greeting rises. This Samsung drops its HDMI link in standby
     * (the box then shows a stand-in display) and brings it back as it boots, reconnecting two or three times over a
     * few seconds; its picture appears a moment after the link settles. So the greeting waits for the TV it knows to
     * be back and steady for [TV_SETTLE_MS] (re-timed by [onTvLink] at each change), [TV_MAX_MS] at most. With no TV
     * learned yet, or a link that never dropped, it waits the fixed [TV_WARMUP_MS] as before.
     */
    private fun wakeWait(sinceWakeMs: Long): Long {
        val tv = tvKnown
        val now = SystemClock.elapsedRealtime()
        waitingForTv = tv != null && Build.VERSION.SDK_INT >= 31
        val wait = when {
            !waitingForTv -> TV_WARMUP_MS - sinceWakeMs
            tvNow() != tv || tvLinkedAt == 0L -> TV_MAX_MS - sinceWakeMs
            tvLinkedAt < wokeAt -> TV_WARMUP_MS - sinceWakeMs
            else -> TV_SETTLE_MS - (now - tvLinkedAt)
        }.coerceIn(250L, TV_MAX_MS)
        Log.i(TAG, "wake: greeting in ${wait}ms (${sinceWakeMs}ms after the wake; display ${tvNow()}, TV $tv)")
        return wait
    }

    /** The display changed: if the known TV just came back on the HDMI link, a waiting greeting starts soon. */
    private fun onTvLink() {
        val now = tvNow()
        val linked = now != null && now == tvKnown
        tvLinkedAt = if (linked) SystemClock.elapsedRealtime() else 0L
        if (!waitingForTv || moment != Moment.HELLO) return
        handler.removeCallbacks(helloStart)
        val wait = if (linked) TV_SETTLE_MS else (wokeAt + TV_MAX_MS - SystemClock.elapsedRealtime()).coerceAtLeast(250L)
        Log.i(TAG, "TV link: $now (${if (linked) "back" else "gone"}), greeting in ${wait}ms")
        handler.postDelayed(helloStart, wait)
    }

    /** The TV's identity from its EDID right now ("SAM 4079"), or null when the box can't tell. */
    private fun tvNow(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val p = displays.getDisplay(Display.DEFAULT_DISPLAY)?.deviceProductInfo ?: return null
        return "${p.manufacturerPnpId} ${p.productId}"
    }

    /** Learn the TV while Home is on screen and the box has been awake a while (the link is steady by then). */
    private fun rememberTv() {
        val now = tvNow() ?: return
        if (now == tvKnown) return
        tvKnown = now
        tvLinkedAt = SystemClock.elapsedRealtime() - 60_000L
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putString("tv", now).apply()
        Log.i(TAG, "learned the TV: $now")
    }

    private val helloStart = Runnable { startHello() }

    private fun startHello() {
        waitingForTv = false
        Log.i(TAG, "greeting")
        handler.removeCallbacks(helloMove)
        if (Fx.reduced) {
            restAll()
            return
        }
        moment = Moment.HELLO
        for (v in listOf(date, topRight, appName, bottom, greeting, blackout)) v.animate().cancel()
        val text = greetingText()
        greeting.text = text
        listOf(date, topRight, appName, greeting).forEach { it.alpha = 0f }
        bottom.alpha = 0f
        bottom.translationY = 48 * dp
        blackout.visibility = View.VISIBLE
        hero.set(HeroView.text(greeting, text, HERO_SCALE), margin = HeroView.textPad(greeting, HERO_SCALE))
        hero.alpha = 0f
        hero.visibility = View.VISIBLE
        hero.post {
            val root = window.decorView
            placeHero(root.width / 2f, root.height * 0.46f, 0.94f)
            val slow = wakeHello
            blackout.animate().alpha(0f).setStartDelay(0).setDuration(if (slow) 1500 else 900).setInterpolator(Motion.decelerate).start()
            hero.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(if (slow) 300 else 200)
                .setDuration(if (slow) 1700 else 1100).setInterpolator(Motion.decelerate).start()
            handler.postDelayed(helloChime, if (slow) WAKE_CHIME_MS else 300L)
            handler.postDelayed(helloMove, if (slow) WAKE_HOLD_MS else 2700L)
        }
    }

    /** The greeting glides home and everything else settles in; [speed] 1 for the full move, less to hurry it. */
    private fun settle(speed: Float) {
        handler.removeCallbacks(helloMove)
        handler.removeCallbacks(helloStart)
        waitingForTv = false
        wakeHello = false
        val k = speed.coerceIn(0.2f, 1f)
        blackout.animate().alpha(0f).setStartDelay(0).setDuration((300 * k).toLong()).start()
        if (hero.visibility == View.VISIBLE && hero.width > 0 && greeting.width > 0) {
            val g = restingCenter(greeting)
            heroTo(g[0], g[1], greeting.width.toFloat() / hero.contentWidth).alpha(1f)
                .setStartDelay(0).setDuration((1150 * k).toLong()).setInterpolator(Motion.emphasized)
                .withEndAction {
                    // the real text takes over where the picture landed
                    greeting.alpha = 1f
                    hero.animate().alpha(0f).setDuration(140).withEndAction { hideHero() }.start()
                    if (moment == Moment.HELLO) moment = Moment.NONE
                }.start()
        } else {
            hideHero()
            greeting.animate().alpha(1f).setStartDelay(0).setDuration((300 * k).toLong()).start()
            if (moment == Moment.HELLO) moment = Moment.NONE
        }
        // fades of whole groups run on cached hardware layers (withLayer): drawn once, then just composited
        for (v in listOf(date, topRight)) {
            v.animate().alpha(1f).setStartDelay((500 * k).toLong()).setDuration((550 * k).toLong()).setInterpolator(Motion.decelerate).withLayer().start()
        }
        bottom.animate().alpha(1f).translationY(0f).setStartDelay((300 * k).toLong()).setDuration((900 * k).toLong())
            .setInterpolator(Motion.emphasized).withLayer().start()
        appName.animate().alpha(1f).setStartDelay((700 * k).toLong()).setDuration((450 * k).toLong()).setInterpolator(Motion.decelerate).start()
    }

    private fun finishHello() = settle(0.35f)

    /**
     * Turn off: the dock and clock slip away, and the greeting (as a picture) glides from the corner to the centre
     * and grows, its words turning into the goodbye as it travels (a second picture, crossfading along the same
     * path). It holds, and the screen fades to black before the box sleeps (and the TV with it, over HDMI-CEC).
     */
    private fun playGoodbye() {
        if (moment == Moment.GOODBYE) return
        Log.i(TAG, "goodbye")
        handler.removeCallbacks(helloMove)
        if (ambientOn) dropAmbient()
        moment = Moment.GOODBYE
        Sounds.goodbye()
        for (v in listOf(date, topRight, appName, bottom, greeting, blackout)) v.animate().cancel()
        blackout.visibility = View.VISIBLE
        if (Fx.reduced) {
            blackout.animate().alpha(1f).setStartDelay(0).setDuration(300).withEndAction { sleepNow() }.start()
            return
        }
        bottom.animate().alpha(0f).translationY(48 * dp).setStartDelay(0).setDuration(450).setInterpolator(Motion.accelerate).withLayer().start()
        for (v in listOf(date, topRight, appName)) {
            v.animate().alpha(0f).setStartDelay(0).setDuration(320).setInterpolator(Motion.accelerate).withLayer().start()
        }
        val pad = HeroView.textPad(greeting, HERO_SCALE)
        hero.set(HeroView.text(greeting, greetingText(), HERO_SCALE), margin = pad)
        hero2.set(HeroView.text(greeting, goodbyeText(), HERO_SCALE), margin = pad)
        hero.alpha = 1f
        hero2.alpha = 0f
        hero.visibility = View.VISIBLE
        hero2.visibility = View.VISIBLE
        hero.post {
            // both pictures are set at the hero size: the same scale puts either at the corner's text size
            val g = restingCenter(greeting)
            val s = greeting.width.toFloat() / hero.contentWidth
            place(hero, g[0], g[1], s)
            place(hero2, g[0], g[1], s)
            greeting.alpha = 0f
            val root = window.decorView
            for (h in listOf(hero, hero2)) {
                moveTo(h, root.width / 2f, root.height * 0.46f, 1f).setStartDelay(150).setDuration(1150).setInterpolator(Motion.emphasized).start()
            }
            // the words change mid-flight
            ObjectAnimator.ofFloat(hero, View.ALPHA, 1f, 0f).apply { startDelay = 420; duration = 480; interpolator = Motion.decelerate }.start()
            ObjectAnimator.ofFloat(hero2, View.ALPHA, 0f, 1f).apply {
                startDelay = 380; duration = 480; interpolator = Motion.decelerate
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) { hero.visibility = View.GONE }
                })
            }.start()
            blackout.alpha = 0f
            blackout.animate().alpha(1f).setStartDelay(2900).setDuration(1000).setInterpolator(Motion.accelerate)
                .withEndAction { sleepNow() }.start()
        }
    }

    private fun sleepNow() {
        if (KeysBridge.sleep(this)) return // the screen goes off; onScreenOff readies the next hello
        // not allowed to sleep the box: say how, and come back
        Toast.makeText(this, R.string.power_needs_service, Toast.LENGTH_LONG).show()
        handler.postDelayed({
            moment = Moment.NONE
            playHello()
        }, 1500)
    }

    private fun cancelGoodbye() {
        Sounds.back()
        for (v in listOf(date, topRight, appName, bottom, greeting, blackout)) v.animate().cancel()
        moment = Moment.HELLO
        greeting.text = greetingText()
        // the goodbye turns back into the greeting where it stands, then glides home
        hero.animate().cancel()
        hero2.animate().cancel()
        hero.set(HeroView.text(greeting, greeting.text.toString(), HERO_SCALE), margin = HeroView.textPad(greeting, HERO_SCALE))
        hero.visibility = View.VISIBLE
        hero.alpha = 0f
        hero.post {
            val root = window.decorView
            place(hero, root.width / 2f, root.height * 0.46f, 1f)
            hero.animate().alpha(1f).setDuration(220).start()
            hero2.animate().alpha(0f).setDuration(220).withEndAction { hero2.visibility = View.GONE; hero2.set(null) }.start()
            settle(0.6f)
        }
    }

    /** The box went to sleep (remote power button or Turn off): reset, so waking up greets from black. */
    private fun onScreenOff() {
        liveAfterWake = true
        waitingForTv = false
        endMove(now = true)
        Log.i(TAG, "screen off")
        closeMenuNow()
        handler.removeCallbacks(helloMove)
        handler.removeCallbacks(helloStart)
        handler.removeCallbacks(helloChime)
        handler.removeCallbacks(holdBack)
        for (v in listOf(date, topRight, appName, bottom, greeting, blackout)) v.animate().cancel()
        if (ambientOn) dropAmbient()
        hideHero()
        moment = Moment.NONE
        blackout.visibility = View.VISIBLE
        blackout.alpha = 1f
        greeting.alpha = 1f
        greeting.text = greetingText()
    }

    /** Everything in its resting place, no animation (effects reduced). */
    private fun restAll() {
        moment = Moment.NONE
        for (v in listOf(date, topRight, appName, bottom, greeting, blackout)) v.animate().cancel()
        hideHero()
        listOf(date, topRight, appName, bottom, greeting, info).forEach { it.alpha = 1f }
        bottom.translationY = 0f
        greeting.text = greetingText()
        blackout.alpha = 0f
    }

    // --- the screensaver -----------------------------------------------------------------------------------

    /** Home goes ambient just before the system screensaver would start (and then keeps it from starting). */
    private fun ambientAfterMs(): Long {
        val t = try { Settings.System.getLong(contentResolver, Settings.System.SCREEN_OFF_TIMEOUT) } catch (e: Exception) { 600_000L }
        return (t - 25_000L).coerceIn(45_000L, 24 * 3600_000L)
    }

    /** When the box would have gone to sleep from the screensaver (the TV's own setting); -1 for never. */
    private fun sleepAfterMs(): Long {
        val t = try { Settings.Secure.getLong(contentResolver, "sleep_timeout") } catch (e: Exception) { 1_200_000L }
        return if (t <= 0) -1L else t
    }

    private fun canAmbient() = resumed && !ambientOn && moment == Moment.NONE && menu == null && !onboarding.showing

    /** Home's corner lines (greeting, date, weather) and the screensaver lines each one turns into. */
    private fun ambientPairs(): List<Pair<View, View>> =
        listOf<View>(greeting, dateText, weatherRow).zip(amb.lines)
            .filter { (a, b) -> a.visibility == View.VISIBLE && b.visibility == View.VISIBLE }

    /** The centre of [v] on screen as it is drawn now (its transforms and its parents' included). */
    private fun drawnCenter(v: View): FloatArray {
        val p = screenPos(v)
        return floatArrayOf(p[0] + v.width / 2f, p[1] + v.height / 2f)
    }

    /**
     * The screensaver, Home's own. The dock and clock slip away, a frosted veil settles over the live background
     * (which keeps moving underneath), the time fades in, and each line of the info top left glides into its own
     * centred line in the middle of the screen, a moment after the one above it. Each line moves as a picture, so
     * it is only transforms. While it shows, the system screensaver is kept from starting (this is the same thing);
     * when the TV's sleep time comes, it fades to black and sleeps the box, as the system one would have.
     */
    private fun enterAmbient() {
        ambientOn = true
        HomeState.ambientShowing = true
        handler.removeCallbacks(holdBack)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val sleepAfter = sleepAfterMs()
        if (sleepAfter > 0) handler.postDelayed(ambientSleep, maxOf(60_000L, sleepAfter - (SystemClock.uptimeMillis() - lastInputAt)))
        amb.bind(greetingText())
        amb.place()
        if (Fx.reduced) {
            listOf(bottom, topRight, greeting, dateText, weatherRow).forEach { it.alpha = 0f }
            (listOf(amb.veil, amb.time) + amb.lines).forEach { it.alpha = 1f }
            return
        }
        val pairs = ambientPairs()
        pairs.forEachIndexed { i, (corner, _) ->
            val h = heroes[i]
            h.set(HeroView.snapshot(corner, AMB_SCALE, LINE_PAD), margin = LINE_PAD * AMB_SCALE)
            h.alpha = 1f
            h.visibility = View.VISIBLE
        }
        hero.post {
            ambRoot.post {
                pairs.forEachIndexed { i, (corner, line) ->
                    val h = heroes[i]
                    val a = restingCenter(corner)
                    place(h, a[0], a[1], corner.width.toFloat() / h.contentWidth)
                    corner.alpha = 0f // the picture stands in for it, pixel for pixel
                    val b = drawnCenter(line)
                    moveTo(h, b[0], b[1], line.width.toFloat() / h.contentWidth)
                        .setStartDelay(100L + 90L * i).setDuration(1300).setInterpolator(Motion.emphasized)
                        .withEndAction {
                            if (!ambientOn) return@withEndAction
                            line.alpha = 1f
                            h.animate().alpha(0f).setDuration(160).withEndAction { h.visibility = View.GONE; h.set(null) }.start()
                        }.start()
                }
                for (v in listOf(bottom, topRight)) v.animate().alpha(0f).setStartDelay(0).setDuration(300).setInterpolator(Motion.accelerate).withLayer().start()
                amb.veil.animate().alpha(1f).setStartDelay(250).setDuration(1100).setInterpolator(Motion.decelerate)
                    .withEndAction { if (ambientOn) amb.drift(true) }.start()
                amb.time.animate().alpha(1f).setStartDelay(800).setDuration(800).setInterpolator(Motion.decelerate).withLayer().start()
            }
        }
    }

    /** Woken: each line glides back into its corner, the veil lifts and the dock returns. */
    private fun exitAmbient() {
        if (!ambientOn) return
        ambientOn = false
        HomeState.ambientShowing = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(ambientSleep)
        amb.drift(false)
        lastInputAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(ambientCheck)
        handler.postDelayed(ambientCheck, ambientAfterMs())
        updateGreeting()
        showWeather(Weather.now)
        if (Fx.reduced) { dropAmbient(); return }
        for (v in listOf(amb.veil, amb.time) + amb.lines + heroes) v.animate().cancel()
        val pairs = ambientPairs()
        pairs.forEachIndexed { i, (corner, _) ->
            val h = heroes[i]
            h.set(HeroView.snapshot(corner, AMB_SCALE, LINE_PAD), margin = LINE_PAD * AMB_SCALE)
            h.alpha = 1f
            h.visibility = View.VISIBLE
        }
        hero.post {
            pairs.forEachIndexed { i, (corner, line) ->
                val h = heroes[i]
                val a = drawnCenter(line)
                place(h, a[0], a[1], line.width.toFloat() / h.contentWidth)
                line.alpha = 0f
                val b = restingCenter(corner)
                moveTo(h, b[0], b[1], corner.width.toFloat() / h.contentWidth)
                    .setStartDelay(60L * i).setDuration(1150).setInterpolator(Motion.emphasized)
                    .withEndAction {
                        if (ambientOn) return@withEndAction
                        corner.alpha = 1f
                        h.animate().alpha(0f).setDuration(140).withEndAction { h.visibility = View.GONE; h.set(null) }.start()
                    }.start()
            }
            amb.time.animate().alpha(0f).setStartDelay(0).setDuration(300).setInterpolator(Motion.accelerate).withLayer().start()
            amb.veil.animate().alpha(0f).setStartDelay(150).setDuration(850).setInterpolator(Motion.decelerate).start()
            for (v in listOf(bottom, topRight)) v.animate().alpha(1f).setStartDelay(650).setDuration(550).setInterpolator(Motion.decelerate).withLayer().start()
        }
    }

    /** Leave the screensaver at once (the screen went off, or the goodbye starts). */
    private fun dropAmbient() {
        ambientOn = false
        HomeState.ambientShowing = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(ambientSleep)
        amb.drift(false)
        for (v in listOf(amb.veil, amb.time) + amb.lines) { v.animate().cancel(); v.alpha = 0f }
        hideHero()
        listOf(info, greeting, dateText, weatherRow, bottom, topRight).forEach { it.animate().cancel(); it.alpha = 1f }
    }

    /** The TV's sleep time came while the screensaver showed: fade to black and sleep, as the system would have. */
    private val ambientSleep = Runnable {
        if (!ambientOn) return@Runnable
        blackout.animate().cancel()
        blackout.visibility = View.VISIBLE
        blackout.alpha = 0f
        blackout.animate().alpha(1f).setStartDelay(0).setDuration(1500).setInterpolator(Motion.accelerate).withEndAction {
            if (!KeysBridge.sleep(this)) {
                // can't sleep the box ourselves: hand back to the system, which will
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                blackout.alpha = 0f
            }
        }.start()
    }

    // --- the live background -------------------------------------------------------------------------------

    /**
     * The background's still, standing in until its video plays on the display's video plane: the background photo
     * when one is on the TV ([Live.photo]; it plays as a one-frame video, and the sky is put away), otherwise the
     * loop's first frame.
     */
    private fun loadStill() {
        val photo = Live.photo(this)
        backgroundStamp = stampOf(photo)
        val pic = Live.decodePhoto(this)
        photoBackground = pic != null
        sky.visibility = if (photoBackground) View.GONE else View.VISIBLE
        if (pic != null) {
            liveStill.setImageBitmap(pic)
            return
        }
        val f = Live.still(this)
        if (f.length() > 0) {
            BitmapFactory.decodeFile(f.path, gpuOnly())?.let { liveStill.setImageBitmap(it); return }
        }
        liveStill.setImageDrawable(ColorDrawable(0xFF061638.toInt()))
    }

    private fun stampOf(f: File) = "${f.length()}:${f.lastModified()}"

    /** The sky only goes over the moving loop (not over a background photo). */
    private fun updateSky(animate: Boolean) {
        if (!photoBackground) sky.update(animate)
    }

    private fun startLive() {
        val s = liveSurface ?: return
        if (!started || player != null || Fx.reduced || !Live.ready(this)) return
        if (liveAfterWake) {
            // just woken: the TV is still syncing to the box's HDMI output, so don't start video decoding (and the
            // display's video plane) in the middle of it; the greeting's black hold covers the wait, and the still
            // shows the same first frame meanwhile
            liveAfterWake = false
            handler.removeCallbacks(liveLater)
            handler.postDelayed(liveLater, LIVE_AFTER_WAKE_MS)
            return
        }
        val surfaceAt = SystemClock.uptimeMillis() - startedAt
        player = LivePlayer(Live.video(this), s) { p ->
            // the loop's first frame is the still, so the moving video takes over from it seamlessly. The decoder
            // reports a frame a moment before the display's video plane shows it (cutting the still at once left a
            // black flash), so the still waits a beat and then fades out, slowly at first: the motion comes through
            // straight away instead of the picture holding still and then jumping ahead
            Log.i(TAG, "live: surface +$surfaceAt ms, first frame +${SystemClock.uptimeMillis() - startedAt} ms after Home came into view (${p.startup})")
            handler.removeCallbacks(hideStill)
            handler.postDelayed(hideStill, STILL_HOLD_MS)
        }.also { it.start() }
    }

    /** The still gives way to the video: a short crossfade in real time, whatever the TV's animation speed. */
    private fun fadeStill() {
        if (player == null) return
        if (Fx.reduced) { liveStill.visibility = View.INVISIBLE; return }
        val k = ValueAnimator.getDurationScale().takeIf { it > 0f } ?: 1f
        liveStill.animate().cancel()
        liveStill.animate().alpha(0f).setStartDelay(0).setDuration((STILL_FADE_MS / k).toLong()).setInterpolator(Motion.accelerate)
            .withEndAction {
                if (player != null) liveStill.visibility = View.INVISIBLE
                liveStill.alpha = 1f
            }.start()
    }

    private fun stopLive() {
        handler.removeCallbacks(liveLater)
        handler.removeCallbacks(hideStill)
        player?.stop()
        player = null
        liveStill.animate().cancel()
        liveStill.alpha = 1f
        liveStill.visibility = View.VISIBLE
    }

    // --- the carousel ----------------------------------------------------------------------------------

    private fun reload() {
        val keep = moving?.pkg ?: selected?.pkg
        val lists = AppRepository.load(this)
        systemItems = lists.system
        dockItems = lists.dock
        val c = CarouselAdapter(dockItems, onFocus = ::onSelect, onClick = ::launch, onLongClick = ::appMenu)
        carousel = c
        val keepAt = dockItems.indexOfFirst { it.pkg == keep }.coerceAtLeast(0)
        // the old tiles go now and focus lands anywhere for a moment: that mustn't change which app is selected
        focusTarget = dockItems.getOrNull(keepAt)?.pkg
        rvDock.adapter = c
        // a plain row (few apps) needs room at both ends to bring its first and last app to the middle
        rvDock.post {
            val pitch = resources.getDimensionPixelSize(R.dimen.tile_w) + 2 * resources.getDimensionPixelSize(R.dimen.tile_gap)
            val pad = if (c.endless) 0 else ((rvDock.width - pitch) / 2).coerceAtLeast(0)
            if (rvDock.paddingLeft != pad) rvDock.setPadding(pad, rvDock.paddingTop, pad, rvDock.paddingBottom)
        }
        val idx = keepAt
        selected = dockItems.getOrNull(idx)
        appName.text = if (moving != null) getString(R.string.moving_hint, moving!!.label) else dockItems.getOrNull(idx)?.label ?: ""
        if (moving != null) {
            movePos = c.startFor(idx)
            dockLm.hiddenPos = movePos
        }
        if (moment != Moment.GOODBYE) focusDock(idx)
    }

    /** Centre item [index] under the selection frame and give it focus. */
    private fun focusDock(index: Int = dockItems.indexOfFirst { it.pkg == selected?.pkg }.coerceAtLeast(0)) {
        val c = carousel ?: return
        if (c.size == 0) return
        val pos = c.startFor(index)
        focusTarget = dockItems.getOrNull(index)?.pkg
        rvDock.post {
            val pitch = resources.getDimensionPixelSize(R.dimen.tile_w) + 2 * resources.getDimensionPixelSize(R.dimen.tile_gap)
            dockLm.scrollToPositionWithOffset(pos, if (c.endless) (rvDock.width - pitch) / 2 else 0)
            focusWhenLaidOut(pos)
        }
    }

    /**
     * Focus the tile at [pos] once a layout has put it on screen. Right after a new list (an app moved, installed or
     * removed) it isn't there yet, and asking too early left focus on whatever tile Android picked instead.
     */
    private fun focusWhenLaidOut(pos: Int) {
        if (!rvDock.isLayoutRequested) dockLm.findViewByPosition(pos)?.let { if (!it.requestFocus()) focusTarget = null; return }
        rvDock.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                rvDock.viewTreeObserver.removeOnGlobalLayoutListener(this)
                val v = dockLm.findViewByPosition(pos)
                if (v == null || !v.requestFocus()) focusTarget = null
            }
        })
    }

    private fun onSelect(app: AppItem) {
        // focus passing through other tiles on its way to the one asked for (a new list, a scroll) changes nothing
        focusTarget?.let { t -> if (app.pkg != t) return else focusTarget = null }
        selected = app
        moving?.let { appName.text = getString(R.string.moving_hint, it.label); return }
        if (navigating()) Sounds.tick()
        showName(app)
    }

    /**
     * The app's window zooms out of its tile (the system's animation, on the compositor); coming back, the system
     * takes the app away over a Home that is already in place. Nothing of Home's moves either way: on this box a
     * heavy app starting or leaving takes everything for a second, and anything Home animated then would stutter.
     */
    private fun launch(app: AppItem) {
        Sounds.select()
        open(app.launch, tileRect(app.pkg))
    }

    /** Where [pkg]'s tile in the middle of the dock is on screen, as drawn (spotlight scale included). */
    private fun tileRect(pkg: String): android.graphics.RectF? {
        val loc = IntArray(2)
        rvDock.getLocationOnScreen(loc)
        val mid = loc[0] + rvDock.width / 2f
        var best: View? = null
        var bestD = Float.MAX_VALUE
        for (i in 0 until rvDock.childCount) {
            val v = rvDock.getChildAt(i) as? TileView ?: continue
            if (v.item?.pkg != pkg) continue
            val d = Math.abs(loc[0] + v.left + v.translationX + v.width / 2f - mid)
            if (d < bestD) { bestD = d; best = v }
        }
        val v = best ?: return null
        if (bestD > v.width / 2f) return null // it isn't the one in the spotlight
        val w = v.width * v.scaleX
        val h = v.height * v.scaleY
        val cx = loc[0] + v.left + v.translationX + v.width / 2f
        val cy = loc[1] + v.top + v.translationY + v.height / 2f
        return android.graphics.RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    private fun showName(app: AppItem) {
        if (appName.text == app.label) return
        appName.text = app.label
        if (!Fx.reduced && moment == Moment.NONE) {
            appName.alpha = 0.15f
            appName.translationY = 6f * dp
            appName.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(240).setInterpolator(Motion.decelerate).start()
        }
    }

    /**
     * Hold OK on an app: move it (Left and Right carry it, OK puts it down), uninstall it if you added it, take a
     * built-in one off the dock (it stays in TV OS settings > System apps), or see its info.
     */
    private fun appMenu(app: AppItem) = showMenu(app.label, {
        buildList {
            if (dockItems.size > 1) add(Row(getString(R.string.move)) { startMove(app) })
            add(Row(getString(R.string.restart)) { restartApp(app) })
            if (!app.system) {
                add(Row(getString(R.string.uninstall)) { open(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg))) })
            } else {
                add(Row(getString(R.string.remove_from_dock)) { AppRepository.hide(this@MainActivity, app.pkg); reload() })
            }
            add(Row(getString(R.string.app_info)) { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg))) })
        }
    }, above = appName)

    /**
     * Hold OK > Restart: [app] is stopped completely through the box's own shell ([BoxShell]) and opened again,
     * fresh. Without the shell (network debugging off, or not allowed) its open screens are closed and it opens
     * again from the start; on Android 13 and older its background processes end too (Android 14 lets no app stop
     * another).
     */
    private fun restartApp(app: AppItem) {
        if (!app.pkg.matches(PKG_NAME)) return
        Sounds.select()
        BoxShell.connect(this, onAsk = ::askToAllowShell) { link ->
            if (link == null) reopen(app, stopped = false)
            else link.run("shell:am force-stop ${app.pkg}") { ok -> reopen(app, ok) }
        }
    }

    private fun reopen(app: AppItem, stopped: Boolean) {
        if (isDestroyed) return
        if (!stopped) {
            try { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).killBackgroundProcesses(app.pkg) } catch (e: Exception) { }
        }
        Log.i(TAG, "restart ${app.label}: ${if (stopped) "stopped" else "its screens closed"}, opening it again")
        val from = if (resumed && selected?.pkg == app.pkg) tileRect(app.pkg) else null
        open(Intent(app.launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK), from)
    }

    /** The TV is about to ask whether TV OS may use the box's shell: say what for. */
    private fun askToAllowShell() {
        Toast.makeText(this, R.string.allow_shell, Toast.LENGTH_LONG).show()
    }

    /**
     * TV OS settings > Restart: a short fade to black with the goodbye's chord, then the box restarts through its own
     * shell ([BoxShell]). Back during the fade keeps it on. Without the shell, Android's About page opens instead,
     * where Restart is.
     */
    private fun restartBox() {
        if (moment != Moment.NONE) return
        BoxShell.connect(this, onAsk = ::askToAllowShell) { link ->
            when {
                isDestroyed -> link?.close()
                link == null -> restartInSettings()
                moment != Moment.NONE -> link.close()
                else -> fadeToRestart(link)
            }
        }
    }

    private fun fadeToRestart(link: BoxShell.Link) {
        Log.i(TAG, "restart the box")
        if (ambientOn) dropAmbient()
        closeMenuNow()
        moment = Moment.GOODBYE
        restartLink = link
        Sounds.goodbye()
        blackout.animate().cancel()
        blackout.visibility = View.VISIBLE
        blackout.alpha = 0f
        blackout.animate().alpha(1f).setStartDelay(0).setDuration(if (Fx.reduced) 300 else RESTART_FADE_MS)
            .setInterpolator(Motion.accelerate).withEndAction {
                val l = restartLink ?: return@withEndAction
                restartLink = null
                l.run("reboot:") { ok ->
                    if (!ok) {
                        backFromRestart()
                        restartInSettings()
                    }
                }
            }.start()
    }

    private fun cancelRestart() {
        restartLink?.close()
        restartLink = null
        Sounds.back()
        backFromRestart()
    }

    private fun backFromRestart() {
        blackout.animate().cancel()
        blackout.animate().alpha(0f).setStartDelay(0).setDuration(450).setInterpolator(Motion.decelerate)
            .withEndAction { moment = Moment.NONE; focusDock() }.start()
    }

    private fun restartInSettings() {
        Toast.makeText(this, R.string.restart_in_settings, Toast.LENGTH_LONG).show()
        open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
    }

    /**
     * Pick [app] up: it floats in the middle of the dock at its usual size (nothing grows past the dock), its own
     * tile in the row is left empty under it, and the other apps dim a little.
     */
    private fun startMove(app: AppItem) {
        val pos = centrePos()
        if (pos == RecyclerView.NO_POSITION) return
        moving = app
        moveSince = SystemClock.uptimeMillis()
        movePos = pos
        val f = moveFloat ?: TileView(this).also { t ->
            t.isFocusable = false
            t.isClickable = false
            t.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val lp = android.widget.FrameLayout.LayoutParams(
                resources.getDimensionPixelSize(R.dimen.tile_w), resources.getDimensionPixelSize(R.dimen.tile_h), Gravity.CENTER,
            )
            (rvDock.parent as ViewGroup).addView(t, lp)
            moveFloat = t
        }
        f.setArt(TileArt.peek(app.pkg))
        f.scaleX = CarouselLayoutManager.CENTER_SCALE
        f.scaleY = CarouselLayoutManager.CENTER_SCALE
        f.visibility = View.VISIBLE
        moveLanding = false
        Log.i(TAG, "move: picked up ${app.label}; order ${dockItems.joinToString(",") { it.label }}")
        dockLm.hiddenPos = pos
        dockLm.dimOthers = true
        dockLm.reshape()
        appName.animate().cancel()
        appName.alpha = 1f
        appName.translationY = 0f
        appName.text = getString(R.string.moving_hint, app.label)
    }

    /** The adapter position of the tile in the middle of the dock (the focused one, or else the nearest). */
    private fun centrePos(): Int {
        rvDock.focusedChild?.let { return rvDock.getChildAdapterPosition(it) }
        val mid = rvDock.width / 2f
        var best = RecyclerView.NO_POSITION
        var bestD = Float.MAX_VALUE
        for (i in 0 until rvDock.childCount) {
            val v = rvDock.getChildAt(i)
            val d = Math.abs((v.left + v.right) / 2f - mid)
            if (d < bestD) { bestD = d; best = rvDock.getChildAdapterPosition(v) }
        }
        return best
    }

    /**
     * OK or Back while moving: put the app down. If the row is still gliding it lands first (showing its tile
     * mid-glide would jump), unless Home is going away ([now]).
     */
    private fun endMove(now: Boolean = false) {
        if (moving == null) return
        if (!now && !Fx.reduced && rvDock.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
            if (!moveLanding) {
                moveLanding = true
                Sounds.select()
                // the row's scroll listener puts it down when the glide ends; this only if that never comes
                handler.postDelayed(landMove, MOVE_STEP_MS + 240)
            }
            return
        }
        if (!now && !moveLanding) Sounds.select()
        putDown()
    }

    private fun putDown() {
        handler.removeCallbacks(landMove)
        moveLanding = false
        val app = moving ?: return
        rvDock.stopScroll()
        // exactly in the middle (a glide cut short leaves it a little off), so its tile shows where the app floats
        dockLm.findViewByPosition(movePos)?.let { v ->
            val dx = (v.left + v.right) / 2 - rvDock.width / 2
            if (dx != 0) rvDock.scrollBy(dx, 0)
        }
        moving = null
        movePos = -1
        dockLm.hiddenPos = -1
        dockLm.dimOthers = false
        dockLm.reshape()
        moveFloat?.let { it.visibility = View.GONE; it.setArt(null) }
        appName.text = app.label
        Log.i(TAG, "move: put down; order ${dockItems.joinToString(",") { it.label }}")
    }

    /**
     * Left or Right while moving: the app trades places with its neighbour at once (saved), and the row glides one
     * place under it, the same glide as any step along the dock; the neighbour passes behind the floating app to
     * its other side as it goes (see [CarouselLayoutManager.hiddenPos]). What's drawn depends only on where the row
     * is, so the swap itself changes nothing on screen, nothing reloads when a step ends, and quick presses carry
     * the glide on from wherever it is.
     */
    private fun moveApp(app: AppItem, delta: Int) {
        val c = carousel ?: return
        if (movePos < 0 || c.size < 2) return
        val (i, j) = AppRepository.move(this, app.pkg, delta, dockItems, wrap = c.endless) ?: return
        Sounds.tick()
        c.swap(i, j)
        dockItems = c.apps
        Log.i(TAG, "move: ${app.label} to place ${j + 1} of ${c.size}")
        selected = app
        redrawSwapped(c, i, j)
        movePos += delta
        dockLm.hiddenPos = movePos
        dockLm.reshape()
        val v = dockLm.findViewByPosition(movePos) ?: return
        if (Fx.reduced) rvDock.scrollBy((v.left + v.right) / 2 - rvDock.width / 2, 0)
        // focus follows the app's own tile; bringing a focused tile to the middle is the dock's usual glide
        focusTarget = app.pkg
        if (!v.requestFocus()) focusTarget = null
    }

    /**
     * After two apps (list indexes [i] and [j]) trade places: the tiles on screen showing either are bound again
     * now, so this frame already shows the new order, and the adapter is told so the tiles RecyclerView keeps just
     * off screen are redone too.
     */
    private fun redrawSwapped(c: CarouselAdapter, i: Int, j: Int) {
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE
        for (k in 0 until rvDock.childCount) {
            val v = rvDock.getChildAt(k) as? TileView ?: continue
            val pos = rvDock.getChildAdapterPosition(v)
            if (pos == RecyclerView.NO_POSITION) continue
            lo = minOf(lo, pos)
            hi = maxOf(hi, pos)
            val now = c.itemAt(pos)
            if (v.item?.pkg != now.pkg) c.onBindViewHolder(rvDock.getChildViewHolder(v) as CarouselAdapter.VH, pos)
        }
        if (lo > hi) return
        for (pos in (lo - CACHE_MARGIN).coerceAtLeast(0)..(hi + CACHE_MARGIN)) {
            val k = pos % c.size
            if (k == i || k == j) c.notifyItemChanged(pos)
        }
    }

    /**
     * Back from an app, on a box with memory to spare: the dock rises and fades into place under the system's own
     * close animation. (On a 1.5 GB box the frames right after a heavy app are too slow
     * for any motion, so there Home is simply in place.)
     */
    private fun enterFromApp() {
        if (!roomy || Fx.reduced || moment != Moment.NONE || blackout.alpha > 0.5f || ambientOn || onboarding.showing) return
        // only the dock moves: fading the info at the top as well made the redrawn area span the whole screen
        bottom.animate().cancel()
        bottom.alpha = 0f
        bottom.translationY = 16f * dp
        bottom.animate().alpha(1f).translationY(0f).setStartDelay(40).setDuration(560).setInterpolator(Motion.emphasized).withLayer().start()
    }

    // --- glass menus -----------------------------------------------------------------------------------

    /** A menu row: an action, a section label (no action), or a choice / toggle that keeps the menu open. */
    private class Row(val label: String, val checked: Boolean = false, val keepOpen: Boolean = false, val action: (() -> Unit)?)

    private fun header(label: String) = Row(label, action = null)

    /** The open menu: its view in [R.id.menuLayer], what Back does, and where focus goes back to. */
    private class OpenMenu(val view: View, val back: () -> Unit, val returnFocus: View?) {
        var closing = false
    }

    private val menuLayer by lazy { findViewById<android.widget.FrameLayout>(R.id.menuLayer) }

    /** Put [v] up as the open menu: top right as a panel, otherwise in the middle. Home's own focus is held back. */
    private fun mountMenu(v: View, panel: Boolean, above: View? = null, back: () -> Unit): OpenMenu {
        val returnFocus = menu?.returnFocus ?: currentFocus
        closeMenuNow(restoreFocus = false)
        val lp = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (panel) {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (84 * dp).toInt()
                marginEnd = (48 * dp).toInt()
            } else if (above != null) {
                // just above [above] (the app's name over the dock), so it stays readable
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                val a = IntArray(2)
                val l = IntArray(2)
                above.getLocationInWindow(a)
                menuLayer.getLocationInWindow(l)
                bottomMargin = (menuLayer.height - (a[1] - l[1]) + 14 * dp).toInt().coerceAtLeast(0)
            } else {
                gravity = Gravity.CENTER
            }
        }
        menuLayer.addView(v, lp)
        home.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        (topRight as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        return OpenMenu(v, back, returnFocus).also { menu = it }
    }

    /** Take the open menu down at once (no animation); focus goes back where it was unless another menu follows. */
    private fun closeMenuNow(restoreFocus: Boolean = true) {
        val m = menu ?: return
        menu = null
        m.view.animate().cancel()
        menuLayer.removeView(m.view)
        home.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        (topRight as ViewGroup).descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        if (restoreFocus) (m.returnFocus?.takeIf { it.isAttachedToWindow } ?: rvDock).requestFocus()
    }

    /**
     * One glass menu for everything: hold-OK options (centred) and the TV OS settings panel and its pages (top right).
     * Long lists scroll inside the glass. [rows] is read again after a keep-open row runs, so ticks stay current.
     * Back from a sub-page returns to [parent].
     */
    private fun showMenu(title: String, rows: () -> List<Row>, panel: Boolean = false, parent: (() -> Unit)? = null, above: View? = null) {
        val glass = layoutInflater.inflate(R.layout.dialog_menu, menuLayer, false) as GlassFrame
        glass.shade = MENU_SHADE
        glass.findViewById<TextView>(R.id.menuTitle).text = title
        val list = glass.findViewById<LinearLayout>(R.id.menuRows)
        val scroll = glass.findViewById<ScrollView>(R.id.menuScroll)
        val shownAt = SystemClock.uptimeMillis()
        lateinit var open: OpenMenu

        fun close(then: () -> Unit) {
            if (open.closing || menu !== open) return
            open.closing = true
            if (Fx.reduced) {
                closeMenuNow(restoreFocus = false)
                then()
                if (menu == null) (open.returnFocus ?: rvDock).requestFocus()
                return
            }
            // on a cached layer: the panel is drawn once and only faded and scaled
            glass.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(120).setInterpolator(Motion.accelerate)
                .withLayer().withEndAction {
                    if (menu === open) closeMenuNow(restoreFocus = false)
                    then()
                    if (menu == null) (open.returnFocus?.takeIf { it.isAttachedToWindow } ?: rvDock).requestFocus()
                }.start()
        }

        var shown = emptyList<Row>()

        fun fill(focusAt: Int) {
            list.removeAllViews()
            var first: View? = null
            val now = rows()
            shown = now
            now.forEachIndexed { n, row ->
                val action = row.action
                val v = if (action == null) sectionView(row.label) else rowView(row, shownAt) {
                    Sounds.select()
                    if (row.keepOpen) {
                        action()
                        refresh(n)
                    } else {
                        close(action)
                    }
                }
                list.addView(v)
                if (action != null && first == null) first = v
                if (n == focusAt) v.post { v.requestFocus() }
            }
            if (focusAt < 0) first?.requestFocus()
            val maxH = if (panel) {
                // end above the dock: what the panel covers is redrawn on every frame of its motion
                val dockTop = screenPos(findViewById(R.id.shelfGlass))[1]
                (dockTop - 84 * dp - 74 * dp).toInt().coerceAtLeast((160 * dp).toInt())
            } else {
                (resources.displayMetrics.heightPixels * 0.80f).toInt()
            }
            list.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            scroll.layoutParams = scroll.layoutParams.apply {
                height = if (list.measuredHeight > maxH) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
            }
        }
        // after a toggle, change just the rows that changed, in place: no rebuild, no jump of focus
        refreshRows = { focusAt ->
            val now = rows()
            if (now.size != shown.size || now.indices.any { (now[it].action == null) != (shown[it].action == null) }) {
                fill(focusAt)
            } else {
                now.forEachIndexed { n, row ->
                    val old = shown[n]
                    if (row.action != null && (row.label != old.label || row.checked != old.checked)) {
                        (list.getChildAt(n) as? TextView)?.apply {
                            text = row.label
                            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, if (row.checked) getDrawable(R.drawable.ic_check) else null, null)
                        }
                    }
                }
                shown = now
            }
        }
        open = mountMenu(glass, panel, above) {
            Sounds.back()
            close { parent?.invoke() }
        }
        fill(-1)
        Sounds.menu()
        popIn(glass, panel)
    }

    /** Set by the open menu: update its rows after a keep-open row ran. */
    private var refreshRows: ((Int) -> Unit)? = null

    private fun refresh(focusAt: Int) { refreshRows?.invoke(focusAt) }

    private fun rowView(row: Row, shownAt: Long, click: () -> Unit) = TextView(this).apply {
        text = row.label
        setTextColor(Color.WHITE)
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setSingleLine()
        setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
        isFocusable = true
        isClickable = true
        isSoundEffectsEnabled = false
        background = rowBackground()
        if (row.checked) setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, getDrawable(R.drawable.ic_check), null)
        setOnClickListener { click() }
        setOnFocusChangeListener { _, f -> if (f && SystemClock.uptimeMillis() - shownAt > 200) Sounds.tick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun rowBackground(): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), SquircleDrawable(14 * dp, fill = 0x40FFFFFF, stroke = 0xE6FFFFFF.toInt(), strokeWidth = 1.5f * dp))
        addState(IntArray(0), ColorDrawable(Color.TRANSPARENT))
    }

    private fun sectionView(label: String) = TextView(this).apply {
        text = label.uppercase()
        setTextColor(0x99FFFFFF.toInt())
        textSize = 10.5f
        letterSpacing = 0.16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
    }

    /**
     * The menu grows out of its corner on a spring; no bounce, so it settles rather than wobbles. It animates on a
     * cached hardware layer: the panel and its rows are drawn once, then only scaled and faded (without one, every
     * frame of the fade drew the whole panel into an offscreen buffer first).
     */
    private fun popIn(v: View, fromCorner: Boolean) {
        if (Fx.reduced) return
        v.alpha = 0f
        v.post {
            v.pivotX = if (fromCorner) v.width.toFloat() else v.width / 2f
            v.pivotY = if (fromCorner) 0f else v.height / 2f
            v.scaleX = 0.97f
            v.scaleY = 0.97f
            v.translationY = if (fromCorner) -8 * dp else 0f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(170).setInterpolator(Motion.decelerate)
                .withLayer().start()
        }
    }

    // --- TV OS settings panel (the clock pill) ---------------------------------------------------------------

    private fun settingsPanel() = showMenu(getString(R.string.app_name), {
        buildList {
            add(header(getString(if (FireOs.isFireTv(this@MainActivity)) R.string.sec_fire_tv else R.string.sec_system)))
            add(Row(getString(R.string.settings)) { openSettings() })
            add(Row(getString(R.string.wifi)) { open(Intent(Settings.ACTION_WIFI_SETTINGS)) })
            FireOs.quickMenu(this@MainActivity)?.let { quick -> add(Row(getString(R.string.quick_menu)) { open(quick) }) }
            add(Row(getString(R.string.restart)) { restartBox() })
            add(header(getString(R.string.app_name)))
            add(Row(getString(R.string.start_screensaver)) { handler.postDelayed({ if (canAmbient()) enterAmbient() }, 150) })
            add(Row(getString(R.string.system_apps, systemItems.size)) { systemAppsMenu() })
            add(Row(getString(if (Sounds.enabled) R.string.sounds_on else R.string.sounds_off), keepOpen = true) { toggleSounds() })
            add(Row(getString(if (Weather.enabled) R.string.weather_on else R.string.weather_off), keepOpen = true) { toggleWeather() })
            if (Weather.enabled) add(Row(weatherPlaceLabel()) { weatherPlaceMenu() })
            add(Row(getString(if (Fx.reduced) R.string.effects_reduced else R.string.effects_full)) { toggleEffects() })
            add(Row(getString(R.string.edit_profile)) { beginOnboarding(tour = false) })
            add(Row(getString(R.string.replay_tour)) { beginOnboarding(tour = true) })
        }
    }, panel = true)

    /** The system's Settings, grown from the clock. On Fire TV, Amazon's grid opened directly (see [FireOs]). */
    private fun openSettings() {
        try {
            startActivity(FireOs.settings(this), launchOptions())
        } catch (e: Exception) {
            open(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun systemAppsMenu() = showMenu(getString(R.string.system_apps_title), {
        buildList {
            if (AppRepository.hidden(this@MainActivity).isNotEmpty()) {
                add(Row(getString(R.string.restore_dock_apps)) { AppRepository.unhideAll(this@MainActivity); reload() })
            }
            systemItems.forEach { app -> add(Row(app.label) { open(app.launch) }) }
        }
    }, panel = true, parent = ::settingsPanel)

    private fun toggleSounds() {
        Sounds.enabled = !Sounds.enabled
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("sounds", Sounds.enabled).apply()
    }

    private fun toggleEffects() {
        Fx.reduced = !Fx.reduced
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("reduced", Fx.reduced).apply()
        stopLive()
        recreate()
    }

    // --- weather -------------------------------------------------------------------------------------------

    private fun showWeather(n: Weather.Now?) {
        updateSky(animate = true)
        if (n == null || !Weather.enabled) {
            weatherRow.visibility = View.GONE
            return
        }
        findViewById<ImageView>(R.id.weatherIcon).setImageResource(Weather.icon(n))
        findViewById<TextView>(R.id.weatherText).text = Weather.line(this, n)
        weatherRow.visibility = View.VISIBLE
    }

    private fun toggleWeather() {
        Weather.enabled = !Weather.enabled
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("weather", Weather.enabled).apply()
        if (Weather.enabled) Weather.refresh(this, force = true)
        showWeather(Weather.now)
    }

    private fun weatherPlaceLabel(): String {
        val place = Weather.place(this)
        return when {
            Weather.chosen(this) && place != null -> getString(R.string.weather_place, place)
            place != null -> getString(R.string.weather_place_auto, place)
            else -> getString(R.string.weather_place_auto_unknown)
        }
    }

    /** Type a city or ZIP code (the TV's keyboard opens), or leave it empty to find the place automatically. */
    private fun weatherPlaceMenu() {
        val glass = layoutInflater.inflate(R.layout.dialog_menu, menuLayer, false) as GlassFrame
        glass.shade = MENU_SHADE
        glass.findViewById<TextView>(R.id.menuTitle).text = getString(R.string.weather_place_title)
        val list = glass.findViewById<LinearLayout>(R.id.menuRows)
        list.addView(TextView(this).apply {
            text = getString(R.string.weather_place_hint)
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 12.5f
            setPadding((14 * dp).toInt(), (2 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        })
        val field = EditText(this).apply {
            setText(if (Weather.chosen(this@MainActivity)) Weather.place(this@MainActivity) else "")
            hint = getString(R.string.weather_place_field)
            background = getDrawable(R.drawable.menu_row)
            setTextColor(Color.WHITE)
            setHintTextColor(0x80FFFFFF.toInt())
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSoundEffectsEnabled = false
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        list.addView(field)
        field.setOnEditorActionListener { _, id, ev ->
            val enter = ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
            if (id != EditorInfo.IME_ACTION_DONE && id != EditorInfo.IME_ACTION_GO && !enter) return@setOnEditorActionListener false
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
            Sounds.select()
            closeMenuNow()
            Weather.choose(this, field.text.toString()) { name ->
                val msg = when {
                    name == null -> getString(R.string.weather_not_found)
                    name.isEmpty() -> getString(R.string.weather_auto)
                    else -> getString(R.string.weather_found, name)
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
            true
        }
        mountMenu(glass, panel = true) {
            Sounds.back()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
            closeMenuNow(restoreFocus = false)
            settingsPanel()
        }
        Sounds.menu()
        popIn(glass, true)
        field.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
    }

    // --- plumbing ---------------------------------------------------------------------------------------

    /**
     * Apps zoom out of the tile (or pill) that launched them, from [from] (on screen) when given: the system's own
     * animation of the app's real window, so it costs Home nothing and runs at the compositor's pace.
     */
    private fun launchOptions(from: android.graphics.RectF? = null): Bundle? {
        if (Fx.reduced) return null
        if (from != null) {
            return ActivityOptions.makeScaleUpAnimation(window.decorView, from.left.toInt(), from.top.toInt(), from.width().toInt(), from.height().toInt()).toBundle()
        }
        val src = currentFocus ?: return null
        return ActivityOptions.makeScaleUpAnimation(src, 0, 0, src.width, src.height).toBundle()
    }

    private fun open(intent: Intent, from: android.graphics.RectF? = null) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), launchOptions(from))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.cant_open, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        startedAt = SystemClock.uptimeMillis()
        // a background photo put on (or taken off) the TV since Home was last in view: the other video plays
        if (stampOf(Live.photo(this)) != backgroundStamp) {
            stopLive()
            loadStill()
            Live.ensure(this, onStill = { loadStill() }, onVideo = { startLive() })
        }
        startLive()
        updateSky(animate = false)
        if (wasStopped) { wasStopped = false; enterFromApp() }
        BoxShell.refresh(this) // once a day at most, so the TV's permission for Restart doesn't lapse
        loadProfile() // a photo put on the TV since the last visit shows up
        updateGreeting()
        Weather.refresh(this)
        handler.postDelayed(rotate, ROTATE_MS)
    }

    override fun onStop() {
        started = false
        stopLive()
        handler.removeCallbacks(rotate)
        endMove(now = true)
        wasStopped = true
        if (!Fx.reduced && moment == Moment.NONE && !ambientOn) {
            // an entrance cut short: everything back in its place for next time
            for (v in listOf(bottom, info, topRight)) { v.animate().cancel(); v.alpha = 1f }
            bottom.translationY = 0f
        }
        super.onStop()
    }

    /** Brought back by the Home key: close any menu, finish a greeting, and keep the selected app centred. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.getStringExtra(REMOTE_EXTRA)) {
            "off" -> { remoteOff(); return }
            "settings" -> { remoteSettings(); return }
        }
        // check the box shell's sign-in without any prompt (see BoxShell.check)
        if (intent.getBooleanExtra("shellcheck", false)) {
            BoxShell.check(this)
            return
        }
        // preview the screensaver now: adb shell am start -n dev.tvos.launcher/.MainActivity --ez ambient true
        if (intent.getBooleanExtra("ambient", false)) {
            handler.postDelayed({ if (canAmbient()) enterAmbient() }, 600)
            return
        }
        if (onboarding.showing) return
        endMove(now = true)
        closeMenuNow()
        if (moment == Moment.HELLO) finishHello()
        if (moment != Moment.GOODBYE) focusDock()
    }

    /** The remote's star button (from anywhere): the goodbye, then off, as holding Back on Home does. */
    private fun remoteOff() {
        if (onboarding.showing || moment == Moment.GOODBYE) return
        endMove(now = true)
        closeMenuNow()
        if (moment == Moment.HELLO) finishHello()
        // Home may only just have come to the front: let it settle for a beat first
        handler.postDelayed({ if (moment != Moment.GOODBYE) playGoodbye() }, 300)
    }

    /** The remote's settings button on Home: the options for the app in the middle, or TV OS settings elsewhere. */
    private fun remoteSettings() {
        lastInputAt = SystemClock.uptimeMillis()
        if (onboarding.showing || moment != Moment.NONE) return
        // like any key, it first wakes Home's screensaver
        if (ambientOn) { exitAmbient(); return }
        if (moving != null) { endMove(); return }
        if (menu != null) { closeMenuNow(); return }
        val app = selected
        if (rvDock.hasFocus() && app != null) appMenu(app) else settingsPanel()
    }

    // Back on Home has nowhere to go; it only steps back through the welcome flow.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (onboarding.showing) onboarding.onBack()
    }

    companion object {
        /** Menus are the same glass as the dock and the pills, a touch denser for text (same deep blue). */
        private const val MENU_SHADE = 0x330B1C3E
        /** One step of moving an app: as long as a normal step along the dock. */
        private const val MOVE_STEP_MS = 260L
        /** Moving an app: tiles this many places beyond those on screen are redone too (RecyclerView keeps a few). */
        private const val CACHE_MARGIN = 6
        /** TV OS settings > Restart: the fade to black before the box restarts (Back during it keeps the box on). */
        private const val RESTART_FADE_MS = 1100L
        /** What a package name can be made of (it goes into a shell command). */
        private val PKG_NAME = Regex("[A-Za-z0-9._]+")
        /** After the video's first frame, the background's still waits this long, then fades out over [STILL_FADE_MS]. */
        private const val STILL_HOLD_MS = 120L
        private const val STILL_FADE_MS = 450L
        /** Set by PowerService when the remote's star ("off") or settings ("settings") button is pressed. */
        const val REMOTE_EXTRA = "remote"
        private const val HERO_SCALE = 2.7f
        /**
         * After a wake, when the greeting starts, counted from the screen coming on. Measured on this Samsung: it
         * reports itself on over HDMI-CEC 2.5-4.5 s after the box wakes it, and its picture follows a moment later.
         */
        private const val TV_WARMUP_MS = 4000L
        private const val TAG = "TvOs"
        /** After a wake, the TV's HDMI link holds this long before the greeting rises (its picture follows the link). */
        private const val TV_SETTLE_MS = 1500L
        /** ...but the greeting never waits longer than this after a wake. */
        private const val TV_MAX_MS = 9000L
        /** After a wake: the chime this long into the greeting, and the glide home this long into it. */
        private const val WAKE_CHIME_MS = 900L
        private const val WAKE_HOLD_MS = 3800L
        /** The screensaver shows Home's top-left info this much larger (ambient_panel.xml matches it). */
        private const val AMB_SCALE = 1.9f
        /** Room around the info block's picture for its text shadows (in Home's pixels). */
        private const val INFO_PAD = 12f
        /** Room around each info line's picture for its shadow (in Home's pixels). */
        private const val LINE_PAD = 12f
        /** After a wake, the live video starts this long after Home shows (the HDMI link settles first). */
        private const val LIVE_AFTER_WAKE_MS = 3500L
        /** Holding Back on Home this long turns the TV off with the goodbye. */
        private const val HOLD_OFF_MS = 900L
        private const val ROTATE_MS = 10 * 60 * 1000L
    }
}
