package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Point
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.AlarmClock
import android.text.format.DateFormat
import android.util.SizeF
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.window.OnBackInvokedDispatcher
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.ceil

@SuppressLint("SetTextI18n", "ClickableViewAccessibility", "NotifyDataSetChanged")
class HomeActivity : Activity() {
    private class Drag(val item: Item, val folder: Item?, val fresh: Boolean)

    private lateinit var layout: Layout
    private lateinit var root: Root
    private lateinit var column: LinearLayout
    private lateinit var pager: RecyclerView
    private lateinit var dots: PageDots
    private lateinit var dock: CellGrid
    private lateinit var barRow: View
    private lateinit var barDots: PageDots
    private lateinit var drawer: DrawerView
    private lateinit var remove: TextView
    private lateinit var host: AppWidgetHost
    private val main = Handler(Looper.getMainLooper())
    private val pages = PagesAdapter()
    private var popup: PopupWindow? = null
    private var folderPanel: View? = null
    private var folderGrid: SortGrid? = null
    /** The open folder an app is being dragged around in, until it is dragged out. */
    private var sorting: SortGrid? = null
    /** An app is being dragged around in the drawer. */
    private var carrying = false
    /** It was dragged out of a folder there. */
    private var carriedOut = false
    /** Where to take an app to put it on the home screen. */
    private lateinit var leave: TextView
    private var drawerOpen = false
    private var extraPage = false
    private var prefsSeen = ""
    private var pendingWidget = 0
    /** A widget already in the stack that the next picked one joins, or 0. */
    private var pendingStack = 0
    /** The next widget picked goes on the dock's second page. */
    private var pendingBar = false
    /** On screen, or behind something see-through. Changes at other times wait, so nothing is drawn for no one. */
    private var started = false
    private var stale = false
    private val onApps: () -> Unit = { if (Apps.dotsOnly) Unit else if (started) appsChanged() else stale = true }

    private var span = 1
    private var splitWith: AppInfo? = null
    /** The app picked next makes a pair with [splitWith] instead of opening beside it. */
    private var pairing = false

    /** Empty space beside and above the pages, when they don't fill the screen. */
    private val side get() = resources.displayMetrics.run {
        // Turned on its side, the inner screen keeps its pages about as wide as they were, or everything would be stretched.
        val most = if (wide && span == 1) minOf(widthPixels * Prefs.homeScale(this@HomeActivity), heightPixels * Prefs.homeScale(this@HomeActivity) * 1.05f)
            else widthPixels * Prefs.homeScale(this@HomeActivity)
        ((widthPixels - most) / 2 + own("side")).toInt().coerceAtLeast(0)
    }
    private val above get() = if (wide) own("top").coerceAtLeast(0) else dp(Prefs.edge(this, "top"))
    /** How much more space was asked for than the size alone gives. */
    private fun own(at: String) = dp(Prefs.edge(this, at) - Prefs.usualEdge(this, at))
    /** The inner screen, turned on its side. */
    private val wide get() = isInner && resources.displayMetrics.run { widthPixels > heightPixels }

    /**
     * How much shorter a page [height] pixels tall is than it would be upright. Sideways, widgets and folders are laid out at
     * their upright height and shrunk by this, so they keep their look instead of changing to fit.
     */
    private fun shrink(height: Float): Float {
        if (!wide || height <= 0) return 1f
        val more = resources.displayMetrics.run { widthPixels - heightPixels - dp(Prefs.edge(this@HomeActivity, "top")) + above }.toFloat()
        return (height / (height + more)).coerceIn(0.5f, 1f)
    }
    private fun fitted(v: View, i: Item): View = if (!wide || i.page < 0) v else
        Keep.Box(this, v, keeps = false) { _, h -> shrink(h * resources.displayMetrics.density * layout.rows / (trying?.trial?.takeIf { it.first === i }?.second ?: i.rect()).height()) }

    /** First home page on screen. With mirroring, a screenful holds two pages. */
    private val page get() = screenful * span
    private val screenful get() = (pager.layoutManager as LinearLayoutManager).let {
        it.findFirstCompletelyVisibleItemPosition().takeIf { p -> p >= 0 } ?: it.findFirstVisibleItemPosition().coerceAtLeast(0)
    }
    /** What the screen was like when this was last built. */
    private var screenSeen = ""
    private var innerSeen = false
    private fun screenNow() = resources.configuration.run { "$screenWidthDp $screenHeightDp $smallestScreenWidthDp $densityDpi" }

    /** Folding and unfolding. Handled here rather than by a restart, which phones may skip or put off. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); fitScreen() }
    private fun fitScreen() {
        // The other screen has sizes of its own.
        if (isInner != innerSeen && resize != null) endResize() else if (screenNow() != screenSeen) rebuild()
    }

    private fun prefsNow() = Prefs.of(this).all.filterKeys { !it.startsWith("n_") && !it.startsWith("layout_") && !it.startsWith("cat_") && !it.startsWith("own_") && !it.startsWith(SwipeUp.KEY) && it != "widget_snap" && !it.startsWith("home_") }.toSortedMap().toString()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setDecorFitsSystemWindows(false)
        pendingWidget = b?.getInt("w") ?: 0; pendingStack = b?.getInt("ws") ?: 0; pendingBar = b?.getBoolean("wb") ?: false
        prefsSeen = prefsNow(); screenSeen = screenNow(); innerSeen = isInner
        layout = Layout(this)
        span = Prefs.span(this)
        host = Widgets.host(this)
        build()
        Apps.start(this); FoldGlass.sync(this)
        Apps.observe(onApps)
        appsChanged()
        pager.scrollToPosition(layout.home / span)
        if (b == null && intent.getBooleanExtra("resize", false)) root.post { openResize() }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("w", pendingWidget); o.putInt("ws", pendingStack); o.putBoolean("wb", pendingBar) }
    override fun onStart() {
        super.onStart(); Widgets.listen(this, this)
        started = true; if (stale) appsChanged()
        Apps.icons.toList().forEach { it.redot(); if (it.dot) it.invalidate() }
        Prefs.of(this).registerOnSharedPreferenceChangeListener(onPrefs)
    }
    override fun onStop() { super.onStop(); started = false; forget(); AutoBackup.maybe(this); Pins.sweep(this); endResize(); Widgets.leave(this, this); closeDrawer(false); closeEdit()
        Prefs.of(this).unregisterOnSharedPreferenceChangeListener(onPrefs); main.removeCallbacks(sync) }
    private val stand by lazy { DeskStand(this) }
    override fun onUserInteraction() { super.onUserInteraction(); DeskStand.touched() }
    override fun onResume() {
        super.onResume()
        dots.wake(); if (TaskbarService.instance == null) stand.start()
        visible = true; covered = drawerOpen || edit != null; Apps.start(this); TaskbarService.instance?.homeChanged()
        catchUp()
        if (Widgets.borrowed) { Widgets.borrowed = false; renderBar() }
        WhatsNew.maybe(this)
        main.removeCallbacks(checkBar); main.postDelayed(checkBar, 6000); Repair.finish(this)
    }

    /** Says so when the taskbar has stopped behind our back. Once, until it has run again. */
    private val checkBar: Runnable = object : Runnable {
        override fun run() {
            if (!visible) return
            if (!TaskbarService.stuck(this@HomeActivity)) { told = false; return }
            if (Repair.can(this@HomeActivity)) {
                Repair.run(this@HomeActivity) { ok ->
                    if (!visible) Unit else if (ok) Toast.makeText(this@HomeActivity, "The taskbar had stopped, and works again", Toast.LENGTH_LONG).show() else this.run() }
                return
            }
            // Something else is open, so wait for a better moment.
            if (!hasWindowFocus() || drawerOpen || edit != null) { main.postDelayed(this, 6000); return }
            if (!told) { told = true; barStopped() }
        }
    }
    private fun barStopped() {
        android.app.AlertDialog.Builder(this).setTitle("The taskbar has stopped")
            .setMessage("Android has stopped FoldDock's taskbar service, though its switch is still on. The taskbar and some gestures won't work until you turn it off and on again.\n\nIn the next screen, open FoldDock taskbar. On Samsung phones it's under Installed apps.")
            .setPositiveButton("Open settings") { _, _ -> runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
            .setNegativeButton("Later", null).show()
    }

    /** Settings lie over the home screen, so changes made there show behind them straight away. */
    private val onPrefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!visible) { main.removeCallbacks(sync); main.postDelayed(sync, 120) }
    }
    private val sync = Runnable { if (!visible) catchUp() }

    private fun catchUp() {
        if (prefsNow() != prefsSeen || screenNow() != screenSeen) rebuild()
        else if (layout.stored != null && layout.stored != layoutSeen) {
            // The taskbar pinned or unpinned something.
            forget(); layout = Layout(this); appsChanged()
        }
    }
    private fun rebuild() {
        // Unfolding starts at the default page. Turning the phone stays where it was.
        val folded = isInner != innerSeen; val at = page
        prefsSeen = prefsNow(); screenSeen = screenNow(); innerSeen = isInner
        popup?.dismiss(); closeFrame(); closeEdit(); folderPanel = null; drawerOpen = false; splitWith = null; pairing = false; forget(); cover(false)
        pager.adapter = null; drawer.animate().cancel()
        layout = Layout(this); span = Prefs.span(this)
        build(); Apps.start(this); appsChanged()
        pager.scrollToPosition(((if (folded) layout.home else at) / span).coerceIn(0, pages.itemCount - 1))
        root.requestApplyInsets()
    }

    override fun onPause() { super.onPause(); stand.stop(); main.removeCallbacks(checkBar); popup?.dismiss(); closeFrame(); visible = false; TaskbarService.instance?.homeChanged() }
    override fun onDestroy() { Apps.unobserve(onApps); popup?.dismiss(); super.onDestroy() }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (WhatsNew.close(this)) return
        if (i.getBooleanExtra("resize", false)) { root.post { openResize() }; return }
        if (resize != null) { endResize(); return }
        if (picker?.isShowing == true) { picker?.cancel(); return }
        if (popup != null || frame != null || edit != null || folderPanel != null || drawerOpen) { drawer.select(null); drawer.closeFolder(); back() } else pager.smoothScrollToPosition(layout.home / span)
    }

    // ---- Resizing the home screen, from the settings ------------------------------------------------

    private var resize: Resize? = null
    private var resizeRoom = 0
    private val again = Runnable { if (resize != null) rebuild() }

    private fun openResize() {
        if (resize != null) return
        if (edit != null) closeEdit()
        closeFolder(); closeFrame(); popup?.dismiss(); if (drawerOpen) closeDrawer(false)
        resize = Resize(this, onChange = { onlySpace ->
            if (onlySpace) { space(); pager.children().forEach { it.setPadding(side, above, side, 0) } }
            // Icons are drawn anew for their size, so not at every step.
            else { main.removeCallbacks(again); main.postDelayed(again, 120) }
        }, onHeight = { resizeRoom = it; aside() }, onDone = {
            endResize(); startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "home").putExtra("resized", true))
        }).also { it.show() }
    }
    private fun endResize() {
        val r = resize ?: return
        resize = null; r.drop(); main.removeCallbacks(again); rebuild()
    }
    private fun ViewGroup.children() = (0 until childCount).map { getChildAt(it) }
    /** The empty space at the bottom; the pages have their own at the sides and top. */
    private fun space() = column.setPadding(insets.left, insets.top + dp(8), insets.right, insets.bottom + dp(Prefs.edge(this, "bottom")))

    /** Draws the home screen smaller above the sliders, with a line where the screen's edges are, so nothing is hidden. */
    private fun aside() {
        if (resize == null || root.height == 0) return
        val k = ((root.height - resizeRoom - insets.top - dp(8)) / root.height.toFloat()).coerceIn(0.4f, 1f)
        column.pivotX = root.width / 2f; column.pivotY = 0f
        column.scaleX = k; column.scaleY = k; column.translationY = insets.top.toFloat()
        column.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(30).toFloat(); setStroke(dp(2), 0x99FFFFFF.toInt()) }
    }

    private var layoutSeen: String? = null

    private fun back() {
        when {
            popup != null && frame == null -> popup?.dismiss()
            frame != null -> { popup?.dismiss(); closeFrame() }
            edit != null -> closeEdit()
            drawerOpen && drawer.folderOpen -> drawer.closeFolder()
            drawerOpen && drawer.selecting -> drawer.select(null)
            folderPanel != null -> closeFolder()
            drawerOpen -> closeDrawer(true)
        }
    }

    private fun appsChanged() {
        if (!Apps.loaded) return
        stale = false
        // A restored backup or the taskbar may have changed it since. What is here would otherwise be saved over that.
        if (layoutSeen != null && dragFrom == null && layout.stored.let { it != null && it != layoutSeen }) { forget(); layout = Layout(this) }
        if (layout.isNew) layout.seed()
        layout.tidy()
        val p = Prefs.of(this)
        val fresh = p.getStringSet("n_new", emptySet())!!.mapNotNull { Apps.byPackage(it) }
        if (fresh.isNotEmpty()) {
            p.edit().remove("n_new").apply()
            fresh.filter { a -> layout.items.none { it.key == a.key || a.key in it.apps } }
                .forEach { layout.placeAnywhere(Item(Item.APP, key = it.key), if (layout.pages > 1) 1 else 0) }
            layout.save()
        }
        render()
    }

    // ---- Building -------------------------------------------------------------------------

    private fun build() {
        root = Root(this)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        if (Prefs.of(this).getBoolean("glance", false)) column.addView(glance())
        pager = RecyclerView(this).apply {
            layoutManager = object : LinearLayoutManager(this@HomeActivity, HORIZONTAL, false) {
                // The pages either side are ready before a swipe starts. Building widgets during one makes it stall.
                override fun calculateExtraLayoutSpace(st: RecyclerView.State, extra: IntArray) { extra[0] = width; extra[1] = width }
            }
            adapter = pages
            itemAnimator = null
            setItemViewCacheSize(8)
            overScrollMode = View.OVER_SCROLL_NEVER
            PagerSnapHelper().attachToRecyclerView(this)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { dots.current = screenful; if (dx != 0) dots.wake() }
            })
        }
        column.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        dots = PageDots(this).apply { fades = true; stay = 3000L }
        column.addView(dots, LinearLayout.LayoutParams(-1, dp(20)))
        val pal = Palette(this)
        // The dock is the taskbar at rest: same apps, same order. The bar behind them only appears over other apps, unless asked for.
        val clear = Prefs.dockLook(this) != "bar"
        dock = CellGrid(this, 1, 1)
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_apps); setColorFilter(pal.accent); contentDescription = "All apps"
                frost(this, 30); setPadding(dp(14), dp(14), dp(14), dp(14))
                setOnClickListener { openDrawer() }
                if (AiSelect.hold(context)) setOnLongClickListener { act("ai_select"); true }
            }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(8) })
            if (clear || !Prefs.of(context).getBoolean("bar_apps", true)) getChildAt(0).visibility = View.GONE
            addView(FrameLayout(context).apply {
                if (!clear) frost(this, 33)
                setPadding(dp(10), dp(3), dp(10), dp(3))
                addView(dock, FrameLayout.LayoutParams(dp(60), dp(60)))
            })
        }
        if (Prefs.searchBar(this) != "off") column.addView(searchBar(),
            LinearLayout.LayoutParams(if (isInner) dp(460 * Prefs.homeScale(this)) else -1, dp(if (isInner) 50 else 54)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; val m = dp(18) + if (isInner) 0 else side; setMargins(m, dp(4), m, dp(if (Prefs.dockLook(this@HomeActivity) == "off") 24 else 10))
            })
        // Last, so it sits at the bottom edge where the taskbar shows in other apps.
        column.addView(bar, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; if (!Prefs.twoBars(this@HomeActivity)) bottomMargin = dp(8) })
        barRow = bar; barDots = PageDots(this).apply { fades = true }
        if (Prefs.twoBars(this)) column.addView(barDots, LinearLayout.LayoutParams(-1, dp(14)))
        if (Prefs.dockLook(this) == "off") { bar.visibility = View.GONE; barDots.visibility = View.GONE }

        remove = TextView(this).apply {
            text = "Remove"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text)
            background = rounded(pal.raised, dp(24).toFloat()); visibility = View.GONE
        }
        root.addView(remove, FrameLayout.LayoutParams(dp(160), dp(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        drawer = DrawerView(this,
            onLaunch = { a, v ->
                val first = splitWith
                if (first != null && pairing) {
                    if (a.key == first.key || a.user != Process.myUserHandle()) Toast.makeText(this, "Choose a different app", Toast.LENGTH_SHORT).show()
                    else { closeDrawer(true); addPair(first, a) }
                } else if (first != null) { closeDrawer(false); Apps.launchSplit(this, first, a) } else {
                    Apps.launch(this, a, v)
                    // Our own settings leave the home screen showing.
                    if (a.pkg == packageName) closeDrawer(true)
                }
            },
            onLong = { a, v -> appMenu(v, a, Item(Item.APP, key = a.key), null, fresh = true) },
            onPull = { dy, released, vel ->
                if (!released) drawer.translationY = dy
                else if (dy > drawer.height * 0.25f || vel > 1500) closeDrawer(true) else openDrawer()
            },
            onLeave = { closeDrawer(false) }, overWallpaper = true)
        drawer.onBatch = { prefsSeen = prefsNow() }
        // Choosing an app to split or pair with comes first.
        drawer.onSwipe = { a -> if (splitWith != null || SwipeUp.of(this, a) == null) null else ({ SwipeUp.go(this, a); closeDrawer(false) }) }
        drawer.onAddHome = { l ->
            l.forEach { a -> layout.placeAnywhere(Item(Item.APP, key = a.key), page) }
            closeDrawer(true); commit()
        }
        drawer.onFolder = { f, v ->
            // The home screen gets a copy, so changing either leaves the other alone.
            val item = Item(Item.FOLDER, title = f.name, apps = drawer.shownIn(f).toMutableList())
            val acts = drawer.folderActs(f).toMutableList()
            if (!Prefs.locked(this)) acts.add(0, Act(R.drawable.act_add, "Add to Home") { addToHome(item) })
            showMenu(v, appMenuView(this, null, acts, f.name) { popup?.dismiss() }, dp(290))
            trackDrag(v, item, null, true)
        }
        drawer.visibility = View.INVISIBLE
        root.addView(drawer, FrameLayout.LayoutParams(-1, -1))
        leave = TextView(this).apply {
            text = "Home screen"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text); elevation = dp(3).toFloat()
            background = rounded(pal.raised, dp(24).toFloat()); visibility = View.GONE
        }
        root.addView(leave, FrameLayout.LayoutParams(dp(180), dp(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        root.setOnApplyWindowInsetsListener { _, wi ->
            val i = wi.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            insets = i; space(); edit?.setPadding(i.left, i.top, i.right, i.bottom)
            for (v in listOf(remove, leave)) (v.layoutParams as FrameLayout.LayoutParams).topMargin = i.top + dp(8)
            if (Prefs.drawerDark(this)) drawer.topInset = i.top else (drawer.layoutParams as FrameLayout.LayoutParams).topMargin = i.top
            drawer.bottomInset(i.bottom)
            root.requestLayout(); if (resize != null) root.post { aside() }
            WindowInsets.CONSUMED
        }
        root.viewTreeObserver.addOnPreDrawListener { blur(); true }
        root.setOnDragListener { _, e -> onDrag(e) }
        setContentView(root)
        window.insetsController?.apply {
            systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (Prefs.of(this@HomeActivity).getBoolean("hide_status", false)) hide(WindowInsets.Type.statusBars()) else show(WindowInsets.Type.statusBars())
        }
    }

    private var insets = android.graphics.Insets.NONE

    /** Google or DuckDuckGo on the left; Samsung Finder, or our own app search, on the right. */
    private fun searchBar() = LinearLayout(this).apply {
        val tint = getColor(android.R.color.system_accent2_600)
        fun pill() = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            // Over Samsung's blur, less colour is enough to read by.
            val blurred = Prefs.blur(context) == 0 && Glass.put(this, Prefs.of(context).getInt("drawer_blur", 60) * 2, tint and 0xFFFFFF or (0x33 shl 24), dp(27).toFloat())
            background = rounded(tint and 0xFFFFFF or ((if (blurred) 0x59 else 0x99) shl 24), dp(27).toFloat()).apply { setStroke(dp(1), 0x40FFFFFF) }
        }
        fun button(icon: Int, label: String, go: () -> Unit) = ImageView(context).apply {
            setImageResource(icon); contentDescription = label; setPadding(dp(8), dp(14), dp(8), dp(14)); setOnClickListener { go() }
        }
        val s = dp(50)
        val show = Prefs.searchBar(context)
        if (show != "apps") addView(pill().apply {
            val duck = Prefs.duck(context)
            contentDescription = if (duck) "DuckDuckGo search" else "Google search"; setOnClickListener { act("web") }
            addView(TextView(context).apply {
                text = if (duck) "Duck" else "Google"; setTextColor(-1); setPadding(dp(20), 0, 0, 0); maxLines = 1; gravity = Gravity.CENTER_VERTICAL
                // Large text on a narrow screen shrinks rather than losing letters.
                setAutoSizeTextTypeUniformWithConfiguration(9, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(0, -1, 1f))
            val b = dp(if (resources.configuration.screenWidthDp < 380) 38 else 44)
            addView(button(R.drawable.ic_mic, "Voice search") { act("voice") }, LinearLayout.LayoutParams(b, s))
            addView(button(R.drawable.ic_lens, "Google Lens") { act("lens") }, LinearLayout.LayoutParams(b, s).apply { marginEnd = dp(4) })
        }, LinearLayout.LayoutParams(0, -1, 1.8f).apply { if (show == "both") marginEnd = dp(10) })
        val samsung = Prefs.of(context).getString("right_search", "finder") == "finder" && Actions.hasFinder(context)
        if (show != "google") addView(pill().apply {
            gravity = Gravity.CENTER; setOnClickListener { act(if (samsung) "finder" else "search") }
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_finder) }, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(TextView(context).apply {
                text = if (samsung) "Finder" else "Apps"; setTextColor(-1); setPadding(dp(8), 0, dp(2), 0); maxLines = 1
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f * minOf(resources.configuration.fontScale, 1f))
            })
        }, LinearLayout.LayoutParams(0, -1, 1f))
    }

    /** What lies left of the first page. Slides in from the left, like a page would. */
    private fun leftPage() = Actions.discover(this, android.app.ActivityOptions.makeCustomAnimation(this,
        R.anim.from_left, R.anim.to_right).toBundle())

    private fun act(name: String) {
        val ok: Boolean = when (name) {
            "web" -> if (Prefs.duck(this)) Actions.duck(this) else Actions.google(this)
            "google" -> Actions.google(this)
            "duck" -> Actions.duck(this)
            "voice" -> Actions.voice(this)
            "lens" -> Actions.lens(this)
            "ai_select" -> AiSelect.open(this) || return AiSelect.sorry(this)
            "finder" -> Actions.finder(this) || true.also { openDrawer(); drawer.showKeyboard() }
            "search" -> true.also { openDrawer(); drawer.showKeyboard() }
            "drawer" -> true.also { openDrawer() }
            "discover" -> leftPage()
            "clock" -> true.also { DeskActivity.show(this) }
            "none" -> true
            else -> if (name.startsWith("app:")) Apps[name.drop(4)]?.let { Apps.launch(this, it); true } ?: false
            else { if (TaskbarService.instance?.run(name) != true) { if (TaskbarService.stuck(this)) barStopped() else if (!TaskbarService.on(this)) needService() }; true }
        }
        if (!ok) Toast.makeText(this, "Nothing on this phone can open that", Toast.LENGTH_SHORT).show()
    }

    /** Pixel-style "at a glance" date and clock. */
    private fun glance() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(26) + side, dp(14), dp(26) + side, dp(10))
        fun clock(skeleton: String, size: Float) = TextClock(context).apply {
            val f = DateFormat.getBestDateTimePattern(resources.configuration.locales[0], skeleton)
            format12Hour = f; format24Hour = f
            textSize = size; setTextColor(-1)
            setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), 0x80000000.toInt())
        }
        addView(clock("EEEEMMMMd", 22f))
        addView(clock(if (DateFormat.is24HourFormat(context)) "Hm" else "hma", 15f))
        setOnClickListener {
            runCatching { startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    fun newWidget(): AppWidgetHostView = WidgetView(this)

    private fun render() {
        pages.notifyDataSetChanged()
        dots.count = pages.itemCount
        dots.current = screenful
        renderBar()
        layoutSeen = layout.stored
    }

    /** Which page of the dock is showing. */
    private var barPage = Item.DOCK

    private fun renderBar() {
        if (!Prefs.twoBars(this)) barPage = Item.DOCK
        val here = layout.bar(barPage)
        val widget = here.any { it.type == Item.WIDGET }
        val clear = Prefs.dockLook(this) != "bar"
        val room = resources.displayMetrics.widthPixels - dp(if (clear) 32 else 100)
        dock.cols = if (widget) 4 else here.size.coerceAtLeast(1)
        dock.layoutParams.width = if (widget) minOf(dp(400), room) else if (here.isEmpty() && barPage == Item.DOCK2) dp(260)
            else dock.cols * minOf(dp(if (clear) (100 * Prefs.homeScale(this)).toInt() else if (isInner) 66 else 60), room / dock.cols)
        // The same height on both pages, so nothing above jumps when they turn.
        dock.layoutParams.height = dp(if (Prefs.twoBars(this) && layout.bar(Item.DOCK2).any { it.type == Item.WIDGET }) 88 else 60)
        fill(dock, barPage)
        if (here.isEmpty() && barPage == Item.DOCK2) dock.addView(TextView(this).apply {
            text = "Drag apps here, or tap to add a widget"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(-1); tag = Item(Item.APP)
            background = rounded(0x40000000, dp(22).toFloat()); setOnClickListener { pendingStack = 0; pendingBar = true; pickWidget() }
        })
        barDots.count = if (Prefs.twoBars(this)) 2 else 1
        barDots.current = if (barPage == Item.DOCK) 0 else 1
        dock.requestLayout()
    }

    /** Turns the dock to its other page. */
    private fun turnBar(on: Boolean) {
        val to = if (on) Item.DOCK2 else Item.DOCK
        if (to == barPage) return
        val way = dp(if (on) -80 else 80).toFloat()
        dock.animate().translationX(way).alpha(0f).setDuration(110).withEndAction {
            barPage = to; renderBar(); dock.translationX = -way
            dock.animate().translationX(0f).alpha(1f).setDuration(150).withEndAction(null).start()
        }.start()
    }

    private fun fill(g: CellGrid, p: Int) {
        g.removeAllViews()
        g.clearHover()
        layout.stacked(p).forEach { i -> itemView(i, p < 0)?.let { it.tag = i; g.addView(it) } }
    }

    private val live = HashMap<Int, java.lang.ref.WeakReference<View>>()
    private fun widgetView(i: Item, id: Int): View? {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return null
        return host.createView(this, id, info).also { v ->
            (v as WidgetView).onLong = { itemMenu(v.whole, i) }
            v.tag = i; live[id] = java.lang.ref.WeakReference(v)
            v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> v.tellSize() }
        }.let { if (i.page >= 0 && Keep.on(this, id)) Keep.Box(this, it) { w, h -> Keep.zoom(info, w, h) } else fitted(it, i) }
    }

    private fun itemView(i: Item, inDock: Boolean): View? = when (i.type) {
        Item.WIDGET -> {
            val live = i.stack.mapNotNull { id -> widgetView(i, id)?.let { id to it } }
            when (live.size) {
                0 -> null
                1 -> live[0].second
                else -> WidgetStack(this, live.map { it.second }, live.indexOfFirst { it.first == i.widget }.coerceAtLeast(0),
                    Prefs.of(this).getInt("stack_turn", 0)) { n, byHand ->
                    i.widget = live[n].first
                    if (byHand) { layout.save(); layoutSeen = layout.stored }
                }
            }
        }
        Item.BLANK -> null
        else -> if (i.enlarged && !inDock) folderTile(i) else IconView(this, if (inDock) minOf(if (Prefs.dockLook(this) == "bar") dp(50) else dp(56 * Prefs.iconScale(this) * Prefs.homeScale(this)).coerceAtMost(dp(60)), dock.layoutParams.width / dock.cols - dp(6)) else dp(Prefs.homeIcon(this)), !inDock && Prefs.labels(this), true).apply {
            setPadding(dp(3), 0, dp(3), 0)
            if (i.type == Item.PAIR) {
                bind(Pairs.name(i), Pairs.icon(context, i, !inDock || Prefs.dockLook(context) != "bar"), i.apps.mapNotNull { Apps[it] })
                setOnClickListener { Pairs.open(this@HomeActivity, i) }
                pressable(this, i, null) { itemMenu(this, i) }
            } else if (i.type == Item.FOLDER) {
                bind(i.title.ifEmpty { "Folder" }, folderBitmap(context, i.apps, !inDock || Prefs.dockLook(context) != "bar"), i.apps.mapNotNull { Apps[it] })
                setOnClickListener { openFolder(i) }
                pressable(this, i, null) { itemMenu(this, i) }
            } else {
                val a = Apps[i.key]
                if (a != null) {
                    bind(a.label, a.icon, listOf(a), true)
                    setOnClickListener { Apps.launch(this@HomeActivity, a, this) }
                    swipes(this, a)
                    pressable(this, i, null) { appMenu(this, a, i, null, fresh = false) }
                }
            }
        }
    }

    private fun folderTile(i: Item): View {
        lateinit var tile: View
        // Holding any part of it holds the folder. Single apps are moved from the open folder.
        fun hold(v: View) = v.setOnLongClickListener { itemMenu(tile, i); trackDrag(v, i, null, false, tile); true }
        val inside = FolderTile(this, i.apps.toList(), dp(Prefs.tileIcon(this)), i.around, i.inside,
            app = { a, v -> v.setOnClickListener { Apps.launch(this, a, v) }; swipes(v, a); hold(v) },
            more = { v -> v.setOnClickListener { openFolder(i) }; hold(v) })
        inside.contentDescription = i.title.ifEmpty { "Folder" }
        inside.setOnClickListener { openFolder(i) }
        hold(inside)
        tile = fitted(inside, i)
        return tile
    }

    // ---- Long press: menu first, drag once the finger moves ----------------------------------

    private fun pressable(v: View, item: Item, folder: Item?, menu: () -> Unit) {
        v.setOnLongClickListener { menu(); trackDrag(v, item, folder, false); true }
    }

    /** Follows the finger on [v], and picks up [whole] once it moves. */
    private fun trackDrag(v: View, item: Item, folder: Item?, fresh: Boolean, whole: View = v) {
        v.parent?.requestDisallowInterceptTouchEvent(true)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var x = Float.NaN; var y = 0f
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (x.isNaN()) { x = e.rawX; y = e.rawY }
                    if (abs(e.rawX - x) > slop || abs(e.rawY - y) > slop) {
                        v.setOnTouchListener(null)
                        popup?.dismiss(); startDrag(whole, Drag(item, folder, fresh))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.setOnTouchListener(null)
            }
            false
        }
    }

    private fun startDrag(v: View, d: Drag) {
        val grid = if (d.folder != null) folderGrid else if (d.fresh && d.item.type == Item.APP) drawer.grid else null
        // The lock is for the home screen, so apps can still be moved in the drawer.
        if (Prefs.locked(this) && (!d.fresh || d.item.type == Item.FOLDER)) { Toast.makeText(this, "The home screen is locked. Unlock it in FoldDock settings", Toast.LENGTH_SHORT).show(); return }
        val shadow = object : View.DragShadowBuilder(v) {
            override fun onProvideShadowMetrics(size: Point, touch: Point) {
                super.onProvideShadowMetrics(size, touch); touch.set(size.x / 2, size.y / 2)
            }
        }
        closeFrame()
        if (v.startDragAndDrop(ClipData.newPlainText("item", ""), shadow, d, View.DRAG_FLAG_OPAQUE)) {
            if (grid != null) { sorting = grid; grid.lift(d.item.entry); return }
            if (d.fresh) { carry(false); return }
            if (!d.fresh && d.folder == null) v.alpha = 0.25f
            closeDrawer(false); closeFolder()
        }
    }

    private fun carry(out: Boolean) {
        carrying = true; carriedOut = out
        leave.visibility = if (Prefs.locked(this)) View.GONE else View.VISIBLE
    }
    private fun putDown() { carrying = false; leaving(false); drawer.dragDone(); leave.visibility = View.GONE }

    /** Resting at the top takes the app out of the drawer, to be placed on the home screen. */
    private var going = false
    private val toHome = Runnable { if (carrying) { putDown(); closeDrawer(false) } }
    private fun leaving(on: Boolean) {
        if (going == on) return
        going = on
        val pal = Palette(this)
        leave.background = rounded(if (on) pal.accent else pal.raised, dp(24).toFloat()); leave.setTextColor(if (on) pal.surface else pal.text)
        main.removeCallbacks(toHome); if (on) main.postDelayed(toHome, 300)
    }
    private fun atTop(y: Float) = leave.visibility == View.VISIBLE && y < maxOf(leave.bottom + dp(8), drawer.ceiling())

    private fun showMenu(v: View, rows: List<Pair<String, () -> Unit>>) =
        showMenu(v, menuView(this, rows.map { (l, a) -> l to { popup?.dismiss(); a() } }), 0)

    /** With [over], the menu leaves touches outside it alone, so the handles under it work straight away. */
    private fun showMenu(v: View, m: View, width: Int, over: WidgetFrame? = null) {
        popup?.dismiss()
        m.measure(if (width > 0) View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(dp(280), View.MeasureSpec.AT_MOST), 0)
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        val x = (at[0] + v.width / 2 - m.measuredWidth / 2).coerceIn(dp(8), (root.width - m.measuredWidth - dp(8)).coerceAtLeast(dp(8)))
        val above = at[1] - m.measuredHeight - dp(if (over != null) 14 else 4)
        val y = if (above > dp(40)) above else (at[1] + v.height + dp(if (over != null) 14 else 4)).coerceAtMost(root.height - m.measuredHeight - dp(24))
        val pw = PopupWindow(m, m.measuredWidth, -2, over == null)
        if (over != null) { pw.isTouchModal = false; pw.isOutsideTouchable = true }
        pw.isClippingEnabled = false
        pw.setOnDismissListener { if (popup === pw) popup = null }
        popup = pw
        pw.showAtLocation(root, Gravity.NO_GRAVITY, x, y)
    }

    /** Puts one of an app's own shortcuts on the page being looked at, or the next with room. */
    private fun keepShortcut(s: android.content.pm.ShortcutInfo) {
        if (Prefs.locked(this)) { Toast.makeText(this, "The home screen is locked. Unlock it in FoldDock settings", Toast.LENGTH_SHORT).show(); return }
        val at = page
        if (!Pins.place(this, s, layout, at) { Pins.hold(this, s) }) { Toast.makeText(this, "The app doesn't allow that one", Toast.LENGTH_SHORT).show(); return }
        closeFolder(); if (drawerOpen) closeDrawer(true)
        commit()
        layout.items.lastOrNull { it.key == Pins.key(this, s) }?.let { pager.smoothScrollToPosition(it.page / span) }
        Toast.makeText(this, "Added to your home screen", Toast.LENGTH_SHORT).show()
    }

    private fun appMenu(v: View, a: AppInfo, item: Item, folder: Item?, fresh: Boolean) {
        if (a.pin) {
            val acts = mutableListOf(swipeUp(a), edit(a))
            if (!Prefs.locked(this)) acts.add(0, Act(R.drawable.act_remove, "Remove") { removeItem(item, folder) })
            showMenu(v, appMenuView(this, a, acts) { popup?.dismiss() }, dp(250)); return
        }
        val mine = a.user == Process.myUserHandle()
        val acts = mutableListOf<Act>()
        if (mine) {
            acts += Act(R.drawable.act_split, "Split view") { pickSplit(a) }
            acts += Act(R.drawable.act_popup, "Pop-up") { Apps.launchPopup(this, a) }
            if (!Prefs.locked(this)) acts += Act(R.drawable.act_pair, "App pair") { pickPair(a) }
        }
        if (fresh) {
            acts += Act(R.drawable.act_add, "Add to Home") { addToHome(item) }
            acts += Act(R.drawable.act_section, "Section") { pickCategory(a) }
            if (DrawerFolders.holds(this, a.key)) acts += Act(R.drawable.act_out, "Take out") { drawer.takeOut(a) }
            else {
                acts += Act(R.drawable.act_folder, "Folder") { drawer.toFolder(listOf(a)) }
                acts += Act(R.drawable.act_select, "Select") { drawer.select(a) }
            }
            acts += Act(R.drawable.act_hide, "Hide") { Apps.hide(this, a.key); prefsSeen = prefsNow(); drawer.closeFolder(); drawer.refresh() }
        } else if (!Prefs.locked(this)) acts += Act(R.drawable.act_remove, "Remove") { removeItem(item, folder) }
        acts += swipeUp(a); acts += edit(a)
        if (mine) acts += Act(R.drawable.act_trash, "Uninstall") { uninstall(a) }
        showMenu(v, appMenuView(this, a, acts, keep = ::keepShortcut) { popup?.dismiss() }, dp(290))
        if (fresh) trackDrag(v, item, null, true)
    }

    private fun swipeUp(a: AppInfo) = Act(R.drawable.act_swipe, "Swipe up") { SwipeUp.ask(this, a) }
    /** Gives [v] what swiping up on [a] does. [then] runs after it. */
    private fun swipes(v: IconView, a: AppInfo, then: () -> Unit = {}) {
        v.up = { if (SwipeUp.of(this, a) == null || edit != null || frame != null) null else ({ SwipeUp.go(this, a); then() }) }
    }
    private fun edit(a: AppInfo) = Act(R.drawable.act_edit, "Edit") { AppEdit(this, a) { AppEdit.askPhoto(this, REQ_PHOTO) }.also { editing = it }.show() }
    private var editing: AppEdit? = null

    /** Android refuses to remove an app with device admin access and only says so afterwards, so say it first. */
    private fun uninstall(a: AppInfo) {
        fun go() = startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${a.pkg}")))
        val admin = runCatching { getSystemService(android.app.admin.DevicePolicyManager::class.java).activeAdmins }.getOrNull().orEmpty().any { it.packageName == a.pkg }
        if (!admin) { go(); return }
        android.app.AlertDialog.Builder(this).setTitle("${a.label} can't be uninstalled yet")
            .setMessage("It has device admin access, and Android keeps such apps until that is turned off. Turn it off in the list that opens next, then come back and uninstall it.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings") { _, _ ->
                val list = Intent().setClassName("com.android.settings", "com.android.settings.Settings\$DeviceAdminSettingsActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { startActivity(list) }.isFailure) runCatching { startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.show()
    }

    private fun pickCategory(a: AppInfo) {
        val all = Sections.list(this).filter { it.on }
        android.app.AlertDialog.Builder(this).setTitle("Move ${a.label} to")
            .setSingleChoiceItems(all.map { it.name }.toTypedArray(), all.indexOfFirst { it.id == Sections.of(this, a, all.map { s -> s.id }.toSet()) }) { d, i ->
                Sections.move(this, a.key, all[i].id)
                // It may just have left the folder that is open.
                if (!DrawerFolders.holds(this, a.key)) drawer.closeFolder()
                // Sort again, so apps like this one can follow it.
                prefsSeen = prefsNow(); Apps.reload(this); d.dismiss()
            }.show()
    }

    /** Nothing is open on the home screen to split with, so ask for the other app. */
    private fun pickSplit(a: AppInfo) {
        closeFolder(); drawer.closeFolder()
        splitWith = a
        // With the list already up, only the hint in its search bar would change.
        if (drawerOpen) Toast.makeText(this, "Now tap the app to open with ${a.label}", Toast.LENGTH_SHORT).show()
        drawer.prompt("Open beside ${a.label}")
        openDrawer()
    }

    private fun pickPair(a: AppInfo) {
        closeFolder(); drawer.closeFolder()
        splitWith = a; pairing = true
        if (drawerOpen) Toast.makeText(this, "Now tap the app to pair with ${a.label}", Toast.LENGTH_SHORT).show()
        drawer.prompt("Pair with")
        openDrawer()
    }
    private fun addPair(one: AppInfo, two: AppInfo) {
        val i = Item(Item.PAIR, apps = mutableListOf(one.key, two.key))
        Pairs.edit(this, i, true) { addToHome(i) }
    }

    private fun pairMenu(v: View, i: Item, folder: Item?) {
        if (Prefs.locked(this)) return
        showMenu(v, actMenuView(this, Pairs.name(i), listOf(Act(R.drawable.act_edit, "Change pair") {
            val old = i.entry
            Pairs.edit(this, i, false) {
                // In a folder, the entry is the pair, so a changed one takes its place.
                folder?.apps?.let { l -> val at = l.indexOf(old); if (at >= 0) { if (i.entry in l && i.entry != old) l.removeAt(at) else l[at] = i.entry } }
                closeFolder(); commit()
            }
        }), listOf(Act(R.drawable.act_remove, "Remove pair") { removeItem(i, folder) })) { popup?.dismiss() }, dp(250))
    }

    private fun itemMenu(v: View, i: Item) {
        val free = !Prefs.locked(this)
        val onBar = i.page < 0
        if (i.type == Item.PAIR) {
            pairMenu(v, i, null)
            return
        }
        if (i.type != Item.WIDGET) {
            if (!free) return
            if (onBar) { showMenu(v, listOf("Remove" to { removeItem(i, null) })); return }
            openFrame(i)
            showMenu(v, actMenuView(this, i.title.ifEmpty { "Folder" }, listOf(Act(R.drawable.act_fine, "Fine positioning") { openFrame(i, fine = true) }), listOf(Act(R.drawable.act_remove, "Remove folder") { removeItem(i, null) }))
                { popup?.dismiss(); closeFrame() }, dp(250), over = frame)
            return
        }
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(i.widget)
        val acts = mutableListOf<Act>()
        if (info?.configure != null) acts += Act(R.drawable.sec_tools, "Configure") { reconfigure(i.widget) }
        val danger = mutableListOf<Act>()
        if (free) {
            if (!onBar) acts += Act(R.drawable.act_fine, "Fine positioning") { openFrame(i, fine = true) }
            if (!onBar && info != null) Keep.on(this, i.widget).let { on ->
                acts += Act(R.drawable.act_popup, if (on) "Fit to size" else "Keep its shape") { Keep.set(this, i.widget, !on); render() }
            }
            if (!onBar) acts += Act(R.drawable.act_stack, "Stack a widget here") { pendingStack = i.widget; pendingBar = false; pickWidget() }
            if (i.stack.size > 1) {
                acts += Act(R.drawable.act_out, "Take out of stack") {
                    val id = i.widget
                    i.stack = i.stack - id
                    layout.placeAnywhere(Item(Item.WIDGET, w = i.w, h = i.h, widget = id), i.page.coerceAtLeast(0)); commit()
                }
                danger += Act(R.drawable.act_remove, "Remove this widget") {
                    val was = before(); val id = i.widget; i.stack = i.stack - id; doomed += id; removed = true; commit(); offer(was)
                }
            }
            danger += Act(R.drawable.act_remove, if (i.stack.size > 1) "Remove stack" else "Remove widget") { removeItem(i, null) }
        }
        if (acts.isEmpty() && danger.isEmpty()) return
        if (free && !onBar) openFrame(i)
        showMenu(v, actMenuView(this, info?.loadLabel(packageManager) ?: "Widget", acts, danger) { popup?.dismiss(); closeFrame() }, dp(250), over = frame)
    }

    // ---- Resizing widgets and folders -------------------------------------------------------------------------

    private var frame: WidgetFrame? = null

    /** The page where something is being resized. */
    private var trying: CellGrid? = null
    private fun endTry() { trying?.trial = null; trying = null }

    private fun openFrame(i: Item, fine: Boolean = false) {
        closeFrame()
        var before = i.rect()
        frame = WidgetFrame(this, i, layout, fine, { gridAt(i.page) }, onChange = { it, old ->
            endTry()
            // Widgets may lie over things, and so may a folder placed by hand. One only resized would hide the apps under it, so those move aside.
            val aside = if (it.type == Item.FOLDER && !fine) layout.makeRoom(it) else emptyList()
            if (aside == null) {
                layout.setRect(it, before)
                Toast.makeText(this, "There isn't room on this page", Toast.LENGTH_SHORT).show()
            }
            before = it.rect()
            layout.save(); layoutSeen = layout.stored
            gridAt(it.page)?.let { g ->
                // One cell shows an icon, more shows the apps.
                if (it.type == Item.FOLDER) remake(g, it)
                g.requestLayout()
                g.post { sizes(g); glide(g, it, old); aside?.forEach { (o, from) -> glide(g, o, from) } }
            }
        }, onTry = { it, r ->
            gridAt(it.page)?.let { g ->
                // It may still be easing into its last place.
                if (g.trial == null) cellView(g, it)?.apply { animate().cancel(); scaleX = 1f; scaleY = 1f; translationX = 0f; translationY = 0f }
                trying = g; g.trial = it to r
            }
        }, onBack = { it, old -> endTry(); gridAt(it.page)?.let { g -> g.post { sizes(g); glide(g, it, old) } }
        }, view = { it -> gridAt(it.page)?.let { g -> cellView(g, it) }        }, onRaise = { it, up ->
            layout.raise(it, up); layout.save(); layoutSeen = layout.stored
            gridAt(i.page)?.let { fill(it, i.page) }
        }, onPadding = { layout.save(); layoutSeen = layout.stored; gridAt(it.page)?.let { g -> remake(g, it) } },
        onClose = { closeFrame() }).also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    }

    private fun remake(g: CellGrid, i: Item) {
        val v = cellView(g, i) ?: return
        val n = g.indexOfChild(v); g.removeViewAt(n)
        itemView(i, false)?.let { new -> new.tag = i; g.addView(new, n) }
    }

    private fun cellView(g: CellGrid, i: Item) = (0 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it.tag === i }

    /** Eases a widget from where it was to where it now is, by stretching its picture rather than drawing every size between. */
    private fun glide(g: CellGrid, i: Item, old: android.graphics.RectF) {
        val v = cellView(g, i) ?: return
        val now = i.rect()
        v.animate().cancel()
        v.pivotX = 0f; v.pivotY = 0f
        v.scaleX = old.width() / now.width(); v.scaleY = old.height() / now.height()
        v.translationX = (old.left - now.left) * g.cellW; v.translationY = (old.top - now.top) * g.cellH
        v.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(WidgetFrame.SETTLE)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
    }

    private fun closeFrame() { endTry(); frame?.let { root.removeView(it) }; frame = null }

    /** Tells widgets how big they are now. */
    private fun sizes(v: View) {
        if (v is WidgetView) v.tellSize() else if (v is ViewGroup) for (k in 0 until v.childCount) sizes(v.getChildAt(k))
    }

    /** Opens the widget's own settings again. */
    private fun reconfigure(id: Int) {
        (live[id]?.get() as? WidgetView)?.takeIf { it.width > 0 }?.let { v ->
            val d = resources.displayMetrics.density; WidgetSize.tell(this, id, v.width / d, v.height / d, v.kept, v.edge)
        }
        if (runCatching { host.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_AGAIN, mayStart()) }.isFailure)
            Toast.makeText(this, "This widget's settings can't be opened from here", Toast.LENGTH_SHORT).show()
    }

    private fun removeItem(i: Item, folder: Item?) {
        // While dragging, the end of the drag offers the way back.
        val back = if (dragFrom == null) before() else null
        if (folder != null) folder.apps -= i.entry else layout.items -= i
        doomed += i.stack; removed = true
        closeFolder(); commit()
        back?.let { offer(it) }
    }

    private fun addToHome(i: Item) { layout.placeAnywhere(i, page); closeDrawer(true); commit(); pager.smoothScrollToPosition(i.page / span) }
    private fun commit() { if (undo != null) forget(); layout.tidy(); layout.save(); render() }

    // ---- Undo -------------------------------------------------------------------------------------

    private class Was(val layout: Layout, val items: String, val home: Int)
    private var undo: View? = null
    /** Widgets taken off the home screen. They are only given up once there is no way back, as they'd need setting up again. */
    private val doomed = ArrayList<Int>()
    private var removed = false
    private var dragFrom: Was? = null
    private val late = Runnable { forget() }

    private fun before(): Was { forget(); removed = false; return Was(layout, layout.snapshot(), layout.home) }
    /** The order they are stored in changes without anything moving. */
    private fun parts(s: String) = org.json.JSONArray(s).let { a -> (0 until a.length()).map { a.getJSONObject(it).toString() }.sorted() }

    private fun offer(was: Was, name: String? = null) {
        if (was.layout !== layout || parts(was.items) == parts(layout.snapshot())) { forget(); return }
        val pal = Palette(this)
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = rounded(pal.raised, dp(24).toFloat()); elevation = dp(10).toFloat(); isClickable = true
            fun part(s: String, color: Int) = TextView(context).apply { text = s; textSize = 16f; setTextColor(color); gravity = Gravity.CENTER; setPadding(dp(18), 0, dp(18), 0) }
            addView(part(name ?: if (removed) "Removed" else "Changed", pal.text), LinearLayout.LayoutParams(-2, -1))
            addView(part("Undo", pal.accent).apply { setOnClickListener { goBack(was) } }, LinearLayout.LayoutParams(-2, -1))
        }
        undo = bar
        root.addView(bar, FrameLayout.LayoutParams(-2, dp(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = insets.top + dp(8) })
        bar.alpha = 0f; bar.animate().alpha(1f).setDuration(150).start()
        main.postDelayed(late, 6000)
    }
    private fun goBack(was: Was) {
        doomed.clear(); forget(); popup?.dismiss(); closeFrame(); closeFolder(); closeEdit()
        layout.restore(was.items, was.home)
        layout = Layout(this); render()
    }
    /** From here on there is no way back. */
    private fun forget() {
        main.removeCallbacks(late)
        undo?.let { root.removeView(it) }; undo = null
        doomed.forEach { host.deleteAppWidgetId(it) }; doomed.clear()
    }

    // ---- Drop handling ------------------------------------------------------------------------

    private var edge = 0
    private val turnPage = object : Runnable {
        override fun run() {
            val to = screenful + edge
            if (edge != 0 && to in 0 until pages.itemCount) { pager.smoothScrollToPosition(to); main.postDelayed(this, 900) }
        }
    }

    private fun gridAt(p: Int) = 
        ((pager.findViewHolderForAdapterPosition(p / span)?.itemView as? ViewGroup)?.getChildAt(p % span) as? CellGrid)

    /** The widget a dragged widget would join: whichever one is under the finger. */
    private fun stackTarget(d: Drag, p: Int, g: CellGrid, l: FloatArray): Item? {
        if (d.item.type != Item.WIDGET) return null
        val (x, y) = g.cellAt(l[0], l[1])
        return layout.at(p, x, y, d.item)?.takeIf { it.type == Item.WIDGET }
    }

    /** Finds the grid under root coordinates, with the point in that grid's own coordinates. */
    private fun locate(x: Float, y: Float): Triple<Int, CellGrid, FloatArray>? {
        val r = IntArray(2).also { root.getLocationInWindow(it) }
        fun local(v: View) = IntArray(2).also { v.getLocationInWindow(it) }.let { floatArrayOf(x + r[0] - it[0], y + r[1] - it[1]) }
        val d = local(dock)
        if (d[1] >= 0 && dock.isShown) return Triple(barPage, dock, d)
        for (p in page + span - 1 downTo page) {
            val g = gridAt(p) ?: continue
            val l = local(g)
            if (l[1] >= 0 && (l[0] >= 0 || p == page)) return Triple(p, g, l)
        }
        return null
    }

    private fun overRemove(x: Float, y: Float) = remove.visibility == View.VISIBLE &&
        y < remove.bottom + dp(12) && x > remove.left - dp(24) && x < remove.right + dp(24)

    private fun clearHover() { dock.clearHover(); 
        for (i in 0 until pager.childCount) (pager.getChildAt(i) as ViewGroup).let { s -> for (k in 0 until s.childCount) (s.getChildAt(k) as CellGrid).clearHover() } }

    /** Middle of a dock icon means "make a folder", anywhere else means "insert here". */
    private fun dockTarget(d: Drag, l: FloatArray): Pair<Item?, Int> {
        val f = l[0] / dock.cellW
        val over = layout.bar(barPage).getOrNull(kotlin.math.floor(f).toInt())?.takeIf { it.small || it.type == Item.FOLDER }
        val middle = f - kotlin.math.floor(f) in 0.28f..0.72f
        val folder = if (middle && d.item.small && over !== d.item) over else null
        return folder to Math.round(f).coerceIn(0, layout.bar(barPage).size)
    }

    private fun originCell(g: CellGrid, l: FloatArray, i: Item) =
        g.cellAt(l[0] - (i.w - 1) * g.cellW / 2, l[1] - (i.h - 1) * g.cellH / 2)

    private var moved: Item? = null

    // ---- Making way for what is being dragged ----

    /** Things on [grid] that have moved aside for a drag over [area]. Only shown so far: dropping makes it so, and moving on puts them back. */
    private class Nudge(val page: Int, val area: RectF, val grid: CellGrid, val to: Map<Item, RectF>, val ways: Map<Item, Layout.Way>)
    private var nudge: Nudge? = null
    /** The place being hovered over, until things there give way. */
    private var waiting: Pair<Int, RectF>? = null
    private var give: Runnable? = null
    /** A place that turned out to have no room. */
    private var full: Pair<Int, RectF>? = null

    /** The dragged item right under the finger, at the size it really has. */
    private fun held(d: Drag, g: CellGrid, l: FloatArray): RectF {
        val r = d.item.rect(); val w = minOf(r.width(), g.cols.toFloat()); val h = minOf(r.height(), g.rows.toFloat())
        val cx = l[0] / g.cellW; val cy = l[1] / g.cellH
        return RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    private fun areaFor(d: Drag, p: Int, g: CellGrid, l: FloatArray): RectF {
        val r = held(d, g, l)
        if (!d.item.small) return layout.settle(p, r, d.item)
        val cx = Math.round(r.left).coerceIn(0, g.cols - 1).toFloat(); val cy = Math.round(r.top).coerceIn(0, g.rows - 1).toFloat()
        return RectF(cx, cy, cx + 1, cy + 1)
    }

    /** What [d] would join if dropped here, a folder or a stack, and whether it is squarely over it. */
    private fun joins(d: Drag, p: Int, g: CellGrid, l: FloatArray): Pair<Item, Boolean>? {
        val t = if (d.item.type == Item.WIDGET) stackTarget(d, p, g, l) else if (!d.item.small) null
            else g.cellAt(l[0], l[1]).let { (x, y) -> layout.at(p, x, y, d.item) }?.takeIf { it.type == Item.FOLDER || it.small }
        // Something that has stepped aside isn't there to join.
        if (t == null || nudge?.to?.containsKey(t) == true) return null
        val r = t.rect()
        val u = abs((l[0] / g.cellW - r.centerX()) / r.width()); val v = abs((l[1] / g.cellH - r.centerY()) / r.height())
        val reach = when (t.type) { Item.FOLDER -> 0.36f; Item.WIDGET -> 0.25f; else -> 0.3f }
        return t to (u < reach && v < reach)
    }

    /** Pushes things away from the edge the drag came in over. */
    private fun makeWay(d: Drag, p: Int, g: CellGrid, l: FloatArray, area: RectF): Nudge? {
        val held = held(d, g, l)
        val first = HashMap<Item, Layout.Way>()
        val to = layout.push(p, area, d.item) { o ->
            val r = o.rect()
            // How far in it is over each edge, on screen. The least is where it came in.
            val order = listOf(Layout.Way.RIGHT to (held.right - r.left) * g.cellW, Layout.Way.LEFT to (r.right - held.left) * g.cellW,
                Layout.Way.DOWN to (held.bottom - r.top) * g.cellH, Layout.Way.UP to (r.bottom - held.top) * g.cellH).sortedBy { it.second }
            // Keep going the way it already went, or it would jump about, unless that has become far the longer way.
            val same = nudge?.ways?.get(o)?.takeIf { w -> order.first { it.first == w }.second <= 2 * order[0].second.coerceAtLeast(g.cellH / 2) }
            (listOfNotNull(same) + order.map { it.first }).distinct().also { first[o] = it.first() }
        } ?: return null
        return Nudge(p, area, g, to, first)
    }

    private fun slide(g: CellGrid, i: Item, to: RectF?) {
        val v = cellView(g, i) ?: return
        val r = i.rect()
        v.animate().cancel()
        v.animate().translationX(((to?.left ?: r.left) - r.left) * g.cellW).translationY(((to?.top ?: r.top) - r.top) * g.cellH).setDuration(220)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
    }
    private fun show(n: Nudge?) {
        val old = nudge; nudge = n
        old?.to?.keys?.forEach { if (n == null || n.grid !== old.grid || it !in n.to) slide(old.grid, it, null) }
        n?.to?.forEach { (i, r) -> slide(n.grid, i, r) }
    }
    /** The drag has gone elsewhere. */
    private fun calm() { hush(); show(null) }
    private fun hush() { give?.let { main.removeCallbacks(it) }; give = null; waiting = null }

    // ---- Shaking an app over another makes a folder, however hard it is to hold it over the middle ----

    private class Shake(val at: Long, val x: Float, val y: Float, val over: Item?)
    private val shakes = ArrayDeque<Shake>()
    /** What the drag was shaken over. It stays put, and dropping goes into a folder with it. */
    private var shaken: Item? = null
    /** The folder to open once the drag is over. */
    private var filled: Item? = null

    /** How often the drag went back and forth lately, along whichever way it did so most. */
    private fun turns(): Int {
        val least = dp(12)
        fun count(of: (Shake) -> Float): Int {
            var n = 0; var way = 0; var far = of(shakes.first())
            for (s in shakes) {
                val v = of(s)
                if (way == 0) { if (abs(v - far) >= least) { way = if (v > far) 1 else -1; far = v } }
                else if ((v - far) * way > 0) far = v
                else if (abs(v - far) >= least) { way = -way; far = v; n++ }
            }
            return n
        }
        return maxOf(count { it.x }, count { it.y })
    }

    /** True while the drag is being shaken over something it can share a folder with. */
    private fun shaking(d: Drag, p: Int, g: CellGrid, l: FloatArray): Boolean {
        if (!d.item.small) return false
        val x = l[0] / g.cellW; val y = l[1] / g.cellH
        shaken?.let { t ->
            if (t.page == p && t.rect().apply { inset(-0.5f, -0.5f) }.contains(x, y)) return true
            letGo(); return false
        }
        val now = android.os.SystemClock.uptimeMillis()
        // What stepped aside counts where it is shown and where it was.
        val over = (nudge?.takeIf { it.page == p }?.to?.entries?.firstOrNull { it.value.contains(x, y) }?.key ?: g.cellAt(l[0], l[1]).let { (cx, cy) -> layout.at(p, cx, cy, d.item) })
            ?.takeIf { (it.type == Item.FOLDER || it.small) && (it.type == Item.FOLDER || it.entry != d.item.entry) }
        shakes += Shake(now, l[0], l[1], over)
        while (now - shakes.first().at > 900) shakes.removeFirst()
        val n = turns()
        if (n < 2) return false
        val t = shakes.mapNotNull { it.over }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return false
        if (n >= 3) {
            shaken = t; calm(); g.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            cellView(g, t)?.animate()?.scaleX(1.12f)?.scaleY(1.12f)?.setDuration(140)?.start()
        }
        // Nothing gives way in the middle of a shake.
        hush()
        return n >= 3
    }
    private fun letGo() {
        shakes.clear()
        shaken?.let { t -> gridAt(t.page)?.let { cellView(it, t) }?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(140)?.start() }
        shaken = null
    }

    private fun dropShaken(d: Drag, p: Int): Boolean {
        val t = shaken?.takeIf { it.page == p && it in layout.items } ?: return false
        drop(d, p, t.x to t.y)
        filled = layout.at(p, t.x, t.y)?.takeIf { it.type == Item.FOLDER }
        return true
    }

    private fun hoverPage(d: Drag, p: Int, g: CellGrid, l: FloatArray) {
        if (shaking(d, p, g, l)) { shaken?.let { t -> g.showHover(t.x, t.y, t.w, t.h) }; return }
        val area = areaFor(d, p, g, l)
        fun mark(r: RectF) = g.showHover(r)
        if (nudge?.let { it.page == p && it.area == area } == true) { hush(); mark(area); return }
        val join = joins(d, p, g, l)
        if (join == null && layout.within(p, area, d.item).isEmpty()) { calm(); mark(area); return }
        if (join?.second == true) calm()
        else if (waiting != p to area) {
            hush(); waiting = p to area
            // Longer over what it could join, so there is time to get to the middle of it.
            give = Runnable { give = null; makeWay(d, p, g, l, area).let { n -> show(n); clearHover(); if (n != null) mark(area) else if (join == null) full = p to area } }.also { main.postDelayed(it, if (join != null) 450 else 120) }
        }
        // Nothing is marked where it can't go.
        if (join != null) join.first.let { t -> g.showHover(t.x, t.y, t.w, t.h) } else if (full != p to area) mark(area)
    }

    /** Drops [d] where things have made way, or can. False when it should join something or just find a free place. */
    private fun dropNudged(d: Drag, p: Int, g: CellGrid, l: FloatArray): Boolean {
        val area = areaFor(d, p, g, l)
        val n = nudge?.takeIf { it.page == p && it.area == area }
            ?: if (joins(d, p, g, l) != null || layout.within(p, area, d.item).isEmpty()) return false else makeWay(d, p, g, l, area) ?: return false
        val i = d.item
        if (d.folder != null) d.folder.apps.remove(i.entry); layout.items -= i
        layout.shift(n.to)
        i.page = p; i.x = area.left.toInt(); i.y = area.top.toInt()
        layout.items += i
        if (!i.small) layout.setRect(i, area)
        return true
    }

    private fun onDrag(e: DragEvent): Boolean {
        val d = e.localState as? Drag ?: return false
        when (e.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                dragFrom = before()
                extraPage = true; pages.notifyItemInserted(pages.itemCount - 1); dots.count = pages.itemCount
                if (!d.fresh) remove.visibility = View.VISIBLE
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                sorting?.let { g ->
                    if (g.holds(e.x, e.y)) { g.move(d.item.entry, e.x, e.y); return true }
                    if (Prefs.locked(this) && d.folder != null) return true
                    // Dragged out: from here on it goes to the home screen, or first to the list if the folder is in the drawer.
                    sorting = null; g.settle()
                    if (d.folder != null) closeFolder() else { drawer.closeFolder(); carry(true) }
                }
                if (carrying) {
                    val top = atTop(e.y)
                    leaving(top)
                    if (top) drawer.dragDone() else if (d.item.type == Item.APP) drawer.dragOver(d.item.key!!, e.x, e.y)
                    return true
                }
                val side = if (e.x < dp(28)) -1 else if (e.x > root.width - dp(28)) 1 else 0
                if (side != edge) { edge = side; main.removeCallbacks(turnPage); if (side != 0) main.postDelayed(turnPage, 500) }
                clearHover()
                val over = overRemove(e.x, e.y)
                if (over) { calm(); letGo() }
                remove.alpha = if (over) 1f else 0.75f
                if (!over) locate(e.x, e.y)?.let { (p, g, l) ->
                    if (p < 0) {
                        calm(); letGo()
                        if (d.item.type != Item.WIDGET) dockTarget(d, l).let { (f, at) -> if (f != null) g.showHover(f.x, 0, 1, 1) else g.showInsert(at) }
                        return true
                    }
                    hoverPage(d, p, g, l)
                } ?: calm()
            }
            DragEvent.ACTION_DROP -> {
                sorting?.let { g ->
                    if (d.folder == null) drawer.keepOrder()
                    else { val rest = d.folder.apps - g.keys.toSet(); d.folder.apps.clear(); d.folder.apps += g.keys + rest }
                    return true
                }
                if (carrying) {
                    val out = carriedOut; val top = atTop(e.y)
                    if (top) { putDown(); addToHome(d.item) } else if (d.item.type != Item.APP) putDown() else { drawer.dragOver(d.item.key!!, e.x, e.y); drawer.dropHere(d.item.key!!, out); putDown() }
                    return true
                }
                if (overRemove(e.x, e.y)) removeItem(d.item, d.folder)
                else locate(e.x, e.y)?.let { (p, g, l) -> 
                    val onto = if (p < 0) null else stackTarget(d, p, g, l)
                    if (p < 0) dropInDock(d, l)
                    else if (dropShaken(d, p)) Unit
                    else if (dropNudged(d, p, g, l)) { if (d.item.type == Item.WIDGET || d.item.w * d.item.h > 1) moved = d.item }
                    else if (onto != null) { layout.items -= d.item; onto.stack = onto.stack + d.item.stack; onto.widget = d.item.widget }
                    else { if (d.item.small) drop(d, p, originCell(g, l, d.item)) else settle(d, p, areaFor(d, p, g, l)); if (d.item.type == Item.WIDGET || d.item.w * d.item.h > 1) moved = d.item } }
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                sorting?.settle(); sorting = null; if (carrying) putDown()
                hush(); nudge = null; full = null; shaken = null; shakes.clear()
                edge = 0; main.removeCallbacks(turnPage); extraPage = false
                remove.visibility = View.GONE; clearHover(); commit()
                dragFrom?.let { offer(it, if (removed) null else if (d.fresh) "Added" else "Moved") }; dragFrom = null
                // A widget or large folder that was just moved keeps its handles, to be resized where it landed.
                if (moved === d.item && d.item in layout.items && d.item.page >= 0) pager.post { if (gridAt(d.item.page) != null) openFrame(d.item) }
                moved = null
                filled?.let { f -> pager.post { if (f in layout.items && folderPanel == null) openFolder(f) } }; filled = null
            }
        }
        return true
    }

    /** Puts a widget or folder at [area], or in the nearest place with room for it. */
    private fun settle(d: Drag, p: Int, area: RectF) {
        val i = d.item
        val to = if (layout.within(p, area, i).isEmpty()) area else layout.nearestTo(p, area, i)
        if (to == null || i.page == p && i in layout.items && to != area && to == i.rect()) { Toast.makeText(this, "No room here", Toast.LENGTH_SHORT).show(); return }
        d.folder?.apps?.remove(i.entry); layout.items -= i
        i.page = p; layout.items += i
        layout.setRect(i, to)
    }

    private fun dropInDock(d: Drag, l: FloatArray) {
        val full = layout.bar(barPage)
        if (d.item.type == Item.WIDGET) {
            if (d.item in full) return
            if (barPage == Item.DOCK2 && full.isEmpty()) {
                layout.items -= d.item; layout.items += d.item
                d.item.apply { page = Item.DOCK2; x = 0; y = 0; w = 4; h = 1; frame = null }
            } else Toast.makeText(this, "Widgets go on the dock's second page, when it's empty", Toast.LENGTH_LONG).show()
            return
        }
        if (full.any { it.type == Item.WIDGET }) { Toast.makeText(this, "This page holds a widget", Toast.LENGTH_SHORT).show(); return }
        val (folder, at) = dockTarget(d, l)
        if (folder != null) { drop(d, barPage, folder.x to 0); return }
        if (!layout.dockInsert(d.item, at, barPage)) { Toast.makeText(this, "The dock is full", Toast.LENGTH_SHORT).show(); return }
        d.folder?.apps?.remove(d.item.entry)
    }

    private fun drop(d: Drag, p: Int, cell: Pair<Int, Int>) {
        val i = d.item
        val (x, y) = cell
        val target = layout.at(p, x, y, i)
        fun detach() { d.folder?.apps?.remove(i.entry); layout.items -= i }
        if (i.small && target?.type == Item.FOLDER) {
            if (target === d.folder) return
            detach()
            if (i.entry !in target.apps) target.apps += i.entry
        } else if (i.small && target?.small == true) {
            if (target.entry == i.entry) return
            detach()
            layout.items -= target
            layout.items += Item(Item.FOLDER, p, target.x, target.y, apps = mutableListOf(target.entry, i.entry))
        } else {
            val spot = layout.nearest(p, x, y, i.w, i.h, i)
            if (spot == null) { Toast.makeText(this, "No room here", Toast.LENGTH_SHORT).show(); return }
            detach()
            val exact = i.frame
            i.page = p; i.x = spot.first; i.y = spot.second
            layout.items += i
            // Keep the size it was stretched to.
            if (exact != null) layout.setRect(i, exact.apply { offsetTo(i.x.toFloat(), i.y.toFloat()) })
        }
    }

    // ---- Folders --------------------------------------------------------------------------------

    private fun openFolder(f: Item) {
        closeFolder()
        val pal = Palette(this)
        val n = f.apps.size
        val cols = Prefs.folderCols(this).takeIf { it > 0 } ?: ceil(Math.sqrt(n.toDouble())).toInt().coerceIn(2, 4)
        val grid = SortGrid(this, cols)
        f.apps.mapNotNull { Apps[it] }.forEach { a ->
            val v = IconView(this, dp(56), true, false)
            v.bind(a.label, a.icon, listOf(a), true)
            v.setOnClickListener { Apps.launch(this, a, v); closeFolder() }
            if (a.pair.isEmpty()) swipes(v, a) { closeFolder() }
            val item = Pairs.loose(a.key)
            pressable(v, item, f) { if (item.type == Item.PAIR) pairMenu(v, item, f) else appMenu(v, a, item, f, fresh = false) }
            grid.add(a.key, v)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = rounded(pal.surface, dp(32).toFloat()); setPadding(dp(14), dp(10), dp(14), dp(14))
            addView(EditText(context).apply {
                setText(f.title); hint = "Folder name"; setSingleLine(); gravity = Gravity.CENTER
                setTextColor(pal.text); setHintTextColor(pal.faint); background = null; textSize = 18f
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) { f.title = s.toString(); this@HomeActivity.layout.save(); layoutSeen = this@HomeActivity.layout.stored }
                })
            }, LinearLayout.LayoutParams(-1, dp(48)))
            addView(ScrollView(context).apply { addView(grid) },
                LinearLayout.LayoutParams(-2, if (n > cols * 4) dp(98 * 4) else -2))
        }
        grid.card = card; folderGrid = grid
        folderPanel = FrameLayout(this).apply {
            setBackgroundColor(0x66000000); isFocusableInTouchMode = true
            setOnClickListener { closeFolder() }
            addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            root.addView(this, FrameLayout.LayoutParams(-1, -1)); requestFocus()
        }
        card.scaleX = 0.85f; card.scaleY = 0.85f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(160).start()
    }

    private fun closeFolder() {
        val p = folderPanel ?: return
        folderPanel = null; folderGrid = null
        // Detached a beat later, because a drag may still be starting from a view inside it.
        p.visibility = View.INVISIBLE
        main.post { root.removeView(p); render() }
    }

    // ---- Drawer ---------------------------------------------------------------------------------

    private var blurred = 0
    /** Blurs the wallpaper in step with the drawer sliding up. In a few steps, since each one re-lays out the window. */
    private fun blur() {
        val full = Prefs.blur(this)
        val up = if (edit != null) 1f else if (drawer.visibility != View.VISIBLE || root.height == 0) 0f else 1 - (drawer.translationY / root.height).coerceIn(0f, 1f)
        val r = full * Math.round(up * 8) / 8
        if (r == blurred) return
        blurred = r
        // Not from inside a draw, where the change would wait for the next one.
        main.post {
            window.attributes = window.attributes.apply {
                blurBehindRadius = r; dimAmount = if (r > 0) 0.02f else 0f
                flags = if (r > 0) flags or BLUR
                    else flags and BLUR.inv()
            }
        }
    }

    private fun cover(on: Boolean) { if (covered != on) { covered = on; TaskbarService.instance?.homeChanged() } }

    private fun openDrawer() {
        cover(true)
        if (!drawerOpen && splitWith == null && Prefs.of(this).getBoolean("auto_keys", false)) drawer.showKeyboard()
        if (!drawerOpen && drawer.visibility != View.VISIBLE) { drawer.translationY = root.height.toFloat(); drawer.visibility = View.VISIBLE }
        drawerOpen = true
        drawer.animate().translationY(0f).setDuration(220).withEndAction(null).start()
        column.animate().alpha(0f).setDuration(180).start()
    }

    private fun closeDrawer(animate: Boolean) {
        if (drawer.visibility != View.VISIBLE) return
        drawerOpen = false; cover(false)
        splitWith = null; pairing = false; drawer.prompt(null)
        val done = Runnable { drawer.visibility = View.INVISIBLE; drawer.reset() }
        drawer.animate().cancel(); column.animate().cancel()
        if (animate) {
            drawer.animate().translationY(root.height.toFloat()).setDuration(200).withEndAction(done).start()
            column.animate().alpha(1f).setDuration(200).start()
        } else { drawer.translationY = root.height.toFloat(); column.alpha = 1f; done.run() }
    }

    // ---- Widgets --------------------------------------------------------------------------------

    private var picker: android.app.Dialog? = null
    private fun pickWidget() { picker = widgetPicker(this, { span(it).let { (w, h) -> "$w × $h" } }, { pendingBar = false }) { addWidget(it) } }

    private fun span(i: AppWidgetProviderInfo): Pair<Int, Int> {
        val g = gridAt(page)
        val cw = g?.cellW ?: dp(80).toFloat(); val ch = g?.cellH ?: dp(90).toFloat()
        return ceil(i.minWidth / cw).toInt().coerceIn(1, layout.cols) to ceil(i.minHeight / ch).toInt().coerceIn(1, layout.rows)
    }

    private fun addWidget(info: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        pendingWidget = id
        val size = sizeFor(info).let { WidgetSize.options(this, info.provider, it.width, it.height, Keep.usual(info) && !pendingBar) }
        if (AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, size)) configure(id)
        else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, size)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), REQ_BIND)
    }

    /** How big a widget will be where it is about to go, in dp. */
    private fun sizeFor(info: AppWidgetProviderInfo): SizeF {
        val d = resources.displayMetrics.density
        if (pendingBar) return SizeF(minOf(400f, resources.displayMetrics.widthPixels / d - 32), 88f)
        val r = layout.items.firstOrNull { pendingStack != 0 && pendingStack in it.stack }?.rect()
            ?: span(info).let { (w, h) -> android.graphics.RectF(0f, 0f, w.toFloat(), h.toFloat()) }
        val g = gridAt(page)
        val w = r.width() * (g?.cellW ?: dp(80).toFloat()) / d; val h = r.height() * (g?.cellH ?: dp(90).toFloat()) / d
        val k = if (Keep.usual(info)) Keep.zoom(info, w, h) else shrink(g?.height?.toFloat() ?: 0f)
        return SizeF(w / k, h / k)
    }

    private fun configure(id: Int) {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return
        val optional = info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (info.configure != null && !optional) {
            sizeFor(info).let { WidgetSize.tell(this, id, it.width, it.height, Keep.usual(info) && !pendingBar) }
            val ok = runCatching { host.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, mayStart()) }.isSuccess
            if (ok) return
        }
        place(id)
    }

    private fun place(id: Int) {
        pendingWidget = 0
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id) ?: return
        if (pendingBar) {
            pendingBar = false
            if (layout.bar(Item.DOCK2).isEmpty()) { layout.items += Item(Item.WIDGET, Item.DOCK2, w = 4, h = 1, widget = id); barPage = Item.DOCK2; commit(); return }
        }
        val (w, h) = span(info)
        val onto = if (pendingStack == 0) null else layout.items.firstOrNull { pendingStack in it.stack }
        pendingStack = 0
        if (onto != null) { onto.stack = onto.stack + id; onto.widget = id; commit(); return }
        val i = Item(Item.WIDGET, w = w, h = h, widget = id)
        layout.placeAnywhere(i, page); commit(); pager.scrollToPosition(i.page / span)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ_PHOTO) { data?.data?.let { editing?.picked(it) }; return }
        if (req == Actions.LENS) { Actions.lensClosed(this); return }
        val id = pendingWidget
        if (id == 0 || req == REQ_AGAIN) return
        if (res != RESULT_OK) { host.deleteAppWidgetId(id); pendingWidget = 0; pendingStack = 0; pendingBar = false }
        else if (req == REQ_BIND) configure(id) else if (req == REQ_CONFIG) place(id)
    }

    inner class WidgetView(c: Context) : AppWidgetHostView(c) {
        var onLong: (() -> Unit)? = null
        /** This, or the box that enlarges it. */
        val whole: View get() = parent as? Keep.Box ?: this
        val kept get() = (parent as? Keep.Box)?.keeps == true
        /** The margin it has, when that isn't the usual one. */
        val edge get() = if (kept) android.graphics.Rect(paddingLeft, paddingTop, paddingRight, paddingBottom) else null
        private var lastSize: SizeF? = null
        private var telling = false
        /** Each size wakes the widget's app, so while it is being resized only a few a second are told. */
        private val tell = Runnable { telling = false; tellNow() }
        fun tellSize() {
            if (trying == null && resize == null) tellNow() else if (!telling) { telling = true; postDelayed(tell, 200) }
        }
        private fun tellNow() {
            val d = resources.displayMetrics.density
            val s = SizeF(width / d, height / d)
            if (lastSize != s && s.width > 0) { lastSize = s; WidgetSize.tell(context, appWidgetId, s.width, s.height, kept, edge) }
        }
        private var fired = false
        private var x0 = 0f; private var y0 = 0f
        private val slop = ViewConfiguration.get(c).scaledTouchSlop
        private val press = Runnable {
            fired = true; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); onLong?.invoke()
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        private fun track(e: MotionEvent) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fired = false; x0 = e.rawX; y0 = e.rawY
                    removeCallbacks(press); postDelayed(press, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> if (abs(e.rawX - x0) > slop || abs(e.rawY - y0) > slop) {
                    removeCallbacks(press)
                    if (fired) { fired = false; popup?.dismiss(); startDrag(whole, Drag(tag as Item, null, false)) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(press)
            }
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean { track(e); return fired }
        override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked != MotionEvent.ACTION_DOWN) track(e); return true }
        override fun onDetachedFromWindow() { removeCallbacks(press); super.onDetachedFromWindow() }
    }

    private inner class PagesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = (layout.pages + span - 1) / span + if (extraPage) 1 else 0
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(
            LinearLayout(this@HomeActivity).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -1); setPadding(side, above, side, 0)
                repeat(span) { addView(CellGrid(context, layout.cols, layout.rows), LinearLayout.LayoutParams(0, -1, 1f)) }
            }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            for (k in 0 until span) fill((h.itemView as ViewGroup).getChildAt(k) as CellGrid, p * span + k)
        }
    }

    // ---- Home gestures ---------------------------------------------------------------------------

    /** Swipe up for apps, swipe down for notifications, double tap to lock, long press for options. */
    private inner class Root(c: Context) : FrameLayout(c) {
        private val slop = ViewConfiguration.get(c).scaledTouchSlop
        private var x0 = 0f; private var y0 = 0f; private var mode = 0; private var allowed = false
        private var vt: VelocityTracker? = null
        private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (empty(e)) act(Prefs.gesture(context, "double"))
                return true
            }
            override fun onLongPress(e: MotionEvent) { if (mode == 0 && empty(e)) openEdit() }
        })

        private fun idle() = frame == null && edit == null && !drawerOpen && folderPanel == null

        private fun hit(v: View, x: Float, y: Float): View? {
            if (v.visibility != VISIBLE) return null
            if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) {
                val k = v.getChildAt(i)
                var kx = x + v.scrollX - k.left - k.translationX; var ky = y + v.scrollY - k.top - k.translationY
                if (v is Keep.Box) { kx /= k.scaleX; ky /= k.scaleY }
                if (kx >= 0 && ky >= 0 && kx < k.width && ky < k.height) hit(k, kx, ky)?.let { return it }
            }
            return if (v is CellGrid || v.parent === pager || v === column || v === pager || v === this) null else v
        }

        private fun empty(e: MotionEvent) = idle() && hit(this, e.x, e.y) == null

        private fun scrollsVertically(v: View?): Boolean {
            var p: View? = v
            while (p != null && p !== this) {
                if (p.canScrollVertically(1) || p.canScrollVertically(-1)) return true
                p = p.parent as? View
            }
            return false
        }

        private var span0 = 0f; private var mid0 = 0f; private var pinched = false
        private fun gap(e: MotionEvent) = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
        private fun mid(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2

        /** Two fingers closing show all pages, and opening goes back. Watched here so it works on top of widgets too. */
        private fun pinch(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> pinched = false
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) { span0 = gap(e); mid0 = mid(e) }
                MotionEvent.ACTION_MOVE -> if (!pinched && e.pointerCount == 2 && popup == null && mode != 2) {
                    val by = gap(e) - span0
                    if (abs(by) < dp(40) || abs(by) < abs(mid(e) - mid0) * 1.5f) return false
                    if (if (by < 0) !idle() else edit == null) return false
                    pinched = true
                    val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(c); c.recycle()
                    if (mode == 1) { vt?.recycle(); vt = null; closeDrawer(false) }
                    mode = 0; column.translationX = 0f
                    if (by < 0) openEdit() else edit?.openNear()
                }
            }
            return pinched
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (pinch(e)) { if (idle()) taps.onTouchEvent(MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }); return true }
            if (idle()) taps.onTouchEvent(e)
            return super.dispatchTouchEvent(e)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.x; y0 = e.y; mode = 0
                    allowed = idle() && !scrollsVertically(hit(this, e.x, e.y))
                }
                MotionEvent.ACTION_MOVE -> return claim(e)
            }
            return false
        }

        private fun claim(e: MotionEvent): Boolean {
            if (!allowed || mode != 0 || popup != null) return false
            if (e.pointerCount > 1) {
                val d = mid(e) - mid0
                // Both fingers the same way is a swipe. Closer together is a pinch.
                if (abs(d) <= slop * 2 || abs(gap(e) - span0) > abs(d)) return false
                mode = 2; act(Prefs.gesture(context, if (d < 0) "up2" else "down2")); return true
            }
            val dx = e.x - x0
            if (Prefs.twoBars(context) && barRow.visibility == VISIBLE && y0 >= column.top + barRow.top && abs(dx) > slop && abs(dx) > abs(e.y - y0) * 1.5f) {
                mode = 4; turnBar(dx < 0); return true
            }
            if (dx > slop && dx > abs(e.y - y0) * 1.5f && screenful == 0 && !pager.canScrollHorizontally(-1)
                && Prefs.of(context).getString("left", "discover") != "none") {
                mode = 3; return true
            }
            val dy = e.y - y0
            if (abs(dy) <= slop || abs(dy) < abs(e.x - x0) * 1.3f) return false
            y0 = e.y
            if (dy < 0) {
                mode = 1; vt = VelocityTracker.obtain()
                drawer.animate().cancel(); drawer.translationY = height.toFloat(); drawer.visibility = VISIBLE
            } else { mode = 2; act(Prefs.gesture(context, "down")) }
            return true
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0) claim(e)
                    if (mode == 3) column.translationX = ((e.x - x0) * 0.5f).coerceAtLeast(0f)
                    if (mode == 1) {
                        vt?.addMovement(e)
                        // The sheet travels faster than the finger so a short swipe is enough.
                        val t = (height + (e.y - y0) * 1.6f).coerceIn(0f, height.toFloat())
                        drawer.translationY = t; column.alpha = (t / height).coerceIn(0f, 1f)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (mode == 3) {
                    column.animate().translationX(0f).setDuration(260).start()
                    mode = 0
                    if (e.actionMasked == MotionEvent.ACTION_UP && e.x - x0 > dp(70)) act(Prefs.of(context).getString("left", "discover")!!)
                } else if (mode == 1) {
                    vt?.computeCurrentVelocity(1000)
                    val v = vt?.yVelocity ?: 0f
                    vt?.recycle(); vt = null; mode = 0
                    if (v < -800 || (v < 800 && drawer.translationY < height * 0.6f)) openDrawer() else closeDrawer(true)
                }
            }
            return true
        }
    }

    private fun needService() =
        Toast.makeText(this, "Turn on the taskbar service in FoldDock settings first", Toast.LENGTH_SHORT).show()

    // ---- Editing pages ---------------------------------------------------------------------------

    private var edit: HomeEdit? = null

    private fun openEdit() {
        if (edit != null) return
        cover(true)
        root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val settings = { page: String -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", page)) }
        edit = HomeEdit(this, layout, page, live = { live[it]?.get() }, shape = { (pager.width - 2 * side) / span to pager.height - above }, shrink = { shrink((pager.height - above).toFloat()) },
            onOpen = { p -> closeEdit(); pager.scrollToPosition(p / span) },
            onSwap = { a, b -> layout.swapPages(a, b); commit() },
            onRemove = { p ->
                val was = before()
                val gone = layout.items.filter { it.page == p }
                doomed += gone.flatMap { it.stack }
                layout.items.removeAll(gone); commit(); offer(was, "Page removed")
            },
            onAdd = { layout.addPage(); commit() },
            onClose = { closeEdit() },
            actions = listOf(
                Act(R.drawable.sec_photo, "Wallpaper") { runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper")) } },
                Act(R.drawable.set_icons, "Icons") { closeEdit(); settings("icons") },
                Act(R.drawable.act_stack, "Widgets") { closeEdit(); pendingStack = 0; pendingBar = false; pickWidget() },
                Act(R.drawable.act_gear, "Settings") { closeEdit(); settings("") },
            )).also {
            it.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            // The page shrinks into its card.
            it.alpha = 0f; it.zoom.scaleX = 1.35f; it.zoom.scaleY = 1.35f
            it.animate().alpha(1f).setDuration(200).start(); it.zoom.animate().scaleX(1f).scaleY(1f).setDuration(240).start()
        }
        column.animate().alpha(0f).scaleX(0.7f).scaleY(0.7f).setDuration(200).start()
    }

    private fun closeEdit() {
        val e = edit ?: return
        edit = null; cover(false)
        e.isEnabled = false
        e.zoom.animate().scaleX(1.35f).scaleY(1.35f).setDuration(180).start()
        e.animate().alpha(0f).setDuration(160).withEndAction { root.removeView(e) }.start()
        column.animate().cancel(); column.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
    }

    companion object {
        var visible = false; private set
        private var told = false
        /** The app list or the page editor is open, which leaves no place for the taskbar. */
        var covered = false; private set
        /** Blur alone draws nothing until something else changes on screen, so it comes with a trace of dimming. */
        private const val BLUR = android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND or android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
        private const val REQ_BIND = 1
        private const val REQ_CONFIG = 2
        private const val REQ_AGAIN = 3
        private const val REQ_PHOTO = 4
    }
}
