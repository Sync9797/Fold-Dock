package app.folddock

import android.annotation.SuppressLint
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView

/** App list with search, scrolling vertically like Pixel or in sideways pages like One UI. Shared by the home screen and the taskbar. */
@SuppressLint("ViewConstructor", "SetTextI18n")
class DrawerView(
    c: Context,
    private val onLaunch: (AppInfo, View) -> Unit,
    private val onLong: (AppInfo, View) -> Unit,
    /** Finger dragged the sheet by dy; the flag is true on release, with velocity in px/s. */
    private val onPull: (Float, Boolean, Float) -> Unit,
    /** Something else was opened, so the drawer should get out of the way. */
    private val onLeave: () -> Unit = {},
    /** On the home screen it covers everything and the wallpaper shows through. Over an app it is a solid sheet. */
    private val overWallpaper: Boolean = false,
) : LinearLayout(c) {
    private val dark = Prefs.drawerDark(c)
    private val pal = Palette(c, dark)
    private val cols = Prefs.drawerCols(c)
    private val paged = Prefs.paged(c)
    private val thumb = Prefs.thumb(c)
    /** Thumb layout: name of the section and its buttons, just above the apps. */
    private val head = LinearLayout(c)
    private val name = TextView(c)
    private val room = FrameLayout(c)
    private var searching = false
    private var inset = 0
    private var keyboard = 0
    /** Dark sheets run up behind the status bar, whose icons are white. */
    var topInset = 0
        set(v) { field = v; pad() }
    private object Blank
    /** The section last looked at, which is where the drawer opens next time. */
    private companion object { var last: String? = null }

    /** Apps ticked for a group action, or null when not selecting. */
    private var picked: LinkedHashSet<String>? = null
    val selecting get() = picked != null
    var onBatch: () -> Unit = {}
    var onAddHome: ((List<AppInfo>) -> Unit)? = null
    private val tray = LinearLayout(c)
    private val count = TextView(c)
    private var pageRows = 5
    private var shown: List<AppInfo> = emptyList()
    /** What the list shows: apps, and headings as strings. */
    private var entries: List<Any> = emptyList()
    private val dots = PageDots(c, pal.text)
    val search = EditText(c)
    private val none = TextView(c)
    /** Other places to look for what was typed. */
    private val beyond = HorizontalScrollView(c)
    private val tabs = LinearLayout(c)
    private var tab: String? = last
    private val list = RecyclerView(c)
    private val adapter: RecyclerView.Adapter<RecyclerView.ViewHolder> = if (paged) PagesAdapter() else AppsAdapter()
    private val observer: () -> Unit = { refresh() }

    init {
        orientation = VERTICAL
        val solid = if (overWallpaper) Prefs.drawerSolid(c) * 255 / 100 else if (Prefs.blur(c) > 0) 215 else 250
        background = rounded(pal.surface and 0xFFFFFF or (solid shl 24), if (overWallpaper && dark) 0f else dp(28).toFloat())
        clipToOutline = true
        isClickable = true
        search.apply {
            hint = "Search apps"; setSingleLine()
            setTextColor(pal.text); setHintTextColor(pal.faint)
            background = rounded(pal.raised, dp(26).toFloat())
            setPadding(dp(22), 0, dp(22), 0)
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
            setOnEditorActionListener { _, _, _ ->
                shown.firstOrNull()?.takeIf { text.isNotBlank() }?.let { onLaunch(it, this) } ?: webSearch()
                true
            }
        }
        if (!thumb) addView(search, LayoutParams(-1, dp(52)).apply { setMargins(dp(20), dp(20), dp(20), dp(10)) })
        none.apply {
            setTextColor(pal.accent); textSize = 16f; setPadding(dp(28), dp(18), dp(28), dp(18))
            visibility = GONE; setOnClickListener {
                val sum = Calc.eval(search.text.toString())
                if (sum == null) webSearch()
                else context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Result", sum))
            }
        }
        beyond.apply {
            isHorizontalScrollBarEnabled = false; visibility = GONE; setPadding(dp(16), 0, dp(16), dp(8)); clipToPadding = false
            addView(LinearLayout(c).apply {
                fun chip(s: String, go: (String) -> Unit) = addView(TextView(c).apply {
                    text = s; textSize = 14f; setTextColor(pal.text); setPadding(dp(16), dp(9), dp(16), dp(9)); background = rounded(pal.raised, dp(20).toFloat())
                    setOnClickListener { go(search.text.toString().trim()) }
                }, LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                fun page(s: String) = go(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(s)))
                fun q(s: String) = android.net.Uri.encode(s)
                chip("Web") { webSearch() }
                chip("Play Store") { page("market://search?q=${q(it)}") }
                chip("Maps") { page("geo:0,0?q=${q(it)}") }
                chip("YouTube") { page("https://www.youtube.com/results?search_query=${q(it)}") }
            })
        }
        if (!thumb) {
            addView(beyond)
            addView(none)
            tabs.setPadding(dp(16), 0, dp(16), dp(8))
            addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        }
        if (paged) {
            list.layoutManager = LinearLayoutManager(c, RecyclerView.HORIZONTAL, false)
            PagerSnapHelper().attachToRecyclerView(list)
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { showPage() }
            })
            // Fit as many rows as the height allows.
            (if (thumb) room else list).addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
                val n = ((b - t - if (thumb) dp(64 + 24) else 0) / dp(96)).coerceAtLeast(1)
                if (n != pageRows) { pageRows = n; list.post { refresh() } }
            }
        } else {
            val lm = GridLayoutManager(c, cols, RecyclerView.VERTICAL, thumb)
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(p: Int) = if (entries.getOrNull(p) is String) cols else 1
            }
            list.layoutManager = lm
            list.clipToPadding = false
        }
        list.adapter = adapter
        if (thumb) buildThumb() else {
            addView(list, LayoutParams(-1, 0, 1f))
            if (paged) addView(dots, LayoutParams(-1, dp(24)))
        }
        buildTray()
        bottomInset(0)
        refresh()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Apps.observe(observer); refresh() }
    override fun onDetachedFromWindow() { Apps.unobserve(observer); super.onDetachedFromWindow() }

    fun reset() { tab = last; picked = null; searching = false; if (search.text.isNotEmpty()) search.setText(""); list.scrollToPosition(0); hideKeyboard(); refresh() }
    /** Says what the next tap is for, or null for the usual text. */
    fun prompt(s: String?) { search.hint = s ?: "Search apps"; asked = s; refresh() }
    private var asked: String? = null

    private fun buildThumb() {
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        head.apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(22), 0, dp(12), dp(8))
            name.apply { textSize = 26f; setTextColor(pal.text); typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            addView(name, LayoutParams(0, -2, 1f))
            addView(search, LayoutParams(0, dp(50), 1f).apply { marginEnd = dp(6) })
            fun b(icon: Int, d: String, go: (View) -> Unit) = addView(ImageView(context).apply {
                setImageResource(icon); setColorFilter(pal.text); contentDescription = d; setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener(go)
            }, LayoutParams(dp(48), dp(48)))
            b(R.drawable.sec_search, "Search apps") {
                if (searching) { searching = false; tab = last; hideKeyboard(); if (search.text.isEmpty()) refresh() else search.setText("") } else showKeyboard()
            }
            b(R.drawable.sec_shop, "Play Store") {
                context.packageManager.getLaunchIntentForPackage("com.android.vending")?.let { go(it) }
            }
            // The panel over other apps can't show the dialogs this needs.
            if (overWallpaper) b(R.drawable.act_select, "Select apps") { if (selecting) select(null) else { picked = LinkedHashSet(); refresh() } }
            b(R.drawable.sec_more, "More options") { v ->
                PopupMenu(context, v).apply {
                    val t = tab
                    if (t != null) menu.add("Edit this section").setOnMenuItemClickListener { settings("section:$t"); true }
                    menu.add("All sections").setOnMenuItemClickListener { settings("sections"); true }
                    menu.add("Drawer settings").setOnMenuItemClickListener { settings("drawer"); true }
                }.show()
            }
        }
        body.addView(head, LayoutParams(-1, dp(64)))
        body.addView(beyond); body.addView(none)
        body.addView(list, LayoutParams(-1, -2))
        if (paged) body.addView(dots, LayoutParams(-1, dp(24)))
        // Only as tall as its apps, so a short section sits at the bottom.
        room.addView(body, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        addView(room, LayoutParams(-1, 0, 1f).apply { topMargin = dp(16) })
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true
            background = rounded(pal.raised, dp(26).toFloat()); clipToOutline = true; addView(tabs)
        }, LayoutParams(-1, dp(58)).apply { setMargins(dp(14), dp(6), dp(14), dp(4)) })
    }

    /** Starts selecting with [a] ticked, or stops when null. */
    fun select(a: AppInfo?) { picked = a?.let { linkedSetOf(it.key) }; refresh() }

    /** What can be done with the ticked apps. Sits above the section bar, so other sections stay in reach while selecting. */
    private fun buildTray() {
        tray.apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; background = rounded(pal.raised, dp(26).toFloat()); setPadding(dp(8), 0, dp(4), 0)
            count.apply { textSize = 14f; setTextColor(pal.accent); gravity = android.view.Gravity.CENTER; maxLines = 2 }
            addView(count, LayoutParams(dp(62), -2))
            fun b(icon: Int, name: String, go: (List<AppInfo>) -> Unit) = addView(LinearLayout(context).apply {
                orientation = VERTICAL; gravity = android.view.Gravity.CENTER; tag = "act"
                addView(ImageView(context).apply { setImageResource(icon); setColorFilter(pal.text) }, LayoutParams(dp(22), dp(22)))
                addView(TextView(context).apply { text = name; textSize = 11f; setTextColor(pal.text); maxLines = 1; gravity = android.view.Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
                setOnClickListener { val l = picked.orEmpty().mapNotNull { Apps[it] }; if (l.isNotEmpty()) go(l) }
            }, LayoutParams(0, -1, 1f))
            b(R.drawable.act_section, "Move") { l -> pickSection(l) }
            b(R.drawable.act_newsec, "New section") { l -> newSection(l) }
            if (overWallpaper) b(R.drawable.act_add, "Home") { l -> picked = null; onAddHome?.invoke(l) }
            b(R.drawable.act_hide, "Hide") { l -> l.forEach { Apps.hide(context, it.key) }; finish("Hid ${apps(l.size)}. They're under Privacy and data") }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.act_close); setColorFilter(pal.text); contentDescription = "Stop selecting"
                setPadding(dp(11), dp(11), dp(11), dp(11)); setOnClickListener { select(null) }
            }, LayoutParams(dp(44), dp(44)))
        }
        addView(tray, if (thumb) childCount - 1 else childCount, LayoutParams(-1, dp(62)).apply { setMargins(dp(14), dp(6), dp(14), dp(if (thumb) 0 else 10)) })
    }

    private fun apps(n: Int) = if (n == 1) "1 app" else "$n apps"
    private fun finish(s: String) {
        picked = null; onBatch(); refresh()
        android.widget.Toast.makeText(context, s, android.widget.Toast.LENGTH_SHORT).show()
    }
    private fun move(l: List<AppInfo>, to: Section) {
        l.forEach { Sections.move(context, it.key, to.id) }
        finish("Moved ${apps(l.size)} to ${to.name}")
        // Sort again, so apps like these can follow them.
        Apps.reload(context)
    }
    private fun pickSection(l: List<AppInfo>) {
        val to = sections
        android.app.AlertDialog.Builder(context).setTitle("Move ${apps(l.size)} to")
            .setItems((listOf("+ New section") + to.map { it.name }).toTypedArray()) { _, i -> if (i == 0) newSection(l) else move(l, to[i - 1]) }.show()
    }
    private fun newSection(l: List<AppInfo>) {
        val e = EditText(context).apply { hint = "Name"; setSingleLine(); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val box = FrameLayout(context).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(e) }
        android.app.AlertDialog.Builder(context).setTitle("New section for ${apps(l.size)}").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = e.text.toString().trim()
                if (name.isNotEmpty()) {
                    val s = Section("my_${System.currentTimeMillis()}", name)
                    Sections.save(context, listOf(s) + Sections.list(context)); tab = s.id; move(l, s)
                }
            }.show()
        e.requestFocus()
    }

    private fun go(i: Intent) { runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; onLeave() }
    private fun settings(page: String) = go(Intent(context, SettingsActivity::class.java).putExtra("page", page)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))

    /** Overlay windows aren't told about the keyboard, so look at the screen's own insets while searching. */
    private val lift = object : Runnable {
        override fun run() {
            val m = context.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics
            val ime = m.windowInsets.getInsets(android.view.WindowInsets.Type.ime()).bottom
            val at = IntArray(2).also { getLocationOnScreen(it) }
            val over = if (ime == 0) 0 else (at[1] - translationY.toInt() + height - (m.bounds.height() - ime)).coerceAtLeast(0)
            if (over != keyboard) { keyboard = over; pad() }
            if (isAttachedToWindow && (searching || keyboard > 0)) postDelayed(this, 120)
        }
    }

    private fun pad() = if (thumb) setPadding(0, topInset, 0, maxOf(inset, keyboard) + dp(8)) else setPadding(0, topInset, 0, paddingBottom)

    fun bottomInset(px: Int) = if (thumb) { inset = px; list.setPadding(dp(10), 0, dp(10), 0); pad() } else if (paged) setPadding(0, topInset, 0, px + dp(8)) else list.setPadding(dp(10), 0, dp(10), px + dp(24))
    private fun showPage() { dots.current = (list.layoutManager as LinearLayoutManager).let {
        it.findFirstCompletelyVisibleItemPosition().takeIf { p -> p >= 0 } ?: it.findFirstVisibleItemPosition() }.coerceAtLeast(0) }

    fun showKeyboard() {
        if (thumb) { searching = true; tab = null; refresh(); removeCallbacks(lift); post(lift) }
        search.requestFocus()
        search.post { context.getSystemService(InputMethodManager::class.java).showSoftInput(search, 0) }
    }

    private fun hideKeyboard() {
        search.clearFocus()
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    private fun webSearch() {
        if (search.text.isBlank()) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, search.text.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun refresh() {
        val q = search.text.toString().trim()
        sections = Sections.list(context).filter { it.on }
        sectionIds = sections.map { it.id }.toSet()
        tray.visibility = if (selecting) VISIBLE else GONE
        ticks()
        name.text = asked ?: sections.firstOrNull { it.id == tab }?.name ?: "All apps"
        name.visibility = if (searching) GONE else VISIBLE
        if (thumb) search.visibility = if (searching) VISIBLE else GONE
        drawTabs(q.isEmpty() && !searching && Prefs.of(context).getBoolean("categories", true))
        if (q.isEmpty()) {
            shown = Apps.sorted(context).filter { tab == null || section(it) == tab }
            val top = if (tab == null && !paged && Prefs.sort(context) != "used") Apps.mostUsed(context, cols) else emptyList()
            entries = if (top.isEmpty()) emptyList() else if (Prefs.sort(context) == "category") top else top + ""
            entries = entries + if (tab == null && !paged && Prefs.sort(context) == "category")
                shown.groupBy { section(it) }.flatMap { (id, apps) -> listOf<Any>((sections.firstOrNull { it.id == id }?.name ?: "Apps")) + apps } else shown
        } else {
            fun rank(a: AppInfo): Int {
                val l = a.label
                val initials = l.split(' ').mapNotNull { it.firstOrNull() }.joinToString("")
                return when {
                    l.startsWith(q, true) -> 0
                    l.split(' ').any { it.startsWith(q, true) } -> 1
                    initials.startsWith(q, true) -> 2
                    l.contains(q, true) -> 3
                    else -> 9
                }
            }
            shown = Apps.visible(context).map { it to rank(it) }.filter { it.second < 9 }.sortedBy { it.second }.map { it.first }
            entries = shown
        }
        val sum = Calc.eval(q)
        beyond.visibility = if (q.isEmpty()) GONE else VISIBLE
        none.visibility = if (sum != null || q.isNotEmpty() && shown.isEmpty()) VISIBLE else GONE
        none.text = if (sum != null) "= $sum   ·   tap to copy" else "Search the web for “$q”"
        if (thumb && !paged) entries = fromBottom(entries)
        if (thumb && paged) list.layoutParams = list.layoutParams.apply {
            height = ((shown.size + cols - 1) / cols).coerceIn(1, pageRows) * dp(96)
        }
        adapter.notifyDataSetChanged()
        dots.count = adapter.itemCount
    }

    /** The list runs upwards here: headings go after their apps, and a part-filled row leans right, towards the thumb. */
    private fun fromBottom(l: List<Any>): List<Any> {
        val out = ArrayList<Any>(); var run = ArrayList<Any>(); var title: Any? = null
        fun end() {
            val spare = run.size % cols
            out.addAll(run.dropLast(spare))
            if (spare > 0) { repeat(cols - spare) { out.add(Blank) }; out.addAll(run.takeLast(spare)) }
            title?.let { out.add(it) }
            run = ArrayList()
        }
        l.forEach { if (it is String) {
            // An empty heading is only a line between the most used apps and the rest.
            if (it.isEmpty()) { end(); out.add(it); title = null } else { end(); title = it }
        } else run.add(it) }
        end()
        return out
    }

    private fun drawTabs(show: Boolean) {
        tabs.removeAllViews()
        if (thumb) (tabs.parent as View?)?.visibility = if (show) VISIBLE else GONE
        if (!show) return
        val used = Apps.visible(context).map { section(it) }.toSet()
        if (tab !in used) tab = null
        tabIds = listOf(null) + sections.map { it.id }.filter { it in used }
        if (thumb) {
            val dotted = Apps.visible(context).filter { it.pkg in Apps.dotted }.map { section(it) }.toSet()
            tabIds.forEach { t ->
                tabs.addView(FrameLayout(context).apply {
                    minimumWidth = dp(46); contentDescription = sections.firstOrNull { it.id == t }?.name ?: "All apps"
                    isSelected = t == tab
                    addView(ImageView(context).apply { setImageResource(Sections.icon(t)); setColorFilter(if (t == tab) pal.accent else pal.text) },
                        FrameLayout.LayoutParams(dp(25), dp(25), android.view.Gravity.CENTER))
                    if (t in dotted) addView(View(context).apply { background = rounded(pal.accent, dp(5).toFloat()) },
                        FrameLayout.LayoutParams(dp(9), dp(9), android.view.Gravity.CENTER).apply { leftMargin = dp(12); bottomMargin = dp(12) })
                    if (t == tab) addView(View(context).apply { background = rounded(pal.accent, dp(2).toFloat()) },
                        FrameLayout.LayoutParams(dp(30), dp(4), android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(3) })
                    setOnClickListener { pick(t) }
                    if (t != null) setOnLongClickListener { settings("section:$t"); true }
                }, LayoutParams(0, -1, 1f))
            }
            return
        }
        tabIds.forEach { t ->
            tabs.addView(TextView(context).apply {
                text = sections.firstOrNull { it.id == t }?.name ?: "All"; textSize = 14f; setPadding(dp(16), dp(9), dp(16), dp(9))
                setTextColor(if (t == tab) pal.surface else pal.text)
                background = rounded(if (t == tab) pal.accent else pal.raised, dp(20).toFloat())
                setOnClickListener { pick(t) }
            }, LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
    }

    private var sections: List<Section> = emptyList()
    private var sectionIds: Set<String> = emptySet()
    private var tabIds: List<String?> = listOf(null)
    private fun section(a: AppInfo) = Sections.of(context, a, sectionIds)

    private fun pick(t: String?) {
        tab = t; last = t; list.scrollToPosition(0); refresh()
        val at = tabIds.indexOf(t)
        tabs.post { tabs.getChildAt(at)?.let { v -> (tabs.parent as HorizontalScrollView).smoothScrollTo(v.left - dp(60), 0) } }
    }

    // Pulling down while the list is at the top closes the sheet.
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var pulling = false
    /** In the scrolling list, a sideways swipe moves between sections. */
    private fun sideways(dx: Float, dy: Float): Boolean {
        if (paged || tabs.childCount == 0 || Math.abs(dx) <= slop * 3 || Math.abs(dx) <= Math.abs(dy) * 2) return false
        tabIds.getOrNull(tabIds.indexOf(tab) + if (dx < 0) 1 else -1).let { t -> if (t != null || dx > 0) pick(t) }
        downX = Float.NaN
        return true
    }
    private fun listTop() = IntArray(2).also { list.getLocationOnScreen(it) }[1]
    private var vt: android.view.VelocityTracker? = null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; pulling = false }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                val onList = downY > listTop() && downY < listTop() + list.height
                if ((onList || thumb && downY < listTop()) && sideways(dx, dy)) return true
                if (dy > slop && dy > Math.abs(dx) && (!list.canScrollVertically(-1) || thumb && !onList)) {
                    pulling = true; downY = e.rawY; hideKeyboard(); return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val raw = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = e.rawY; pulling = true }
            MotionEvent.ACTION_MOVE -> if (pulling && thumb && e.rawY - downY < slop && sideways(e.rawX - downX, e.rawY - downY)) pulling = false
            else if (pulling) {
                (vt ?: android.view.VelocityTracker.obtain().also { vt = it }).addMovement(raw)
                onPull((e.rawY - downY).coerceAtLeast(0f), false, 0f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulling) {
                pulling = false
                vt?.computeCurrentVelocity(1000)
                onPull((e.rawY - downY).coerceAtLeast(0f), true, vt?.yVelocity ?: 0f)
                vt?.recycle(); vt = null
            }
        }
        raw.recycle()
        return true
    }

    private fun icon() = IconView(context, (dp(56) * Prefs.iconScale(context)).toInt(), true, false).apply { setPadding(dp(4), 0, dp(4), 0); setTextColor(pal.text) }

    private fun tick(a: AppInfo) {
        val p = picked ?: return
        if (!p.remove(a.key)) p += a.key
        ticks(); adapter.notifyItemRangeChanged(0, adapter.itemCount, Unit)
    }
    private fun ticks() {
        val n = picked?.size ?: 0
        count.text = if (n == 0) "Tap apps" else "$n\nselected"
        for (i in 0 until tray.childCount) tray.getChildAt(i).let { if (it.tag == "act") it.alpha = if (n == 0) 0.4f else 1f }
    }

    private fun bind(v: IconView, a: AppInfo) {
        v.bind(a.label, a.icon, a.pkg in Apps.dotted, Apps.counts[a.pkg] ?: 0)
        v.picked = picked?.contains(a.key)
        v.setOnClickListener { if (picked != null) tick(a) else onLaunch(a, v) }
        v.setOnLongClickListener { if (picked != null) tick(a) else onLong(a, v); true }
    }

    private inner class PagesAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val per get() = cols * pageRows
        override fun getItemCount() = (shown.size + per - 1) / per
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = object : RecyclerView.ViewHolder(
            CellGrid(context, cols, pageRows).apply { layoutParams = RecyclerView.LayoutParams(-1, -1) }) {}

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val g = h.itemView as CellGrid
            g.rows = if (thumb) ((shown.size + cols - 1) / cols).coerceIn(1, pageRows) else pageRows
            g.removeAllViews()
            shown.drop(p * per).take(per).forEachIndexed { i, a ->
                g.addView(icon().also { v -> v.tag = Item(Item.APP, x = i % cols, y = if (thumb) g.rows - 1 - i / cols else i / cols); bind(v, a) })
            }
        }
    }

    private inner class AppsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = entries.size
        override fun getItemViewType(p: Int) = when (entries[p]) { is String -> 1; Blank -> 2; else -> 0 }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = if (type == 1) LinearLayout(context).apply {
                orientation = VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(View(context).apply { setBackgroundColor(pal.raised) }, LayoutParams(-1, dp(1)))
                addView(TextView(context).apply { textSize = 14f; setTextColor(pal.accent); setPadding(0, dp(10), 0, 0) })
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            } else if (type == 2) View(context).apply { layoutParams = RecyclerView.LayoutParams(-1, dp(98)) } else icon().apply { layoutParams = RecyclerView.LayoutParams(-1, dp(98)) }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (val e = entries[p]) {
                is AppInfo -> bind(h.itemView as IconView, e)
                is String -> ((h.itemView as LinearLayout).getChildAt(1) as TextView).apply {
                    text = e; visibility = if (e.isEmpty()) GONE else VISIBLE
                }
            }
        }
    }
}
