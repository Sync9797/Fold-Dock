package app.folddock

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.MediaStore
import android.net.Uri
import android.view.View
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
fun View.dp(v: Number): Int = context.dp(v)

/**
 * The Fold's inner screen is ~670dp wide; the cover screen is ~380dp. A large screen zoom takes the inner one
 * below 600, so a nearly square screen counts too.
 */
val Context.isInner: Boolean get() = resources.configuration.run {
    smallestScreenWidthDp >= 600 || smallestScreenWidthDp >= 480 &&
        maxOf(screenWidthDp, screenHeightDp) < minOf(screenWidthDp, screenHeightDp) * 1.5f
}
/** The cover screen held upright, too narrow for two apps next to each other. */
val Context.isUprightCover: Boolean get() = !isInner && resources.configuration.run { screenHeightDp > screenWidthDp }
val Context.isDark: Boolean
    get() = when (Prefs.of(this).getString("theme", "auto")) {
        "light" -> false
        "dark" -> true
        else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

class Palette(c: Context, dark: Boolean = c.isDark) {
    val surface = c.getColor(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50)
    val raised = c.getColor(if (dark) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_100)
    val text = c.getColor(if (dark) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900)
    val faint = c.getColor(if (dark) android.R.color.system_neutral2_300 else android.R.color.system_neutral2_600)
    val accent = c.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
    /** One UI's taskbar: slightly see-through with a hairline edge. */
    val glass = (if (dark) 0x1B1B21 else 0xF5F5FA) or ((Prefs.barSolid(c) * 255 / 100) shl 24)
    val glassEdge = if (dark) 0x40FFFFFF else 0x24000000
    val iconBg = c.getColor(if (dark) android.R.color.system_accent1_800 else android.R.color.system_accent1_100)
    val iconFg = c.getColor(if (dark) android.R.color.system_accent1_100 else android.R.color.system_accent1_800)
}

object Prefs {
    fun of(c: Context): SharedPreferences = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    /** One UI's "cover screen mirroring": both screens share one layout, and unfolding shows two pages at once. */
    fun mirror(c: Context) = of(c).getBoolean("mirror", false)
    /** Which saved layout this screen uses. */
    fun slot(c: Context) = if (c.isInner && !mirror(c)) "inner" else "cover"
    /** Home pages visible side by side. */
    fun span(c: Context) = if (c.isInner && mirror(c)) 2 else 1

    fun defCols(s: String) = if (s == "inner") 8 else 6
    fun defRows(s: String) = if (s == "inner") 8 else 6
    fun cols(c: Context, s: String = slot(c)) = of(c).getInt("cols_$s", defCols(s))
    fun rows(c: Context, s: String = slot(c)) = of(c).getInt("rows_$s", defRows(s))
    fun dock(c: Context, s: String = slot(c)) = of(c).getInt("dock_$s", if (s == "inner") 7 else 5)
    fun twoBars(c: Context) = of(c).getBoolean("bar_two", true)
    fun taskbarHere(c: Context) = of(c).getBoolean(if (c.isInner) "taskbar_inner" else "taskbar_cover", true)
    fun themed(c: Context) = of(c).getBoolean("themed", false)
    fun locked(c: Context) = of(c).getBoolean("locked", false)
    /** "clear" is bare icons, "bar" looks like the taskbar, "off" hides it. */
    /** Whether the taskbar can be swiped up on this home screen: always, never, or only while the dock is hidden. */
    fun homeBar(c: Context) = when (of(c).getString("home_bar", "dockless")) { "always" -> true; "never" -> false; else -> dockLook(c) == "off" }
    fun dockLook(c: Context) = of(c).getString("dock_look", if (of(c).getBoolean("show_dock", true)) "clear" else "off")!!
    /** Which searches the home screen offers: "both", "google", "apps" or "off". */
    fun searchBar(c: Context) = of(c).getString("search_bar", if (of(c).getBoolean("show_search", true)) "both" else "off")!!
    /** Web searches go to DuckDuckGo instead of Google. */
    fun duck(c: Context) = of(c).getString("search_with", "google") == "duck"
    /** Size and typeface of app names. */
    fun nameSize(c: Context) = 12f * of(c).getInt("name_size", 100) / 100
    val fonts = linkedMapOf("" to "Phone's own", "sans-serif-medium" to "Medium", "sans-serif-light" to "Light", "sans-serif-condensed" to "Condensed",
        "serif" to "Serif", "monospace" to "Monospace", "casual" to "Casual", "cursive" to "Handwritten")
    fun font(c: Context): android.graphics.Typeface? = of(c).getString("font", "")!!.let { if (it.isEmpty()) null else android.graphics.Typeface.create(it, 0) }
    fun folderCols(c: Context) = of(c).getInt("folder_cols", 0)
    fun shape(c: Context) = of(c).getString("shape", "squircle")!!
    fun pack(c: Context) = of(c).getString("icon_pack", "")!!
    /** Redraws apps the icon pack or themed icons leave out. */
    fun matchIcons(c: Context) = of(c).getBoolean("match_icons", true)
    fun reshape(c: Context) = of(c).getBoolean("reshape", true)
    fun reshapePack(c: Context) = of(c).getBoolean("reshape_pack", false)
    val sorts = linkedMapOf("az" to "A to Z", "za" to "Z to A", "used" to "Most used first", "new" to "Newest first", "category" to "Grouped by section")
    /** The order of all apps. */
    fun sort(c: Context) = of(c).getString("sort", "az")!!
    /** The order within each section. */
    fun sortIn(c: Context) = of(c).getString("sort_in", "used")!!
    val sortsIn = LinkedHashMap(sorts).apply { remove("category") }
    fun paged(c: Context) = of(c).getString("drawer", "vertical") == "pages"
    private fun canBlur(c: Context) = c.getSystemService(android.view.WindowManager::class.java).isCrossWindowBlurEnabled
    /** Blur behind the drawer in pixels, or 0 where the phone has window blurs off (some do in power saving). */
    fun blur(c: Context) = if (canBlur(c)) c.dp(of(c).getInt("drawer_blur", 60) * 0.6f) else 0
    /** Without blur the wallpaper is busier behind the names, so cover more of it. */
    fun drawerSolid(c: Context) = of(c).getInt("drawer_solid", if (blurs(c)) 45 else 75)
    /** Whether anything can be blurred here, by Android or by Samsung. */
    fun blurs(c: Context) = blur(c) > 0 || Glass.here(c) && of(c).getInt("drawer_blur", 60) > 0
    /** The taskbar, which only Samsung's blur reaches. */
    fun barSolid(c: Context) = of(c).getInt("bar_solid", if (blur(c) == 0 && blurs(c)) 60 else 90)
    /** The same for the app list over other apps. Without any blur it has to be nearly solid to be readable. */
    fun panelSolid(c: Context) = of(c).getInt("panel_solid", if (blurs(c)) 60 else 98)
    fun drawerDark(c: Context) = c.isDark || of(c).getString("drawer_tone", "dark") == "dark"
    /** Apps fill up from the bottom edge, within reach of a thumb. */
    fun thumb(c: Context) = of(c).getString("drawer_from", "bottom") == "bottom"
    /** Brushing the right edge of all apps goes through them by letter. */
    fun letters(c: Context) = of(c).getBoolean("letters", true)
    fun drawerCols(c: Context) = of(c).getInt(if (c.isInner) "drawer_inner" else "drawer_cover", if (c.isInner) 7 else 4)
    fun gesture(c: Context, which: String) = of(c).getString("g_$which",
        when (which) { "double" -> "lock"; "down" -> "notifications"; else -> "none" })!!
    /** How much of the screen the home page fills. The big screen gets wide margins, as on One UI. */
    fun defScale(s: String) = if (s == "inner") 85 else 100
    fun homeScale(c: Context) = (if (c.isInner) "inner" else "cover").let { of(c).getInt("scale_$it", defScale(it)) } / 100f
    /** Icon sizes in dp: loose on a page, and inside an enlarged folder. */
    /** Empty space at the "side", "top" or "bottom" of the home screen held upright, in dp. Follows the size until it is set. */
    fun edge(c: Context, at: String) = of(c).getInt(edgeKey(c, at), usualEdge(c, at))
    fun edgeKey(c: Context, at: String) = "edge_${at}_${if (c.isInner) "inner" else "cover"}"
    fun usualEdge(c: Context, at: String) = c.resources.displayMetrics.run {
        val whole = when (at) { "side" -> minOf(widthPixels, heightPixels); "top" -> maxOf(widthPixels, heightPixels); else -> 0 }
        Math.round(whole * (1 - homeScale(c)) / 2 / density)
    }
    fun homeIcon(c: Context) = 58 * iconScale(c) * homeScale(c)
    fun tileIcon(c: Context) = 48 * iconScale(c) * homeScale(c)
    fun iconScale(c: Context) = of(c).getInt("icon_scale", 100) / 100f
    fun labels(c: Context) = of(c).getBoolean("labels", true)
    fun stripExtra(c: Context) = of(c).getInt("strip_extra", 16)
    fun stripWidth(c: Context) = of(c).getInt("strip_width", 100)
    /** Packages of the apps where the taskbar stays away. */
    fun barOff(c: Context): Set<String> = of(c).getStringSet("bar_off", emptySet())!!
    /** Packages of the apps where folding shows no glass. */
    fun glassOff(c: Context): Set<String> = of(c).getStringSet("glass_off", emptySet())!!
    fun autoHide(c: Context) = of(c).getInt("auto_hide", 4)
    fun recents(c: Context) = of(c).getInt("recents", 3)
}

data class AppInfo(
    val component: ComponentName, val user: UserHandle, val key: String,
    val label: String, val icon: Bitmap, val category: String, val installed: Long,
) {
    val pkg: String get() = component.packageName
    /** Set when this stands for an app pair in a folder: the packages it opens. */
    var pair: List<String> = emptyList()
    /** The same app in a work profile or Secure Folder has dots of its own. */
    val dotKey get() = Apps.dotKey(pkg, user)
    /** Set when this is a shortcut from the app rather than the app itself; see [Pins]. */
    var pin = false
    val dot get() = if (pin) false else if (pair.isEmpty()) dotKey in Apps.dotted else pair.any { it in Apps.dotted }
}

/** Installed apps with rendered icons. Loaded off the main thread, observed on it. */
object Apps {
    var all: List<AppInfo> = emptyList(); private set
    var loaded = false; private set
    var dotted: Set<String> = emptySet(); private set
    private var byKey: Map<String, AppInfo> = emptyMap()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var started = false

    /** An app, or a pair kept in a folder, which has a key of its own. */
    operator fun get(key: String?): AppInfo? = if (key != null && Pins.isKey(key)) pins[key] ?: pairs[key] ?: ctx?.let { c -> Pins.missing(c, key)?.also { pairs[key] = it } } else if (key != null && Pairs.isKey(key)) pairs[key] ?: ctx?.let { c -> Pairs.face(c, key)?.also { pairs[key] = it } } else byKey[key]
    /** The shortcuts Android holds for us, by key. */
    var pins: Map<String, AppInfo> = emptyMap(); private set
    private val pairs = HashMap<String, AppInfo>()
    private var ctx: Context? = null
    fun byPackage(pkg: String) = all.firstOrNull { it.pkg == pkg && it.user == Process.myUserHandle() }
    fun observe(l: () -> Unit) { listeners += l }
    fun unobserve(l: () -> Unit) { listeners -= l }

    fun dotKey(pkg: String, user: UserHandle) = if (user == Process.myUserHandle()) pkg else "$pkg@${user.hashCode()}"
    /** Notifications per package, when the dots show numbers. */
    var counts: Map<String, Int> = emptyMap(); private set
    fun setDots(m: Map<String, Int>, numbers: Boolean) { val n = if (numbers) m else emptyMap(); val d = m.keys.toSet(); if (d != dotted || n != counts) {
        dotted = d; counts = n; icons.toList().forEach { it.redot() }
        dotsOnly = true; try { listeners.toList().forEach { it() } } finally { dotsOnly = false }
    } }
    /** True while listeners hear that only dots changed. Icons have changed theirs by then. */
    var dotsOnly = false; private set
    /** Every icon in use, for its dot. Those no longer used drop out by themselves. */
    val icons: MutableSet<IconView> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    fun start(c: Context) {
        val ctx = c.applicationContext; this.ctx = ctx
        if (started) {
            if (look(ctx) != drawnLook) reload(ctx)
            // FoldDock may have become the home app since.
            else if (untold && ctx.getSystemService(LauncherApps::class.java).hasShortcutHostPermission()) { untold = false; reload(ctx, emptySet()) }
            return
        }
        started = true
        ctx.getSystemService(LauncherApps::class.java).registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(p: String, u: UserHandle) = later(ctx, p)
            override fun onPackageAdded(p: String, u: UserHandle) {
                // Remembered until the home screen next draws, in case it isn't running.
                if (Prefs.of(ctx).getBoolean("add_new", false)) Prefs.of(ctx).edit()
                    .putStringSet("n_new", Prefs.of(ctx).getStringSet("n_new", emptySet())!! + p).apply()
                later(ctx, p)
            }
            override fun onPackageChanged(p: String, u: UserHandle) = later(ctx, p)
            override fun onShortcutsChanged(p: String, l: MutableList<android.content.pm.ShortcutInfo>, u: UserHandle) {
                if (pins.values.any { it.pkg == p && it.user == u }) later(ctx)
            }
            override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = later(ctx, *p)
            override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = later(ctx, *p)
        }, main)
        reload(ctx)
    }

    /** Everything icons depend on, including the date because packs have calendar icons. */
    private fun look(c: Context) = listOf(c.isDark, Prefs.themed(c), Prefs.shape(c), Prefs.pack(c), Prefs.reshape(c),
        Prefs.reshapePack(c), Prefs.matchIcons(c), Palette(c).iconBg, java.time.LocalDate.now()).toString()
    private var drawnLook = ""

    private val changed = HashSet<String>()
    private val catchUp = Runnable { val c = ctx ?: return@Runnable; val l = changed.toSet(); changed.clear(); reload(c, l) }
    /** Apps often change several at a time, so wait a moment and take them together. */
    private fun later(c: Context, vararg p: String) { ctx = c; changed += p; main.removeCallbacks(catchUp); main.postDelayed(catchUp, 400) }

    /** What the worker made last, and for which look. Only the worker uses these. */
    private var made: List<AppInfo> = emptyList()
    private var madeLook = ""
    /** Android wouldn't say which shortcuts it holds. */
    @Volatile private var untold = false
    private var madePins: Map<String, AppInfo> = emptyMap()

    /** Counts reloads. Those before [whole], the last one of everything, needn't be done any more. */
    private var asked = 0
    @Volatile private var whole = 0
    /** Every icon is being drawn again. */
    var drawing = false; private set
    /** How the chosen icon pack got on when icons were last drawn, or null without one. */
    var packSays: String? = null; private set

    /** Draws every icon again, or with [only], just those apps' and keeps the rest. */
    fun reload(c: Context, only: Set<String>? = null) {
        val ctx = c.applicationContext
        val look = look(ctx); drawnLook = look
        val turn = ++asked
        if (only == null) { whole = turn; drawing = true }
        worker.execute {
            // Trying several looks quickly shows the last one straight away, without drawing those before it.
            if (turn < whole) return@execute
            val began = android.os.SystemClock.uptimeMillis()
            val part = only != null && look == madeLook && Prefs.pack(ctx) !in only && IconPack.installed(ctx).keys.none { it in only }
            val keep = if (part) made.filter { it.pkg !in only!! }.associateBy { it.key } else emptyMap()
            val la = ctx.getSystemService(LauncherApps::class.java)
            val um = ctx.getSystemService(UserManager::class.java)
            val icons by lazy { IconFactory(ctx) }
            val cats by lazy { Sections.Sorter(ctx) }
            val list = la.profiles.flatMap { user ->
                val serial = um.getSerialNumberForUser(user)
                runCatching { la.getActivityList(null, user) }.getOrDefault(emptyList()).mapNotNull { a ->
                    if (turn < whole) return@execute
                    runCatching {
                        val key = "${a.componentName.flattenToString()}#$serial"
                        keep[key] ?: AppInfo(a.componentName, user, key,
                            Own.name(ctx, key) ?: a.label.toString(), icons.render(a, Own.icon(ctx, key)), cats.sort(a.applicationInfo, a.label.toString()), a.firstInstallTime)
                    }.getOrNull()
                }
            }.sortedBy { it.label.lowercase() }
            // Not being told now doesn't mean they are gone.
            val held = Pins.load(ctx, list, { icons }, anew = !part).also { untold = it == null } ?: madePins
            val same = part && list == made && held == madePins
            madePins = held
            made = list; madeLook = look
            val says = if (part || Prefs.pack(ctx).isEmpty()) null else if (!icons.packRead) "Its icons couldn't be read" else if (icons.fromPack == 0) "Has no icons for your apps"
                else "Has icons for ${icons.fromPack} of your ${list.size} apps"
            if (!part) android.util.Log.d("FoldDock", "icons: ${list.size} drawn in ${android.os.SystemClock.uptimeMillis() - began} ms")
            if (!same) main.post {
                // Something newer is on its way, and this would only flash by.
                if (turn < whole) return@post
                if (!part) { drawing = false; packSays = says }
                all = list; pins = held; byKey = list.associateBy { it.key }; pairs.clear(); loaded = true
                listeners.toList().forEach { it() }
            }
        }
    }

    fun launch(c: Context, app: AppInfo, from: View? = null) {
        if (app.pin) { Pins.open(c, app); return }
        if (app.pair.isNotEmpty()) { Pairs.open(c, Pairs.item(app.key)); return }
        val opts = from?.let { ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height) }?.toBundle()
        try {
            c.getSystemService(LauncherApps::class.java).startMainActivity(app.component, app.user, null, opts)
            Usage.count(c, app)
        } catch (e: Exception) {
            Toast.makeText(c, "Couldn't open ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens in a floating window: One UI's pop-up view, Android's freeform mode. */
    fun launchPopup(c: Context, app: AppInfo, cx: Float? = null, cy: Float? = null) {
        if (app.pin || app.user != Process.myUserHandle()) { launch(c, app); return }
        val b = c.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val w = (b.width() * if (c.isInner) 0.45f else 0.8f).toInt()
        val h = (b.height() * if (c.isInner) 0.5f else 0.55f).toInt()
        // Centred on the drop point, clear of the status and gesture bars.
        val x = ((cx ?: (b.width() / 2f)) - w / 2f).toInt().coerceIn(0, b.width() - w)
        val y = ((cy ?: (b.height() / 2f)) - h / 2f).toInt().coerceIn(c.dp(40), b.height() - h - c.dp(40))
        popup(c, app, android.graphics.Rect(x, y, x + w, y + h))
    }

    fun popup(c: Context, app: AppInfo, at: android.graphics.Rect) {
        val opts = ActivityOptions.makeBasic().setLaunchBounds(at).toBundle()
        // There is no public setter for this; 5 is WINDOWING_MODE_FREEFORM.
        opts.putInt("android.activity.windowingMode", 5)
        try {
            c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts)
            Usage.count(c, app)
        } catch (e: Exception) { launch(c, app) }
    }

    /** Opens each of [l] as a pop-up in its place. */
    fun launchPopups(c: Context, l: List<AppInfo>, at: List<Pairs.Place>) =
        // Together, all but the first may be dropped.
        l.zip(at).forEachIndexed { n, (a, p) -> main.postDelayed({ popup(c, a, Pairs.bounds(c, p)) }, n * 350L) }

    /** Opens two apps in split screen, [first] on the left or top. [side] is where the second goes, one of [SplitActivity]'s, or 0 for the phone's choice. An upright cover screen always gets top and bottom. [over] float on top. [of] is the pair they are opened as. */
    fun launchSplit(c: Context, first: AppInfo, second: AppInfo, side: Int = 0, over: List<AppInfo> = emptyList(), of: Item? = null) {
        if (first.key == second.key) { launch(c, second); return }
        // Splits have two apps of this user. Others can't be told apart by their windows.
        if (first.user == second.user && first.user == Process.myUserHandle())
            TaskbarService.instance?.splitting(of ?: Item(Item.PAIR, apps = mutableListOf(first.key, second.key)))
        Usage.count(c, first); Usage.count(c, second)
        // One UI's own way in, where it has been set up. It only splits left and right, so the rest go the long way.
        if (c.isInner && side != SplitActivity.BOTTOM && Panes.can(c, listOf(first, second))) {
            val app = c.applicationContext
            Panes.split(first, second, then = {
                if (over.isNotEmpty()) launchPopups(app, over, Pairs.places("", over.size + 2, true).drop(2))
            }) { stones(app, first, second, side, over, true) }
        } else stones(c, first, second, if (c.isUprightCover) SplitActivity.BOTTOM else side, over, c.isInner)
    }

    /** Into split screen with help from [SplitActivity]. */
    fun stones(c: Context, first: AppInfo, second: AppInfo, side: Int, over: List<AppInfo>, inner: Boolean) {
        c.startActivity(Intent(c, SplitActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(SplitActivity.CURRENT, first.key).putExtra(SplitActivity.BESIDE, second.key).putExtra(SplitActivity.SIDE, side)
            .putExtra(SplitActivity.INNER, inner).putExtra(SplitActivity.OVER, over.map { it.key }.toTypedArray()))
    }

    fun hidden(c: Context): Set<String> = Prefs.of(c).getStringSet("hidden", emptySet())!!
    fun hide(c: Context, key: String) = Prefs.of(c).edit().putStringSet("hidden", hidden(c) + key).apply()
    fun visible(c: Context): List<AppInfo> { val h = hidden(c); return all.filter { it.key !in h } }

    /** Drawer apps in the order chosen in settings. */
    fun sorted(c: Context, order: String = Prefs.sort(c)): List<AppInfo> {
        val p = Prefs.of(c)
        return when (order) {
            "za" -> visible(c).reversed()
            "used" -> visible(c).sortedByDescending { Usage.rank(p, it) }
            "new" -> visible(c).sortedByDescending { it.installed }
            "category" -> {
                val on = Sections.list(c).filter { it.on }.map { it.id }
                val set = on.toSet()
                visible(c).sortedBy { on.indexOf(Sections.of(c, it, set)) }
            }
            else -> visible(c)
        }
    }

    fun mostUsed(c: Context, n: Int): List<AppInfo> {
        val p = Prefs.of(c)
        return visible(c).map { it to Usage.rank(p, it) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(n).map { it.first }
    }
}

/** Something placed on the home screen. [page] == DOCK puts it in the dock. */
class Item(
    val type: String, var page: Int = 0, var x: Int = 0, var y: Int = 0,
    var w: Int = 1, var h: Int = 1, val key: String? = null, var widget: Int = 0,
    var title: String = "", val apps: MutableList<String> = mutableListOf(),
) {
    /** Exact place in cells, for widgets off the grid or lying over something. [x], [y], [w] and [h] then cover it. */
    var frame: RectF? = null
    /** Higher is nearer the front, where things overlap. */
    var z = 0
    /** An enlarged folder's space around it, on top of what widgets get, and between its edge and its apps. In dp. */
    var around = AROUND; var inside = INSIDE
    /** How a pair opens, one of [Pairs.ways]. */
    var way = ""
    /** A folder big enough to show its apps, rather than an icon. */
    val enlarged get() = type == FOLDER && page >= 0 && (frame?.let { it.width() > 1.3f || it.height() > 1.3f } ?: (w * h > 1))
    /** An app or a pair: what can go in a folder. */
    val small get() = type == APP || type == PAIR
    /** What a folder stores for this. */
    val entry get() = if (type == PAIR) Pairs.key(this) else key!!
    fun rect() = frame?.let { RectF(it) } ?: RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())

    /** The widgets here. A stack lists them all in [apps], and [widget] is the one on top. */
    var stack: List<Int>
        get() = if (type != WIDGET) emptyList() else apps.mapNotNull { it.toIntOrNull() }.ifEmpty { listOf(widget) }
        set(v) { apps.clear(); if (v.size > 1) apps += v.map { it.toString() }; if (widget !in v) widget = v.first() }

    fun json() = JSONObject().put("t", type).put("p", page).put("x", x).put("y", y).put("w", w).put("h", h)
        .put("k", key).put("i", widget).put("n", title).put("a", JSONArray(apps))
        .apply { if (way.isNotEmpty()) put("o", way); if (z != 0) put("z", z); if (around != AROUND) put("fa", around); if (inside != INSIDE) put("fi", inside); frame?.let { f -> put("f", JSONArray(listOf(f.left, f.top, f.right, f.bottom).map { it.toDouble() })) } }

    companion object {
        const val DOCK = -1
        const val AROUND = 0; const val INSIDE = 6
        /** The taskbar's second page: more apps, or one widget four wide and one tall. */
        const val DOCK2 = -2
        const val APP = "app"; const val FOLDER = "folder"; const val WIDGET = "widget"; const val PAIR = "pair"
        /** Takes no room, and only keeps an empty page from closing. */
        const val BLANK = "blank"
        fun from(o: JSONObject): Item {
            val a = o.optJSONArray("a") ?: JSONArray()
            return Item(o.getString("t"), o.getInt("p"), o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"),
                if (o.isNull("k")) null else o.optString("k"), o.optInt("i"), o.optString("n"),
                MutableList(a.length()) { a.getString(it) }).apply {
                way = o.optString("o"); z = o.optInt("z"); around = o.optInt("fa", AROUND); inside = o.optInt("fi", INSIDE)
                o.optJSONArray("f")?.let { f -> frame = RectF(f.getDouble(0).toFloat(), f.getDouble(1).toFloat(), f.getDouble(2).toFloat(), f.getDouble(3).toFloat()) }
            }
        }
    }
}

/** Separate layouts for the cover and inner screens, like One UI. */
class Layout(private val c: Context) {
    /** The smallest a widget can be, in cells. */
    companion object { const val LEAST = 0.25f }

    private val name = "layout_${Prefs.slot(c)}"
    val items = mutableListOf<Item>()
    val cols = Prefs.cols(c); val rows = Prefs.rows(c); val dock = Prefs.dock(c)
    val pages get() = (items.maxOfOrNull { it.page } ?: 0).coerceAtLeast(0) + 1

    /** The page the Home button goes to. Each screen has its own. */
    var home: Int
        get() = Prefs.of(c).getInt(homeKey, 0).coerceIn(0, pages - 1)
        set(v) = Prefs.of(c).edit().putInt(homeKey, v).apply()
    private val homeKey = "home_${Prefs.slot(c)}"

    fun swapPages(a: Int, b: Int) {
        val h = home
        items.forEach { if (it.page == a) it.page = b else if (it.page == b) it.page = a }
        if (h == a) home = b else if (h == b) home = a
    }

    init {
        Prefs.of(c).getString(name, null)?.let { s ->
            val a = JSONArray(s)
            for (i in 0 until a.length()) items += Item.from(a.getJSONObject(i))
            reflow()
        }
    }

    val dockItems get() = bar(Item.DOCK)
    /** One page of the dock and taskbar: [Item.DOCK] or [Item.DOCK2]. */
    fun bar(page: Int) = items.filter { it.page == page }.sortedBy { it.x }

    /** Puts [i] in the dock before position [at]. False when the dock is full. */
    fun dockInsert(i: Item, at: Int, page: Int = Item.DOCK): Boolean {
        val old = bar(page)
        if (old.any { it.type == Item.WIDGET }) return false
        val before = old.indexOf(i)
        if (before < 0 && old.size >= dock) return false
        val list = old.toMutableList().apply { remove(i) }
        val to = if (before in 0 until at) at - 1 else at
        items.remove(i); items += i
        // Only one cell each here, whatever size a folder was.
        i.page = page; i.y = 0; i.w = 1; i.h = 1; i.frame = null
        list.add(to.coerceIn(0, list.size), i)
        list.forEachIndexed { n, it -> it.x = n }
        return true
    }

    /** Everything here as text, to compare or come back to. */
    fun snapshot() = JSONArray(items.map { it.json() }).toString()
    /** Puts a [snapshot] back. A new [Layout] shows it. */
    fun restore(s: String, page: Int) = Prefs.of(c).edit().putString(name, s).putInt(homeKey, page).apply()

    val stored get() = Prefs.of(c).getString(name, null)
    val isNew get() = !Prefs.of(c).contains(name)
    fun save() = Prefs.of(c).edit().putString(name, JSONArray(items.map { it.json() }).toString()).apply()

    fun at(page: Int, x: Int, y: Int, except: Item? = null) =
        items.firstOrNull { it !== except && it.page == page && x in it.x until it.x + it.w && y in it.y until it.y + it.h }

    fun fits(page: Int, x: Int, y: Int, w: Int, h: Int, except: Item? = null): Boolean {
        val mc = if (page < 0) dock else cols
        val mr = if (page < 0) 1 else rows
        if (x < 0 || y < 0 || x + w > mc || y + h > mr) return false
        return items.none {
            it !== except && it.page == page && x < it.x + it.w && it.x < x + w && y < it.y + it.h && it.y < y + h
        }
    }

    /** Closest free cell to (x, y) on [page], or null when the page is full. */
    fun nearest(page: Int, x: Int, y: Int, w: Int, h: Int, except: Item? = null): Pair<Int, Int>? {
        val mc = if (page < 0) dock else cols
        val mr = if (page < 0) 1 else rows
        return (0 until mr).flatMap { r -> (0 until mc).map { it to r } }
            .filter { fits(page, it.first, it.second, w, h, except) }
            .minByOrNull { (it.first - x) * (it.first - x) + (it.second - y) * (it.second - y) }
    }

    /** Puts [i] exactly at [to], over other things if need be. */
    fun setRect(i: Item, to: RectF) {
        val fw = to.width().coerceIn(LEAST, cols.toFloat()); val fh = to.height().coerceIn(LEAST, rows.toFloat())
        val l = to.left.coerceIn(0f, cols - fw); val t = to.top.coerceIn(0f, rows - fh)
        i.x = floor(l + 0.02f).toInt().coerceIn(0, cols - 1); i.y = floor(t + 0.02f).toInt().coerceIn(0, rows - 1)
        i.w = (ceil(l + fw - 0.02f).toInt() - i.x).coerceIn(1, cols - i.x); i.h = (ceil(t + fh - 0.02f).toInt() - i.y).coerceIn(1, rows - i.y)
        val whole = listOf(l - i.x, t - i.y, fw - i.w, fh - i.h).all { abs(it) < 0.02f }
        i.frame = if (whole && fits(i.page, i.x, i.y, i.w, i.h, i)) null else RectF(l, t, l + fw, t + fh)
    }

    /**
     * Moves whatever [i] now covers to the nearest free cells of the page. Gives what moved and from where,
     * or null, with nothing moved, when the page hasn't the room. Things laid over others on purpose stay.
     */
    fun makeRoom(i: Item): List<Pair<Item, RectF>>? {
        val hit = items.filter { it !== i && it.page == i.page && it.type != Item.BLANK && it.frame == null &&
            it.x < i.x + i.w && i.x < it.x + it.w && it.y < i.y + i.h && i.y < it.y + it.h }
        val old = hit.map { it to it.rect() }
        items.removeAll(hit)
        for (o in hit.sortedByDescending { it.w * it.h }) {
            val to = nearest(i.page, o.x, o.y, o.w, o.h)
            if (to == null) {
                items.removeAll(hit); items += hit
                old.forEach { (it, r) -> it.x = r.left.toInt(); it.y = r.top.toInt() }
                return null
            }
            o.x = to.first; o.y = to.second; items += o
        }
        setRect(i, i.rect())
        return old
    }

    /** Which way something is pushed. */
    enum class Way { LEFT, RIGHT, UP, DOWN }
    private fun hits(a: RectF, b: RectF) = a.left < b.right - 0.02f && b.left < a.right - 0.02f && a.top < b.bottom - 0.02f && b.top < a.bottom - 0.02f
    /** What on [page] lies in [area], apart from [i]. */
    fun within(page: Int, area: RectF, i: Item?) = stacked(page).filter { it !== i && hits(it.rect(), area) }

    /**
     * Where [i] goes on [page] when held at [at]: on the nearest lines of the grid, or right against the edge of the page or
     * of what is beside it, if that is as near. Things that were stretched don't fill their cells, so lines alone would keep
     * them out of places they fit.
     */
    fun settle(page: Int, at: RectF, i: Item): RectF {
        val w = at.width(); val h = at.height()
        val near = RectF(at).apply { inset(-1f, -1f) }
        val around = stacked(page).filter { it !== i && RectF.intersects(near, it.rect()) }.map { it.rect() }
        fun spots(v: Float, size: Float, most: Int, edges: List<Float>): List<Float> {
            val last = most - size
            val line = Math.round(v).toFloat().coerceIn(0f, last).let { if (abs(last - v) < abs(it - v)) last else it }
            return (listOf(line, floor(v), ceil(v), last) + edges).filter { it > -0.02f && it < last + 0.02f && (it == line || abs(it - v) <= 0.5f) }.map { it.coerceIn(0f, last) }.distinct()
        }
        val xs = spots(at.left, w, cols, around.flatMap { listOf(it.right, it.left - w) })
        val ys = spots(at.top, h, rows, around.flatMap { listOf(it.bottom, it.top - h) })
        fun rect(x: Float, y: Float) = RectF(x, y, x + w, y + h)
        // The lines come first, and the rest only where they don't do.
        val line = rect(xs[0], ys[0])
        if (within(page, line, i).isEmpty()) return line
        return xs.flatMap { x -> ys.map { y -> rect(x, y) } }.filter { within(page, it, i).isEmpty() }.minByOrNull { far(it, at) } ?: line
    }
    private fun far(a: RectF, b: RectF) = (a.left - b.left) * (a.left - b.left) + (a.top - b.top) * (a.top - b.top)

    /** The free place nearest to [at] that is as big. */
    fun nearestTo(page: Int, at: RectF, i: Item): RectF? {
        val xs = (0..floor(cols - at.width() + 0.02f).toInt()).map { it.toFloat() } + (cols - at.width())
        val ys = (0..floor(rows - at.height() + 0.02f).toInt()).map { it.toFloat() } + (rows - at.height())
        return xs.flatMap { x -> ys.map { y -> RectF(x, y, x + at.width(), y + at.height()) } }
            .filter { within(page, it, i).isEmpty() }.minByOrNull { far(it, at) }
    }

    /**
     * Where things on [page] would go to clear [area] for [i], without moving them yet. Each is pushed the first of its
     * [ways] that has room, taking along what is behind it, or else goes to the nearest free place. Null when the page is too full.
     */
    fun push(page: Int, area: RectF, i: Item, ways: (Item) -> List<Way>): Map<Item, RectF>? {
        val all = stacked(page).filter { it !== i }
        val start = all.associateWith { it.rect() }
        fun shove(o: Item, by: RectF, way: Way, at: MutableMap<Item, RectF>): Boolean {
            val r = RectF(at.getValue(o))
            when (way) {
                Way.LEFT -> r.offset(by.left - r.right, 0f); Way.RIGHT -> r.offset(by.right - r.left, 0f)
                Way.UP -> r.offset(0f, by.top - r.bottom); Way.DOWN -> r.offset(0f, by.bottom - r.top)
            }
            // Things on the grid stay on it, even when what pushes them isn't.
            if (o.frame == null) r.offsetTo(if (way == Way.LEFT) floor(r.left + 0.02f) else ceil(r.left - 0.02f), if (way == Way.UP) floor(r.top + 0.02f) else ceil(r.top - 0.02f))
            if (r.left < -0.02f || r.top < -0.02f || r.right > cols + 0.02f || r.bottom > rows + 0.02f) return false
            at[o] = r
            // What already overlapped was put that way on purpose.
            return all.filter { it !== o && hits(at.getValue(it), r) && !hits(start.getValue(it), start.getValue(o)) }.all { !hits(at.getValue(it), r) || shove(it, r, way, at) }
        }
        var now: Map<Item, RectF> = start
        for (o in all.filter { hits(start.getValue(it), area) }) {
            if (!hits(now.getValue(o), area)) continue
            val pushed = ways(o).firstNotNullOfOrNull { w ->
                now.toMutableMap().takeIf { m -> shove(o, area, w, m) && m.none { (k, r) -> r != start[k] && hits(r, area) } }
            }
            now = pushed ?: run {
                val from = now.getValue(o); val w = ceil(from.width() - 0.02f).toInt(); val h = ceil(from.height() - 0.02f).toInt()
                val spot = (0..rows - h).flatMap { y -> (0..cols - w).map { x -> RectF(x.toFloat(), y.toFloat(), x + from.width(), y + from.height()) } }
                    .filter { r -> !hits(r, area) && now.none { (k, v) -> k !== o && hits(v, r) } }
                    .minByOrNull { (it.left - from.left) * (it.left - from.left) + (it.top - from.top) * (it.top - from.top) } ?: return null
                now + (o to spot)
            }
        }
        return now.filter { (k, r) -> r != start[k] }
    }

    /** Carries out a [push]. */
    fun shift(to: Map<Item, RectF>) {
        val (loose, grid) = to.entries.partition { it.key.frame != null }
        grid.forEach { (o, r) -> o.x = Math.round(r.left); o.y = Math.round(r.top) }
        loose.forEach { (o, r) -> setRect(o, r) }
    }

    /** Everything on a page, back to front. */
    fun stacked(page: Int) = items.filter { it.page == page && it.type != Item.BLANK }.sortedBy { it.z }

    /** [i] and whatever it touches, back to front. */
    fun pile(i: Item): List<Item> {
        val r = i.rect().apply { inset(0.02f, 0.02f) }
        return stacked(i.page).filter { it === i || RectF.intersects(r, it.rect()) }
    }

    /** Moves [i] past the next thing it overlaps. */
    fun raise(i: Item, up: Boolean) {
        val pile = pile(i)
        val past = pile.getOrNull(pile.indexOf(i) + if (up) 1 else -1) ?: return
        val all = stacked(i.page).toMutableList().apply { remove(i) }
        all.add(all.indexOf(past) + if (up) 1 else 0, i)
        all.forEachIndexed { n, it -> it.z = n }
    }

    /** An empty page after the last one. */
    fun addPage() {
        val n = pages
        // Empty pages close up unless marked, and the first may be empty too.
        for (p in 0..n) if (p == n || items.none { it.page == p }) items += Item(Item.BLANK, p, w = 0, h = 0)
    }

    fun placeAnywhere(item: Item, fromPage: Int = 0) {
        var p = fromPage.coerceAtLeast(0)
        while (true) {
            val spot = nearest(p, 0, 0, item.w, item.h, item)
            if (spot != null) { item.page = p; item.x = spot.first; item.y = spot.second; break }
            p++
        }
        if (item !in items) items += item
    }

    /** Re-homes anything that no longer fits after a grid-size change. */
    private fun reflow() {
        val old = items.toList(); items.clear()
        val homeless = mutableListOf<Item>()
        for (i in old.filter { it.frame == null }) {
            if (i.page == Item.DOCK2 || i.type == Item.BLANK) { items += i; continue }
            i.w = i.w.coerceIn(1, cols); i.h = i.h.coerceIn(1, rows)
            if (fits(i.page, i.x, i.y, i.w, i.h)) items += i else homeless += i
        }
        // Overlapping widgets stay where they were put, as long as that is still on the grid.
        old.forEach { i -> i.frame?.let { items += i; setRect(i, it) } }
        homeless.forEach { placeAnywhere(it) }
    }

    /** Drops uninstalled apps, dissolves tiny folders and closes empty pages. */
    fun tidy() {
        val ready = Apps.loaded && Apps.all.isNotEmpty()
        for (i in items.toList()) {
            if (i.type == Item.APP && ready && Apps[i.key] == null) items -= i
            if (i.type == Item.FOLDER || i.type == Item.PAIR) {
                if (ready) {
                    // A pair in a folder can lose an app too, and one app left is just that app.
                    val left = i.apps.mapNotNull { k -> if (Pairs.isKey(k)) Pairs.trim(k) else k.takeIf { Apps[it] != null } }.distinct()
                    if (left != i.apps) { i.apps.clear(); i.apps += left }
                }
                if (i.apps.size < 2) {
                    items -= i
                    i.apps.firstOrNull()?.let { items += Pairs.loose(it).apply { page = i.page; x = i.x; y = i.y } }
                }
            }
        }
        for (p in listOf(Item.DOCK, Item.DOCK2)) bar(p).forEachIndexed { n, it -> it.x = n }
        // Mirrored pages are seen in pairs, so closing a gap would move apps to the other half.
        if (Prefs.mirror(c)) return
        val used = items.map { it.page }.filter { it >= 0 }.distinct().sorted()
        val h = Prefs.of(c).getInt(homeKey, 0); val to = used.count { it < h }
        if (to != h) home = to
        items.forEach { if (it.page >= 0) it.page = used.indexOf(it.page) }
    }

    fun seed() {
        val pm = c.packageManager
        val wanted = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        ).mapNotNull { pm.resolveActivity(it, 0)?.activityInfo?.packageName }
            .distinct().mapNotNull { Apps.byPackage(it) }
        wanted.take(dock).forEachIndexed { i, a -> items += Item(Item.APP, Item.DOCK, i, 0, key = a.key) }
        save()
    }
}

/**
 * Which apps are opened most from FoldDock, kept on the phone only. An opening counts half as much after two weeks, so the order
 * follows what is used now.
 */
object Usage {
    private const val HALF = 14 * 86_400_000.0
    private const val FINE = 1000
    /** Up to 0.22 this was a plain number of openings. Those count as if made on this day. */
    private const val PLAIN = 100_000
    private const val THEN = 1_798_329_600_000

    /**
     * One number per app: the time at which a single opening would be worth as much as all of them, in half-lives. Everything
     * fades alike, so these never need to be brought up to date to be compared.
     */
    fun rank(p: SharedPreferences, a: AppInfo): Int {
        val v = p.getInt("n_${a.key}", 0)
        return if (v in 1 until PLAIN) ((THEN / HALF + log2(v.toDouble())) * FINE).toInt() else v
    }
    fun count(c: Context, a: AppInfo) {
        if (a.pin || a.pair.isNotEmpty()) return
        val p = Prefs.of(c); val now = System.currentTimeMillis() / HALF; val was = rank(p, a) / FINE.toDouble()
        val next = if (was <= 0) now else maxOf(was, now).let { it + log2(1 + 2.0.pow(minOf(was, now) - it)) }
        p.edit().putInt("n_${a.key}", (next * FINE).roundToInt()).apply()
    }
}
