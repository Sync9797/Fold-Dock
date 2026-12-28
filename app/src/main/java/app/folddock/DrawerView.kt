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
    private companion object {
        var last: String? = null
        val finder: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
        /** What was typed last. Only that is worth looking for. */
        @Volatile var asking = ""
    }

    /** Apps ticked for a group action, or null when not selecting. */
    private var picked: LinkedHashSet<String>? = null
    val selecting get() = picked != null
    /** While ticking the apps of a folder: that folder, or an empty one for a new one. */
    private var filling: DrawerFolder? = null
    var onBatch: () -> Unit = {}
    var onAddHome: ((List<AppInfo>) -> Unit)? = null
    /** A folder was held. */
    var onFolder: ((DrawerFolder, View) -> Unit)? = null
    /** What swiping up on an app does, if anything. */
    var onSwipe: ((AppInfo) -> (() -> Unit)?)? = null
    private fun swipes(v: IconView, a: AppInfo) {
        // At the right edge, a swipe is for the letters.
        v.up = { if (picked != null || edge && starts.isNotEmpty() && open == null) null else onSwipe?.invoke(a) }
    }
    /** What was found besides apps, and what was searched for then. */
    private var finds: List<Find> = emptyList()
    private var findsFor = ""
    /** Where pages turn sideways, those go in a short list above them instead. */
    private val short = LinearLayout(c).apply { orientation = VERTICAL; visibility = GONE; setPadding(dp(10), 0, dp(10), dp(4)) }
    private val tray = LinearLayout(c)
    private val count = TextView(c)
    private var pageRows = 5
    private var shown: List<AppInfo> = emptyList()
    /** What the list shows: apps, and headings as strings. */
    private var entries: List<Any> = emptyList()
    private val dots = PageDots(c, pal.text, pal.accent)
    /** Apps dragged over it aren't text to be dropped in. */
    val search = @SuppressLint("AppCompatCustomView") object : EditText(c) { override fun onDragEvent(e: android.view.DragEvent) = false }
    private val none = TextView(c)
    /** Other places to look for what was typed. */
    private val beyond = HorizontalScrollView(c)
    private val tabs = LinearLayout(c)
    /** Thumb layout: which page of sections is showing. */
    private val tabDots = PageDots(c, pal.text, pal.accent)
    private var tab: String? = last
    private val list = RecyclerView(c)
    /** Folders, in a row that stays put above the apps. */
    private val shelf = object : HorizontalScrollView(c) {
        // When they all fit, a sideways swipe there is for the next section.
        private val scrolls get() = canScrollHorizontally(1) || canScrollHorizontally(-1)
        override fun onInterceptTouchEvent(e: MotionEvent) = scrolls && super.onInterceptTouchEvent(e)
        @SuppressLint("ClickableViewAccessibility") override fun onTouchEvent(e: MotionEvent) = scrolls && super.onTouchEvent(e)
    }
    private var folders: List<DrawerFolder> = emptyList()
    private var open: FrameLayout? = null
    /** The apps of the folder that is open. */
    var grid: SortGrid? = null; private set
    private var opened: DrawerFolder? = null
    private val adapter: RecyclerView.Adapter<RecyclerView.ViewHolder> = if (paged) PagesAdapter() else AppsAdapter()
    private val wave = LetterWave(this, pal)
    /** Where each letter starts: a place in the list, or among the apps when they are in pages. In the order of the list. */
    private var starts: List<Int> = emptyList()
    /** Where the apps in order begin, after the most used ones. */
    private var first = 0
    /** The letter being brushed. Apps under others are dimmed. */
    private var letter: String? = null
    /** Something changed while this was out of sight. Drawing it then would be wasted work. */
    private var stale = false
    private val observer: () -> Unit = {
        if (windowVisibility != VISIBLE) stale = true
        else if (Apps.dotsOnly) tabs(search.text.toString().trim())
        else refresh()
    }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v == VISIBLE && stale) refresh() }
    private fun tabs(q: String) = drawTabs(q.isEmpty() && !searching && Prefs.of(context).getBoolean("categories", true))

    init {
        orientation = VERTICAL
        val solid = (if (overWallpaper) Prefs.drawerSolid(c) else Prefs.panelSolid(c)) * 255 / 100
        // Where Android's own blur is off, as on Samsung phones.
        if (Prefs.blur(c) == 0) Glass.put(this, Prefs.of(c).getInt("drawer_blur", 60) * 2, pal.surface and 0xFFFFFF or (0x33 shl 24), if (overWallpaper && dark) 0f else dp(28).toFloat())
        background = rounded(pal.surface and 0xFFFFFF or (solid shl 24), if (overWallpaper && dark) 0f else dp(28).toFloat())
        clipToOutline = true
        isClickable = true
        search.apply {
            hint = "Search apps"; setSingleLine()
            setTextColor(pal.text); setHintTextColor(pal.faint)
            // The drawer's blur shows through.
            background = rounded(if (Prefs.blurs(c)) pal.raised and 0xFFFFFF or (0x99 shl 24) else pal.raised, dp(26).toFloat())
            setPadding(dp(22), 0, dp(22), 0)
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
            setOnEditorActionListener { _, _, _ ->
                shown.firstOrNull()?.takeIf { text.isNotBlank() }?.let { if (selecting) tick(it) else onLaunch(it, this) }
                    ?: finds.firstOrNull()?.takeIf { findsFor == text.toString().trim() }?.let { pickFind(it) } ?: webSearch()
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
        shelf.apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true; visibility = GONE; setPadding(dp(10), 0, dp(10), 0); clipToPadding = false
            addView(android.widget.GridLayout(c))
        }
        if (!thumb) {
            addView(beyond)
            addView(none)
            addView(short)
            tabs.setPadding(dp(16), 0, dp(16), dp(8))
            addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
            addView(shelf, LayoutParams(-1, dp(98)))
        }
        if (paged) {
            list.layoutManager = LinearLayoutManager(c, RecyclerView.HORIZONTAL, false)
            PagerSnapHelper().attachToRecyclerView(list)
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { showPage() }
            })
            // Fit as many rows as the height allows.
            (if (thumb) room else list).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (rowsThatFit() != pageRows) list.post { refresh() }
            }
        } else {
            val lm = GridLayoutManager(c, cols, RecyclerView.VERTICAL, thumb)
            // The folders and section bar can take some of its height as it opens. It should still start at its start.
            list.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot && lm.findFirstVisibleItemPosition() == 0) list.post { lm.scrollToPositionWithOffset(0, 0) } }
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(p: Int) = if (entries.getOrNull(p).let { it is String || it is Find }) cols else 1
            }
            list.layoutManager = lm
            list.clipToPadding = false
        }
        list.adapter = adapter
        list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) = shade(v)
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
        if (thumb) buildThumb() else {
            addView(list, LayoutParams(-1, 0, 1f))
            if (paged) addView(dots, LayoutParams(-1, dp(24)))
        }
        buildTray()
        bottomInset(0)
        refresh()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Apps.observe(observer); refresh() }
    override fun onDetachedFromWindow() { slide?.finish(); Apps.unobserve(observer); super.onDetachedFromWindow() }

    private fun rowsThatFit() = ((if (thumb) room.height - dp(64 + 24) - (if (shelf.visibility == VISIBLE) dp(98) * shelfRows else 0) else list.height) / dp(96)).coerceAtLeast(1)

    fun reset() { slide?.finish(); grabbed = false; endBrush(); closeFolder(); tab = last; sought = false; picked = null; filling = null; searching = false; if (search.text.isNotEmpty()) search.setText(""); list.scrollToPosition(0); hideKeyboard(); refresh() }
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
                PopupMenu(context, v, android.view.Gravity.END).apply {
                    val t = tab
                    if (t != null) menu.add("Edit this section").setOnMenuItemClickListener { settings("section:$t"); true }
                    menu.add(if (t == null) "Sort apps" else "Sort sections").setOnMenuItemClickListener { sortCard(); true }
                    if (overWallpaper) menu.add("New folder").setOnMenuItemClickListener {
                        choose(DrawerFolder("", mutableListOf())); true
                    }
                    menu.add("All sections").setOnMenuItemClickListener { settings("sections"); true }
                    menu.add("Drawer settings").setOnMenuItemClickListener { settings("drawer"); true }
                }.show()
            }
        }
        body.addView(head, LayoutParams(-1, dp(64)))
        body.addView(beyond); body.addView(none); body.addView(short)
        body.addView(shelf, LayoutParams(-1, dp(98)))
        body.addView(list, LayoutParams(-1, -2))
        if (paged) body.addView(dots, LayoutParams(-1, dp(24)))
        // The heading glides from one height to another between sections.
        room.clipChildren = false
        // Only as tall as its apps, so a short section sits at the bottom.
        room.addView(body, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        addView(room, LayoutParams(-1, 0, 1f).apply { topMargin = dp(16) })
        addView(PageStrip(context) { tabDots.current = it }.apply {
            background = rounded(pal.raised, dp(26).toFloat()); clipToOutline = true; addView(tabs)
        }, LayoutParams(-1, dp(58)).apply { setMargins(dp(14), dp(6), dp(14), dp(4)) })
        addView(tabDots, LayoutParams(-1, dp(10)))
    }

    /** Starts selecting with [a] ticked, or stops when null. */
    fun select(a: AppInfo?) {
        // Apps of a folder were being ticked, so back to where that began.
        if (a == null && filling != null) { filling = null; tab = last }
        picked = a?.let { linkedSetOf(it.key) }; refresh()
    }

    /** What can be done with the ticked apps. Sits above the section bar, so other sections stay in reach while selecting. */
    private fun buildTray() {
        tray.apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; background = rounded(pal.raised, dp(26).toFloat()); setPadding(dp(8), 0, dp(4), 0)
            count.apply { textSize = 14f; setTextColor(pal.accent); gravity = android.view.Gravity.CENTER; maxLines = 2 }
            addView(count, LayoutParams(dp(62), -2))
            fun b(icon: Int, name: String, go: (List<AppInfo>) -> Unit) = addView(LinearLayout(context).apply {
                orientation = VERTICAL; gravity = android.view.Gravity.CENTER; tag = if (name == "Done") "done" else "act"
                addView(ImageView(context).apply { setImageResource(icon); setColorFilter(pal.text) }, LayoutParams(dp(22), dp(22)))
                addView(TextView(context).apply { text = name; textSize = 11f; setTextColor(pal.text); maxLines = 1; gravity = android.view.Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
                setOnClickListener { val l = picked.orEmpty().mapNotNull { Apps[it] }; if (l.isNotEmpty()) go(l) }
            }, LayoutParams(0, -1, 1f))
            b(R.drawable.act_select, "Done") { l -> filled(l) }
            b(R.drawable.act_folder, "Folder") { l -> toFolder(l) }
            b(R.drawable.act_section, "Section") { l -> pickSection(l) }
            if (overWallpaper) b(R.drawable.act_add, "Home") { l -> picked = null; onAddHome?.invoke(l) }
            b(R.drawable.act_hide, "Hide") { l -> l.forEach { Apps.hide(context, it.key) }; finish("Hid ${apps(l.size)}. They're under Privacy and data") }
            addView(ImageView(context).apply {
                setImageResource(R.drawable.act_close); setColorFilter(pal.text); contentDescription = "Stop selecting"
                setPadding(dp(11), dp(11), dp(11), dp(11)); setOnClickListener { select(null) }
            }, LayoutParams(dp(44), dp(44)))
        }
        addView(tray, if (thumb) indexOfChild(tabs.parent as View) else childCount, LayoutParams(-1, dp(62)).apply { setMargins(dp(14), dp(6), dp(14), dp(if (thumb) 0 else 10)) })
    }

    private fun apps(n: Int) = if (n == 1) "1 app" else "$n apps"
    private fun finish(s: String) {
        if (filling != null) { filling = null; tab = last }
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
        var icon = "star"
        val box = LinearLayout(context).apply {
            orientation = VERTICAL; setPadding(dp(22), dp(8), dp(22), 0); addView(e, LayoutParams(-1, -2))
            addView(sectionIcons(context, icon, 2) { icon = it }, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        android.app.AlertDialog.Builder(context).setTitle("New section for ${apps(l.size)}").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = e.text.toString().trim()
                if (name.isNotEmpty()) {
                    val s = Section("my_${System.currentTimeMillis()}", name, icon = icon)
                    Sections.save(context, listOf(s) + Sections.list(context)); tab = s.id; move(l, s)
                }
            }.show()
        e.requestFocus()
    }

    // ---- Folders ----

    val folderOpen get() = open != null
    private fun inside(f: DrawerFolder) = Apps.hidden(context).let { h -> f.apps.mapNotNull { Apps[it] }.filter { it.key !in h } }
    private fun changed() { onBatch(); refresh() }

    private fun ask(title: String, now: String, then: (String) -> Unit) {
        val e = EditText(context).apply { hint = "Folder"; setText(now); setSingleLine(); setSelection(text.length)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val box = FrameLayout(context).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(e) }
        android.app.AlertDialog.Builder(context).setTitle(title).setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ -> then(e.text.toString().trim().ifEmpty { "Folder" }) }.show()
        e.requestFocus()
    }
    private fun newFolder(l: List<AppInfo>) = ask("New folder for ${apps(l.size)}", "") { n ->
        DrawerFolders.fill(context, DrawerFolders.list(context), DrawerFolder(n, mutableListOf(), if (filling != null) last else tab), l.map { it.key })
        finish("Folders are at the top of your apps")
    }
    private fun addTo(all: List<DrawerFolder>, f: DrawerFolder, l: List<AppInfo>) {
        DrawerFolders.fill(context, all, f, (f.apps + l.map { it.key }).distinct())
        finish("Added ${apps(l.size)} to ${f.name}")
    }
    /** Puts apps in a new folder, or in one that is there already. */
    fun toFolder(l: List<AppInfo>) {
        val all = DrawerFolders.list(context)
        if (all.isEmpty()) { newFolder(l); return }
        android.app.AlertDialog.Builder(context).setTitle("Put ${apps(l.size)} in")
            .setItems((listOf("+ New folder") + all.map { it.name }).toTypedArray()) { _, i -> if (i == 0) newFolder(l) else addTo(all, all[i - 1], l) }.show()
    }
    fun takeOut(a: AppInfo) {
        closeFolder()
        DrawerFolders.save(context, DrawerFolders.list(context).onEach { it.apps -= a.key }); changed()
    }

    private var shelfRows = 1

    /** Among all apps, folders that don't fit in one row go on in a second. Past that, or in a section, they scroll sideways. */
    private fun drawShelf(show: List<DrawerFolder>) {
        val row = shelf.getChildAt(0) as android.widget.GridLayout
        val tall = if (height > 0) height else resources.displayMetrics.heightPixels
        shelfRows = if (tab == null && show.size > cols && tall > dp(520)) 2 else 1
        shelf.layoutParams = shelf.layoutParams.apply { height = dp(98) * shelfRows }
        row.removeAllViews()
        shelf.visibility = if (show.isEmpty()) GONE else VISIBLE
        val wide = (if (width > 0) width else resources.displayMetrics.widthPixels) - dp(20)
        // When there are more than fit, half of the next one shows that the row scrolls.
        val scrolls = show.size > cols * shelfRows
        val cell = if (scrolls) (wide / (cols + 0.5f)).toInt() else wide / cols
        show.forEachIndexed { n, f ->
            // Scrolling, they run down and then across, so the first ones are all on screen. Otherwise a part-filled row leans towards the thumb.
            val line = if (scrolls) n % shelfRows else n / cols
            val at = if (scrolls) n / shelfRows else n % cols + if (thumb) (cols - (show.size - line * cols)).coerceAtLeast(0) else 0
            val apps = inside(f)
            row.addView(icon().apply {
                bind(f.name, folderBitmap(context, apps.map { it.key }), apps)
                contentDescription = "${f.name} folder"; tag = f
                setOnClickListener {
                    val l = this@DrawerView.picked?.mapNotNull { Apps[it] }
                    if (l == null) openFolder(f) else if (l.isNotEmpty()) addTo(folders, f, l)
                }
                // The panel over other apps can't show the dialogs these need.
                if (overWallpaper) setOnLongClickListener { onFolder?.invoke(f, this); true }
            }, android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(line), android.widget.GridLayout.spec(at)).apply { width = cell; height = dp(98) })
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); if (w != ow) slide?.finish(); if (w != ow) post { refresh() } }

    /** What holding a folder offers, besides dragging it to the home screen. */
    fun folderActs(f: DrawerFolder) = listOf(
        Act(R.drawable.act_section, "Section") {
            val to = sections
            android.app.AlertDialog.Builder(context).setTitle("Show ${f.name} in")
                .setSingleChoiceItems(to.map { it.name }.toTypedArray(), to.indexOfFirst { it.id == home(f) }) { d, i ->
                    change(f) { it.section = to[i].id }; d.dismiss()
                }.setNegativeButton("Cancel", null).show()
        },
        Act(R.drawable.act_select, "Choose apps") { choose(f) },
        Act(R.drawable.act_edit, "Rename") { ask("Rename folder", f.name) { n -> change(f) { it.name = n } } },
        Act(R.drawable.act_remove, "Remove") { DrawerFolders.save(context, DrawerFolders.list(context).also { it.remove(stored(it, f)) }); changed() },
    )
    private fun change(f: DrawerFolder, how: (DrawerFolder) -> Unit) {
        val all = DrawerFolders.list(context)
        stored(all, f)?.let { how(it); DrawerFolders.save(context, all) }
        changed()
    }
    /** The apps of [f] to show, for a copy on the home screen. */
    fun shownIn(f: DrawerFolder) = inside(f).map { it.key }

    /** The folder as it is stored now. Folders have no ids, so by name and apps. */
    private fun stored(all: List<DrawerFolder>, f: DrawerFolder) = all.firstOrNull { it.name == f.name && it.apps.toSet() == f.apps.toSet() }

    /** Shows every app, section by section, to tick the ones that go in [f]. */
    private fun choose(f: DrawerFolder) {
        slide?.finish(); closeFolder(); filling = f; picked = LinkedHashSet(inside(f).map { it.key }); tab = null
        list.scrollToPosition(0); refresh()
    }
    private fun filled(l: List<AppInfo>) {
        val f = filling ?: return
        if (f.apps.isEmpty()) { newFolder(l); return }
        val all = DrawerFolders.list(context); val now = stored(all, f)
        filling = null; picked = null; tab = last; searching = false; hideKeyboard()
        if (search.text.isNotEmpty()) search.setText("")
        // Hidden apps aren't offered, so they stay.
        if (now != null) DrawerFolders.fill(context, all, now, l.map { it.key } + (now.apps - inside(now).map { it.key }.toSet()))
        changed()
        if (now != null) openFolder(now)
    }

    // ---- Dragging an app within the drawer ----

    /** What the dragged app would join: a folder, or an app to make one with. */
    private var target: View? = null
    private var dragX = 0f; private var dragY = 0f; private var dragged = ""
    /** Scrolls while the finger rests near an edge. Starts after a moment, as many apps are picked up there. */
    private var push = 0
    private val roll = object : Runnable {
        override fun run() {
            when (push) {
                1, -1 -> { list.scrollBy(0, push * dp(7)); aim(); postDelayed(this, 16) }
                2, -2 -> { (list.layoutManager as LinearLayoutManager).let { m ->
                    val to = dots.current + push / 2
                    if (to in 0 until m.itemCount) list.smoothScrollToPosition(to) }; postDelayed(this, 900) }
                3, -3 -> { shelf.scrollBy(push / 3 * dp(7), 0); aim(); postDelayed(this, 16) }
            }
        }
    }
    private fun on(v: View, x: Float, y: Float): Boolean {
        val a = IntArray(2).also { v.getLocationOnScreen(it) }
        return v.isShown && x >= a[0] && x < a[0] + v.width && y >= a[1] && y < a[1] + v.height
    }
    private fun ViewGroup.each() = (0 until childCount).map { getChildAt(it) }

    private fun aim() {
        val row = shelf.getChildAt(0) as ViewGroup
        val at = if (on(shelf, dragX, dragY)) row.each().firstOrNull { on(it, dragX, dragY) }?.takeIf { v -> dragged !in (v.tag as DrawerFolder).apps }
            else if (on(list, dragX, dragY)) list.each().flatMap { if (it is CellGrid) it.each() else listOf(it) }
                .firstOrNull { it is IconView && it.app != null && it.app != dragged && on(it, dragX, dragY) }
                // Only the icon itself, so an app let go beside others doesn't end up in a folder.
                ?.takeIf { v -> val a = IntArray(2).also { v.getLocationOnScreen(it) }; Math.abs(dragX - a[0] - v.width / 2f) < dp(30) }
            else null
        if (at === target) return
        unmark(); target = at
        at?.apply {
            background = rounded(pal.accent and 0xFFFFFF or 0x55000000, dp(22).toFloat())
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    private fun unmark() { target?.background = null; target = null }

    fun dragOver(key: String, x: Float, y: Float) {
        dragged = key; dragX = x; dragY = y
        aim()
        val a = IntArray(2).also { list.getLocationOnScreen(it) }; val near = dp(40)
        val to = if (on(shelf, x, y)) { if (x < near && shelf.canScrollHorizontally(-1)) -3 else if (x > width - near && shelf.canScrollHorizontally(1)) 3 else 0 }
            else if (paged) { if (x < dp(24)) -2 else if (x > width - dp(24)) 2 else 0 }
            else if (y > a[1] + list.height - list.paddingBottom - near && list.canScrollVertically(1)) 1
            else if (y > a[1] - near && y < a[1] + near && list.canScrollVertically(-1)) -1 else 0
        if (to != push) { push = to; removeCallbacks(roll); if (to != 0) postDelayed(roll, 400) }
    }
    fun dragDone() { push = 0; removeCallbacks(roll); unmark() }

    /** Lets go of an app: into a folder, onto another app, or back in the list if it was dragged out of a folder. */
    fun dropHere(key: String, out: Boolean) {
        val v = target; dragDone()
        val all = DrawerFolders.list(context)
        val f = v?.tag as? DrawerFolder; val other = (v as? IconView)?.app
        if (f != null) stored(all, f)?.let { DrawerFolders.fill(context, all, it, it.apps + key); changed() }
        else if (other != null) {
            DrawerFolders.fill(context, all, DrawerFolder("Folder", mutableListOf(), tab), listOf(other, key)); changed()
            ask("Name the folder", "") { n ->
                val l = DrawerFolders.list(context)
                l.firstOrNull { key in it.apps }?.name = n
                DrawerFolders.save(context, l); changed()
            }
        } else if (out) Apps[key]?.let { takeOut(it) }
    }

    /** Above this, a dragged app is on its way to the home screen. */
    fun ceiling() = if (thumb) IntArray(2).also { head.getLocationOnScreen(it) }[1] else 0

    /** Opens over the drawer, inside the same window, so holding and dragging apps works as it does in the list. */
    private fun openFolder(f: DrawerFolder) {
        val over = parent as? FrameLayout ?: return
        closeFolder(); hideKeyboard()
        val apps = inside(f); val n = apps.size
        val most = ((width - dp(60)) / dp(78)).coerceAtLeast(1)
        val across = (Prefs.folderCols(context).takeIf { it > 0 } ?: Math.ceil(Math.sqrt(n.toDouble())).toInt().coerceIn(2, 4)).coerceAtMost(most)
        val grid = SortGrid(context, across)
        apps.forEach { a ->
            val v = icon()
            v.bind(a.label, a.icon, listOf(a), true)
            v.setOnClickListener { onLaunch(a, v); closeFolder() }
            swipes(v, a)
            v.setOnLongClickListener { onLong(a, v); true }
            grid.add(a.key, v)
        }
        val card = LinearLayout(context).apply {
            orientation = VERTICAL; isClickable = true; gravity = android.view.Gravity.CENTER_HORIZONTAL
            background = rounded(pal.surface, dp(32).toFloat()); setPadding(dp(14), dp(10), dp(14), dp(14))
            addView(FrameLayout(context).apply {
                addView(TextView(context).apply { text = f.name; textSize = 18f; setTextColor(pal.text); gravity = android.view.Gravity.CENTER
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(44), 0, dp(44), 0) }, FrameLayout.LayoutParams(-1, -1))
                if (overWallpaper) addView(ImageView(context).apply {
                    setImageResource(R.drawable.act_plus); setColorFilter(pal.text); contentDescription = "Choose apps"; setPadding(dp(12), dp(12), dp(12), dp(12))
                    setOnClickListener { choose(f) }
                }, FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.END))
            }, LayoutParams(across * dp(78), dp(48)))
            addView(android.widget.ScrollView(context).apply { addView(grid) }, LayoutParams(-2, if (n > across * 4) dp(98 * 4) else -2))
        }
        show(over, card)
        grid.card = card; this.grid = grid; opened = f
    }

    /** Keeps the order the open folder was dragged into. */
    fun keepOrder() {
        val f = opened ?: return; val keys = grid?.keys ?: return
        val all = DrawerFolders.list(context)
        val it = stored(all, f) ?: return
        val order = keys + (it.apps - keys.toSet())
        it.apps.clear(); it.apps += order
        DrawerFolders.save(context, all); changed()
    }

    private fun sortCard() {
        val over = parent as? FrameLayout ?: return
        // For what is showing: all apps, or the sections.
        val all = tab == null
        val now = if (all) Prefs.sort(context) else Prefs.sortIn(context)
        show(over, menuView(context, (if (all) Prefs.sorts else Prefs.sortsIn).map { (k, s) -> (if (k == now) "$s  ✓" else s) to {
            closeFolder(); Prefs.of(context).edit().putString(if (all) "sort" else "sort_in", k).apply(); list.scrollToPosition(0); changed()
        } }))
    }

    /** Lays [card] over the drawer. [closeFolder] takes it away. */
    private fun show(over: FrameLayout, card: View) {
        closeFolder()
        open = FrameLayout(context).apply {
            setBackgroundColor(0x66000000); elevation = dp(2).toFloat(); setOnClickListener { closeFolder() }
            addView(card, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            over.addView(this, FrameLayout.LayoutParams(-1, -1))
        }
        card.scaleX = 0.85f; card.scaleY = 0.85f; card.alpha = 0f
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(160).start()
    }

    /** True if one was open. */
    fun closeFolder(): Boolean {
        val p = open ?: return false
        open = null; grid = null; opened = null
        // Detached a beat later, because a drag may still be starting from a view inside it.
        p.visibility = INVISIBLE
        p.post { (p.parent as? ViewGroup)?.removeView(p) }
        return true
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
        slide?.finish()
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
        if (Prefs.duck(context)) { Actions.duck(context, search.text.toString().trim()); return }
        runCatching {
            context.startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, search.text.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun refresh() {
        stale = false
        val q = search.text.toString().trim()
        sections = Sections.list(context).filter { it.on }
        sectionIds = sections.map { it.id }.toSet()
        tray.visibility = if (selecting) VISIBLE else GONE
        ticks()
        name.text = asked ?: filling?.let { if (it.apps.isEmpty()) "New folder" else it.name } ?: sections.firstOrNull { it.id == tab }?.name ?: "All apps"
        name.visibility = if (searching) GONE else VISIBLE
        if (thumb) search.visibility = if (searching) VISIBLE else GONE
        folders = DrawerFolders.list(context)
        tabs(q)
        // Each folder is in one section, and its apps are only in the folder.
        val here = folders.filter { f -> inside(f).isNotEmpty() && (tab == null || home(f) == tab) }
        drawShelf(if (q.isNotEmpty() || searching || filling != null) emptyList() else here)
        if (paged && (if (thumb) room else list).height > 0) pageRows = rowsThatFit()
        if (q.isEmpty()) {
            val away = if (searching || filling != null) emptySet() else folders.flatMap { it.apps }.toSet()
            shown = Apps.sorted(context, if (tab == null) Prefs.sort(context) else Prefs.sortIn(context)).filter { it.key !in away && (tab == null || section(it) == tab) }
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
        beyond.visibility = if (q.isEmpty() || selecting) GONE else VISIBLE
        none.text = if (sum != null) "= $sum   ·   tap to copy" else "Search the web for “$q”"
        if (thumb && !paged) entries = fromBottom(entries)
        lookFurther(if (selecting || asked != null) "" else q)
        none.visibility = if (sum != null || q.isNotEmpty() && shown.isEmpty() && finds.isEmpty()) VISIBLE else GONE
        findLetters(q.isEmpty())
        if (thumb && paged) list.layoutParams = list.layoutParams.apply {
            height = ((shown.size + cols - 1) / cols).coerceIn(if (shelf.visibility == VISIBLE) 0 else 1, pageRows) * dp(96)
        }
        adapter.notifyDataSetChanged()
        dots.count = adapter.itemCount
    }

    /** Finds things besides apps. Those from before stay until the new ones are there, so nothing jumps while typing. */
    private fun lookFurther(q: String) {
        if (q.length < 2 || !Finds.any(context)) { finds = emptyList(); findsFor = "" }
        else if (q != findsFor) {
            val c = context.applicationContext; asking = q
            finder.execute {
                if (asking != q) return@execute
                val l = Finds.look(c, q)
                post { if (search.text.toString().trim() == q && !selecting && asked == null) { finds = l; findsFor = q; refresh() } }
            }
        }
        if (!paged) entries = entries + finds
        else { short.removeAllViews(); finds.take(3).forEach { f -> short.addView(findRow().also { showFind(it, f) }) }; short.visibility = if (finds.isEmpty()) GONE else VISIBLE }
    }
    private fun pickFind(f: Find) { hideKeyboard(); if (f.go(context)) onLeave() else android.widget.Toast.makeText(context, "That didn't open", android.widget.Toast.LENGTH_SHORT).show() }
    private fun findRow() = LinearLayout(context).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(6)); layoutParams = RecyclerView.LayoutParams(-1, dp(56))
        android.util.TypedValue().also { context.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId.let { if (it != 0) setBackgroundResource(it) }
        addView(ImageView(context), LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(16) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            fun line(size: Float, color: Int) = addView(TextView(context).apply { textSize = size; setTextColor(color); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            line(16f, pal.text); line(12f, pal.faint)
        }, LayoutParams(0, -2, 1f))
    }
    private fun showFind(v: LinearLayout, f: Find) {
        (v.getChildAt(0) as ImageView).setImageDrawable(f.icon)
        (v.getChildAt(1) as ViewGroup).let { (it.getChildAt(0) as TextView).text = f.title; (it.getChildAt(1) as TextView).text = f.sub }
        v.setOnClickListener { pickFind(f) }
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
        if (!show) { tabDots.visibility = GONE; return }
        // Choosing apps for a folder shows them all, so every section counts then.
        val homes = if (filling != null) emptyMap() else folders.flatMap { f -> val h = home(f); f.apps.map { it to h } }.toMap()
        fun place(a: AppInfo) = if (a.key in homes) homes[a.key] else section(a)
        val used = Apps.visible(context).mapNotNull { place(it) }.toSet()
        if (tab !in used) tab = null
        tabIds = listOf(null) + sections.map { it.id }.filter { it in used }
        if (thumb) {
            val dotted = Apps.visible(context).filter { it.dot }.mapNotNull { place(it) }.toSet()
            // Whole pages: five on a narrow screen. A wide one shows as many as fit, shared evenly between the pages.
            val wide = (if (width > 0) width else resources.displayMetrics.widthPixels) - dp(28)
            val most = if (wide > dp(480)) wide / dp(54) else 5
            val pages = (tabIds.size + most - 1) / most
            val per = if (most == 5) 5 else (tabIds.size + pages - 1) / pages
            if (wide != tabsWide) { tabsWide = wide; sought = false }
            tabsPer = per; tabDots.count = pages; tabDots.visibility = if (pages > 1) VISIBLE else GONE
            fun cell(n: Int) = if (pages == 1) LayoutParams(0, -1, 1f) else LayoutParams((n % per + 1) * wide / per - n % per * wide / per, -1)
            tabIds.forEachIndexed { n, t ->
                tabs.addView(FrameLayout(context).apply {
                    contentDescription = sections.firstOrNull { it.id == t }?.name ?: "All apps"
                    isSelected = t == tab
                    addView(ImageView(context).apply { setImageResource(Sections.icon(sections.firstOrNull { it.id == t })); setColorFilter(if (t == tab) pal.accent else pal.text) },
                        FrameLayout.LayoutParams(dp(25), dp(25), android.view.Gravity.CENTER))
                    if (t in dotted) addView(View(context).apply { background = rounded(pal.accent, dp(5).toFloat()) },
                        FrameLayout.LayoutParams(dp(9), dp(9), android.view.Gravity.CENTER).apply { leftMargin = dp(12); bottomMargin = dp(12) })
                    if (t == tab) addView(View(context).apply { background = rounded(pal.accent, dp(2).toFloat()) },
                        FrameLayout.LayoutParams(dp(30), dp(4), android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(3) })
                    setOnClickListener { turnTo(t) }
                    if (t != null) setOnLongClickListener { settings("section:$t"); true }
                }, cell(n))
            }
            // The last page is as wide as the others.
            if (pages > 1) for (n in tabIds.size until pages * per) tabs.addView(View(context), cell(n))
            reveal()
            return
        }
        tabIds.forEach { t ->
            tabs.addView(TextView(context).apply {
                text = sections.firstOrNull { it.id == t }?.name ?: "All"; textSize = 14f; setPadding(dp(16), dp(9), dp(16), dp(9))
                setTextColor(if (t == tab) pal.surface else pal.text)
                background = rounded(if (t == tab) pal.accent else pal.raised, dp(20).toFloat())
                setOnClickListener { turnTo(t) }
            }, LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        reveal()
    }

    private var sections: List<Section> = emptyList()
    private var sectionIds: Set<String> = emptySet()
    private var tabIds: List<String?> = listOf(null)
    private fun section(a: AppInfo) = Sections.of(context, a, sectionIds)

    /** The section a folder is in. */
    private fun home(f: DrawerFolder) = f.section?.takeIf { it in sectionIds } ?: inside(f).groupingBy { section(it) }.eachCount().maxByOrNull { it.value }?.key

    private fun pick(t: String?) {
        tab = t; if (filling == null) last = t
        list.scrollToPosition(0); refresh()
    }

    private var slide: SectionSlide? = null
    /** Opens section [t], sliding over from the one that shows. Under a finger it waits to be moved. */
    private fun turnTo(t: String?, held: Boolean = false) {
        slide?.finish()
        val was = tab; val way = tabIds.indexOf(t).compareTo(tabIds.indexOf(was))
        // Before it has been laid out there is nothing to slide.
        if (way == 0 || !isHardwareAccelerated || windowVisibility != VISIBLE || width == 0 || list.isLayoutRequested) { pick(t); return }
        val place = list.layoutManager?.onSaveInstanceState()
        slide = SectionSlide(this, listOfNotNull(list, shelf, dots.takeIf { paged }), head.takeIf { thumb }, name.takeIf { thumb }, way) { on ->
            slide = null
            if (!on) { pick(was); place?.let { list.layoutManager?.onRestoreInstanceState(it) } }
        }
        pick(t)
        slide?.run { put(0f); if (!held) go(true) }
    }

    private var revealed: String? = null
    private var sought = false
    private var tabsWide = 0; private var tabsPer = 5
    /** Brings the section just opened to the middle of the row. */
    private fun reveal() {
        if (tab == revealed && sought) return
        revealed = tab; sought = true
        val at = tabIds.indexOf(tab)
        if (thumb) tabs.post { (tabs.parent as PageStrip).turn(at / tabsPer) }
        else tabs.post { tabs.getChildAt(at)?.let { v -> (tabs.parent as HorizontalScrollView).let { it.smoothScrollTo(v.left - (it.width - v.width) / 2, 0) } } }
    }

    // ---- Going through all apps by letter, along the right edge ----

    private fun findLetters(all: Boolean) {
        val found = LinkedHashMap<String, Int>()
        if (all && tab == null && Prefs.letters(context) && Prefs.sort(context).let { it == "az" || it == "za" }) {
            val l: List<Any> = if (paged) shown else entries
            first = l.indexOf("") + 1
            if (first > 0) found[LetterWave.STAR] = 0
            for (n in first until l.size) (l[n] as? AppInfo)?.let { found.putIfAbsent(LetterWave.of(it.label), n) }
        }
        if (found.size < 3) found.clear()
        starts = found.values.toList()
        wave.names = found.keys.toList().let { if (thumb) it.reversed() else it }
        if (starts.isEmpty()) endBrush()
    }

    private fun listBox() = android.graphics.Rect(0, 0, list.width, list.height).also { offsetDescendantRectToMyCoords(list, it) }

    private fun brush(x: Float, y: Float) {
        val box = listBox()
        val to = wave.move(x, y, box.top + dp(6).toFloat(), box.bottom - dp(6).toFloat()).let { if (thumb) starts.size - 1 - it else it }
        val near = Math.round(to)
        val name = wave.names[if (thumb) starts.size - 1 - near else near]
        if (name != letter) {
            letter = name; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            for (n in 0 until list.childCount) shade(list.getChildAt(n))
            if (paged) list.scrollToPosition(starts[near] / (cols * pageRows))
        }
        if (paged) return
        val lm = list.layoutManager as LinearLayoutManager
        if (name == LetterWave.STAR) { lm.scrollToPositionWithOffset(0, 0); return }
        // Between two letters it is between their rows, so it glides. The row stays level with the finger where the list allows.
        fun row(n: Int) = ((starts[n.coerceIn(0, starts.size - 1)] - first) / cols).coerceAtLeast(0)
        val low = to.toInt(); val at = row(low) + (row(low + 1) - row(low)) * (to - low)
        val tall = dp(98); val whole = at.toInt()
        val from = (if (thumb) box.bottom - list.paddingBottom - y else y - box.top - list.paddingTop)
            .coerceIn(tall / 2f, maxOf(tall / 2f, box.height() - list.paddingTop - list.paddingBottom - tall / 2f))
        lm.scrollToPositionWithOffset(first + whole * cols, (from - tall / 2f - (at - whole) * tall).toInt())
    }

    /** Whether [x], [y] is beside this sheet, level with its letters. In this view's own terms. */
    fun edgeAt(x: Float, y: Float) = open == null && starts.isNotEmpty() && x >= width && listBox().let { y > it.top && y < it.bottom }
    /** Brushes from out there. */
    fun brushBeside(x: Float, y: Float, over: Boolean) {
        if (over) { endBrush(); return }
        if (starts.isEmpty()) return
        if (!wave.brushing) hideKeyboard()
        brush(x.coerceAtMost(width.toFloat()), y)
    }

    private fun endBrush() {
        wave.end(); if (letter == null) return
        letter = null
        for (n in 0 until list.childCount) shade(list.getChildAt(n), true)
    }

    private fun shade(v: View, slowly: Boolean = false) {
        if (v is CellGrid) { v.each().forEach { shade(it, slowly) }; return }
        val a = if (letter == null || letter == LetterWave.STAR || v !is IconView || v.app?.let { Apps[it] }?.let { LetterWave.of(it.label) } == letter) 1f else .2f
        v.animate().cancel()
        if (slowly) v.animate().alpha(a).setDuration(250).start() else v.alpha = a
    }

    override fun dispatchDraw(cv: android.graphics.Canvas) { super.dispatchDraw(cv); slide?.draw(cv); wave.draw(cv) }

    // Pulling down while the list is at the top closes the sheet.
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var downX = 0f; private var downY = 0f; private var pulling = false
    /** The finger came down on the edge with the letters. */
    private var edge = false
    /** In the scrolling list, a sideways swipe moves between sections. */
    private fun sideways(dx: Float, dy: Float): Boolean {
        if (paged || tabs.childCount == 0 || Math.abs(dx) <= slop * 3 || Math.abs(dx) <= Math.abs(dy) * 2) return false
        slide?.finish()
        val to = tabIds.indexOf(tab) + if (dx < 0) 1 else -1
        if (to in tabIds.indices) turnTo(tabIds[to], true)
        grabbed = true; grabX = downX + Math.copySign(slop * 3f, dx)
        slide?.let { it.put(-it.way * (downX + dx - grabX) / width) }
        parent?.requestDisallowInterceptTouchEvent(true)
        downX = Float.NaN
        return true
    }
    /** A finger is moving from one section to another. */
    private var grabbed = false; private var grabX = 0f
    private val speed = android.view.VelocityTracker.obtain()
    /** From the first touch on, as a quick flick is over soon after it is seen to be one. */
    private fun time(e: MotionEvent) { val raw = MotionEvent.obtain(e); raw.setLocation(e.rawX, e.rawY); speed.addMovement(raw); raw.recycle() }
    private fun drag(e: MotionEvent) {
        val s = slide
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> s?.put(-s.way * (e.x - grabX) / width)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                grabbed = false
                speed.computeCurrentVelocity(1000)
                // Quick flicks count however short they are. Slowly, a third of the way is enough to mean it.
                val took = e.eventTime - e.downTime
                // A long section can take a moment to appear, and then the finger seems to have stopped. A quick swipe is judged as a whole.
                val fast = if (took in 1..300) (e.x - (grabX - Math.copySign(slop * 3f, -(s?.way ?: 0).toFloat()))) * 1000 / took else speed.xVelocity
                val v = -(s?.way ?: 0) * fast
                s?.go(e.actionMasked == MotionEvent.ACTION_UP && (v > dp(300) || v > -dp(300) && s.at > .33f))
            }
        }
    }
    private fun listTop() = IntArray(2).also { list.getLocationOnScreen(it) }[1]
    private var vt: android.view.VelocityTracker? = null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        time(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; pulling = false; grabbed = false
                edge = starts.isNotEmpty() && e.x > width - dp(30) && listBox().let { e.y > it.top && e.y < it.bottom }
            }
            MotionEvent.ACTION_MOVE -> {
                // Taps and holds there still reach the apps.
                if (edge) (e.rawY - downY).let { dy ->
                    if (Math.abs(dy) > slop * .8f && Math.abs(dy) > Math.abs(e.rawX - downX)) {
                        hideKeyboard(); parent?.requestDisallowInterceptTouchEvent(true); brush(e.x, e.y); return true
                    }
                }
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                val onList = downY > listTop() && downY < listTop() + list.height
                // A row of folders too long for the screen scrolls sideways itself.
                val onShelf = shelf.visibility == VISIBLE && (shelf.canScrollHorizontally(1) || shelf.canScrollHorizontally(-1)) &&
                    IntArray(2).also { shelf.getLocationOnScreen(it) }[1].let { downY > it && downY < it + shelf.height }
                if (!onShelf && (onList || thumb && downY < listTop()) && sideways(dx, dy)) return true
                if (dy > slop && dy > Math.abs(dx) && (!list.canScrollVertically(-1) || thumb && !onList)) {
                    pulling = true; downY = e.rawY; hideKeyboard(); return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (wave.brushing) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE) brush(e.x, e.y)
            else if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) endBrush()
            return true
        }
        if (e.actionMasked != MotionEvent.ACTION_DOWN) time(e)
        val raw = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        if (grabbed) { drag(raw); raw.recycle(); return true }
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
        val f = filling
        count.text = if (n == 0) "Tap apps" else if (f == null) "$n\nselected" else "${apps(n)} in ${if (f.apps.isEmpty()) "the new folder" else f.name}"
        count.layoutParams = LayoutParams(if (f == null) dp(62) else 0, -2, if (f == null) 0f else 3f)
        for (i in 0 until tray.childCount) tray.getChildAt(i).let { if (it.tag != null) {
            it.alpha = if (n == 0) 0.4f else 1f; it.visibility = if ((it.tag == "done") == (f != null)) VISIBLE else GONE
        } }
    }

    private fun bind(v: IconView, a: AppInfo) {
        v.bind(a.label, a.icon, listOf(a), true)
        v.picked = picked?.contains(a.key); v.app = a.key; if (v === target) unmark()
        v.setOnClickListener { if (picked != null) tick(a) else onLaunch(a, v) }
        swipes(v, a)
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
        override fun getItemViewType(p: Int) = when (entries[p]) { is String -> 1; Blank -> 2; is Find -> 3; else -> 0 }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = if (type == 1) LinearLayout(context).apply {
                orientation = VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(View(context).apply { setBackgroundColor(pal.raised) }, LayoutParams(-1, dp(1)))
                addView(TextView(context).apply { textSize = 14f; setTextColor(pal.accent); setPadding(0, dp(10), 0, 0) })
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            } else if (type == 3) findRow() else if (type == 2) View(context).apply { layoutParams = RecyclerView.LayoutParams(-1, dp(98)) } else icon().apply { layoutParams = RecyclerView.LayoutParams(-1, dp(98)) }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (val e = entries[p]) {
                is AppInfo -> bind(h.itemView as IconView, e)
                is Find -> showFind(h.itemView as LinearLayout, e)
                is String -> ((h.itemView as LinearLayout).getChildAt(1) as TextView).apply {
                    text = e; visibility = if (e.isEmpty()) GONE else VISIBLE
                }
            }
        }
    }
}
