package app.folddock

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * An experiment: the screen turns to frosted glass while the phone is opened or closed, as if its picture stayed where it was
 * and the glass moved over it. That takes a picture of the screen, so it is a service of its own that is off, and not even
 * listed, until asked for. The taskbar's service still can't see the screen.
 */
object FoldGlass {
    const val KEY = "glass_on"
    fun wanted(c: Context) = Prefs.of(c).getBoolean(KEY, false)
    private fun me(c: Context) = ComponentName(c, GlassService::class.java)
    /** Android's switch for it. */
    fun on(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        .split(':').any { ComponentName.unflattenFromString(it) == me(c) }
    /** Lists or hides the service, going by the setting. */
    fun sync(c: Context) {
        val to = if (wanted(c)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        if (c.packageManager.getComponentEnabledSetting(me(c)) != to) runCatching { c.packageManager.setComponentEnabledSetting(me(c), to, PackageManager.DONT_KILL_APP) }
    }

    /**
     * The picture lies flat, where the open screen will be. Each point looks through the tilted glass at the picture behind it.
     * It is sharp at the hinge, and towards the free edge it blurs with the cube of the distance and gets darker.
     */
    const val LOOK = """
        uniform shader a0; uniform shader a1; uniform shader a2;
        uniform shader b0; uniform shader b1; uniform shader b2;
        uniform float2 size; uniform float hinge; uniform float reach; uniform float eye; uniform float moves;
        uniform float tilt; uniform float amount; uniform float blur; uniform float dim; uniform float through;

        half4 a(float2 p, float far) { return far < 1.0 ? mix(a0.eval(p), a1.eval(p), half(far)) : mix(a1.eval(p), a2.eval(p), half(far - 1.0)); }
        half4 b(float2 p, float far) { return far < 1.0 ? mix(b0.eval(p), b1.eval(p), half(far)) : mix(b1.eval(p), b2.eval(p), half(far - 1.0)); }

        half4 main(float2 at) {
            float side = at.x < hinge ? -1.0 : 1.0;
            float still = moves * side < -0.5 ? 1.0 : 0.0;
            float d = abs(at.x - hinge);
            float u = clamp(d / reach, 0.0, 1.0) * (1.0 - still);
            float turn = tilt * (1.0 - still);
            float away = size.x * 2.4;
            float2 e = float2(eye, size.y * 0.5);
            float2 glass = float2(hinge + side * d * cos(turn), at.y);
            float2 p = e + (glass - e) * (away / max(away - d * sin(turn), away * 0.3));

            float r = blur * amount * (0.12 * u + 0.88 * u * u * u);
            float far = clamp(log2(max(r, 1.0) / 2.0) / 2.5, 0.0, 2.0);
            half4 sum = half4(0.0);
            float spin = fract(sin(dot(at, float2(12.9898, 78.233))) * 43758.5453) * 6.2832;
            for (int i = 0; i < 6; i++) {
                float n = float(i);
                float2 q = p + r * 0.7 * sqrt((n + 0.5) / 6.0) * float2(cos(n * 2.39996 + spin), sin(n * 2.39996 + spin));
                half4 s = a(q, far);
                if (through > 0.0) s = mix(s, b(q, far), half(through));
                sum += s;
            }
            half3 col = sum.rgb / 6.0;

            float shade = 1.0 - dim * amount * (0.10 + 0.90 * u * sqrt(u)) * (1.0 - still);
            // Light catching the glass, and the bend itself.
            float sheen = amount * u * (1.0 - u) * 0.16 * (1.0 - still);
            float bend = 1.0 - 0.22 * amount * exp(-d * d / (size.x * size.x * 0.00012)) * (hinge > 1.0 && hinge < size.x - 1.0 ? 1.0 : 0.0);
            return half4(half3(clamp((float3(col) * shade + sheen * 0.35) * bend, 0.0, 1.0)), 1.0);
        }
    """
}

@SuppressLint("AccessibilityPolicy")
class GlassService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var hinge: Hinge? = null
    private lateinit var ctx: Context
    private lateinit var wm: WindowManager
    private var pane: Pane? = null
    private var inner = false
    private var rot = 0

    /** A picture of the screen, and smaller ones to blur it with. [of] is what was open, [rot] how the phone was held. Never leaves memory. */
    private class Shot(val all: Bitmap, val mid: Bitmap, val small: Bitmap, val w: Int, val h: Int, val of: String?, val rot: Int) {
        private val taken = SystemClock.uptimeMillis()
        /** Apps may show something else by now, such as another call. The home screen hardly changes. */
        val fresh get() = of == "home" || SystemClock.uptimeMillis() - taken < 30_000
        /** Its size with the phone upright, where the hinge runs from top to bottom. */
        val sideways = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
        val uw = if (sideways) h else w
        val uh = if (sideways) w else h
        /** From a place on the upright phone to one on this picture. */
        fun turned() = Matrix().apply {
            when (rot) {
                Surface.ROTATION_90 -> { setRotate(-90f); postTranslate(0f, uw.toFloat()) }
                Surface.ROTATION_180 -> { setRotate(180f); postTranslate(uw.toFloat(), uh.toFloat()) }
                Surface.ROTATION_270 -> { setRotate(90f); postTranslate(uh.toFloat(), 0f) }
            }
        }
        /** The middle-sized picture as seen with the phone upright. */
        val across get() = if (sideways) mid.height else mid.width
        val down get() = if (sideways) mid.width else mid.height
        fun at(x: Int, y: Int) = when (rot) {
            Surface.ROTATION_90 -> mid.getPixel(y, across - 1 - x)
            Surface.ROTATION_180 -> mid.getPixel(across - 1 - x, down - 1 - y)
            Surface.ROTATION_270 -> mid.getPixel(down - 1 - y, x)
            else -> mid.getPixel(x, y)
        }
    }
    /** The last ones of the inner and the cover screen, for the moment after switching to it. Dropped when the screen goes off. */
    private var lastInner: Shot? = null; private var lastCover: Shot? = null
    private var asked = 0L

    override fun onServiceConnected() {
        instance = this
        Prefs.of(this).registerOnSharedPreferenceChangeListener(this)
        registerReceiver(screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        attach(); wake()
    }
    override fun onDestroy() {
        if (instance === this) instance = null
        Prefs.of(this).unregisterOnSharedPreferenceChangeListener(this)
        runCatching { unregisterReceiver(screen) }
        sleep(); main.removeCallbacksAndMessages(null); work.shutdown()
        super.onDestroy()
    }
    override fun onAccessibilityEvent(e: AccessibilityEvent) {}
    override fun onInterrupt() {}
    override fun onSharedPreferenceChanged(p: SharedPreferences?, k: String?) {
        if (k == "glass_live" && hinge != null) { sleep(); wake() }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            // Unlocked without a touch, such as by a finger on the side.
            if (i?.action == Intent.ACTION_USER_PRESENT && pane?.s?.of == LOCK) clear()
            if (i?.action == Intent.ACTION_SCREEN_OFF) sleep() else wake()
        }
    }
    private fun wake() {
        if (!getSystemService(PowerManager::class.java).isInteractive) return
        // Shizuku may have been started since.
        hinge?.listen() ?: Hinge(this) { moving() }.let { hinge = it; it.start() }
    }
    private fun sleep() { hinge?.stop(); hinge = null; clear(); lastInner = null; lastCover = null; play = 0; away = Float.NaN }

    private fun attach() {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        ctx = createDisplayContext(d).createWindowContext(LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        wm = ctx.getSystemService(WindowManager::class.java)
        inner = ctx.isInner; rot = d.rotation
    }

    /** The other screen has come on, or the phone was turned. */
    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        val was = inner; val held = pane?.s?.rot
        attach()
        if (was == inner) { if (held != null && held != rot) { clear(); again() }; return }
        clear(); away = Float.NaN; leave = 0
        val h = hinge ?: return
        if (play > 0 || SystemClock.uptimeMillis() - h.moved > 2500) return
        Log.d(TAG, "glass switched to ${if (inner) "inner" else "cover"} at ${h.angle()}")
        opened = SystemClock.uptimeMillis(); tries = 0
        val known = (if (inner) lastInner else lastCover)?.takeIf { it.of != null && it.of == open() && it.rot == rot && it.fresh }
        // With no smooth angle, it starts from where this screen comes on.
        if (!h.live) h.jump(if (inner) 90f else 60f)
        // Seen before with the same thing open, so it can start at once. Otherwise the screen has to be drawn first.
        if (known != null) show(known) else main.postDelayed({ if (pane == null) begin() }, (asked + GAP - opened).coerceAtLeast(150))
    }
    /** When this screen came on because of folding. */
    private var opened = 0L; private var tries = 0

    private fun locked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private fun open() = if (locked()) LOCK else if (HomeActivity.visible) "home" else TaskbarService.instance?.front

    /** How frosted the glass is, from 0 to 1. */
    private fun amount(angle: Float): Float = if (angle.isNaN()) 0f else if (inner) ((174 - angle) / (174 - 85)).coerceIn(0f, 1f) else ((angle - 8) / (80 - 8)).coerceIn(0f, 1f)

    /** The desk clock is there, or a call, whose buttons have to be seen, or an app that was left out. The glass would be in the way. */
    private fun clock() = play == 0L && (DeskActivity.open || calling() || leftOut())
    /** An app chosen to fold without glass is on screen. The lock screen covers it, so there it doesn't count. */
    private fun leftOut(): Boolean {
        val off = Prefs.glassOff(this)
        return off.isNotEmpty() && !locked() && TaskbarService.instance?.showing().orEmpty().any { it in off }
    }
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    private fun calling() = audio.mode != android.media.AudioManager.MODE_NORMAL
    /** Until when the cover is left alone, after the glass has gone from it without the phone being opened or shut. */
    private var leave = 0L

    /** The angle at which it was touched away, or NaN. It is being used like that, such as for reading, and a hand is never quite still. */
    private var away = Float.NaN
    private fun moving() {
        val h = hinge ?: return
        if (!away.isNaN()) {
            // Until it is flat or shut again, or clearly being folded further.
            if (h.ended) away = Float.NaN
            else if (h.live && abs(h.angle() - away) > 35) away = Float.NaN
            if (h.ended || !away.isNaN()) return
        }
        if (pane == null && play == 0L) begin()
    }

    /** Takes a picture and puts the glass over it. */
    private fun begin() {
        val h = hinge ?: return
        val now = SystemClock.uptimeMillis()
        if (clock() || play == 0L && (!away.isNaN() || now < leave)) return
        if (now - asked < GAP) return
        // Lying flat or shut, with nothing to show yet.
        if (play == 0L && amount(h.angle()) <= 0.0f && now - h.moved > 400) return
        // Nearly done moving to that already.
        if (play == 0L && h.live && amount(h.angle()) < 0.2f && (if (inner) h.way > 0 else h.way < 0)) return
        asked = now
        val of = open(); val side = inner; val held = rot
        takeScreenshot(Display.DEFAULT_DISPLAY, work, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val s = runCatching { r.hardwareBuffer.use { b -> Bitmap.wrapHardwareBuffer(b, r.colorSpace)?.let { small(it, of, held) } } }.onFailure { Log.w(TAG, "glass", it) }.getOrNull()
                main.post {
                    Log.d(TAG, "glass picture ${s?.w}x${s?.h} after ${SystemClock.uptimeMillis() - now} ms")
                    val b = wm.maximumWindowMetrics.bounds
                    if (s != null && pane == null && side == inner && SystemClock.uptimeMillis() - opened < 1600 && tries < 3 && stale(s)) { tries++; Log.d(TAG, "glass picture is of the other screen still"); again(); return@post }
                    if (s != null && hinge != null && side == inner && held == rot && pane == null && s.w == b.width() && s.h == b.height()) { if (inner) lastInner = s else lastCover = s; show(s) }
                    else if (pane == null) again()
                }
            }
            // Such as when a banking app is open.
            override fun onFailure(code: Int) { Log.d(TAG, "glass no picture $code"); if (code != ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) main.post { again() } }
        })
    }
    /**
     * Right after switching, Android shows what was on the other screen until apps have drawn themselves anew. Told by the other
     * screen's picture showing in this one, or by a black strip where it doesn't reach. A mistake only means a later start.
     */
    private fun stale(s: Shot): Boolean {
        val w = s.across; val h = s.down
        fun light(p: Int) = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
        var strip = 0
        for (y in h / 10 until h step 3) for (x in w * 9 / 10 until w step 2) strip = maxOf(strip, light(s.at(x, y)))
        if (strip <= 2) return true
        val o = (if (inner) lastCover else lastInner)?.takeIf { it.rot == s.rot } ?: return false
        val across = minOf(w, o.across); val down = minOf(h, o.down)
        // Only what stands out counts, or any two dark pictures would be alike.
        var sum = 0L; var all = 0
        for (y in 0 until down step 3) for (x in 0 until across step 3) { sum += light(o.at(x, y)); all++ }
        val mean = (sum / all.coerceAtLeast(1)).toInt()
        fun same(dx: Int): Boolean {
            var hit = 0; var seen = 0
            for (y in h / 12 until down step 3) for (x in 0 until across step 3) {
                if (x + dx !in 0 until w) continue
                val c = light(o.at(x, y)); if (abs(c - mean) < 30) continue
                seen++; if (abs(c - light(s.at(x + dx, y))) < 22) hit++
            }
            return seen > 40 && hit > seen * 0.75f
        }
        return same(0) || w > o.across && same((w - o.across) / 2)
    }
    /** The screens were just being switched, or Android wants more time between pictures. */
    private fun again() { main.postDelayed({ val h = hinge; if (h != null && pane == null && SystemClock.uptimeMillis() - h.moved < 1200) begin() }, (asked + GAP - SystemClock.uptimeMillis()).coerceAtLeast(60)) }

    /** Null when there is nothing to see, as with apps that don't allow pictures. */
    private fun small(b: Bitmap, of: String?, rot: Int): Shot? {
        val all = b.copy(Bitmap.Config.ARGB_8888, false)
        fun less(from: Bitmap, by: Int) = Bitmap.createScaledBitmap(from, (from.width / by).coerceAtLeast(1), (from.height / by).coerceAtLeast(1), true)
        // Halving each time keeps small bright things from flickering.
        val mid = less(less(less(all, 2), 2), 2); val tiny = less(less(mid, 2), 2)
        var light = 0
        for (y in 0 until tiny.height) for (x in 0 until tiny.width) { val p = tiny.getPixel(x, y); if (Color.red(p) + Color.green(p) + Color.blue(p) > 12) light++ }
        if (light == 0) return null
        // Drawn from the graphics chip's own copy.
        return Shot(all.copy(Bitmap.Config.HARDWARE, false) ?: all, mid, tiny, b.width, b.height, of, rot)
    }

    @SuppressLint("RtlHardcoded")
    private fun show(s: Shot) {
        clear()
        if (clock() || play == 0L && !away.isNaN()) return
        val v = runCatching { Pane(ctx, s) }.onFailure { Log.w(TAG, "glass", it) }.getOrNull() ?: return
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            title = "FoldDock glass"; layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; fitInsetsTypes = 0; windowAnimations = 0
        }
        runCatching { wm.addView(v, lp); pane = v }.onFailure { Log.w(TAG, "glass", it) }
    }
    private fun clear() { pane?.let { runCatching { wm.removeViewImmediate(it) } }; pane = null }

    /** When the example started, or 0. */
    private var play = 0L
    /** Folds and unfolds on screen only, to see what it looks like. */
    fun play() {
        if (play > 0 || hinge == null) return
        play = SystemClock.uptimeMillis(); asked = 0; begin()
        main.postDelayed({ if (pane == null) play = 0 }, 1500)
    }
    private fun angle(): Float {
        if (play == 0L) return hinge?.angle() ?: Float.NaN
        val t = (SystemClock.uptimeMillis() - (pane?.born ?: play)) / 3200f
        val out = (1 - kotlin.math.cos(t.coerceIn(0f, 1f) * 2 * Math.PI.toFloat())) / 2
        if (t >= 1f) { play = 0; hinge?.let { it.jump(it.angle()) }; return if (inner) 180f else 0f }
        return if (inner) 180 - 92 * out else 82 * out
    }

    /** The glass itself, over everything and out of the way of touches. */
    private inner class Pane(c: Context, val s: Shot) : View(c), Choreographer.FrameCallback {
        /** All of it is worked out for the upright phone, and drawn turned. */
        private val w = s.uw; private val h = s.uh
        private val turned = s.turned()
        val born = SystemClock.uptimeMillis()
        private val look = RuntimeShader(FoldGlass.LOOK)
        private val paint = Paint().apply { shader = look }
        /** What the open screen showed last, to look through to from the cover. */
        private val beyond = if (inner) null else lastInner?.takeIf { it.of != null && it.of == s.of && it.rot == s.rot && it.fresh }
        /** The clock may come up on the cover, so there the glass only stays while the phone moves. */
        private val short = !inner && Prefs.of(c).getBoolean(DeskStand.KEY, false)
        private var now = 0f; private var part = 0f; private var seen = 1f; private var rest = 0L; private var touched = false; private var drew = -1f
        /** How fast it is being folded, in degrees a second. */
        private var pace = 0f; private var was = Float.NaN; private var last = 0L; private var tapped = 0L
        /** Where it was when it last really went on, and when that was. A hand that holds it moves it a little all the time. */
        private var mark = Float.NaN; private var went = born
        private var call = false; private var asked = 0L

        init {
            // From the picture to the upright phone, then to the size it has there.
            fun put(name: String, o: Shot, b: Bitmap, scale: Float, x: Float) = look.setInputShader(name, BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(Matrix().apply {
                    setScale(o.w / b.width.toFloat(), o.h / b.height.toFloat())
                    val up = Matrix(); o.turned().invert(up); postConcat(up); postScale(scale, scale); postTranslate(x, 0f)
                }) })
            listOf(s.all, s.mid, s.small).forEachIndexed { n, b -> put("a$n", s, b, 1f, 0f) }
            // As tall as the cover, with its middle at the hinge: the part of it that lies behind.
            (beyond ?: s).let { o -> listOf(o.all, o.mid, o.small).forEachIndexed { n, b ->
                if (o === s) put("b$n", s, b, 1f, 0f) else (h / o.uh.toFloat()).let { k -> put("b$n", o, b, k, -o.uw * k / 2) } } }
            val p = Prefs.of(c); val half = p.getString("glass_half", "left")
            look.setFloatUniform("size", w.toFloat(), h.toFloat())
            // The cover turns about its left edge, where the hinge is.
            look.setFloatUniform("hinge", if (inner) w / 2f else 0f)
            look.setFloatUniform("reach", if (inner) w / 2f else w.toFloat())
            look.setFloatUniform("eye", w / 2f)
            // Left and right as they are seen. Held sideways the halves are above each other, and it's the top one that comes down.
            look.setFloatUniform("moves", if (!inner || half == "both") 0f else when (s.rot) {
                Surface.ROTATION_90 -> 1f; Surface.ROTATION_270 -> -1f
                else -> (if (half == "right") 1f else -1f) * if (s.rot == Surface.ROTATION_180) -1 else 1
            })
            look.setFloatUniform("blur", w * (if (inner) 0.05f else 0.075f) * p.getInt("glass_blur", 100) / 100f)
            look.setFloatUniform("dim", (0.62f * p.getInt("glass_dim", 100) / 100f).coerceAtMost(0.95f))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); step(); Choreographer.getInstance().postFrameCallback(this) }
        override fun onDetachedFromWindow() { Choreographer.getInstance().removeFrameCallback(this); super.onDetachedFromWindow() }

        override fun doFrame(n: Long) {
            if (pane !== this) return
            if (step()) Choreographer.getInstance().postFrameCallback(this) else clear()
        }
        /** False once there is nothing left to show. */
        private fun step(): Boolean {
            val t = SystemClock.uptimeMillis(); val at = angle(); val a = amount(at)
            if (t > last) { if (!was.isNaN()) pace += (abs(at - was) * 1000 / (t - last) - pace) * 0.15f; was = at; last = t }
            // Eases in, unless this screen has only just come on.
            part = if (born - opened < 60) 1f else ((t - born) / 140f).coerceIn(0f, 1f)
            now = a * part
            // Held half open it stays, until the phone is used that way: touched, left like that for a while, or a desk clock, which the glass would cover.
            if (mark.isNaN() || abs(at - mark) > 6) { mark = at; went = t }
            val held = t - went
            if (t - asked > 250) { asked = t; call = calling() || leftOut() }
            // On the cover it is only for the way there. The phone may say late that it is shut, or never.
            val over = !inner && (held > 1500 || t - born > 6000)
            val still = play == 0L && (touched || held > 20_000 || DeskActivity.open || call || over || short && held > 500)
            if (play == 0L && over && !touched) leave = t + 3000
            if (play == 0L && away.isNaN() && (touched || held > 20_000)) away = at
            if (still) { if (rest == 0L) rest = t } else rest = 0
            seen = if (rest == 0L) (seen + 0.1f).coerceAtMost(1f) else (1 - (t - rest) / if (touched) 180f else 350f).coerceIn(0f, 1f)
            if (abs(now - drew) > 0.0008f || rest > 0 || seen < 1f) { drew = now; invalidate() }
            return seen > 0f && (a > 0.004f || t - born < 300 || play > 0)
        }

        /** Only tells that something underneath was touched. A hand that takes hold while folding doesn't count, unless it taps twice. */
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                val t = SystemClock.uptimeMillis()
                if (pace < 25 && t - born > 350 || t - tapped < 1200) touched = true
                tapped = t
            }
            return false
        }

        override fun onDraw(cv: Canvas) {
            look.setFloatUniform("amount", now)
            look.setFloatUniform("tilt", now * 0.95f)
            look.setFloatUniform("through", if (beyond == null) 0f else ((now - 0.12f) / 0.6f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) })
            // What is underneath may have changed since, so the last bit of the way is a fade.
            paint.alpha = (255 * seen * (now / 0.1f).coerceIn(0f, 1f)).toInt()
            cv.concat(turned)
            cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
    }

    /** What it knows about the hinge, for the settings. */
    val following get() = hinge?.live == true
    fun story() = hinge?.story().orEmpty()

    companion object {
        private const val TAG = "FoldDock"
        private const val LOCK = "lock"
        /** Android refuses a second picture within a third of a second. */
        private const val GAP = 345L
        var instance: GlassService? = null; private set
    }
}
