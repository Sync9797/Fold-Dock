package app.folddock

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The one connection to Android's widgets. The home screen and the taskbar share it, because Android keeps only the latest one. */
object Widgets {
    private var host: AppWidgetHost? = null
    private val users = HashSet<Any>()
    /** The taskbar has drawn a widget since the home screen did, which stops the home screen's copy updating. */
    var borrowed = false

    fun host(c: Context): AppWidgetHost = host ?: object : AppWidgetHost(c.applicationContext, 1) {
        override fun onCreateView(v: Context, id: Int, i: AppWidgetProviderInfo?): AppWidgetHostView =
            (v as? HomeActivity)?.newWidget() ?: AppWidgetHostView(v)
    }.also { host = it }

    fun listen(c: Context, who: Any) { users += who; runCatching { host(c).startListening() } }
    fun leave(c: Context, who: Any) { if (users.remove(who) && users.isEmpty()) runCatching { host(c).stopListening() } }
}

/**
 * Some widgets only have certain looks at two cells by two, or pills at one cell high. Samsung's camera ones lose their outline when larger.
 * These are always told they are that small, and enlarged as a picture instead.
 */
object Keep {
    /** The shorter side such a widget is given, in dp. Just under two cells. */
    private const val SHORT = 165f
    /** The same for a pill, which is one cell high. Told any more, it would turn into something else. */
    private const val PILL = 75f
    fun on(c: Context, id: Int): Boolean = Prefs.of(c).run { if (contains("own_keep_$id")) getBoolean("own_keep_$id", false) else usual(AppWidgetManager.getInstance(c).getAppWidgetInfo(id)) }
    fun set(c: Context, id: Int, v: Boolean) = Prefs.of(c).edit().putBoolean("own_keep_$id", v).apply()
    /** Whether it starts out on. */
    fun usual(i: AppWidgetProviderInfo?) = i != null && (i.provider.packageName.startsWith("com.sec.") || i.provider.packageName.startsWith("com.samsung.")) &&
        "camera" in i.provider.flattenToString().lowercase()
    /** How much larger than its told size a widget [w] by [h] dp is drawn. */
    fun zoom(i: AppWidgetProviderInfo?, w: Float, h: Float) = (minOf(w, h) / if (pill(i, w, h)) PILL else SHORT).coerceAtLeast(0.1f)

    /** Whether a place [w] by [h] dp is long, and the widget made to be a single cell across its shorter side. */
    private fun pill(i: AppWidgetProviderInfo?, w: Float, h: Float): Boolean {
        if (i == null || maxOf(w, h) < 1.6f * minOf(w, h)) return false
        val lying = w > h
        if ((if (lying) i.targetCellHeight else i.targetCellWidth) == 1) return true
        // The camera ones have a long look at two cells as well, and were fine as they were.
        if (usual(i)) return false
        val d = android.content.res.Resources.getSystem().displayMetrics.density
        val least = (if (lying) listOf(i.minHeight, i.minResizeHeight) else listOf(i.minWidth, i.minResizeWidth)).filter { it > 0 }.minOrNull() ?: return false
        return least / d <= 100
    }

    @android.annotation.SuppressLint("ViewConstructor")
    /** Lays [inside] out at its size divided by [zoom], which is given the place's size in dp, and enlarges or shrinks the result to fill it. */
    class Box(c: Context, val inside: View, val keeps: Boolean = true, private val zoom: (Float, Float) -> Float) : android.widget.FrameLayout(c) {
        init { addView(inside, LayoutParams(-1, -1)) }
        private var edge: android.graphics.Rect? = null
        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs); val d = resources.displayMetrics.density
            val k = zoom(w / d, h / d)
            setMeasuredDimension(w, h)
            // The margin Android puts round a widget stays as wide as everyone else's.
            if (keeps && inside is AppWidgetHostView) {
                val p = edge ?: android.graphics.Rect(inside.paddingLeft, inside.paddingTop, inside.paddingRight, inside.paddingBottom).also { edge = it }
                fun f(v: Int) = Math.round(v / k)
                inside.setPadding(f(p.left), f(p.top), f(p.right), f(p.bottom))
            }
            inside.measure(MeasureSpec.makeMeasureSpec((w / k).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((h / k).toInt(), MeasureSpec.EXACTLY))
        }
        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = inside.measuredWidth; val h = inside.measuredHeight
            inside.layout(0, 0, w, h)
            inside.pivotX = 0f; inside.pivotY = 0f
            if (w > 0 && h > 0) { inside.scaleX = (r - l) / w.toFloat(); inside.scaleY = (b - t) / h.toFloat() }
        }
    }
}

/** Tells widgets how big they are. Said before a widget's settings open too, because those draw their preview from it. */
object WidgetSize {
    /** About one cell of a phone's usual grid. FoldDock's cells are often smaller, so its own counts would mislead. */
    private const val CELL = 84f

    /** Samsung's launcher also gives the size in cells, under names of its own. Read from the phone where it has them. */
    private val across: Set<String>; private val down: Set<String>
    init {
        val names = runCatching { AppWidgetManager::class.java.fields.filter { it.type == String::class.java && "SPAN" in it.name }
            .mapNotNull { f -> (f.get(null) as? String)?.let { f.name to it } } }.getOrDefault(emptyList())
        across = names.filter { "COL" in it.first }.map { it.second }.toSet() + "semAppWidgetColumnSpan"
        down = names.filter { "ROW" in it.first }.map { it.second }.toSet() + "semAppWidgetRowSpan"
    }

    /** What to tell [provider] about a place [w] by [h] dp. With [keep] it counts as two cells across the shorter side, or one for a pill. */
    fun options(c: Context, provider: android.content.ComponentName?, w: Float, h: Float, keep: Boolean = false, edge: android.graphics.Rect? = null) = Bundle().apply {
        // Those that keep their shape are given one cell or two across the shorter side, never anything between.
        fun cells(side: Float) = if (keep && minOf(w, h) < 120) Math.round((side + 15) / 90) else if (keep) 2 * Math.round(side / minOf(w, h)) else Math.round(side / CELL)
        val d = c.resources.displayMetrics.density
        val pad = edge ?: AppWidgetHostView.getDefaultPaddingForWidget(c, provider, null)
        val s = android.util.SizeF((w - (pad.left + pad.right) / d).coerceAtLeast(1f), (h - (pad.top + pad.bottom) / d).coerceAtLeast(1f))
        for (k in listOf(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)) putInt(k, s.width.toInt())
        for (k in listOf(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)) putInt(k, s.height.toInt())
        putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(s))
        putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        across.forEach { putInt(it, cells(w).coerceAtLeast(1)) }
        down.forEach { putInt(it, cells(h).coerceAtLeast(1)) }
    }

    /** Each change wakes the widget's app, so nothing is sent twice. */
    fun tell(c: Context, id: Int, w: Float, h: Float, keep: Boolean = false, edge: android.graphics.Rect? = null) {
        val m = AppWidgetManager.getInstance(c)
        val new = options(c, m.getAppWidgetInfo(id)?.provider, w, h, keep, edge)
        val old = m.getAppWidgetOptions(id)
        @Suppress("DEPRECATION")
        if (new.keySet().any { new.get(it) != old.get(it) }) m.updateAppWidgetOptions(id, new)
    }
}

/** Apps that have widgets. Tapping one shows them; the search finds apps and widgets by name. */
fun widgetPicker(a: Activity, size: (AppWidgetProviderInfo) -> String, onCancel: () -> Unit = {}, then: (AppWidgetProviderInfo) -> Unit): android.app.Dialog = with(a) {
    val pal = Palette(this)
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(32)) }
    val dialog = android.app.Dialog(this, android.R.style.Theme_DeviceDefault_DayNight)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    class Group(val pkg: String, val label: String, val widgets: List<Pair<AppWidgetProviderInfo, String>>) {
        val name = plain(label)
        val arrow = ImageView(a).apply { setImageResource(R.drawable.set_down); setColorFilter(pal.faint) }
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(dp(8), 0, 0, dp(10)) }
        val head = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(9), dp(8), dp(9))
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(pal.faint and 0x33FFFFFF), null, rounded(-1, dp(18).toFloat()))
            addView(ImageView(a).apply { setImageDrawable(Apps.byPackage(pkg)?.let { android.graphics.drawable.BitmapDrawable(resources, it.icon) }
                ?: runCatching { a.packageManager.getApplicationIcon(pkg) }.getOrNull()) }, LinearLayout.LayoutParams(dp(46), dp(46)))
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(8), 0)
                addView(TextView(a).apply { text = label; textSize = 17f; setTextColor(pal.text); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(a).apply { text = if (widgets.size == 1) "1 widget" else "${widgets.size} widgets"; textSize = 13f; setTextColor(pal.faint) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(arrow, LinearLayout.LayoutParams(dp(24), dp(24)))
            setOnClickListener { show(list.visibility != View.VISIBLE) }
        }
        private var rows: List<Pair<View, String>>? = null

        /** Previews are only drawn once asked for, as some phones have hundreds. [q] narrows them to those with it in their name. */
        fun show(on: Boolean, q: String = "") {
            list.visibility = if (on) View.VISIBLE else View.GONE; arrow.rotation = if (on) 180f else 0f
            head.stateDescription = if (on) "Open" else "Closed"
            if (!on) return
            val made = rows ?: widgets.map { (info, name) -> row(info, name) to plain(name) }.also { r -> rows = r; r.forEach { list.addView(it.first) } }
            made.forEach { (v, n) -> v.visibility = if (q in n) View.VISIBLE else View.GONE }
        }

        private fun row(info: AppWidgetProviderInfo, name: String) = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(ImageView(a).apply {
                setImageDrawable(runCatching { info.loadPreviewImage(a, 0) ?: info.loadIcon(a, 0) }.getOrNull())
            }, LinearLayout.LayoutParams(dp(110), dp(76)))
            addView(TextView(a).apply { text = "$name\n${size(info)}"; textSize = 15f; setTextColor(pal.text); setPadding(dp(16), 0, 0, 0) })
            setOnClickListener { dialog.dismiss(); then(info) }
        }
    }
    val groups = AppWidgetManager.getInstance(this).installedProviders.groupBy { it.provider.packageName }.map { (pkg, l) ->
        val label = Apps.byPackage(pkg)?.label ?: runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        Group(pkg, label, l.map { it to it.loadLabel(packageManager) }.sortedBy { it.second.lowercase() })
    }.sortedBy { it.name }
    groups.forEach { box.addView(it.head); box.addView(it.list) }
    val none = TextView(this).apply { textSize = 15f; setTextColor(pal.faint); gravity = Gravity.CENTER; setPadding(dp(16), dp(48), dp(16), 0); visibility = View.GONE }
    box.addView(none)
    val scroll = ScrollView(this).apply { addView(box) }
    val search = EditText(this).apply {
        hint = "Search apps and widgets"; setSingleLine(); textSize = 16f; setTextColor(pal.text); setHintTextColor(pal.faint)
        background = rounded(pal.raised, dp(25).toFloat()); setPadding(dp(20), 0, dp(20), 0)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = plain(s.toString().trim())
                val byApp = groups.filter { q in it.name }
                for (g in groups) {
                    // An app's name brings the app, a widget's name just that widget.
                    val app = g in byApp; val some = app || g.widgets.any { q in plain(it.second) }
                    g.head.visibility = if (some) View.VISIBLE else View.GONE
                    if (app) g.show(q.isNotEmpty() && byApp.size == 1) else g.show(some, q)
                }
                val any = groups.any { it.head.visibility == View.VISIBLE }
                none.text = "No widgets match \u201c${s.toString().trim()}\u201d"; none.visibility = if (any) View.GONE else View.VISIBLE
                scroll.scrollTo(0, 0)
            }
        })
    }
    dialog.setContentView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.surface)
        // Takes the first focus, so the keyboard waits until the search is tapped.
        isFocusableInTouchMode = true
        addView(search, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(dp(16), dp(12), dp(16), dp(4)) })
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setOnApplyWindowInsetsListener { v, wi ->
            val t = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime()
            wi.getInsets(t).let { v.setPadding(it.left, it.top, it.right, it.bottom) }
            android.view.WindowInsets.CONSUMED
        }
    })
    dialog.window?.setDecorFitsSystemWindows(false)
    dialog.setOnCancelListener { onCancel() }
    dialog.show()
    val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
    dialog.window?.insetsController?.setSystemBarsAppearance(if (isDark) 0 else light, light)
    dialog
}

/** Android 14 and later want the launcher to say it allows the widget's app to open a screen. */
fun mayStart(): Bundle? = if (android.os.Build.VERSION.SDK_INT < 34) null else android.app.ActivityOptions.makeBasic()
    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
