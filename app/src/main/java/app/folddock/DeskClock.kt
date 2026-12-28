package app.folddock

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.AlarmClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** A clock for the phone standing on a desk. Half open, the time is on one half and everything else on the other. */
class DeskActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var all: LinearLayout
    private lateinit var face: DeskFace
    private lateinit var side: LinearLayout
    private lateinit var close: View
    /** The style, which shows with the close button. */
    private lateinit var name: TextView
    private lateinit var alarm: TextView
    private lateinit var power: TextView
    private lateinit var music: LinearLayout
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var play: ImageView
    /** It opened by itself, so it goes by itself as well. */
    private var byStand = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        byStand = intent.getBooleanExtra("stand", false)
        setShowWhenLocked(true)
        if (byStand) setTurnScreenOn(true)
        window.setDecorFitsSystemWindows(false)
        build()
        val p = Prefs.of(this)
        if (p.getBoolean("desk_own", false)) window.attributes = window.attributes.apply { screenBrightness = p.getInt("desk_light", 30) / 100f }
        live = this
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); if (!i.getBooleanExtra("stand", false)) byStand = false }

    // ---- What's on it ----

    private fun label(size: Float, color: Int) = TextView(this).apply { textSize = size; setTextColor(color); gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private fun press(round: Boolean) = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(if (round) 40 else 20).toFloat() })
    private fun button(icon: Int, name: String, size: Int, go: () -> Unit) = ImageView(this).apply {
        setImageResource(icon); setColorFilter(TEXT); scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = dp(14); setPadding(p, p, p, p); background = press(true); contentDescription = name; setOnClickListener { go() }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginStart = dp(6); marginEnd = dp(6) }
    }

    private fun build() {
        face = DeskFace(this)
        alarm = label(18f, FAINT).apply { background = press(false); setPadding(dp(18), dp(12), dp(18), dp(12)); contentDescription = "Alarms"
            setOnClickListener { runCatching { startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS)) } } }
        power = label(18f, FAINT).apply { setPadding(dp(18), dp(8), dp(18), dp(8)) }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            background = GradientDrawable().apply { setColor(0xFF1C1C20.toInt()); cornerRadius = dp(18).toFloat() } }
        title = label(20f, TEXT); artist = label(16f, FAINT)
        play = button(R.drawable.med_play, "Play", 68) { player?.let { if (playing(it)) it.transportControls.pause() else it.transportControls.play() } }
        music = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE
            addView(art, LinearLayout.LayoutParams(dp(132), dp(132)).apply { bottomMargin = dp(16) })
            addView(title); addView(artist)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
                addView(button(R.drawable.med_prev, "Previous", 60) { player?.transportControls?.skipToPrevious() }); addView(play)
                addView(button(R.drawable.med_next, "Next", 60) { player?.transportControls?.skipToNext() })
            })
        }
        side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
            addView(music, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
            addView(alarm, LinearLayout.LayoutParams(-2, -2)); addView(power, LinearLayout.LayoutParams(-2, -2))
        }
        all = LinearLayout(this).apply { addView(face); addView(side) }
        close = ImageView(this).apply {
            setImageResource(R.drawable.act_close); setColorFilter(TEXT); val p = dp(14); setPadding(p, p, p, p)
            background = press(true); contentDescription = "Close the clock"; setOnClickListener { leave() }
        }
        name = label(16f, TEXT).apply {
            setPadding(dp(22), dp(12), dp(22), dp(12)); background = press(true); contentDescription = "Next clock style"; setOnClickListener { turn(1) }
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(all, FrameLayout.LayoutParams(-1, -1))
            addView(close, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.END).apply { val m = dp(20); setMargins(m, m, m, m) })
            addView(name, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(28) })
        }
        setContentView(root)
        arrange()
    }

    /** The time and the rest each get a half. The hinge runs along the phone, so on its side it lies across the picture. */
    private fun arrange() {
        val across = display?.rotation.let { it == Surface.ROTATION_90 || it == Surface.ROTATION_270 }
        val wide = resources.configuration.run { screenWidthDp > screenHeightDp }
        val below = if (isInner) across else !wide
        all.orientation = if (below) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (v in listOf(face, side)) v.layoutParams = if (below) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
        // There is little height on the cover held sideways.
        val low = (resources.configuration.screenHeightDp / if (below) 2 else 1) < 400
        art.layoutParams = art.layoutParams.apply { val s = dp(if (low) 72 else 132); width = s; height = s }
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); arrange() }

    // ---- Staying up to date ----

    private val seconds by lazy { Prefs.of(this).getBoolean("desk_seconds", false) }
    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            face.show(now, seconds)
            // Black pixels are off, and the lit ones move a little each minute, so none of them wears out.
            val n = (now / 60000).toInt()
            all.translationX = dp(6) * STEPS[n % STEPS.size].toFloat(); all.translationY = dp(6) * STEPS[(n / 2 + 3) % STEPS.size].toFloat()
            val every = if (seconds) 1000L else 60000L
            main.postDelayed(this, every - now % every + 5)
        }
    }
    private fun showAlarm() {
        val next = getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime
        alarm.visibility = if (next == null) View.GONE else View.VISIBLE
        if (next == null) return
        val soon = next - System.currentTimeMillis() < 24 * 3600_000L
        alarm.text = "Alarm " + (if (soon) "" else SimpleDay.format(next) + " ") + DateFormat.getTimeFormat(this).format(Date(next))
    }
    private val news = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val pct = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    val full = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0) == BatteryManager.BATTERY_STATUS_FULL
                    power.text = if (full) "Charged" else if (plugged) "$pct%, charging" else "$pct%"
                    // Nearly empty and not charging, the screen may go off as it always does.
                    if (plugged || pct > 15) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> showAlarm()
                else -> { main.removeCallbacks(tick); tick.run(); showAlarm() }
            }
        }
    }

    private var player: MediaController? = null
    private val media by lazy { getSystemService(MediaSessionManager::class.java) }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { choose(it.orEmpty()) }
    private val playerNews = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = showMusic()
        override fun onMetadataChanged(m: MediaMetadata?) = showMusic()
        override fun onSessionDestroyed() = choose(emptyList())
    }
    private fun playing(c: MediaController) = c.playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING }
    private fun choose(l: List<MediaController>) {
        player?.unregisterCallback(playerNews)
        player = l.firstOrNull { playing(it) } ?: l.firstOrNull { it.metadata != null }
        player?.registerCallback(playerNews, main)
        showMusic()
    }
    private fun showMusic() {
        val m = player?.metadata
        val name = m?.run { getString(MediaMetadata.METADATA_KEY_TITLE) ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) }
        music.visibility = if (name.isNullOrBlank()) View.GONE else View.VISIBLE
        if (m == null || name.isNullOrBlank()) return
        title.text = name
        artist.text = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val b: Bitmap? = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        art.setImageBitmap(b); art.visibility = if (b == null) View.GONE else View.VISIBLE
        val on = playing(player!!)
        play.setImageResource(if (on) R.drawable.med_pause else R.drawable.med_play); play.contentDescription = if (on) "Pause" else "Play"
    }

    // ---- Folding ----

    private val hinge = object : SensorEventListener {
        var was = -1f
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values[0]; val from = was
            was = v
            // Shut, it mustn't stay on in a pocket. Opened flat, someone is about to use it.
            // The first reading can be an old one, so only a change counts.
            if (from > SHUT && v <= SHUT || byStand && from in 0f..FLAT && v >= FLAT) leave()
        }
    }

    override fun onStart() {
        super.onStart()
        main.removeCallbacks(gone)
        registerReceiver(news, IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED); addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        tick.run(); showAlarm()
        getSystemService(SensorManager::class.java).run { getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)?.let { registerListener(hinge, it, SensorManager.SENSOR_DELAY_NORMAL, main) } }
        // Only with notification access, which is Android's rule for seeing what plays.
        val me = ComponentName(this, DotsService::class.java)
        runCatching { media.addOnActiveSessionsChangedListener(sessions, me, main); choose(media.getActiveSessions(me)) }
        open = true; TaskbarService.instance?.homeChanged()
        wake()
    }

    private val gone = Runnable { finish() }
    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(news) }
        main.removeCallbacks(tick)
        getSystemService(SensorManager::class.java).unregisterListener(hinge); hinge.was = -1f
        runCatching { media.removeOnActiveSessionsChangedListener(sessions) }
        player?.unregisterCallback(playerNews); player = null
        open = false; TaskbarService.instance?.homeChanged()
        // Turned off or left, it is over. Moving to the other screen also stops it, for a moment.
        if (!getSystemService(PowerManager::class.java).isInteractive) main.postDelayed(gone, 1500) else main.postDelayed(gone, 3000)
    }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); if (live === this) live = null; super.onDestroy() }

    private fun leave() { if (!isFinishing) { finish(); @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out) } }

    // ---- The close button, which shows for a moment at a touch ----

    private val fade = Runnable { for (v in listOf(close, name)) v.animate().alpha(0f).setDuration(400).withEndAction { v.visibility = View.INVISIBLE } }
    private fun wake() {
        main.removeCallbacks(fade)
        name.text = "\u2039   ${DeskFace.names[face.style]}   \u203a"
        close.animate().cancel(); close.visibility = View.VISIBLE; close.alpha = 0.7f
        name.animate().cancel(); name.visibility = View.VISIBLE; name.alpha = 0.7f
        main.postDelayed(fade, 4000)
    }

    /** The next or the last style, which comes in from that side. */
    private fun turn(by: Int) {
        val all = DeskFace.names.keys.toList()
        val to = all[(all.indexOf(face.style) + by + all.size) % all.size]
        Prefs.of(this).edit().putString(DeskFace.KEY, to).apply()
        val far = dp(70).toFloat() * by
        face.animate().translationX(-far).alpha(0f).setDuration(130).withEndAction {
            face.style = to; face.translationX = far
            face.animate().translationX(0f).alpha(1f).setDuration(260).setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
        }.start()
        face.style.let { name.text = "\u2039   ${DeskFace.names[to]}   \u203a" }
        main.removeCallbacks(fade); main.postDelayed(fade, 4000)
    }
    private var downX = 0f; private var downY = 0f; private var swiped = false
    /** Swiping sideways anywhere changes the style. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; swiped = false; wake() }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                if (!swiped && abs(dx) > dp(48) && abs(dx) > abs(e.y - downY) * 1.5f) {
                    swiped = true; turn(if (dx < 0) 1 else -1)
                    // What was under the finger mustn't take it for a tap.
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }; super.dispatchTouchEvent(c); c.recycle()
                }
            }
        }
        return if (swiped) true else super.dispatchTouchEvent(e)
    }
    override fun onWindowFocusChanged(on: Boolean) {
        super.onWindowFocusChanged(on)
        if (on) window.insetsController?.run { systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsets.Type.systemBars()) }
    }

    private object SimpleDay { fun format(t: Long): String = java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(Date(t)) }

    companion object {
        private const val TEXT = 0xFFECECF1.toInt()
        private const val FAINT = 0xFF9A9AA5.toInt()
        private val STEPS = intArrayOf(0, 1, 2, 1, 0, -1, -2, -1)
        const val SHUT = 25f
        const val FLAT = 150f
        /** On screen now. */
        var open = false; private set
        private var live: DeskActivity? = null

        fun intent(c: Context, stand: Boolean = false): Intent = Intent(c, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("stand", stand)
        fun show(c: Context, stand: Boolean = false) {
            runCatching { c.startActivity(intent(c, stand)) }.onFailure { android.util.Log.w("FoldDock", "clock", it); android.widget.Toast.makeText(c, "The clock couldn't open: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
        }
        fun hide() { live?.leave() }
    }
}

/** The button in the quick settings panel. Tapping it again closes the clock. */
class ClockTile : TileService() {
    private fun paint(on: Boolean) { qsTile?.apply { state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE; updateTile() } }
    override fun onStartListening() = paint(DeskActivity.open)
    override fun onClick() {
        if (DeskActivity.open) { DeskActivity.hide(); paint(false); return }
        paint(true)
        // This way Android asks to unlock first, which a clock doesn't need. The taskbar's service may open it over the lock screen.
        if (isLocked) TaskbarService.instance?.let { it.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE); DeskActivity.show(it); return }
        val i = DeskActivity.intent(this)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
        // Just after an update, Android can have lost track of this button and ignores what it asks.
        Handler(Looper.getMainLooper()).postDelayed({
            if (!DeskActivity.open) TaskbarService.instance?.let { it.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE); DeskActivity.show(it) }
        }, 1200)
    }
}

/**
 * Opens the clock when the phone stands half open, on the home or lock screen, on either screen: like a laptop, a tent, or lying
 * with the cover raised. The taskbar's service runs it, or the home screen as long as that isn't on.
 */
class DeskStand(private val c: Context) : SensorEventListener {
    private val sensors = c.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var on = false; private var half = false; private var last = -1f
    private var awake: PowerManager.WakeLock? = null

    /** Starts or stops, going by the setting. */
    fun sync() { if (Prefs.of(c).getBoolean(KEY, false)) start() else stop() }
    fun start() {
        if (on || !Prefs.of(c).getBoolean(KEY, false)) return
        val h = sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) ?: return
        on = true; half = false
        sensors.registerListener(this, h, SensorManager.SENSOR_DELAY_NORMAL, main)
    }
    fun stop() { on = false; half = false; sensors.unregisterListener(this); main.removeCallbacks(check); free() }
    private fun free() { awake?.let { if (it.isHeld) it.release() }; awake = null }

    override fun onAccuracyChanged(s: Sensor?, n: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { feel(e.values); return }
        val v = e.values[0]; val now = v in 40f..140f
        if (v != last) { last = v; moved = SystemClock.uptimeMillis(); say("hinge ${v.toInt()}°") }
        if (!now) done = false
        if (now == half) return
        half = now; main.removeCallbacks(check)
        val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (!now) { gyro?.let { sensors.unregisterListener(this, it) }; free(); return }
        moved = SystemClock.uptimeMillis(); shook = moved; usual = null; feels = gyro != null
        gyro?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI, main) }
        // With the screen off, the phone would fall asleep before the time is up.
        if (!lit()) runCatching { awake = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FoldDock:clock").apply { acquire(HELD + 2000) } }
        main.postDelayed(check, DOWN)
    }
    /**
     * Opening the phone or standing it up as a clock: both pass half open. Put down, it is perfectly still. In a hand it never is,
     * so then the phone is just being opened, or held like that.
     */
    private fun feel(v: FloatArray) {
        val now = SystemClock.uptimeMillis()
        // A sensor at rest may be off by a little, always the same.
        val u = usual ?: v.copyOf(3).also { usual = it }
        if ((0..2).any { abs(v[it] - u[it]) > 0.05f }) shook = now
        for (n in 0..2) u[n] += (v[n] - u[n]) * 0.1f
        if (v.any { abs(it) > 0.35f }) moved = now
    }
    private var usual: FloatArray? = null; private var shook = 0L; private var feels = false
    private fun lit() = c.getSystemService(PowerManager::class.java).isInteractive
    /** Null where it may open, or else why not. Never over an app, which may well be read half open. */
    private fun busy(): String? = when {
        DeskActivity.open -> "open already"
        !lit() || HomeActivity.visible || TaskbarService.instance?.atHome == true -> null
        c.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked -> null
        else -> "an app is open"
    }
    private val check: Runnable = object : Runnable {
        override fun run() {
            if (!on || !half || done) return
            val now = SystemClock.uptimeMillis()
            val down = feels && now - maxOf(moved, shook) >= DOWN
            if (!down && now - moved < if (feels) HELD else STILL) {
                if (feels && now - moved > STILL) say("in a hand, waits")
                main.postDelayed(this, 200); return
            }
            val no = busy()
            // Going home later on will do as well.
            if (no != null) { say("waits, $no"); if (lit()) main.postDelayed(this, 1500); return }
            done = true
            say((if (down) "put down, opens" else "held still, opens") + if (lit()) "" else ", screen was off")
            DeskActivity.show(c, true); free()
            sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.unregisterListener(this@DeskStand, it) }
        }
    }

    /** For the settings, to find out why it doesn't open on some phone. */
    private fun say(s: String) {
        if (story.lastOrNull()?.endsWith(s) == true) return
        if (story.size >= 6) story.removeFirst()
        story += DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString() + " " + (if (c.isInner) "inner" else "cover") + ", " + s
        android.util.Log.d("FoldDock", "stand $s")
    }

    companion object {
        const val KEY = "desk_stand"
        /** How long it has to stand: put down, held in a hand without using it, and where there is no way to tell. */
        private const val DOWN = 1500L; private const val HELD = 8000L; private const val STILL = 2500L
        /** It has opened for this time of standing. Closed by hand, it stays closed until the phone moves again. */
        private var done = false
        /** When it was last moved about or touched. */
        private var moved = 0L
        private val story = ArrayDeque<String>()
        fun story() = story.joinToString("\n")
        fun touched() { moved = SystemClock.uptimeMillis() }
    }
}
