package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** A list of categories, each opening its own page. Pages are built by the functions in [pages]. */
@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class SettingsActivity : Activity() {
    private class Page(val id: String, val name: String, val sub: String, val icon: Int, val fill: () -> Unit)
    private class Found(val title: String, val sub: String?, val page: Page)

    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private lateinit var scroll: ScrollView
    /** Shows what the icon settings do, beside or above them so it never scrolls away. */
    private lateinit var pane: LinearLayout
    private var bars = android.graphics.Insets.NONE
    private lateinit var sheet: Sheet
    private var card: LinearLayout? = null
    private var at = ""
    private var unlocked = false
    private val onBack = OnBackInvokedCallback { if (at == "") sheet.close() else open(parent(at)) }
    private val onApps: () -> Unit = { if (Apps.dotsOnly) Unit else if (at == "sections" || at.startsWith("section:") || at == "hidden") fill() else if (at == "icons") { preview(); packSub?.text = packState() } else if (at == "barapps") fill() }

    private val pages = listOf(
        Page("home", "Home screen", "Grid, dock, widget stacks, mirroring, lock layout", R.drawable.set_home, ::homePage),
        Page("manager", "Page manager", "Move and remove home pages", R.drawable.set_pages, ::managerPage),
        Page("icons", "Icons", "Size, shape, icon packs, themed icons", R.drawable.set_icons, ::iconsPage),
        Page("theme", "Theme", "Day and night, drawer blur, taskbar", R.drawable.set_theme, ::themePage),
        Page("drawer", "App drawer", "Reach, scrolling, order, columns", R.drawable.ic_apps, ::drawerPage),
        Page("sections", "App sections", "Sorts your apps, and learns from your moves", R.drawable.set_folder, ::sectionsPage),
        Page("taskbar", "Taskbar", "Where it shows, swipe area, recent apps", R.drawable.set_taskbar, ::taskbarPage),
        Page("barapps", "Taskbar apps", "Apps, folders and a widget on its two pages", R.drawable.act_pin, ::barPage),
        Page("only", "Just the taskbar", "Use it with another launcher", R.drawable.act_popup, ::onlyPage),
        Page("gestures", "Gestures", "Swipes, double tap, two fingers", R.drawable.set_gesture, ::gesturesPage),
        Page("search", "Search and Google", "Search bar, Discover on the far left", R.drawable.set_search, ::searchPage),
        Page("dots", "Notifications", "Dots on app icons", R.drawable.set_bell, ::dotsPage),
        Page("privacy", "Privacy and data", "Hidden apps, and what FoldDock can see", R.drawable.set_lock, ::privacyPage),
        Page("backup", "Backup", "Save or bring back your settings, layouts and sections", R.drawable.set_backup, ::backupPage),
        Page("lab", "Experimental", "Dynamic Glass, desk clock, third app", R.drawable.set_lab, ::labPage),
        Page("glass", "Dynamic Glass", "The screen turns to frosted glass while you fold", R.drawable.set_glass, ::glassPage),
        Page("clock", "Desk clock", "For a phone standing half open, with a quick settings button", R.drawable.pick_clock, ::clockPage),
        Page("third", "Third app", "A tab at the edge that swaps a third app into split screen", R.drawable.act_pair, ::thirdPage),
        Page("setup", "Setup", "Default home app and permissions", R.drawable.set_info, ::setupPage),
        Page("updates", "Updates", "Get new versions of FoldDock", R.drawable.act_update, ::updatesPage),
    )

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        at = (if (b != null) b.getString("at") else intent.getStringExtra("page")).orEmpty()
        barWidget = b?.getInt("bw") ?: 0
        // Hidden apps always ask again after leaving.
        if (at == "hidden") at = "privacy"
        pal = Palette(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply {
            setBackgroundColor(pal.surface); clipToPadding = false; addView(box)
        }
        pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF6A6A6A.toInt(), 0xFF333333.toInt()))
        }
        val body = LinearLayout(this).apply {
            orientation = if (isInner) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(pane, if (isInner) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, -2))
            addView(scroll, if (isInner) LinearLayout.LayoutParams(0, -1, 1.2f) else LinearLayout.LayoutParams(-1, 0, 1f))
        }
        sheet = Sheet(this, body, pal, opening = b == null) { finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0) }
        setContentView(sheet.apply {
            setOnApplyWindowInsetsListener { _, wi ->
                bars = wi.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                sheet.fit(bars, wi.isVisible(WindowInsets.Type.ime())); space(); WindowInsets.CONSUMED
            }
        })
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, onBack)
        Apps.start(this); Apps.observe(onApps)
    }

    private fun space() {
        val shown = pane.visibility == View.VISIBLE
        scroll.setPadding(dp(14), dp(if (shown && !isInner) 10 else 0), dp(14), bars.bottom + dp(32))
        pane.setPadding(dp(12), dp(18), dp(12), dp(18))
    }

    override fun onDestroy() { Apps.unobserve(onApps); super.onDestroy() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("at", at); o.putInt("bw", barWidget) }
    override fun onStop() { super.onStop(); unlocked = false; if (at == "hidden") at = "privacy" }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); barIcons() }
    /** White status bar icons, over the dimmed home screen. */
    private fun barIcons() {
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        window.insetsController?.setSystemBarsAppearance(0, light)
    }

    override fun onResume() {
        super.onResume(); fill()
        // Back from resizing, to where it was started.
        if (at == "home" && intent.getBooleanExtra("resized", false)) { intent.removeExtra("resized"); scroll.postDelayed({ sizeCard?.let { scroll.scrollTo(0, it.top - dp(48)) } }, 60) }
        // Only where it shows, so a search or a half-typed name isn't wiped.
        Updater.onChange = { if (at == "updates") fill() else if (at.isEmpty() && Updater.ready != null && !told) { told = true; fill() } }
        Updater.maybeCheck(this)
        WhatsNew.maybe(this)
    }
    private var told = false
    override fun onPause() { super.onPause(); Updater.onChange = null }

    // ---- Moving between pages --------------------------------------------------------------

    private fun parent(id: String) = when { id.startsWith("section:") -> "sections"; id == "hidden" -> "privacy"; id == "glass" || id == "clock" || id == "third" -> "lab"; else -> "" }

    private fun open(id: String) { at = id; fill(); scroll.scrollTo(0, 0) }

    private fun fill() {
        box.removeAllViews(); card = null
        pane.visibility = if (at == "icons") View.VISIBLE else View.GONE
        space(); if (at == "icons") preview()
        barIcons()
        val page = pages.firstOrNull { it.id == at }
        val section = if (at.startsWith("section:")) Sections.list(this).firstOrNull { it.id == at.substringAfter(':') } else null
        when {
            page != null -> { title(page.name); page.fill() }
            section != null -> { title(section.name); sectionPage(section) }
            at == "hidden" -> { title("Hidden apps"); hiddenPage() }
            else -> mainPage()
        }
    }

    private fun title(s: String) = box.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(context).apply {
            setImageResource(R.drawable.set_back); setColorFilter(pal.text); contentDescription = "Back"
            setPadding(dp(12), dp(12), dp(12), dp(12)); setOnClickListener { open(parent(at)) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(text(s, 26f, pal.text).apply { setPadding(dp(6), 0, 0, 0) })
    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })

    private fun mainPage() {
        box.addView(text("FoldDock settings", 30f, pal.text).apply { setPadding(dp(10), dp(12), 0, dp(14)) })
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(EditText(this).apply {
            hint = "Search settings"; setHintTextColor(pal.faint); setTextColor(pal.text); textSize = 16f; isSingleLine = true
            background = rounded(pal.raised, dp(26).toFloat()); setPadding(dp(20), 0, dp(20), 0)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable) = list(results, e.toString().trim())
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }, LinearLayout.LayoutParams(-1, dp(52)))
        box.addView(results)
        list(results, "")
    }

    private fun list(into: LinearLayout, q: String) {
        into.removeAllViews()
        val outer = box; box = into; card = null
        if (q.isEmpty()) {
            Updater.ready?.let { newCard(); link("Version ${it.version} is ready", "Tap to update FoldDock", R.drawable.act_update) { open("updates") } }
            if (AutoBackup.stuck(this)) { newCard(); link("Backups aren't being saved", "Tap to choose the folder again", R.drawable.set_backup) { open("backup") } }
            val bar = Prefs.of(this).getBoolean("just_bar", false)
            if (!isHome() && !bar || !taskbarOn()) {
                head("Finish setting up")
                if (!isHome() && !bar) homeStep()
                if (!taskbarOn()) taskbarStep()
            }
            val groups = if (bar) listOf("only barapps taskbar", "icons theme", "drawer sections", "dots privacy backup lab setup updates")
                else listOf("home manager icons theme", "drawer sections", "taskbar barapps only", "gestures search dots", "privacy backup lab setup updates")
            groups.forEach { g -> newCard(); g.split(' ').forEach { id -> pages.first { it.id == id }.let { p -> link(p.name, p.sub, p.icon) { open(p.id) } } } }
        } else {
            val found = index.filter { q.lowercase() in "${it.title} ${it.sub.orEmpty()} ${it.page.name}".lowercase() }
            newCard()
            found.forEach { f -> link(f.title, f.page.name, f.page.icon) { open(f.page.id) } }
            if (found.isEmpty()) row("No settings match", null, null)
        }
        box = outer; card = null
    }

    /** Every row on every page, found by building each page into nothing. */
    private val index: List<Found> by lazy {
        val out = mutableListOf<Found>()
        val outer = box
        pages.forEach { p ->
            out += Found(p.name, p.sub, p)
            box = LinearLayout(this); card = null
            note = { t, s -> out += Found(t, s, p) }
            // That one only leads to other pages.
            if (p.id != "lab") p.fill()
        }
        note = null; box = outer; card = null
        out
    }
    private var note: ((String, String?) -> Unit)? = null

    // ---- Pages -----------------------------------------------------------------------------

    private fun isHome() = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
    private fun taskbarOn() = TaskbarService.on(this) && !TaskbarService.stuck(this)
    private fun dotsOn() = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().contains(packageName)

    private fun homeStep() = step("Default home app", "Makes FoldDock your home screen", isHome()) {
        @Suppress("DEPRECATION")
        startActivityForResult(getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_HOME), 1)
    }
    private fun repair() = Repair.run(this) { ok ->
        if (!isDestroyed) { Toast.makeText(this, if (ok) "The taskbar works again" else "That didn't help. Turn its switch off and on again", Toast.LENGTH_LONG).show(); fill() }
    }
    private fun repairRow() {
        if (Repair.ready(this)) toggle("Repair itself", "self_repair", true, "If Android stops the taskbar, FoldDock turns its switch off and on again")
        else step("Repair itself", "Optional. Android sometimes stops the taskbar. With one permission, from Shizuku or a computer, FoldDock can start it again", false) { Repair.explain(this) { fill() } }
    }
    private fun taskbarStep() = if (TaskbarService.stuck(this) && Repair.on(this)) step("Taskbar service", "It's switched on, but Android has stopped it. Tap to start it again", false) { repair() }
        else step("Taskbar service", if (TaskbarService.stuck(this)) "It's switched on, but Android has stopped it. Turn FoldDock taskbar off and on again"
        else "Accessibility access, needed to draw over other apps. If the switch is greyed " +
        "out, open Setup → App info, then ⋮ → Allow restricted settings", taskbarOn()) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    private fun dotsStep() = step("Notification access", "Lets FoldDock see which apps have notifications, and what music plays", dotsOn()) {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun updatesPage() {
        newCard()
        val r = Updater.ready; val busy = Updater.progress
        row("Your version", "FoldDock ${Updater.version(this)}", text("What's new", 15f, pal.accent)).setOnClickListener { WhatsNew.show(this) }
        if (r != null) {
            row("Version ${r.version} is ready", when {
                busy >= 0 -> "Downloading, $busy%"
                Updater.note.isNotEmpty() -> Updater.note
                else -> "Android asks before it installs. Your layout stays as it is"
            }, if (busy >= 0) null else text("Update", 15f, pal.accent)).setOnClickListener { Updater.install(this) }
            if (r.notes.isNotEmpty()) row("What's new", r.notes, null)
        }
        row("Check for updates", if (r == null) Updater.note.ifEmpty { null } else null, if (Updater.checking) null else text("Check", 15f, pal.accent))
            .setOnClickListener { Updater.check(this) }
        val sw = Switch(this).apply { isChecked = Updater.onStart(context); setOnCheckedChangeListener { _, v -> Updater.setOnStart(context, v) } }
        row("Check when settings open", "A few times a day at most. Updates come from FoldDock's GitHub page, and nothing about you is sent", sw).setOnClickListener { sw.toggle() }
        row("Open source licences", "The free software and icons FoldDock is built with", null).setOnClickListener {
            AlertDialog.Builder(this).setTitle("Open source licences").setMessage(assets.open("licenses.txt").bufferedReader().use { it.readText() })
                .setPositiveButton("OK", null).show()
        }
    }

    private fun setupPage() {
        newCard()
        homeStep(); taskbarStep(); repairRow(); dotsStep()
        if (Panes.samsung) step("Three apps side by side", "Optional. Lets app pairs use Samsung's three-way split, set up with Shizuku or a computer", Panes.ready(this)) { Panes.explain(this) { fill() } }
        step("App info", "Permissions and restricted settings", null) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private var sizeCard: View? = null
    private fun homePage() {
        head("Layout")
        toggle("Cover screen mirroring", "mirror", false, "Both screens share one layout, and unfolding shows two pages " +
            "side by side. Off gives each screen its own layout. Neither is lost when you switch") { box.post { fill() } }
        toggle("Lock Home screen layout", "locked", false, "Stops icons and widgets being moved or removed by accident")
        toggle("Add new apps to Home screen", "add_new", false)
        for (s in if (Prefs.mirror(this)) listOf("cover") else if (isInner) listOf("inner", "cover") else listOf("cover", "inner")) {
            head(when { Prefs.mirror(this) -> "Shared grid"; s == "inner" -> "Inner screen grid"; else -> "Cover screen grid" })
            stepper("Columns", "cols_$s", Prefs.defCols(s), 3..12, 1)
            stepper("Rows", "rows_$s", Prefs.defRows(s), 3..12, 1)
            stepper("Dock and taskbar apps", "dock_$s", if (s == "inner") 7 else 5, 3..9, 1)
        }
        head("Size and empty space")
        sizeCard = card
        link("Resize the home screen", "Its size, its icons, and the empty space at the sides, top and bottom, with the home screen in view", R.drawable.act_fine) {
            startActivity(Intent(this, HomeActivity::class.java).putExtra("resize", true)); finish()
        }
        row("Each screen has its own", "This changes the ${if (isInner) "inner" else "cover"} screen. ${if (isInner) "Fold" else "Unfold"} the phone to change the other. Only the icon size is shared", null)
        head("Show")
        toggle("App names", "labels", true)
        toggle("Hide the status bar", "hide_status", false, "On the home screen only. Swipe down from the top to see it")
        toggle("Date and time", "glance", false)
        searchChoice()
        choice("Dock", "dock_look", Prefs.dockLook(this), linkedMapOf("clear" to "Icons only", "bar" to "Solid, like the taskbar", "off" to "Hidden"))
        choice("Taskbar on the home screen", "home_bar", "dockless", linkedMapOf("dockless" to "When the dock is hidden", "always" to "Always", "never" to "Never"))
        row("About the dock and taskbar", "They hold the same apps. To show the taskbar on the home screen, swipe up from the bottom edge. Swiping up higher still opens your apps", null)
        head("Widget stacks")
        row("Making a stack", "Drag one widget onto another, or hold a widget and choose Stack a widget here. Swipe sideways to turn through it", null)
        choice("Turn by themselves", "stack_turn", 0, linkedMapOf(0 to "Off", 10 to "Every 10 seconds", 30 to "Every 30 seconds", 60 to "Every minute"))
        head("Folders")
        choice("Folder columns", "folder_cols", 0, linkedMapOf(0 to "Automatic", 2 to "2", 3 to "3", 4 to "4", 5 to "5", 6 to "6"))
    }

    /** Picks what a gesture does, which can be opening any app. */
    private fun gesture(title: String, key: String, def: String) {
        val p = Prefs.of(this)
        fun name() = p.getString(key, def)!!.let { Actions.names[it] ?: Apps[it.removePrefix("app:")]?.label ?: "Not installed" }
        val v = text(name(), 15f, pal.accent).apply { maxWidth = dp(160) }
        row(title, null, v).setOnClickListener {
            val keys = Actions.names.keys.toList()
            fun put(s: String) { p.edit().putString(key, s).apply(); v.text = name() }
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems((Actions.names.values + "Open an app…").toTypedArray(),
                    keys.indexOf(p.getString(key, def)).let { if (it < 0) keys.size else it }) { d, i ->
                    d.dismiss()
                    if (i < keys.size) put(keys[i]) else Apps.visible(this).let { l ->
                        AlertDialog.Builder(this).setTitle("Open which app?").setItems(l.map { it.label }.toTypedArray()) { _, n -> put("app:" + l[n].key) }.show()
                    }
                }.show()
        }
    }

    // ---- The taskbar with another launcher -----------------------------------------------------------

    private fun homeApps() = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        .map { it.activityInfo }.filter { it.packageName != "com.android.settings" }.distinctBy { it.packageName }

    private fun onlyPage() {
        newCard()
        toggle("Just the taskbar", "just_bar", false, "Keep the launcher you like and use only FoldDock's taskbar. Hides the settings for FoldDock's own home screen") { box.post { fill() } }
        row("How it works", "The taskbar runs by itself, so FoldDock doesn't need to be your home app. Your launcher stays in charge and keeps all its features", null)
        if (!Prefs.of(this).getBoolean("just_bar", false) && note == null) return
        head("Your launcher")
        val now = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        if (note == null) homeApps().filter { it.packageName != packageName || it.packageName == now }.forEach { h ->
            val name = h.applicationInfo.loadLabel(packageManager).toString()
            val mine = h.packageName == now
            row(name, if (mine && now == packageName) "Tap another one to switch" else null, text(if (mine) "In use" else "Use", 15f, if (mine) pal.faint else pal.accent), ImageView(this).apply {
                setImageDrawable(h.applicationInfo.loadIcon(packageManager)); layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(16) }
            }).setOnClickListener {
                if (!mine) {
                    // Only the owner of the phone can change this, on Android's own screen.
                    Toast.makeText(this, "Choose $name on this screen", Toast.LENGTH_LONG).show()
                    runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                }
            }
        }
        head("Taskbar")
        taskbarStep()
        toggle("On your launcher's home screen too", "bar_on_home", true, "Swipe up a short way from the bottom, just as in apps. Off keeps it to apps")
        link("Taskbar apps", "Choose its apps, folders and widget", R.drawable.act_pin) { open("barapps") }
    }

    private fun barPage() {
        val l = Layout(this)
        if (l.isNew && Apps.loaded) l.seed()
        fun save() { l.tidy(); l.save(); fill() }
        head(when { Prefs.mirror(this) -> "First page"; isInner -> "First page, inner screen"; else -> "First page, cover screen" })
        barRows(l, Item.DOCK, ::save)
        if (!Prefs.mirror(this)) row("Each screen has its own", "Fold or unfold the phone to change the other one", null)
        head("Second page")
        toggle("Second page", "bar_two", true, "Swipe sideways on the taskbar to reach it") { box.post { fill() } }
        if (!Prefs.twoBars(this)) return
        val w = l.bar(Item.DOCK2).firstOrNull { it.type == Item.WIDGET }
        if (w != null) {
            row(AppWidgetManager.getInstance(this).getAppWidgetInfo(w.widget)?.loadLabel(packageManager) ?: "Widget", "Four wide, one tall", text("Remove", 15f, pal.accent)).setOnClickListener {
                w.stack.forEach { Widgets.host(this).deleteAppWidgetId(it) }; l.items -= w; save()
            }
            return
        }
        barRows(l, Item.DOCK2, ::save)
        if (l.bar(Item.DOCK2).isEmpty()) row("Use a widget instead", "One widget fills the page", text("+", 24f, pal.accent)).setOnClickListener {
            widgetPicker(this, { "Shown four wide, one tall" }) { info -> addBarWidget(info) }
        }
    }

    /** The apps and folders on one page of the taskbar, with ways to add, drag, open and remove them. */
    private fun barRows(l: Layout, page: Int, save: () -> Unit) {
        val here = l.bar(page)
        val room = l.dock - here.size
        val rows = mutableListOf<View>()
        if (note == null) here.forEach { i ->
            val folder = i.type == Item.FOLDER
            val a = Apps[i.key]
            val name = if (folder) i.title.ifEmpty { "Folder" } else if (i.type == Item.PAIR) Pairs.name(i) else a?.label ?: "App"
            val start = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(grip(name, rows) { from, to ->
                    val list = here.toMutableList(); list.add(to, list.removeAt(from)); list.forEachIndexed { n, it -> it.x = n }; save()
                })
                addView(ImageView(context).apply { setImageBitmap(if (folder) folderBitmap(context, i.apps) else if (i.type == Item.PAIR) Pairs.icon(context, i) else a?.icon) },
                    LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(16) })
            }
            rows += row(name, if (folder) "${i.apps.size} apps. Tap to change" else if (i.type == Item.PAIR) "${i.apps.size} apps, opened together. Tap to change" else null, text("Remove", 15f, pal.accent).apply {
                setPadding(dp(8), dp(10), 0, dp(10)); setOnClickListener { l.items -= i; save() }
            }, start).apply { if (folder) setOnClickListener { editFolder(i, save) } else if (i.type == Item.PAIR) setOnClickListener { Pairs.edit(this@SettingsActivity, i, false, save) } }
        }
        fun full(n: Int): Boolean = (n > room).also { if (it) Toast.makeText(this, "This page holds ${l.dock}. Raise the limit below, or remove some first", Toast.LENGTH_LONG).show() }
        fun add(i: Item) { l.dockInsert(i, l.bar(page).size, page) }
        row("Add apps", if (room > 0) "Room for $room more" else "Full", text("+", 24f, pal.accent)).setOnClickListener {
            pick("Add to the taskbar", Apps.visible(this).filter { a -> here.none { it.key == a.key } }) { p ->
                if (!full(p.size)) { p.forEach { add(Item(Item.APP, key = it.key)) }; save() }
            }
        }
        row("Add an app pair", "Two to four apps that open together", text("+", 24f, pal.accent)).setOnClickListener {
            if (!full(1)) pick("Apps to open together", Apps.visible(this).filter { it.user == android.os.Process.myUserHandle() }) { p ->
                if (p.size !in 2..Pairs.MOST) Toast.makeText(this, "Tick two, three or four apps", Toast.LENGTH_SHORT).show()
                else Item(Item.PAIR, apps = p.map { it.key }.toMutableList()).let { i -> Pairs.edit(this, i, true) { add(i); save() } }
            }
        }
        row("Add a folder", "Several apps behind one icon", text("+", 24f, pal.accent)).setOnClickListener {
            if (!full(1)) pick("Apps in the folder", Apps.visible(this)) { p ->
                if (p.size < 2) Toast.makeText(this, "A folder needs at least two apps", Toast.LENGTH_SHORT).show()
                else ask("Name the folder", "Folder") { n -> add(Item(Item.FOLDER, title = n, apps = p.map { it.key }.toMutableList())); save() }
            }
        }
        if (note == null || page == Item.DOCK) stepper("Most apps on a page", "dock_${Prefs.slot(this)}", if (Prefs.slot(this) == "inner") 7 else 5, 3..9, 1) { box.post { fill() } }
    }

    private fun editFolder(i: Item, save: () -> Unit) {
        AlertDialog.Builder(this).setTitle(i.title.ifEmpty { "Folder" }).setItems(arrayOf("Rename", "Choose apps")) { _, n ->
            if (n == 0) ask("Rename folder", i.title) { i.title = it; save() }
            else pick("Apps in the folder", i.apps.filter { Pairs.isKey(it) || Pins.isKey(it) }.mapNotNull { Apps[it] } + Apps.visible(this), i.apps.toSet()) { p ->
                if (p.size < 2) Toast.makeText(this, "A folder needs at least two apps", Toast.LENGTH_SHORT).show()
                // Keep the order of those already there.
                else { val keys = p.map { it.key }; val kept = i.apps.filter { it in keys }; i.apps.clear(); i.apps += kept + (keys - kept.toSet()); save() }
            }
        }.show()
    }

    private var barWidget = 0
    @Suppress("DEPRECATION")
    private fun addBarWidget(info: AppWidgetProviderInfo) {
        barWidget = Widgets.host(this).allocateAppWidgetId()
        if (AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(barWidget, info.profile, info.provider, null)) setUpBarWidget()
        else startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, barWidget)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), 4)
    }
    private fun setUpBarWidget() {
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(barWidget) ?: return
        val optional = info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        // The dock's second page is four wide and one tall.
        WidgetSize.tell(this, barWidget, minOf(400f, resources.displayMetrics.run { widthPixels / density } - 32), 88f)
        if (info.configure != null && !optional &&
            runCatching { Widgets.host(this).startAppWidgetConfigureActivityForResult(this, barWidget, 0, 5, mayStart()) }.isSuccess) return
        keepBarWidget()
    }
    private fun keepBarWidget() {
        val l = Layout(this)
        if (l.bar(Item.DOCK2).isEmpty()) { l.items += Item(Item.WIDGET, Item.DOCK2, w = 4, h = 1, widget = barWidget); l.save() }
        else Widgets.host(this).deleteAppWidgetId(barWidget)
        barWidget = 0; fill()
    }

    private fun searchChoice() = choice("Search bar", "search_bar", Prefs.searchBar(this), linkedMapOf("both" to "Web and Finder or apps",
        "google" to "Web only", "apps" to "Finder or apps only", "off" to "Hidden"))

    private fun iconsPage() {
        newCard()
        slider("Icon size", "icon_scale", 100, 60, 140, 5) { preview(it) }
        packRow()
        head("Shape")
        shapeGrid()
        head("Names")
        choice("Font", "font", "", Prefs.fonts) { preview() }
        slider("Text size", "name_size", 100, 80, 140, 5)
        head("One app at a time")
        row("Rename an app or change its icon", "Hold it on the home screen or in the drawer, then choose Edit", null)
        newCard()
        toggle("Themed icons", "themed", false, "Tints icons to match your wallpaper, where the app supports it") { Apps.reload(this) }
        toggle("Match missing icons", "match_icons", true, "Redraws apps your icon pack or themed icons leave out, so they look like the rest") { Apps.reload(this) }
        toggle("Shape older icons", "reshape", true, "Gives apps without a modern icon the same outline") { Apps.reload(this) }
        toggle("Shape icon pack icons", "reshape_pack", false, "Most packs have their own outline, so this is usually best off") { Apps.reload(this) }
    }

    private fun preview(scale: Int = Prefs.of(this).getInt("icon_scale", 100)) {
        pane.removeAllViews()
        val l = Layout(this)
        val apps = (l.dockItems.mapNotNull { Apps[it.key] } + Apps.visible(this)).distinctBy { it.key }.take(7)
        val size = (dp(58) * scale / 100f).toInt()
        val labels = Prefs.labels(this)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun add(name: String, b: android.graphics.Bitmap) = row.addView(IconView(this, size, labels, true).apply { bind(name, b) },
            LinearLayout.LayoutParams(0, dp(112), 1f))
        apps.take(3).forEach { add(it.label, it.icon) }
        if (apps.size > 3) add("Folder", folderBitmap(this, apps.drop(3).map { it.key }))
        pane.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** The line under Icon pack, which follows the drawing. */
    private var packSub: TextView? = null
    private fun packState(packs: Map<String, String> = IconPack.installed(this)): String {
        val now = Prefs.of(this).getString("icon_pack", "")!!
        return if (now.isEmpty()) "None" else packs[now]?.let { n -> n + (if (Apps.drawing) "\nDrawing your icons…" else Apps.packSays?.let { "\n$it" } ?: "") } ?: "Not installed"
    }

    private fun packRow() {
        val p = Prefs.of(this)
        val now = p.getString("icon_pack", "")!!
        fun face(pkg: String) = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()
        val start = if (now.isEmpty()) null else ImageView(this).apply {
            setImageDrawable(face(now)); layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(16) }
        }
        val row = row("Icon pack", packState(), text("Change", 15f, pal.accent), start)
        packSub = (0 until row.childCount).firstNotNullOfOrNull { row.getChildAt(it) as? LinearLayout }?.getChildAt(1) as? TextView
        row.setOnClickListener {
            // Asked now, as one may have been installed since the page was drawn.
            val packs = IconPack.installed(this)
            val keys = listOf("") + packs.keys
            val list = object : android.widget.ArrayAdapter<String>(this, android.R.layout.select_dialog_item, keys.map { packs[it] ?: "None" }) {
                override fun getView(i: Int, v: View?, g: android.view.ViewGroup) = (super.getView(i, v, g) as TextView).apply {
                    val d = (if (i == 0) getDrawable(R.drawable.set_icons)?.mutate()?.apply { setTint(pal.faint) } else face(keys[i]))
                    d?.setBounds(0, 0, dp(36), dp(36)); setCompoundDrawables(d, null, null, null); compoundDrawablePadding = dp(16)
                }
            }
            AlertDialog.Builder(this).setTitle("Icon pack").setAdapter(list) { _, i ->
                p.edit().putString("icon_pack", keys[i]).apply(); Apps.reload(this); fill()
            }.show()
        }
    }

    private fun shapeGrid() {
        note?.invoke("Icon shape", "Circle, square, squircle, teardrop, flower")
        val p = Prefs.of(this)
        val now = Prefs.shape(this)
        val per = 5
        Shapes.names.entries.chunked(per).forEach { line ->
            card!!.addView(LinearLayout(this).apply {
                setPadding(dp(12), dp(5), dp(12), dp(5))
                line.forEach { (id, name) ->
                    addView(ImageView(context).apply {
                        val s = dp(38); val on = id == now
                        val b = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888)
                        Canvas(b).drawPath(Shapes.path(id, s.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (on) pal.iconFg else pal.faint })
                        setImageBitmap(b); scaleType = ImageView.ScaleType.CENTER; isSelected = on
                        contentDescription = name; tooltipText = name
                        background = rounded(if (on) pal.iconBg else pal.surface, dp(14).toFloat())
                        setOnClickListener { p.edit().putString("shape", id).apply(); Apps.reload(context); fill() }
                    }, LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
                }
                repeat(per - line.size) { addView(View(context), LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginStart = dp(4); marginEnd = dp(4) }) }
            })
        }
    }

    private fun themePage() {
        newCard()
        choice("Day and night", "theme", "auto", linkedMapOf("auto" to "Follow phone", "light" to "Always light", "dark" to "Always dark")) { recreate() }
        slider("Taskbar solidness", "bar_solid", Prefs.barSolid(this), 20, 100, 5)
        slider("Solidness of its app list", "panel_solid", Prefs.panelSolid(this), 0, 100, 5)
        head("App drawer")
        choice("Colour", "drawer_tone", "dark", linkedMapOf("dark" to "Dark", "auto" to "Same as day and night"))
        slider("Background blur", "drawer_blur", 60, 0, 100, 5)
        slider("Background solidness", "drawer_solid", Prefs.drawerSolid(this), 0, 100, 5)
        if (!getSystemService(android.view.WindowManager::class.java).isCrossWindowBlurEnabled && !Glass.here(this))
            row("Blur is off on this phone right now", "Power saving, or Android's own blur setting, can turn it off", null)
    }

    private fun drawerPage() {
        newCard()
        link("Order of the sections", "Drag them into the order you want, rename them or turn them off", R.drawable.set_folder) { open("sections") }
        newCard()
        choice("Apps start from", "drawer_from", "bottom", linkedMapOf("bottom" to "The bottom, near your thumb", "top" to "The top"))
        choice("Scrolling", "drawer", "vertical", linkedMapOf("vertical" to "Up and down", "pages" to "Left and right pages"))
        choice("Order in All apps", "sort", "az", Prefs.sorts)
        choice("Order in the other sections", "sort_in", "used", Prefs.sortsIn)
        toggle("Scroll by letter", "letters", true, "In All apps, brush up or down the right edge. Works when its order is A to Z or Z to A")
        toggle("Open the keyboard straight away", "auto_keys", false, "Ready to type as soon as the drawer opens")
        toggle("Section tabs", "categories", true, "Swipe sideways to move between them when scrolling up and down")
        newCard()
        stepper("Columns, inner screen", "drawer_inner", 7, 3..12, 1)
        stepper("Columns, cover screen", "drawer_cover", 4, 3..8, 1)
    }

    private fun taskbarPage() {
        head("Show the taskbar")
        toggle("On the inner screen", "taskbar_inner", true)
        toggle("On the cover screen", "taskbar_cover", true)
        barOffRow()
        repairRow()
        head("Opening and closing")
        stepper("Swipe area height", "strip_extra", 16, 0..40, 4, " dp",
            "Sits just above the gesture bar. Swipes starting here never go home. Raise it if the taskbar is hard to open")
        stepper("Swipe area width", "strip_width", 100, 30..100, 10, "%", "Lower it if the area gets in the way of buttons at the bottom of apps")
        stepper("Hide after", "auto_hide", 4, 0..15, 1, " s", "0 keeps it open until you tap elsewhere")
        head("On the bar")
        toggle("Second page", "bar_two", true, "Swipe sideways on the dock or taskbar for more apps, or one wide widget. Fill it from the home screen. Over other apps the taskbar always opens on the first page")
        toggle("Apps button", "bar_apps", true, "Opens all your apps. A solid dock shows it too")
        if (AiSelect.here(this)) { choice("AI Select", "bar_select_by", AiSelect.choice(this), linkedMapOf("button" to "Its own button", "hold" to "Hold the Apps button", "off" to "Off")); selectRows() }
        stepper("Recent apps", "recents", 3, 0..8, 1, "", "The last apps you used, after the divider")
        toggle("Recent apps on their own page", "recents_page", true, "On the cover screen, swipe sideways on the taskbar to see them")
        Panes.missed?.let { m -> row("Copy split screen details", "FoldDock couldn't tell whether the last split opened. This copies how the phone lists it, with the names of open apps, to help fix it", null).setOnClickListener {
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Split screen", m))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        } }
    }

    private fun barOffRow() = offRow("bar_off", Prefs.barOff(this), "Choose apps where swiping up shouldn't open it, such as games", "No taskbar in")

    /** Apps that something stays away from. [off] are their packages, stored as [key]. */
    private fun offRow(key: String, off: Set<String>, none: String, ask: String) {
        val names = Apps.all.filter { it.pkg in off }.distinctBy { it.pkg }.map { it.label }
        row("Off in some apps", if (names.isEmpty()) none else names.joinToString(), text(if (names.isEmpty()) "None" else "${names.size}", 15f, pal.accent)).setOnClickListener {
            val from = Apps.visible(this).filter { it.pkg != packageName }.distinctBy { it.pkg }
            pick(ask, from, from.filter { it.pkg in off }.map { it.key }.toSet()) { p ->
                // Those not in the list, being hidden or uninstalled for now, stay chosen.
                Prefs.of(this).edit().putStringSet(key, (off - from.map { it.pkg }.toSet()) + p.map { it.pkg }).apply(); fill()
            }
        }
    }

    private fun thirdPage() {
        newCard()
        toggle("Third app", ThreeRow.KEY, true, "Two apps are side by side on the inner screen, and a third waits as a tab at the right edge. Turn this off to go back to Samsung's own split screen") { TaskbarService.instance?.homeChanged(); fill() }
        if (ThreeRow.on(this)) {
            row("Add one", "With two apps side by side, hold another in the taskbar and tap Third app", null)
            row("As a pair", "Hold a pair of three apps on the home screen, tap Change pair, and choose Two at a time, the third as a tab", null)
        } else {
            row("Pairs of three", "The ones set to use the tab open as Samsung's three-way split instead. They use the tab again when you turn this back on", null)
            if (Panes.samsung) step("Three apps side by side", "Samsung's three-way split needs a one-time setup, with Shizuku or a computer. Without it, two are split and the third floats", Panes.ready(this)) { Panes.explain(this) { fill() } }
        }
    }

    /** Every clock style, small and running. */
    private fun faces() {
        val p = Prefs.of(this); val now = p.getString(DeskFace.KEY, "simple")
        val strip = LinearLayout(this).apply { setPadding(dp(12), 0, dp(12), dp(12)) }
        var chosen: View? = null
        for ((id, name) in DeskFace.names) strip.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = "$name clock"
            if (id == now) chosen = this
            addView(android.widget.FrameLayout(context).apply {
                background = rounded(android.graphics.Color.BLACK, dp(18).toFloat()).apply { if (id == now) setStroke(dp(3), pal.accent) }
                addView(DeskFace(context).apply {
                    style = id; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    val tick = object : Runnable { override fun run() { if (!isAttachedToWindow) return; val t = System.currentTimeMillis(); show(t, p.getBoolean("desk_seconds", false)); postDelayed(this, 1000 - t % 1000) } }
                    show(System.currentTimeMillis(), p.getBoolean("desk_seconds", false)); post(tick)
                }, android.widget.FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            }, LinearLayout.LayoutParams(dp(168), dp(124)))
            addView(text(name, 14f, if (id == now) pal.accent else pal.text).apply { setPadding(0, dp(6), 0, 0) })
            setOnClickListener { p.edit().putString(DeskFace.KEY, id).apply(); fill() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4); marginEnd = dp(8) })
        card!!.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(strip)
            post { chosen?.let { scrollTo((it.left - (width - it.width) / 2).coerceAtLeast(0), 0) } }
        })
    }

    private fun clockPage() {
        newCard()
        row("Show the clock", "Stand the phone half open. Touch the clock for its close button", text("Open", 15f, pal.accent)).setOnClickListener { DeskActivity.show(this) }
        row("Quick settings button", "Opens the clock from the panel at the top, and closes it again", text("Add", 15f, pal.accent)).setOnClickListener {
            fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
            runCatching {
                getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(android.content.ComponentName(this, ClockTile::class.java), "Desk clock",
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.pick_clock), mainExecutor) { r ->
                    if (r == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) say("It's already in your quick settings")
                    else if (r >= 1000) say("Edit your quick settings and drag Desk clock in")
                }
            }.onFailure { say("Edit your quick settings and drag Desk clock in") }
        }
        if (getSystemService(android.hardware.SensorManager::class.java).getDefaultSensor(android.hardware.Sensor.TYPE_HINGE_ANGLE) != null)
            toggle("Open by itself", DeskStand.KEY, false, "Put the phone down half open, on the home or lock screen: like a laptop, as a tent, or lying down with one half raised. The clock opens once the phone lies still. While it is in your hand, FoldDock takes it that you are just opening it, unless you hold it half open for 8 seconds without using it. It closes when you open it flat or shut it. On the cover screen, Dynamic Glass then clears as soon as the phone is still") { fill() }
        if (Prefs.of(this).getBoolean(DeskStand.KEY, false)) row("What it last saw", DeskStand.story().ifEmpty { "Nothing yet. Fold the phone half open, then look here again" }, null)
        head("Style")
        row("Clock style", "Tap one here, or swipe sideways on the clock itself", null)
        faces()
        head("Look")
        toggle("Seconds", "desk_seconds", false) { fill() }
        toggle("Own brightness", "desk_own", false, "Off uses your phone's brightness") { box.post { fill() } }
        if (Prefs.of(this).getBoolean("desk_own", false)) slider("Brightness", "desk_light", 30, 5, 100, 5)
        head("Music")
        row("What's playing", "Shows the song, with buttons, when music plays. Android only allows that with notification access", null)
        dotsStep()
    }

    /** Each experiment has a page of its own. */
    private fun labPage() {
        for (id in listOf("glass", "clock", "third")) pages.first { it.id == id }.let { p -> newCard(); link(p.name, p.sub, p.icon) { open(p.id) } }
    }

    private fun glassPage() {
        newCard()
        toggle("Dynamic Glass", FoldGlass.KEY, false, "The screen turns to frosted glass while you open or close the phone. An experiment, which may not work well on every phone") {
            FoldGlass.sync(this)
            // It stays with Android as long as it is switched on there, so stop it from here as well.
            if (!FoldGlass.wanted(this)) GlassService.instance?.disableSelf()
            box.postDelayed({ if (at == "glass") fill() }, 400)
        }
        if (!FoldGlass.wanted(this)) {
            row("What it needs", "Its own accessibility switch, apart from the taskbar's, as it has to take a picture of the screen each time you fold. The picture stays in memory for that moment, and is never saved or sent", null)
            return
        }
        val on = GlassService.instance != null
        step("Allow it to see the screen", "Turn on FoldDock Dynamic Glass under Accessibility. On Samsung phones it's under Installed apps. The picture it takes stays in memory, and is never saved or sent", on) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        val live = Hinge.allowed(this)
        step("Follow the hinge", if (live) (if (GlassService.instance?.following == true) "Works: your phone gives the exact angle through Shizuku" else "On, but no exact angle has come in yet. Until then the glass goes by the phone's motion sensor") +
            ". Shizuku has to be started again after the phone restarts"
            else "Optional. Samsung only tells apps when the phone is shut, half open or flat. In between, the glass goes by the phone's motion sensor. Shizuku may be able to read the exact angle from the system log or Android's list of sensor readings", live) {
            ShizukuHelp.grant(this, emptyList(), "FoldDock can use Shizuku for the hinge") { Prefs.of(this).edit().putBoolean("glass_live", true).apply(); fill() }
        }
        if (on) row("See an example", "Plays it on the screen you're using, without folding", text("Play", 15f, pal.accent)).setOnClickListener { GlassService.instance?.play() }
        offRow("glass_off", Prefs.glassOff(this), "Choose apps that should fold without the glass, such as games or videos", "No glass in")
        if (TaskbarService.instance == null && Prefs.glassOff(this).isNotEmpty())
            row("Needs the taskbar service", "It tells Dynamic Glass which app is open. While it is off, the glass shows in every app", null)
        head("Look")
        choice("Which half moves", "glass_half", "left", linkedMapOf("left" to "The left one", "right" to "The right one", "both" to "Both"))
        row("Held sideways", "The top half moves, unless both do", null)
        slider("Blur", "glass_blur", 100, 20, 200, 10)
        slider("Darkness", "glass_dim", 100, 0, 150, 10)
        if (on) {
            head("If it doesn't follow your hand")
            row("Copy hinge details", "Open and close the phone once, then tap this. It copies what your phone says about its hinge, to help fix it", null).setOnClickListener {
                val copy = { s: String? ->
                    getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Hinge",
                        "${android.os.Build.MODEL}, ${android.os.Build.DISPLAY}, Android ${android.os.Build.VERSION.RELEASE}\n${GlassService.instance?.story()}\n-- log\n" + (s ?: "No Shizuku")))
                    Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
                }
                if (live) Hinge.details(this, copy) else copy(null)
            }
        }
    }

    private fun gesturesPage() {
        head("Home screen")
        gesture("Swipe down", "g_down", "notifications")
        gesture("Double tap", "g_double", "lock")
        gesture("Swipe down with two fingers", "g_down2", "none")
        gesture("Swipe up with two fingers", "g_up2", "none")
        gesture("Swipe right on the first page", "left", "discover")
    }

    private fun searchPage() {
        head("Search bar")
        searchChoice()
        choice("Search the web with", "search_with", "google", linkedMapOf("google" to "Google", "duck" to "DuckDuckGo")) { fill() }
        if (Prefs.duck(this)) row("About DuckDuckGo", (if (Actions.hasDuck(this)) "Opens the DuckDuckGo app" else "The DuckDuckGo app isn't on this phone, so searches open in your browser") +
            ". The microphone and camera buttons still use Google", null)
        choice("App search button opens", "right_search", "finder", linkedMapOf("finder" to "Samsung Finder", "apps" to "FoldDock search"))
        finderRow()
        head("In the app search, also find")
        toggle("Phone settings", "find_settings", true, "Such as Wi-Fi, display or battery")
        toggle("Shortcuts of apps", "find_shortcuts", true, "What you also see when holding an app. Needs FoldDock as your home app")
        val people = Switch(this).apply { isChecked = Finds.contacts(context); isClickable = false; isFocusable = false }
        row("Contacts", "Off unless you turn it on. FoldDock looks through them on the phone while you type, and keeps and sends nothing", people).setOnClickListener {
            val p = Prefs.of(this)
            if (Finds.contacts(this)) { p.edit().putBoolean("find_contacts", false).apply(); fill() }
            else { p.edit().putBoolean("find_contacts", true).apply(); if (Finds.mayRead(this)) fill() else requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS), 8) }
        }
        head("Far left of the Home screen")
        gesture("Swipe right on the first page", "left", "discover")
        row("About Discover", "Google opens as its own screen. It no longer lets other launchers place Discover inside a home page", null)
    }

    /** As with Finder, the way in differs between One UI versions. */
    private fun selectRows() {
        val names = AiSelect.ways(this).map { it.name }
        val now = Prefs.of(this).getString("select_via", "")!!.takeIf { it in names }.orEmpty()
        row("How AI Select opens", if (names.isEmpty()) "Samsung Capture is on this phone, but shows no way to open AI Select" else "If the wrong thing opens, or nothing does, try these one by one. ${names.size} found",
            if (names.isEmpty()) null else text(now.ifEmpty { "Automatic" }, 15f, pal.accent).apply { maxWidth = dp(150) }).setOnClickListener {
            if (names.isNotEmpty()) AlertDialog.Builder(this).setTitle("Tap one to try it")
                .setSingleChoiceItems((listOf("Automatic") + names).toTypedArray(), names.indexOf(now) + 1) { d, i ->
                    Prefs.of(this).edit().putString("select_via", if (i == 0) "" else names[i - 1]).apply()
                    d.dismiss(); fill()
                    if (!AiSelect.open(this)) AiSelect.sorry(this)
                }.show()
        }
        row("Copy AI Select details", "If nothing opens it, this copies the names of Samsung Capture's screens, to help fix it", null).setOnClickListener {
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("AI Select", AiSelect.details(this)))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
    }

    /** Finder's entry point differs between One UI versions, so let the owner of the phone find it. */
    private fun finderRow() {
        val names = Actions.finderScreens(this)
        // Before 0.5 this held a bare class name, which no longer counts.
        val now = Prefs.of(this).getString("finder_via", "")!!.takeIf { it in names }.orEmpty()
        val sub = when {
            !Actions.hasFinder(this) -> "Samsung Finder isn't on this phone, so FoldDock search is used"
            names.isEmpty() -> "Finder is installed, but it doesn't let other apps open it"
            else -> "If the wrong thing opens, or nothing does, try these one by one. ${names.size} found"
        }
        row("How Finder opens", sub, if (names.isEmpty()) null else text(if (now.isEmpty()) "Automatic" else now.substringAfterLast('.'), 15f, pal.accent)
            .apply { maxWidth = dp(150) }).setOnClickListener {
            if (names.isNotEmpty()) AlertDialog.Builder(this).setTitle("Tap one to try it")
                .setSingleChoiceItems((listOf("Automatic") + names.map { it.substringAfterLast('.') + if (it.startsWith("com.sec")) " (One UI Home)" else "" }).toTypedArray(), names.indexOf(now) + 1) { d, i ->
                    Prefs.of(this).edit().putString("finder_via", if (i == 0) "" else names[i - 1]).apply()
                    d.dismiss(); fill()
                    if (!Actions.finder(this)) Toast.makeText(this, "That one didn't open", Toast.LENGTH_SHORT).show()
                }.show()
        }
        row("Copy Finder details", "If nothing opens Finder, this copies the names of its screens, to help fix it", null).setOnClickListener {
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Finder", Actions.finderDetails(this)))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dotsPage() {
        newCard()
        toggle("Dots on app icons", "dots", true) { DotsService.live?.sync() }
        toggle("Show how many", "dot_count", false, "A number instead of a plain dot") { DotsService.live?.sync() }
        dotsStep()
        val now = DotsService.live?.takeIf { Prefs.of(this).getBoolean("dots", true) }?.reasons()?.filter { w -> !Apps.loaded || Apps.all.any { it.dotKey == w.app } } ?: return
        head("Showing a dot now")
        if (now.isEmpty()) row("Nothing", "No app has a notification that counts", null)
        now.forEach { w ->
            row(Apps.all.firstOrNull { it.dotKey == w.app }?.label ?: w.app.substringBefore('@'), w.why, text("Clear", 15f, pal.accent)).setOnClickListener {
                DotsService.live?.clear(w.keys)
                window.decorView.postDelayed({ if (!isDestroyed) fill() }, 400)
            }
        }
    }

    private fun managerPage() {
        val l = Layout(this)
        head(when { Prefs.mirror(this) -> "Shared layout"; isInner -> "Inner screen"; else -> "Cover screen" })
        if (!Prefs.mirror(this)) row("Pages for the screen you're using now", "Fold or unfold the phone to change the other one", null)
        else row("Pages 1 and 2 sit side by side when unfolded, then 3 and 4", null, null)
        if (note != null) return
        fun change(f: () -> Unit) { f(); l.save(); fill() }
        fun swap(a: Int, b: Int) = change { l.swapPages(a, b) }
        val strip = LinearLayout(this)
        for (p in 0 until l.pages) strip.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(text("Page ${p + 1}${if (p == l.home) ", default" else ""}", 14f, pal.faint))
            addView(Mini(l, p), LinearLayout.LayoutParams(dp(150), dp(if (isInner) 130 else 210)).apply { topMargin = dp(6) })
            addView(LinearLayout(context).apply {
                fun b(s: String, d: String, ok: Boolean, go: () -> Unit) = addView(text(s, 20f, if (ok) pal.accent else pal.faint).apply {
                    gravity = Gravity.CENTER; contentDescription = d; isEnabled = ok; if (ok) setOnClickListener { go() }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                b("‹", "Move page ${p + 1} left", p > 0) { swap(p, p - 1) }
                b("⌂", "Make page ${p + 1} the default", p != l.home) { l.home = p; fill() }
                b("✕", "Remove page ${p + 1}", true) {
                    val gone = l.items.filter { it.page == p }
                    AlertDialog.Builder(context).setTitle("Remove page ${p + 1}?")
                        .setMessage("Its ${gone.count { it.type != Item.BLANK }} icons and widgets leave the home screen. The apps stay installed.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ -> change {
                            val host = Widgets.host(this@SettingsActivity)
                            gone.flatMap { it.stack }.forEach { host.deleteAppWidgetId(it) }
                            val h = l.home; l.items.removeAll(gone); l.items.forEach { if (it.page > p) it.page-- }; if (h > p) l.home = h - 1
                        } }.show()
                }
                b("›", "Move page ${p + 1} right", p < l.pages - 1) { swap(p, p + 1) }
            })
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(14) })
        card!!.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setPadding(dp(16), dp(10), 0, dp(6)); addView(strip) })
        row("Adding a page", "Pinch the home screen with two fingers, swipe to the last card and tap +", null)
    }

    /** A small drawing of one home page. */
    private inner class Mini(val l: Layout, val page: Int) : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun onDraw(c: Canvas) {
            p.color = pal.surface
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dp(14).toFloat(), dp(14).toFloat(), p)
            val m = dp(8); val cw = (width - 2f * m) / l.cols; val ch = (height - 2f * m) / l.rows
            l.stacked(page).forEach { i ->
                val r = i.rect().let { RectF(m + it.left * cw, m + it.top * ch, m + it.right * cw, m + it.bottom * ch) }
                val icon = Apps[i.key]?.icon
                if (icon != null) {
                    val s = minOf(cw, ch) * 0.9f
                    c.drawBitmap(icon, null, RectF(r.centerX() - s / 2, r.centerY() - s / 2, r.centerX() + s / 2, r.centerY() + s / 2), p)
                } else { p.color = pal.iconBg; r.inset(2f, 2f); c.drawRoundRect(r, dp(4).toFloat(), dp(4).toFloat(), p) }
            }
        }
    }

    private fun sectionsPage() {
        head("Automatic sorting")
        row("How it works", "Each app is scored on its name, its maker, what it says it is and what it can do. Apps you move " +
            "teach it where others from the same maker go. It all runs on your phone", null)
        row("Forget my moves", "Put every app back where automatic sorting would", null).setOnClickListener {
            AlertDialog.Builder(this).setTitle("Forget your moves?").setMessage("Apps you moved by hand go back to automatic sorting.")
                .setNegativeButton("Cancel", null).setPositiveButton("Forget") { _, _ ->
                    val p = Prefs.of(this); val e = p.edit()
                    p.all.keys.filter { it.startsWith("cat_") }.forEach { e.remove(it) }
                    e.apply(); Apps.reload(this)
                }.show()
        }
        head("Sections")
        row("Add a section", "Then choose its apps. To move many at once, use Select in the drawer", text("+", 24f, pal.accent)).setOnClickListener {
            var icon = "star"
            ask("New section", "", sectionIcons(this, icon, 2) { icon = it }) { n ->
                val s = Section("my_${System.currentTimeMillis()}", n, icon = icon)
                Sections.save(this, listOf(s) + Sections.list(this)); open("section:${s.id}")
            }
        }
        if (note != null) return
        val all = Sections.list(this)
        val on = all.filter { it.on }.map { it.id }.toSet()
        val count = Apps.visible(this).groupingBy { Sections.of(this, it, on) }.eachCount()
        head("Order in the drawer: drag by the lines")
        val rows = mutableListOf<View>()
        all.forEach { s ->
            val sw = Switch(this).apply {
                isChecked = s.on; contentDescription = "Show ${s.name}"
                setOnCheckedChangeListener { _, v ->
                    // Apps need somewhere to go, so the last section stays on.
                    if (!v && all.count { it.on } == 1) { isChecked = true; return@setOnCheckedChangeListener }
                    s.on = v; Sections.save(this@SettingsActivity, all); box.post { fill() }
                }
            }
            row(s.name, if (!s.on) "Off" else count[s.id].let { if (it == null) "Empty, so not shown" else if (it == 1) "1 app" else "$it apps" }, sw, LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(grip(s.name, rows) { from, to -> all.add(to, all.removeAt(from)); Sections.save(this@SettingsActivity, all); fill() })
                addView(sectionIcon(s), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
            }).also { rows += it }.setOnClickListener { open("section:${s.id}") }
        }
    }

    /** A handle that drags its row up and down among [rows]. */
    @SuppressLint("ClickableViewAccessibility")
    private fun grip(name: String, rows: List<View>, moved: (Int, Int) -> Unit) = ImageView(this).apply {
        setImageResource(R.drawable.act_drag); setColorFilter(pal.faint); contentDescription = "Drag to reorder $name"
        setPadding(dp(8), dp(12), dp(8), dp(12)); layoutParams = LinearLayout.LayoutParams(dp(40), dp(48)).apply { marginStart = -dp(8); marginEnd = dp(8) }
        var y0 = 0f; var y = 0f; var s0 = 0; var from = 0; var to = 0; var held = false
        fun follow() {
            val row = rows[from]
            val dy = (y - y0 + scroll.scrollY - s0).coerceIn((rows.first().top - row.top).toFloat(), (rows.last().bottom - row.bottom).toFloat())
            row.translationY = dy
            val mid = (row.top + row.bottom) / 2 + dy
            val now = rows.indices.count { it != from && (if (it < from) rows[it].bottom else rows[it].top).toFloat() <
                (if (it < from) row.top + dy + row.height / 2 else mid + row.height / 2 - rows[it].height / 2) }
            if (now != to) {
                to = now; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                rows.forEachIndexed { i, v -> if (i != from) v.animate().translationY(
                    if (i in (from + 1)..to) -row.height.toFloat() else if (i in to until from) row.height.toFloat() else 0f).setDuration(140).start() }
            }
        }
        // Near the top or bottom of the sheet, the list scrolls along.
        val creep = object : Runnable {
            override fun run() {
                if (!held) return
                val a = IntArray(2).also { scroll.getLocationOnScreen(it) }
                val by = if (y < a[1] + dp(70)) -dp(8) else if (y > a[1] + scroll.height - bars.bottom - dp(70)) dp(8) else 0
                if (by != 0) { scroll.scrollBy(0, by); follow() }
                postOnAnimation(this)
            }
        }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    held = true; v.parent.requestDisallowInterceptTouchEvent(true); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    y0 = e.rawY; y = y0; s0 = scroll.scrollY; from = rows.indexOfFirst { row -> generateSequence(v.parent) { p -> p.parent }.any { p -> p === row } }.coerceAtLeast(0); to = from
                    rows[from].apply { setBackgroundColor(pal.iconBg); translationZ = dp(6).toFloat() }
                    postOnAnimation(creep)
                }
                android.view.MotionEvent.ACTION_MOVE -> { y = e.rawY; follow() }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> if (held) {
                    held = false
                    val drop = to != from && e.actionMasked == android.view.MotionEvent.ACTION_UP
                    // Once this touch is over: taking the row away sooner would cancel the touch, and land here again.
                    box.post { if (drop) moved(from, to) else fill() }
                }
            }
            true
        }
    }

    private fun sectionIcon(s: Section) = ImageView(this).apply { setImageResource(Sections.icon(s)); setColorFilter(pal.text) }

    private fun sectionPage(s: Section) {
        val all = Sections.list(this); val i = all.indexOfFirst { it.id == s.id }
        fun put(l: List<Section>) { Sections.save(this, l); fill() }
        newCard()
        row("Name", s.name, null).setOnClickListener { ask("Rename section", s.name) { n -> all[i].name = n; put(all) } }
        row("Icon", if (Prefs.thumb(this)) "Shown at the bottom of the drawer" else "Shown when the drawer's apps start from the bottom", sectionIcon(s).apply { layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)) }).setOnClickListener {
            var d: AlertDialog? = null
            val grid = sectionIcons(this, Sections.iconName(s), 0) { all[i].icon = it; put(all); d?.dismiss() }.apply { setPadding(dp(12), dp(12), dp(12), 0) }
            d = AlertDialog.Builder(this).setTitle("Icon for ${s.name}").setView(android.widget.ScrollView(this).apply { addView(grid) })
                .setNegativeButton("Cancel", null).apply {
                    if (s.icon != null && Sections.isBuilt(s.id)) setNeutralButton("Original") { _, _ -> all[i].icon = null; put(all) }
                }.show()
        }
        row("Position", "Tab ${i + 1} of ${all.size}", LinearLayout(this).apply {
            fun b(icon: Int, d: String, to: Int) = addView(ImageView(context).apply {
                setImageResource(icon); setColorFilter(if (to in all.indices) pal.accent else pal.faint); contentDescription = d
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { if (to in all.indices) { all.add(to, all.removeAt(i)); put(all) } }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            b(R.drawable.set_up, "Move earlier", i - 1); b(R.drawable.set_down, "Move later", i + 1)
        })
        if (!Sections.isBuilt(s.id)) row("Delete section", "Its apps go back to automatic sorting", null).setOnClickListener {
            val p = Prefs.of(this); val e = p.edit()
            p.all.forEach { (k, v) -> if (k.startsWith("cat_") && v == s.id) e.remove(k) }
            e.apply(); all.removeAt(i); Sections.save(this, all); open("sections"); Apps.reload(this)
        }
        val on = all.filter { it.on || it.id == s.id }.map { it.id }.toSet()
        val (mine, others) = Apps.visible(this).partition { Sections.of(this, it, on) == s.id }
        head("Apps")
        row("Add apps", null, text("+", 24f, pal.accent)).setOnClickListener {
            pick("Add to ${s.name}", others) { l -> l.forEach { Sections.move(this, it.key, s.id) }; Apps.reload(this) }
        }
        mine.forEach { a ->
            appRow(a, "Move").setOnClickListener {
                val to = all.filter { it.on && it.id != s.id }
                AlertDialog.Builder(this).setTitle("Move ${a.label} to").setItems(to.map { it.name }.toTypedArray()) { _, n ->
                    Sections.move(this, a.key, to[n].id); Apps.reload(this)
                }.show()
            }
        }
    }

    private fun privacyPage() {
        head("Hidden apps")
        link("Hidden apps", "Kept out of the drawer and search. Still installed, and still in Android's own settings", R.drawable.set_lock) {
            if (Prefs.of(this).getBoolean("hidden_lock", false) && !unlocked) unlock { open("hidden") } else open("hidden")
        }
        val sw = Switch(this).apply { isChecked = Prefs.of(context).getBoolean("hidden_lock", false); isClickable = false; isFocusable = false }
        row("Lock this list", "Asks for your fingerprint, face or PIN before showing hidden apps", sw).setOnClickListener {
            // Needed to turn it off too, or the lock would mean nothing.
            unlock { Prefs.of(this).edit().putBoolean("hidden_lock", !sw.isChecked).apply(); fill() }
        }
        head("Your data")
        row("Nothing leaves your phone", "The internet is only used to look for updates on GitHub. The taskbar sees which app is open, not what's in it. Only the experimental Dynamic Glass takes pictures of the screen, if you turn it on, and it keeps none", null)
        link("What the app search finds", "Contacts are left out unless you turn them on", R.drawable.set_search) { open("search") }
    }

    private fun backupPage() {
        newCard()
        @Suppress("DEPRECATION")
        row("Save a backup", "One file, kept where you choose", null).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "folddock-${java.time.LocalDate.now()}.json"), 2)
        }
        @Suppress("DEPRECATION")
        row("Restore a backup", "Replaces your current settings and layouts", null).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 3)
        }
        head("By itself")
        choice("Back up", "auto_backup", 0, linkedMapOf(0 to "Never", 1 to "Every day", 7 to "Every week", 30 to "Every month")) {
            if (AutoBackup.every(this) > 0 && AutoBackup.folder(this) == null) AutoBackup.choose(this, 7)
            box.post { fill() }
        }
        if (AutoBackup.every(this) > 0 || note != null) {
            row("Folder", AutoBackup.folderName(this) ?: "Not chosen yet. Tap to choose where they go", null).setOnClickListener { AutoBackup.choose(this, 7) }
            if (AutoBackup.folder(this) != null) row("Back up now", if (AutoBackup.failed(this)) "The last one couldn't be saved. Try again, or choose the folder again"
                else AutoBackup.last(this).let { if (it == 0L) "None saved yet" else "Last saved ${android.text.format.DateUtils.formatDateTime(this, it, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME)}" }, null).setOnClickListener {
                AutoBackup.run(this) { ok -> Toast.makeText(this, if (ok) "Backup saved" else "Couldn't save there", Toast.LENGTH_LONG).show(); if (at == "backup" && !isDestroyed) fill() }
            }
            row("The newest five are kept", "Older ones made this way are deleted. Those you save yourself are left alone", null)
        }
        head("What's in it")
        row("Settings", "Everything on these pages, and the hidden apps list", null)
        row("Layouts", "The home pages, dock, taskbar, folders and widgets of both screens", null)
        row("App sections", "Your sections, the apps you moved, and folders in the app list", null)
        row("Your own names and icons", "Including icons made from pictures", null)
        head("After a restore")
        row("Some widgets need setting up again", "What you chose inside a widget is kept by its own app, not by FoldDock", null)
    }

    private fun askRestore(p: Backup.Plan) {
        val n = p.wanted.size
        AlertDialog.Builder(this).setTitle("Restore this backup?")
            .setMessage(listOfNotNull(p.saved?.let { d -> "Saved " + runCatching { java.time.LocalDate.parse(d)
                .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG)) }.getOrDefault(d) + "." },
                "It replaces your current settings, layouts and app sections.",
                if (n == 0) null else "${if (n == 1) "One widget has" else "$n widgets have"} to be added again. Android may ask you to allow that.",
            ).joinToString("\n\n"))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ -> Backup.plan = p; restore() }.show()
    }

    /** Adds the missing widgets one by one, as Android may ask about each, then puts the backup in place. */
    private fun restore() {
        val p = Backup.plan ?: return
        while (true) {
            val w = p.wanted.firstOrNull() ?: break
            val id = Widgets.host(this).allocateAppWidgetId()
            if (runCatching { AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, w.user, w.provider, null) }.getOrDefault(false)) {
                p.ids[w.old] = id; p.wanted.removeFirst(); continue
            }
            Backup.asking = id; Backup.askedInner = isInner
            @Suppress("DEPRECATION")
            if (runCatching { startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, w.provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, w.user), 6) }.isSuccess) return
            widgetAnswer(false)
        }
        Backup.plan = null
        val ok = runCatching { Backup.apply(this, p) }.isSuccess
        Toast.makeText(this, when { !ok -> "Couldn't restore that backup"; p.lost == 0 -> "Backup restored"
            p.lost == 1 -> "Backup restored, except for one widget"; else -> "Backup restored, except for ${p.lost} widgets" }, Toast.LENGTH_LONG).show()
        if (ok) { Apps.reload(this); recreate() }
    }
    private fun widgetAnswer(yes: Boolean) {
        val p = Backup.plan ?: return
        val w = p.wanted.removeFirstOrNull() ?: return
        if (yes) p.ids[w.old] = Backup.asking else { Widgets.host(this).deleteAppWidgetId(Backup.asking); p.lost++ }
        Backup.asking = 0
    }

    private fun hiddenPage() {
        val (gone, shown) = Apps.all.partition { it.key in Apps.hidden(this) }
        fun set(k: Set<String>) { Prefs.of(this).edit().putStringSet("hidden", k).apply(); fill() }
        newCard()
        row("Hide apps", null, text("+", 24f, pal.accent)).setOnClickListener {
            pick("Hide apps", shown) { l -> set(Apps.hidden(this) + l.map { it.key }) }
        }
        gone.forEach { a -> appRow(a, "Show").setOnClickListener { set(Apps.hidden(this) - a.key) } }
    }

    private fun unlock(then: () -> Unit) {
        BiometricPrompt.Builder(this).setTitle("Hidden apps")
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build()
            .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { unlocked = true; then() }
                override fun onAuthenticationError(code: Int, s: CharSequence) {
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
                        Toast.makeText(this@SettingsActivity, s, Toast.LENGTH_LONG).show()
                }
            })
    }

    override fun onRequestPermissionsResult(req: Int, what: Array<out String>, said: IntArray) {
        super.onRequestPermissionsResult(req, what, said)
        if (req != 8) return
        if (!Finds.mayRead(this)) {
            Prefs.of(this).edit().putBoolean("find_contacts", false).apply()
            // Once refused for good, Android doesn't ask any more.
            if (said.isNotEmpty() && !shouldShowRequestPermissionRationale(android.Manifest.permission.READ_CONTACTS)) Toast.makeText(this, "To allow it, open Setup, App info, Permissions", Toast.LENGTH_LONG).show()
        }
        fill()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        if (req in 4..5) {
            if (barWidget == 0) return
            if (res != RESULT_OK) { Widgets.host(this).deleteAppWidgetId(barWidget); barWidget = 0 } else if (req == 4) setUpBarWidget() else keepBarWidget()
            return
        }
        if (req == 6) {
            // Folding the phone closes the question without an answer, so it is asked again.
            if (res != RESULT_OK && isInner != Backup.askedInner) { Widgets.host(this).deleteAppWidgetId(Backup.asking); Backup.asking = 0 }
            else widgetAnswer(res == RESULT_OK)
            restore(); return
        }
        val uri = d?.data
        if (res != RESULT_OK || uri == null) return
        if (req == 7) {
            if (runCatching { AutoBackup.chosen(this, uri) }.isSuccess) AutoBackup.run(this) { ok ->
                Toast.makeText(this, if (ok) "Backup saved" else "Couldn't save there", Toast.LENGTH_LONG).show(); if (at == "backup" && !isDestroyed) fill() }
            else Toast.makeText(this, "That folder can't be used", Toast.LENGTH_LONG).show()
        }
        if (req == 2) Toast.makeText(this, if (runCatching { Backup.write(this, uri) }.isSuccess) "Backup saved" else "Couldn't save there", Toast.LENGTH_LONG).show()
        if (req == 3) runCatching { Backup.read(this, uri) }.onSuccess { askRestore(it) }
            .onFailure { Toast.makeText(this, "That isn't a FoldDock backup. Nothing was changed", Toast.LENGTH_LONG).show() }
    }

    // ---- Pieces ----------------------------------------------------------------------------

    private fun text(s: String, size: Float, color: Int) = TextView(this).apply { text = s; textSize = size; setTextColor(color) }

    private fun newCard() {
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(pal.raised, dp(26).toFloat()); clipToOutline = true
            setPadding(0, dp(4), 0, dp(4))
        }
        box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    private fun head(s: String) {
        box.addView(text(s, 14f, pal.accent).apply { setPadding(dp(18), dp(20), 0, 0) })
        newCard()
        (card!!.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
    }

    private fun row(title: String, sub: String?, end: View?, start: View? = null): LinearLayout = LinearLayout(this).apply {
        note?.invoke(title, sub)
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(60); setPadding(dp(18), dp(10), dp(16), dp(10))
        val press = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        setBackgroundResource(press.resourceId)
        start?.let { addView(it) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 17f, pal.text)); if (sub != null) addView(text(sub, 13f, pal.faint))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        end?.let { addView(it) }
        card!!.addView(this)
    }

    private fun link(title: String, sub: String, icon: Int, go: () -> Unit) {
        row(title, sub, ImageView(this).apply { setImageResource(R.drawable.set_next); setColorFilter(pal.faint) }, ImageView(this).apply {
            setImageResource(icon); setColorFilter(pal.iconFg); background = rounded(pal.iconBg, dp(20).toFloat())
            setPadding(dp(9), dp(9), dp(9), dp(9)); layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(16) }
        }).setOnClickListener { go() }
    }

    private fun appRow(a: AppInfo, action: String) = row(a.label, null, text(action, 15f, pal.accent), ImageView(this).apply {
        setImageBitmap(a.icon); layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(16) }
    })

    private fun step(title: String, sub: String, done: Boolean?, go: () -> Unit) {
        row(title, sub, text(when (done) { true -> "On"; false -> "Set up"; null -> "Open" }, 15f,
            if (done == true) pal.faint else pal.accent)).setOnClickListener { go() }
    }

    private fun ask(title: String, now: String, extra: View? = null, then: (String) -> Unit) {
        val e = EditText(this).apply { setText(now); isSingleLine = true; setSelection(text.length) }
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0); addView(e, LinearLayout.LayoutParams(-1, -2))
            extra?.let { addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) } }
        AlertDialog.Builder(this).setTitle(title).setView(pad).setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ -> e.text.toString().trim().let { if (it.isNotEmpty()) then(it) } }.show()
        e.requestFocus()
    }

    private fun pick(title: String, from: List<AppInfo>, ticked: Set<String> = emptySet(), then: (List<AppInfo>) -> Unit) {
        val on = BooleanArray(from.size) { from[it].key in ticked }
        AlertDialog.Builder(this).setTitle(title)
            .setMultiChoiceItems(from.map { it.label }.toTypedArray(), on) { _, i, v -> on[i] = v }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Done") { _, _ -> then(from.filterIndexed { i, _ -> on[i] }) }.show()
    }

    /** Pick one of [options], stored as text or as a number depending on the type of its keys. */
    private fun <T : Any> choice(title: String, key: String, def: T, options: Map<T, String>, then: () -> Unit = {}) {
        val p = Prefs.of(this)
        fun now(): Any = if (def is Int) p.getInt(key, def) else p.getString(key, def as String)!!
        fun name() = options.entries.firstOrNull { it.key == now() }?.value ?: "Not installed"
        val v = text(name(), 15f, pal.accent)
        row(title, null, v).setOnClickListener {
            val keys = options.keys.toList()
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(options.values.toTypedArray(), keys.indexOfFirst { it == now() }) { d, i ->
                    val k = keys[i]
                    p.edit().apply { if (k is Int) putInt(key, k) else putString(key, k as String) }.apply()
                    v.text = name(); d.dismiss(); then()
                }.show()
        }
    }

    private fun toggle(title: String, key: String, def: Boolean, sub: String? = null, then: () -> Unit = {}) {
        val p = Prefs.of(this)
        val sw = Switch(this).apply {
            isChecked = p.getBoolean(key, def)
            setOnCheckedChangeListener { _, v -> p.edit().putBoolean(key, v).apply(); then() }
        }
        row(title, sub, sw).setOnClickListener { sw.toggle() }
    }

    private fun slider(title: String, key: String, def: Int, min: Int, max: Int, by: Int, unit: String = "%", done: () -> Unit = {}, live: (Int) -> Unit = {}) {
        val p = Prefs.of(this)
        val v = text("${p.getInt(key, def)}$unit", 15f, pal.accent)
        row(title, null, v)
        card!!.addView(SeekBar(this).apply {
            contentDescription = title; this.max = (max - min) / by; progress = (p.getInt(key, def) - min) / by
            progressTintList = ColorStateList.valueOf(pal.accent); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, n: Int, user: Boolean) { v.text = "${min + n * by}$unit"; if (user) live(min + n * by) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) { p.edit().putInt(key, min + s.progress * by).apply(); done() }
            })
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { marginStart = dp(6); marginEnd = dp(6); bottomMargin = dp(6) })
    }

    private fun stepper(title: String, key: String, def: Int, range: IntRange, by: Int, unit: String = "", sub: String? = null, then: () -> Unit = {}) {
        val p = Prefs.of(this)
        val v = text("", 16f, pal.text).apply { gravity = Gravity.CENTER; minWidth = dp(52) }
        fun now() = p.getInt(key, def)
        fun show() { v.text = "${now()}$unit" }
        fun b(s: String, d: Int) = Button(this).apply {
            text = s; textSize = 18f; setTextColor(pal.iconFg); stateListAnimator = null; setPadding(0, 0, 0, 0)
            background = rounded(pal.iconBg, dp(20).toFloat()); contentDescription = if (d > 0) "More: $title" else "Less: $title"
            setOnClickListener { p.edit().putInt(key, (now() + d).coerceIn(range)).apply(); show(); then() }
        }
        show()
        row(title, sub, LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(b("−", -by), LinearLayout.LayoutParams(dp(40), dp(40))); addView(v)
            addView(b("+", by), LinearLayout.LayoutParams(dp(40), dp(40)))
        })
    }
}
