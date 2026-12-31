package app.folddock

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast

/**
 * The taskbar. An invisible strip along the bottom edge watches for a short upward swipe.
 *
 * Android reserves that edge for its own home gesture and no app can override it. When the system
 * claims a swipe the strip gets ACTION_CANCEL and recents opens briefly, even for a half swipe. If the
 * same app then regains focus it was a half swipe, so the taskbar is shown; if home or recents keeps
 * focus, it isn't. Swipes starting in the few dp above the reserved area belong to us entirely.
 */
@SuppressLint("ClickableViewAccessibility")
class TaskbarService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var ctx: Context
    private lateinit var wm: WindowManager
    private var strip: View? = null
    private var bar: LinearLayout? = null
    private var menu: View? = null
    private var panel: View? = null
    private var homes: Set<String> = emptySet()
    private var current: String? = null
    var front: String? = null; private set
    /** Packages, and splits as the key of their pair. The last used comes first. */
    private val recent = ArrayDeque<String>()
    private var tab: RowTab? = null
    private var tabMenu: View? = null
    private val onApps: () -> Unit = { if (bar != null && !Apps.dotsOnly) { hideBar(); showBar() } }

    override fun onServiceConnected() {
        instance = this
        Apps.start(this)
        Apps.observe(onApps)
        registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        })
        Prefs.of(this).registerOnSharedPreferenceChangeListener(this)
        rebuild()
        stand.sync()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        stand.stop()
        Apps.unobserve(onApps)
        runCatching { unregisterReceiver(screen) }
        Prefs.of(this).unregisterOnSharedPreferenceChangeListener(this)
        main.removeCallbacksAndMessages(null)
        if (::wm.isInitialized) { hidePanel(); hideBar(); slid(); dropStrip(); dropTab() }
        looker.shutdown()
        super.onDestroy()
    }

    /** Keeps the strip off the lock screen, where it would block the swipe to unlock. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF && ::wm.isInitialized) { hidePanel(); hideBar(); slid(); dropStrip(); dropTab(); main.removeCallbacks(keyboardCheck) } else homeChanged()
        }
    }
    private val locked get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onInterrupt() {}
    override fun onSharedPreferenceChanged(p: SharedPreferences?, k: String?) {
        if (k == DeskStand.KEY) stand.sync()
        if (k == null || k.startsWith("strip") || k.startsWith("taskbar") || k == "theme" || k.startsWith("bar_")) rebuild()
    }

    /** Fires on fold, unfold and rotation. */
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); if (::wm.isInitialized) rebuild() }

    private fun rebuild() {
        if (::wm.isInitialized) { hidePanel(); hideBar(); slid(); dropStrip(); dropTab() }
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        ctx = createDisplayContext(d).createWindowContext(LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        wm = ctx.getSystemService(WindowManager::class.java)
        Apps.start(this)
        homes = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.filter { it != "com.android.settings" }.toSet()
        homeChanged()
    }

    /** Another launcher's home screen is in front. */
    private var onHome = false
    val atHome get() = onHome
    private val stand by lazy { DeskStand(this) }
    /** The last window to open was that launcher's. */
    private var homeLast = false

    fun homeChanged() {
        if (!::wm.isInitialized) return
        typing = false
        main.post(rowNow)
        if (DeskActivity.open) { cancelPending(); hidePanel(); hideBar(); dropStrip() }
        else if (HomeActivity.visible) {
            cancelPending(); hideBar(); leaveSplit()
            // The dock stands in for the taskbar at home, unless it is hidden or the taskbar is wanted as well.
            if (Prefs.homeBar(ctx) && !HomeActivity.covered && Prefs.taskbarHere(ctx) && !locked) addStrip() else dropStrip()
        }
        else if (Prefs.taskbarHere(ctx) && !locked && !muted() && !(onHome && !Prefs.of(this).getBoolean("bar_on_home", true))) addStrip() else dropStrip()
    }
    /** In an app where the taskbar should stay away. */
    /** Packages of the apps on screen, both halves of a split. None on a home screen. */
    fun showing(): Set<String> = if (onHome || HomeActivity.visible) emptySet() else setOfNotNull(front) + split?.let { packages(it) }.orEmpty()
    private fun muted() = !onHome && front.let { it != null && it in Prefs.barOff(this) }

    /** Gestures that only the accessibility service is allowed to perform. */
    fun run(action: String) = performGlobalAction(when (action) {
        "lock" -> GLOBAL_ACTION_LOCK_SCREEN
        "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
        "recents" -> GLOBAL_ACTION_RECENTS
        "screenshot" -> GLOBAL_ACTION_TAKE_SCREENSHOT
        else -> GLOBAL_ACTION_NOTIFICATIONS
    })

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (e.className?.toString()?.contains("SoftInput") == true || pkg == keyboard()) { watchKeyboard(); return }
        val cls = e.className?.toString() ?: ""
        Log.d(TAG, "window $pkg $cls")
        if (!cls.startsWith("android.")) Panes.came[pkg] = SystemClock.uptimeMillis()
        if (pkg == packageName && cls != SettingsActivity::class.java.name) return
        if (pkg in homes || cls.contains("Recents")) {
            homeLast = pkg == homeNow() && !cls.contains("Recents")
            if (!cls.startsWith("android.")) dropTab()
            // Recents also opens mid-swipe. Keep the bar up and wait to see where focus lands.
            if (SystemClock.uptimeMillis() < armedUntil) { main.removeCallbacks(settle)
                // Recents is slow to come and go when it hasn't been used for a while.
                main.postDelayed(settle, if (backAt > 0 && SystemClock.uptimeMillis() - backAt < WARM_MS) SETTLE_MS else SLOW_SETTLE_MS) }
            // The system launcher also reports bare helper windows, some time after a swipe home. Only a real screen counts.
            // One that comes late, after the swipe has already ended back in the app.
            else if (bar != null && justBack()) homeLast = false
            else if (!cls.startsWith("android.")) { hideBar(); if (pkg == homeNow() && !cls.contains("Recents")) setHome(true) }
        } else if (HomeActivity.visible && cls.startsWith("android.")) {
            // A helper window of an app that is closing. Nobody went back to it.
        } else if (pkg != "com.android.systemui" && pkg != "android") {
            // Any app coming back this soon is the one the swipe began in. [front] can't tell: it is empty after a restart,
            // and may name a helper window that has since closed.
            val back = SystemClock.uptimeMillis() < armedUntil
            if (back) { backAt = SystemClock.uptimeMillis(); main.removeCallbacks(settle); armedUntil = 0; if (bar == null) showBar() else touchTimer() }
            // In split screen, the other app can report itself right after the first. Nobody went anywhere.
            else if (front != null && pkg != front && !justBack() && split?.let { packages(it) }.let { it == null || pkg !in it || front !in it }) { cancelPending(); hideBar() }
            val was = muted(); val new = pkg != front
            front = pkg; homeLast = false; setHome(false)
            if (muted() != was) homeChanged()
            // Screens can belong to helper packages; only real apps count as recent.
            if (Apps.byPackage(pkg) != null) {
                current = pkg
                if (split.let { it != null && pkg in packages(it) }) remember(split!!)
                // While one opens, apps of a split left earlier can flash by.
                else if (split != null && SystemClock.uptimeMillis() < splitUntil - 3000) Unit
                else { split = null; remember(pkg) }
            }
            if (new) look(900)
            main.removeCallbacks(rowNow); main.postDelayed(rowNow, 250)
        }
    }

    /** The launcher in charge. The phone's own one also draws Recents, so its windows alone don't mean home. */
    private fun homeNow() = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    private fun setHome(on: Boolean) { if (onHome != on) { onHome = on; if (on) leaveSplit(); homeChanged() } }

    // ---- Splits among the recent apps -----------------------------------------------------------------

    /** The split on screen, as the key of its pair. */
    private var split: String? = null
    /** It was just asked for, so its apps may not be there yet. */
    private var splitUntil = 0L
    /** The phone has shown this split in its list of windows, so it will also show when it ends. */
    private var splitSeen = false
    private fun packages(pair: String) = Pairs.item(pair).apps.mapNotNull { Apps[it]?.pkg }
    private fun leaveSplit() { if (SystemClock.uptimeMillis() > splitUntil) split = null }

    private fun remember(entry: String) {
        // The same apps together count once, whichever way they are split.
        if (Pairs.isKey(entry)) { val l = Pairs.item(entry).apps.toSet(); recent.removeAll { Pairs.isKey(it) && Pairs.item(it).apps.toSet() == l } }
        else recent.remove(entry)
        recent.addFirst(entry)
        while (recent.size > 12) recent.removeLast()
    }

    /** A split is opening. It stands in for its apps from here on. */
    fun splitting(i: Item) {
        val key = Pairs.key(i)
        splitUntil = SystemClock.uptimeMillis() + 7000
        enter(key); look(7500)
        dropTab(); if (ThreeRow.isRow(i)) main.postDelayed(rowNow, 1800)
    }

    // ---- Three in a row: the tab for the one that isn't on screen ----------------------------------------

    private val rowNow = Runnable { row() }
    private fun dropTab() { main.removeCallbacks(rowNow); tab?.hide(); tab = null; dropTabMenu() }
    private fun dropTabMenu() { tabMenu?.let { runCatching { wm.removeViewImmediate(it) } }; tabMenu = null }

    /** Shows the tab for as long as the row is what's on screen. */
    private fun row() {
        if (!::wm.isInitialized) return
        val i = split?.let { Pairs.item(it) }?.takeIf { ThreeRow.isRow(it) }
        if (i == null || !ThreeRow.on(this) || !ctx.isInner || HomeActivity.visible || DeskActivity.open || onHome || locked || i.apps.any { Apps[it] == null }) { dropTab(); return }
        val now = tab
        if (now != null && now.item.apps == i.apps) return
        dropTab()
        tab = RowTab(ctx, wm, i, { ThreeRow.open(this, ThreeRow.turn(i)) }, ::rowMenu).takeIf { it.show() }
        main.postDelayed(rowCheck, 5000)
    }
    /** A split can end without a word, such as by dragging its divider to the side. */
    private val rowCheck: Runnable = object : Runnable { override fun run() { main.removeCallbacks(this); if (tab != null) { if (SystemClock.uptimeMillis() > splitUntil) look(0); main.postDelayed(this, 5000) } } }

    @SuppressLint("RtlHardcoded")
    private fun rowMenu(t: RowTab) {
        dropTabMenu()
        val l = t.item.apps.mapNotNull { Apps[it] }
        if (l.size < 3) return
        val on = l.take(2)
        val acts = mutableListOf(Act(R.drawable.act_split, "Swap with ${l[1].label}") { ThreeRow.open(this, ThreeRow.turn(t.item)) })
        if (Panes.can(this, l)) acts += Act(R.drawable.act_all, "Show all three") { Pairs.open(this, Item(Item.PAIR, title = t.item.title, apps = t.item.apps).apply { way = "three" }) }
        acts += Act(R.drawable.act_remove, "Close the tab") { endRow(Item(Item.PAIR, apps = on.map { it.key }.toMutableList()).apply { way = "columns" }) }
        val box = FrameLayout(ctx).apply { setOnClickListener { dropTabMenu() } }
        val m = actMenuView(ctx, t.app?.label ?: "", acts, emptyList()) { dropTabMenu() }
        box.addView(m, FrameLayout.LayoutParams(ctx.dp(270), -2, Gravity.TOP or Gravity.RIGHT).apply { rightMargin = ctx.dp(42) })
        m.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.translationY = (t.middle - v.height / 2f).coerceIn(ctx.dp(24).toFloat(), (box.height - v.height - ctx.dp(24)).coerceAtLeast(ctx.dp(24)).toFloat()) }
        val lp = params(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.FLAG_NOT_FOCUSABLE).apply { title = "FoldDock row menu" }
        if (runCatching { wm.addView(box, lp) }.isSuccess) tabMenu = box
    }
    /** The row is over. [to] is what stays on screen. */
    private fun endRow(to: Item) {
        enter(Pairs.key(to))
        dropTab()
    }
    /** The two apps on screen, if a third can join them. */
    private fun two() = split?.takeIf { ctx.isInner && ThreeRow.on(this) }?.let { Pairs.item(it) }?.takeIf { it.apps.size == 2 && it.way !in setOf("rows", "beside", "above") }
    private fun joinRow(i: Item, a: AppInfo) {
        enter(Pairs.key(Item(Item.PAIR, apps = (i.apps + a.key).toMutableList()).apply { way = ThreeRow.WAY }))
        row()
    }
    private fun enter(key: String) { split = key; splitSeen = false; recent.removeAll(packages(key).toSet()); remember(key) }

    private val looker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val lookNow = Runnable {
        runCatching { looker.execute { val l = Panes.now()?.filter { it.split }; main.post { if (instance === this && l != null) seen(l) } } }
    }
    /** Checks for splits opened some other way, where the phone has been set up to tell. */
    private fun look(wait: Long) { if (Panes.ready(this)) { main.removeCallbacks(lookNow); main.postDelayed(lookNow, wait) } }

    /** An app may be showing a page of another, such as a sign-in. The one it all began with is what was opened. */
    private fun appOf(p: Panes.Pane) = p.all.reversed().firstNotNullOfOrNull { Apps.byPackage(it) }

    private fun seen(panes: List<Panes.Pane>) {
        // Still on its way into one.
        if (panes.any { it.pkg == packageName }) return
        val was = split
        val here = panes.mapNotNull { p -> appOf(p)?.let { it to p } }.distinctBy { it.first.key }
        val apps = here.map { it.first }
        if (apps.size < 2 || HomeActivity.visible) {
            // Not seeing a split that was just opened from here says more about the looking.
            if (SystemClock.uptimeMillis() < splitUntil || split != null && !splitSeen) return
            split = null
            if (was != null && current != null && !HomeActivity.visible && !onHome) remember(current!!)
        } else {
            val keys = apps.map { it.key }
            // One opened as a pair keeps its name, and any app floating over it.
            if (was != null && Pairs.item(was).apps.containsAll(keys)) { splitSeen = true; return }
            val (order, way) = Panes.shape(here.map { it.second })
            val known = recent.firstOrNull { Pairs.isKey(it) && Pairs.item(it).apps.toSet() == keys.toSet() }
            enter(Pairs.key(Item(Item.PAIR, title = known?.let { Pairs.item(it).title }.orEmpty(),
                apps = order.map { p -> here.first { it.second === p }.first.key }.toMutableList()).apply { this.way = way }))
            splitSeen = true
        }
        if (split != was) row()
        // The bar may have opened on what was true before.
        if (split != was && bar != null && menu == null && dropZones == null) { hideBar(); showBar() }
    }

    // ---- Keyboard: give its bottom row back ---------------------------------------------------------

    private var typing = false
    private fun keyboard() = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    /** Opening the keyboard sends an event but closing it doesn't, so check now and then while it is up. */
    private val keyboardCheck = object : Runnable {
        override fun run() {
            val now = wm.maximumWindowMetrics.windowInsets.isVisible(WindowInsets.Type.ime())
            if (now != typing) { typing = now; if (now) hideBar(); resizeStrip() }
            // One at a time: opening the keyboard asks twice.
            if (now) { main.removeCallbacks(this); main.postDelayed(this, 400) }
        }
    }
    private fun watchKeyboard() {
        main.removeCallbacks(keyboardCheck)
        main.postDelayed(keyboardCheck, 60); main.postDelayed(keyboardCheck, 450)
    }

    private fun resizeStrip() {
        val v = strip ?: return
        val lp = v.layoutParams as LayoutParams
        lp.height = stripHeight().coerceAtLeast(1)
        runCatching { wm.updateViewLayout(v, lp) }
    }

    // ---- Bottom edge strip ---------------------------------------------------------------------

    private fun params(w: Int, h: Int, flags: Int) = LayoutParams(w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    private fun insets() = wm.maximumWindowMetrics.windowInsets
    private fun reserved() = insets().getInsetsIgnoringVisibility(WindowInsets.Type.mandatorySystemGestures()).bottom
    private fun stripHeight() = reserved() + if (typing) 0 else ctx.dp(Prefs.stripExtra(ctx))

    private fun dropStrip() { strip?.let { runCatching { wm.removeViewImmediate(it) } }; strip = null }

    private fun addStrip() {
        if (strip != null) return
        val v = View(ctx)
        val width = wm.maximumWindowMetrics.bounds.width() * Prefs.stripWidth(ctx) / 100
        val lp = params(if (Prefs.stripWidth(ctx) >= 100) LayoutParams.MATCH_PARENT else width, stripHeight().coerceAtLeast(1), LayoutParams.FLAG_NOT_FOCUSABLE)
        lp.title = "FoldDock edge"
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var x = 0f; var y = 0f; var top = 0f; var t = 0L
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY; top = y; t = e.eventTime; armedUntil = 0; main.removeCallbacks(settle)
                    if (SystemClock.uptimeMillis() > splitUntil) look(0) }
                MotionEvent.ACTION_MOVE -> {
                    top = minOf(top, e.rawY)
                    if (bar == null && !again() && y - e.rawY > ctx.dp(20)) { v.performHapticFeedback(HapticFeedbackConstants.GESTURE_START); showBar() }
                }
                MotionEvent.ACTION_UP -> {
                    Log.d(TAG, "up dy=${y - e.rawY}")
                    val up = y - e.rawY
                    val screen = wm.maximumWindowMetrics.bounds.height()
                    when {
                        // Swiping up again while the bar is showing goes home, as on Samsung.
                        up > screen * 0.3f || again() && up > ctx.dp(40) -> { hideBar(); performGlobalAction(GLOBAL_ACTION_HOME) }
                        up > ctx.dp(16) && !again() -> showBar()
                        Math.abs(up) < slop && Math.abs(e.rawX - x) < slop -> passThrough(v, lp, x, y, e.eventTime - t)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    Log.d(TAG, "cancel dy=${y - e.rawY}")
                    // The system took the swipe. Show the bar while it is still going, like One UI; it goes
                    // away again if this ends at home or recents. Sideways swipes switch apps, so skip those.
                    if (y - top >= Math.abs(e.rawX - x) && !again()) {
                        armedUntil = SystemClock.uptimeMillis() + ARMED_MS
                        v.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        showBar()
                        // The launcher can report itself before this cancel arrives, with nothing afterwards to hide the bar.
                        if (!onHome) main.postDelayed({ if (homeLast && !onHome) { ended(); setHome(true) } }, 900)
                    }
                }
            }
            true
        }
        strip = v
        runCatching { wm.addView(v, lp) }.onFailure { strip = null; Log.w(TAG, "strip", it) }
    }

    private var armedUntil = 0L
    /** When a swipe last ended back in its app. */
    private var backAt = 0L
    private var dismissedAt = 0L
    /** True when this touch is also what closed an open taskbar. */
    private fun again() = SystemClock.uptimeMillis() - dismissedAt < 1500
    private fun justBack() = backAt > 0 && SystemClock.uptimeMillis() - backAt < 1500
    /** The swipe ended in recents, not back in the app. */
    private fun ended() { armedUntil = 0; hideBar() }
    /**
     * No app has said that it is back. After recents that's right, but apps in split screen often don't say so, so look at what
     * is in front. Where the phone won't tell, a split gets the benefit of the doubt: a touch closes the bar anyway.
     */
    private val settle: Runnable = Runnable {
        val swipe = armedUntil
        fun decide(app: Boolean) {
            // The swipe was settled some other way by now.
            if (instance !== this || armedUntil != swipe) return
            Log.d(TAG, "nobody came back, app in front=$app split=${split != null}")
            if (app) { armedUntil = 0; backAt = SystemClock.uptimeMillis(); touchTimer() } else ended()
        }
        val guess = split != null
        if (!Panes.ready(this)) decide(guess)
        else runCatching { looker.execute { val p = Panes.front(); main.post { decide(if (p == null) guess else p !in homes && p != packageName) } } }.onFailure { decide(guess) }
    }
    private fun cancelPending() { armedUntil = 0; main.removeCallbacks(settle) }

    /** Hands taps back to the app underneath, so its bottom row of buttons still works. */
    private fun passThrough(v: View, lp: LayoutParams, x: Float, y: Float, held: Long) {
        lp.flags = lp.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(v, lp) }
        val restore = Runnable {
            lp.flags = lp.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (strip === v) runCatching { wm.updateViewLayout(v, lp) }
        }
        main.postDelayed({
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(
                Path().apply { moveTo(x, y) }, 0, held.coerceIn(40, 1500))).build()
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { main.post(restore) }
                override fun onCancelled(d: GestureDescription?) { main.post(restore) }
            }, main)
            if (!ok) restore.run()
        }, 32)
    }

    // ---- The bar -------------------------------------------------------------------------------

    private val autoHide = Runnable { slideBar() }
    private fun touchTimer() {
        main.removeCallbacks(autoHide)
        val s = Prefs.autoHide(ctx)
        if (s > 0) main.postDelayed(autoHide, s * 1000L)
    }

    /** The bar on its way off the screen. It no longer counts as open, and touches go through it. */
    private var sliding: View? = null
    private fun slid() { sliding?.let { runCatching { wm.removeViewImmediate(it) } }; sliding = null }

    /** Closes the bar by sliding it off the bottom of the screen. */
    private fun slideBar() {
        val b = bar ?: return hideBar()
        slid(); bar = null; hideBar(); sliding = b
        val lp = b.layoutParams as LayoutParams
        lp.flags = lp.flags and LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH.inv() or LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(b, lp) }
        for (n in 0 until b.childCount) b.getChildAt(n).animate().translationY(b.height.toFloat()).setDuration(220)
            .setInterpolator(android.view.animation.AccelerateInterpolator()).start()
        // Timed here, since an animation's own end never comes if the screen turns off.
        main.postDelayed({ if (sliding === b) slid() }, 240)
    }

    private fun hideBar() {
        dropZonesGone()
        main.removeCallbacks(autoHide)
        bar?.let { runCatching { wm.removeViewImmediate(it) } }
        bar = null; menu = null
        Widgets.leave(this, this)
    }

    /** The second page's widget. The home screen's own copy is refreshed when it next shows. */
    private fun barWidget(id: Int): View? {
        val info = android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return null
        Widgets.listen(this, this); Widgets.borrowed = true
        return runCatching { Widgets.host(this).createView(ctx, id, info) }.getOrNull()
    }

    private fun showBar() {
        if (bar != null || panel != null || !Apps.loaded) return
        slid(); AutoBackup.maybe(this)
        val pal = Palette(ctx)
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        val most0 = if (ctx.isInner) 48f else 42f
        var size = most0; var gap = 5f
        val apps = Prefs.of(ctx).getBoolean("bar_apps", true)
        val select = AiSelect.button(ctx)
        val tools = (if (apps) 1 else 0) + if (select) 1 else 0
        /** Makes everything on a page small enough for [n] icons to fit without scrolling, down to a size that can still be tapped. */
        fun fit(n: Int, line: Boolean = false) {
            val room = wm.maximumWindowMetrics.bounds.width() / ctx.resources.displayMetrics.density - 32 - 28 - 4 -
                (if (tools > 0) 8 + 52 + 44 * (tools - 1) else 0) - if (line) 13 else 0
            val each = room / n.coerceAtLeast(1)
            gap = if (each >= most0 + 10) 5f else if (each >= 40) 3f else 2f
            size = (each - 2 * gap).coerceIn(28f, most0)
        }
        fun cell(v: View) = row.addView(v, LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size)).apply { marginStart = ctx.dp(gap); marginEnd = ctx.dp(gap) })

        // The bar goes first, so that it isn't in the picture.
        fun aiSelect() { hideBar(); main.postDelayed({ if (!AiSelect.open(ctx)) AiSelect.sorry(ctx) }, 350) }
        val all = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_apps); setColorFilter(pal.accent); contentDescription = "All apps"
            setOnClickListener { hideBar(); showPanel() }
            // Once the finger lifts, or its touch would land in AI Select.
            if (AiSelect.hold(ctx)) {
                var held = false
                setOnLongClickListener { held = true; main.removeCallbacks(autoHide); true }
                setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) held = false
                    else if (held && e.actionMasked == MotionEvent.ACTION_UP) { held = false; main.post { aiSelect() } }
                    false
                }
            }
        }
        val ai = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_select); setColorFilter(pal.accent); contentDescription = "AI Select"
            setOnClickListener { aiSelect() }
        }
        val layout = Layout(ctx)
        val pinned = layout.dockItems
        val second = if (Prefs.twoBars(ctx)) layout.bar(Item.DOCK2) else emptyList()
        fun put(l: List<Item>) = l.forEach { i ->
            if (i.type == Item.WIDGET) { barWidget(i.widget)?.let { row.addView(it, LinearLayout.LayoutParams(
                minOf(ctx.dp(400), wm.maximumWindowMetrics.bounds.width() - ctx.dp(130)), ctx.dp(84))) }; return@forEach }
            if (i.type == Item.FOLDER) cell(ImageView(ctx).apply {
                setImageBitmap(folderBitmap(ctx, i.apps, tile = false)); contentDescription = i.title.ifEmpty { "Folder" }
                setOnClickListener { showMenu(i.apps.mapNotNull { Apps[it] }.map { a -> a.label to { open(a, this) } }) }
            }) else if (i.type == Item.PAIR) cell(ImageView(ctx).apply {
                setImageBitmap(Pairs.icon(ctx, i)); contentDescription = Pairs.name(i)
                setOnClickListener { hideBar(); Pairs.open(this@TaskbarService, i) }
            }) else Apps[i.key]?.let { cell(appIcon(it)) }
        }
        val pins = (pinned + second).mapNotNull { Apps[it.key]?.pkg }.toSet()
        // The cover screen is too narrow for recent apps beside the pinned ones, so they get a page of their own.
        val apart = !ctx.isInner && Prefs.of(ctx).getBoolean("recents_page", true)
        val most = Prefs.recents(ctx)
        val pairs = (pinned + second).filter { it.type == Item.PAIR }.map { it.apps.toSet() }
        // A split is listed even while it is on screen.
        val rec = recent.filter { if (Pairs.isKey(it)) Pairs.item(it).apps.toSet() !in pairs else it !in pins && !(apart && split == null && it == current) }
            .mapNotNull { if (Pairs.isKey(it)) Apps[it] else Apps.byPackage(it) }.take(if (apart && most > 0) maxOf(most, 5) else most)
        val pages = mutableListOf({
            fit(pinned.size + if (apart) 0 else rec.size, !apart && rec.isNotEmpty())
            put(pinned)
            if (rec.isNotEmpty() && !apart) {
                row.addView(View(ctx).apply { setBackgroundColor(pal.faint); alpha = 0.4f },
                    LinearLayout.LayoutParams(ctx.dp(1), ctx.dp(28)).apply { marginStart = ctx.dp(6); marginEnd = ctx.dp(6) })
                rec.forEach { cell(appIcon(it)) }
            }
        })
        if (apart && rec.isNotEmpty()) pages += { fit(rec.size); rec.forEach { cell(appIcon(it)) } }
        if (second.isNotEmpty()) pages += { fit(second.size); put(second) }
        val dots = PageDots(ctx, pal.text, pal.accent).apply { fades = true; count = pages.size }
        fun show(page: Int) { row.removeAllViews(); dots.current = page; pages[page]() }
        // Always opens on the apps, whichever page was used last.
        show(0)
        val scroll = HorizontalScrollView(ctx)

        val box = object : LinearLayout(ctx) {
            private var y0 = 0f
            private var leaving = false
            private var x0 = 0f
            private var turned = false
            /** Swipes scroll a long row first, and turn the page from its end. */
            private var ends = false to false
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_OUTSIDE -> { dismissedAt = SystemClock.uptimeMillis(); post { if (bar === this) slideBar() }; return true }
                    MotionEvent.ACTION_DOWN -> { y0 = e.rawY; leaving = false; touchTimer()
                        x0 = e.rawX; turned = false; ends = !scroll.canScrollHorizontally(-1) to !scroll.canScrollHorizontally(1) }
                    MotionEvent.ACTION_MOVE -> if (turned) return true
                    else if (!leaving && dots.count > 1 && menu == null && dropZones == null && Math.abs(e.rawX - x0) > dp(32) && Math.abs(e.rawX - x0) > 2 * Math.abs(e.rawY - y0)
                        && (if (e.rawX < x0) ends.second else ends.first)) {
                        turned = true; touchTimer()
                        val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(c); c.recycle()
                        val on = e.rawX < x0
                        val to = (dots.current + if (on) 1 else -1).coerceIn(0, dots.count - 1)
                        if (to != dots.current) post {
                            show(to); scroll.scrollTo(0, 0)
                            row.translationX = dp(if (on) 60 else -60).toFloat(); row.alpha = 0f
                            row.animate().translationX(0f).alpha(1f).setDuration(160).start()
                        }
                        return true
                    } else if (!leaving && y0 - e.rawY > dp(48) && menu == null && dropZones == null) {
                        // A plain swipe up over the bar is the home gesture.
                        leaving = true
                        val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(c); c.recycle()
                        return true
                    } else if (leaving) return true
                    else if (e.rawY - y0 > dp(28) && menu == null && dropZones == null) {
                        // The bar is still there when the finger lifts, which mustn't count as a tap.
                        turned = true
                        val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(c); c.recycle()
                        post { if (bar === this) slideBar() }
                        return true
                    }
                    MotionEvent.ACTION_UP -> if (turned) return true else if (leaving || y0 - e.rawY > dp(48) && menu == null && dropZones == null) {
                        if (!leaving) { e.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(e) }
                        post { hideBar(); performGlobalAction(GLOBAL_ACTION_HOME) }
                        return true
                    }
                }
                return super.dispatchTouchEvent(e)
            }
        }.apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), dp(12), dp(16), dp(16)); clipToPadding = false }
        scroll.apply {
            isHorizontalScrollBarEnabled = false; clipToOutline = true
            frost(this, 34); addView(row)
        }
        val line = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; clipToPadding = false; clipChildren = false }
        // The buttons share one round piece of glass, a little closer together than they'd be apart.
        if (tools > 0) line.addView(LinearLayout(ctx).apply {
            frost(this, 30)
            val both = tools > 1
            if (apps) { all.setPadding(dp(14), dp(14), dp(if (both) 8 else 14), dp(14)); addView(all, LinearLayout.LayoutParams(ctx.dp(if (both) 46 else 52), ctx.dp(52))) }
            if (select) { ai.setPadding(dp(if (both) 12 else 14), dp(14), dp(14), dp(14)); addView(ai, LinearLayout.LayoutParams(ctx.dp(if (both) 50 else 52), ctx.dp(52))) }
        }, LinearLayout.LayoutParams(-2, ctx.dp(52)).apply { marginEnd = ctx.dp(8) })
        // The dots sit inside the bar, or they'd be lost over the app behind it.
        line.addView(FrameLayout(ctx).apply {
            addView(scroll); addView(dots, FrameLayout.LayoutParams(ctx.dp(60), ctx.dp(9), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }, LinearLayout.LayoutParams(-2, -2))
        box.clipChildren = false
        box.addView(line, LinearLayout.LayoutParams(-2, -2))
        barLine = line
        val lp = params(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        lp.y = 0; lp.title = "FoldDock taskbar"
        // A menu of another height resizes this window. Android would slide it to its new place, taking the bar along.
        if (android.os.Build.VERSION.SDK_INT >= 34) lp.setCanPlayMoveAnimation(false)
        if (runCatching { wm.addView(box, lp) }.isFailure) return
        bar = box
        line.translationY = ctx.dp(24).toFloat(); line.alpha = 0f
        line.animate().translationY(0f).alpha(1f).setDuration(170).start()
        touchTimer()
    }

    private fun appIcon(a: AppInfo) = IconView(ctx, ctx.dp(if (ctx.isInner) 48 else 42), false, false).apply {
        bind(a.label, a.icon, listOf(a), true)
        setOnClickListener { open(a, this) }
        setOnLongClickListener { appMenu(a); if (!a.pin && a.pair.isEmpty()) dragOut(this, a) { bar }; true }
    }

    private fun appMenu(a: AppInfo) {
        val pinned = Layout(ctx).let { it.dockItems + it.bar(Item.DOCK2) }.any { it.key == a.key }
        if (a.pair.isNotEmpty()) {
            val i = Pairs.item(a.key)
            val acts = mutableListOf(Act(R.drawable.act_pin, "Pin") { pin(i) })
            if (!Prefs.locked(this)) acts += Act(R.drawable.act_add, "Add to Home") {
                Layout(ctx).run { placeAnywhere(i, home); save() }
                Toast.makeText(this, "Added to your home screen", Toast.LENGTH_SHORT).show()
            }
            showMenu(appMenuView(ctx, null, acts, a.label) { hideBar() }, ctx.dp(250)); return
        }
        if (a.pin) { showMenu(appMenuView(ctx, a, listOf(Act(R.drawable.act_remove, "Unpin") { togglePin(a) })) { hideBar() }, ctx.dp(250)); return }
        showMenu(appMenuView(ctx, a, listOf(
            Act(R.drawable.act_split, "Split view") { split(a, false) },
            Act(R.drawable.act_popup, "Pop-up") { Apps.launchPopup(this, a) },
            *(two()?.takeIf { a.key !in it.apps && a.user == Process.myUserHandle() }?.let { i -> arrayOf(Act(R.drawable.act_pair, "Third app") { joinRow(i, a) }) } ?: emptyArray()),
            Act(if (pinned) R.drawable.act_remove else R.drawable.act_pin, if (pinned) "Unpin" else "Pin") { togglePin(a) },
        )) { hideBar(); hidePanel() }, ctx.dp(290))
    }

    /** Splits the open app with [a], which goes left/top when [first]. */
    private fun split(a: AppInfo, first: Boolean) {
        val now = current?.let { Apps.byPackage(it) }
        if (now == null || a.user != Process.myUserHandle()) Apps.launch(this, a)
        else if (first) Apps.launchSplit(this, a, now) else Apps.launchSplit(this, now, a)
    }

    /** Adds [a] to the [two] apps on screen, sharing one's half with it. What came of it is read from the screen after. */
    private fun join(two: List<AppInfo>?, a: AppInfo, at: Int) {
        if (two != null && split?.let { ThreeRow.isRow(Pairs.item(it)) } == true)
            endRow(Item(Item.PAIR, apps = two.map { it.key }.toMutableList()).apply { way = "columns" })
        Usage.count(this, a)
        Panes.add(a, at) { ok -> if (ok) look(800) else Apps.launchPopup(this, a) }
    }

    private fun togglePin(a: AppInfo) {
        val l = Layout(ctx)
        val old = (l.dockItems + l.bar(Item.DOCK2)).firstOrNull { it.key == a.key }
        if (old == null) { pin(Item(Item.APP, key = a.key)); return }
        l.items -= old; l.tidy(); l.save(); hideBar(); showBar()
    }
    private fun pin(i: Item) {
        val l = Layout(ctx)
        // When the first page is full, the second takes over.
        if (!l.dockInsert(i, l.dock) && !(Prefs.twoBars(ctx) && l.dockInsert(i, l.dock, Item.DOCK2))) {
            Toast.makeText(this, "The taskbar is full", Toast.LENGTH_SHORT).show(); return
        }
        l.tidy(); l.save(); hideBar(); showBar()
    }

    /**
     * After a long press, dragging the icon out shows One UI style drop areas: a side for split view,
     * the middle for a pop-up. Touches keep going to the window the press began in, so that window
     * has to stay until the finger lifts. The taskbar stays visible; the all-apps panel is made clear.
     */
    private fun dragOut(v: View, a: AppInfo, window: () -> View?) {
        if (a.user != Process.myUserHandle()) return
        v.parent?.requestDisallowInterceptTouchEvent(true)
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var x = Float.NaN; var y = 0f
        var zones: DropZones? = null
        // The two apps side by side that this one can join, from left to right.
        var beside: List<AppInfo>? = null
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (x.isNaN()) { x = e.rawX; y = e.rawY }
                    if (zones == null && (Math.abs(e.rawX - x) > slop || Math.abs(e.rawY - y) > slop)) {
                        main.removeCallbacks(autoHide)
                        val screen = wm.maximumWindowMetrics.bounds
                        val barTop = if (bar == null) screen.height() - ctx.dp(84f)
                            else IntArray(2).also { barLine?.getLocationOnScreen(it) }[1]
                        val z = DropZones(ctx, a.icon, barTop.toFloat())
                        val lp = params(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE)
                        lp.title = "FoldDock drop areas"
                        if (runCatching { wm.addView(z, lp) }.isSuccess) {
                            zones = z; dropZones = z
                            if (ctx.isInner && Panes.joins(this, a)) runCatching { looker.execute {
                                val l = Panes.now()?.filter { it.split }?.let { Panes.shape(it) }?.takeIf { it.first.size == 2 && it.second == "columns" }?.first
                                main.post {
                                    val apps = l?.mapNotNull { appOf(it) }
                                    if (dropZones === z && apps?.size == 2 && a.key !in apps.map { it.key }) { beside = apps; z.cut = l[1].at.left }
                                }
                            } }
                            if (panel != null) window()?.alpha = 0f
                            else { v.alpha = 0.3f; menu?.visibility = View.INVISIBLE }
                            v.performHapticFeedback(HapticFeedbackConstants.DRAG_START)
                        }
                    }
                    zones?.move(e.rawX, e.rawY)
                    zones != null
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.setOnTouchListener(null)
                    val z = zones
                    val dx = e.rawX; val dy = e.rawY
                    if (z != null) {
                        val where = if (e.actionMasked == MotionEvent.ACTION_UP) z.target else DropZones.NONE
                        // Let the press finish before its window goes away.
                        main.post {
                            dropZonesGone(); hideBar(); hidePanel()
                            when (where) {
                                DropZones.FIRST -> beside?.let { Apps.launchSplit(this, a, it[1]) } ?: split(a, true)
                                DropZones.SECOND -> beside?.let { Apps.launchSplit(this, it[0], a) } ?: split(a, false)
                                DropZones.LEFT_TOP -> join(beside, a, Panes.LEFT + Panes.TOP)
                                DropZones.LEFT_BOTTOM -> join(beside, a, Panes.LEFT + Panes.BOTTOM)
                                DropZones.RIGHT_TOP -> join(beside, a, Panes.RIGHT + Panes.TOP)
                                DropZones.RIGHT_BOTTOM -> join(beside, a, Panes.RIGHT + Panes.BOTTOM)
                                DropZones.POPUP -> Apps.launchPopup(this, a, dx, dy)
                            }
                        }
                    }
                    z != null
                }
                else -> false
            }
        }
    }

    private var barLine: View? = null
    private var dropZones: View? = null
    private fun dropZonesGone() { dropZones?.let { runCatching { wm.removeViewImmediate(it) } }; dropZones = null }

    private fun open(a: AppInfo, v: View) { Apps.launch(this, a, v); hideBar(); hidePanel() }

    /** Menus live inside the bar's own window: popups can't attach to accessibility overlays reliably. */
    private fun showMenu(rows: List<Pair<String, () -> Unit>>) = showMenu(menuView(ctx, rows), -2)
    private fun showMenu(m: View, width: Int) {
        val b = bar ?: return
        val first = menu == null
        menu?.let { b.removeView(it) }
        menu = m.also { b.addView(it, 0, LinearLayout.LayoutParams(width, -2).apply { bottomMargin = ctx.dp(8) }) }
        if (first) { m.alpha = 0f; m.animate().alpha(1f).setDuration(120).start() }
        touchTimer()
    }

    // ---- All apps, over the current app ----------------------------------------------------------

    private fun hidePanel() { panel?.let { runCatching { wm.removeViewImmediate(it) } }; panel = null }

    private fun showPanel() {
        if (panel != null) return
        lateinit var drawer: DrawerView
        val frame = object : FrameLayout(ctx) {
            /** A finger beside the list, at the phone's own edge. The letters answer to it there too. */
            private var beside = false
            private var y0 = 0f; private var moved = false
            private fun side(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { beside = open == null && drawer.edgeAt(e.x - drawer.x, e.y - drawer.y); y0 = e.y; moved = false }
                if (!beside) return false
                if (Math.abs(e.y - y0) > ViewConfiguration.get(ctx).scaledTouchSlop) moved = true
                val up = e.actionMasked == MotionEvent.ACTION_UP; val over = up || e.actionMasked == MotionEvent.ACTION_CANCEL
                if (moved) drawer.brushBeside(e.x - drawer.x, e.y - drawer.y, over)
                if (over) { beside = false; if (up && !moved) post { hidePanel() } }
                return true
            }
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) goBack(); return true }
                return super.dispatchKeyEvent(e)
            }
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                val m = open
                if (e.actionMasked == MotionEvent.ACTION_DOWN && m != null) {
                    val r = android.graphics.Rect().also { m.getHitRect(it) }
                    if (!r.contains(e.x.toInt(), e.y.toInt())) { removeView(m); open = null; return true }
                }
                if (side(e)) return true
                return super.dispatchTouchEvent(e)
            }
            var open: View? = null
            private var backAt = 0L
            /** One press can arrive both as a key and as a back gesture. */
            private fun goBack() {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - backAt < 250) return
                backAt = now
                if (!drawer.closeFolder()) hidePanel()
            }
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(0) { goBack() }
            }
        }
        frame.setBackgroundColor(0x66000000)
        var chosen: View? = null
        frame.setOnClickListener { hidePanel() }
        drawer = DrawerView(ctx, onLaunch = { a, v -> open(a, v) },
            onLong = { a, v ->
                chosen?.let { frame.removeView(it) }
                val m = appMenuView(ctx, a, listOf(
                    Act(R.drawable.act_split, "Split view") { split(a, false) },
                    Act(R.drawable.act_popup, "Pop-up") { Apps.launchPopup(this, a) },
                    Act(R.drawable.act_pin, "Pin") { togglePin(a) },
                )) { hidePanel() }
                chosen = m; frame.open = m
                frame.addView(m, FrameLayout.LayoutParams(ctx.dp(290), -2, Gravity.CENTER))
                v.isPressed = false
                dragOut(v, a) { panel }
            },
            onPull = { dy, released, vel ->
                if (!released) drawer.translationY = dy
                else if (dy > drawer.height * 0.25f || vel > 1500) hidePanel()
                else drawer.animate().translationY(0f).setDuration(160).start()
            }, onLeave = { hidePanel() })
        val bars = insets().getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val b = wm.maximumWindowMetrics.bounds
        drawer.bottomInset(bars.bottom)
        frame.addView(drawer, FrameLayout.LayoutParams(
            if (ctx.isInner) (b.width() * 0.86f).toInt() else -1, (b.height() * 0.78f).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        val lp = params(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, 0)
        Prefs.blur(ctx).let { if (it > 0) { lp.flags = lp.flags or LayoutParams.FLAG_BLUR_BEHIND; lp.blurBehindRadius = it } }
        lp.title = "FoldDock apps"; lp.softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        if (runCatching { wm.addView(frame, lp) }.isFailure) return
        panel = frame
        drawer.translationY = b.height() * 0.4f
        drawer.animate().translationY(0f).setDuration(220).start()
    }

    companion object {
        private const val TAG = "FoldDock"
        /** Recents held this long means the swipe really was for recents. */
        private const val SETTLE_MS = 700L
        private const val SLOW_SETTLE_MS = 1300L
        private const val WARM_MS = 300_000L
        /** How long after a system-claimed swipe the app regaining focus still counts as a half swipe. */
        private const val ARMED_MS = 3000L
        var instance: TaskbarService? = null; private set

        /** Switched on in the phone's settings, which doesn't always mean that it runs. */
        fun on(c: Context) = Settings.Secure.getString(c.contentResolver, "enabled_accessibility_services").orEmpty()
            .split(':').any { android.content.ComponentName.unflattenFromString(it) == android.content.ComponentName(c, TaskbarService::class.java) }
        private fun alive() = runCatching { instance?.serviceInfo != null }.getOrDefault(false)
        /** Android sometimes leaves the switch on without starting the service, as after an update. Only the switch brings it back. */
        fun stuck(c: Context) = on(c) && !alive() && SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() > 5000
    }
}
