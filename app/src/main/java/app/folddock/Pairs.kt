package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/** Two to four apps behind one icon, opened together. */
object Pairs {
    const val MOST = 4
    /** Where one app goes, in parts of the screen, and whether it floats over the others. */
    class Place(val at: RectF, val floats: Boolean = false)

    private fun real(way: String) = way == "three" || way == "left" || way == "right"

    /**
     * The ways [n] apps can open. Only Samsung phones let a launcher say which way to split, and only two apps can be
     * split without the setup in [Panes]. Pop-ups go exactly where told.
     */
    fun ways(c: Context, n: Int): Map<String, String> {
        val more = when (n) { 2 -> ""; 3 -> ", one floating"; else -> ", two floating" }
        val m = linkedMapOf("" to "Split screen, phone decides$more", "columns" to "Split left and right$more", "rows" to "Split top and bottom$more")
        if (n > 2) { val last = if (n > 3) ", one floating" else ""
            if (n == 3 && ThreeRow.on(c)) m[ThreeRow.WAY] = "Two at a time, the third as a tab"
            m["three"] = "Three across$last"; m["left"] = "One left, two right$last"; m["right"] = "Two left, one right$last" }
        if (n < 4) { m["beside"] = "Pop-ups, left to right"; m["above"] = "Pop-ups, top to bottom" } else m["grid"] = "Pop-ups, two by two"
        return m
    }
    /** How [n] apps set to open [way] do so now. Losing an app can leave a pair with a way that no longer fits, and with the tab off it's Samsung's three-way split. */
    private fun way(c: Context, way: String, n: Int) = ways(c, n).let { if (way in it) way else if (way == ThreeRow.WAY && "three" in it) "three" else "" }

    /** Where each of [n] apps goes. [inner] is for the wide screen. */
    fun places(way: String, n: Int, inner: Boolean): List<Place> {
        val split = when (way) {
            "beside" -> return List(n) { Place(RectF(it / n.toFloat(), 0f, (it + 1f) / n, 1f), true) }
            "above" -> return List(n) { Place(RectF(0f, it / n.toFloat(), 1f, (it + 1f) / n), true) }
            "grid" -> return List(n) { val x = it % 2 / 2f; val y = it / 2 / 2f; Place(RectF(x, y, x + .5f, y + .5f), true) }
            // One UI gives the first of three columns half the screen.
            "three" -> listOf(RectF(0f, 0f, .5f, 1f), RectF(.5f, 0f, .75f, 1f), RectF(.75f, 0f, 1f, 1f))
            "left" -> listOf(RectF(0f, 0f, .5f, 1f), RectF(.5f, 0f, 1f, .5f), RectF(.5f, .5f, 1f, 1f))
            "right" -> listOf(RectF(0f, 0f, .5f, .5f), RectF(0f, .5f, .5f, 1f), RectF(.5f, 0f, 1f, 1f))
            ThreeRow.WAY -> listOf(RectF(0f, 0f, .44f, 1f), RectF(.44f, 0f, .88f, 1f), RectF(.88f, .3f, 1f, .7f))
            "columns" -> listOf(RectF(0f, 0f, .5f, 1f), RectF(.5f, 0f, 1f, 1f))
            "rows" -> listOf(RectF(0f, 0f, 1f, .5f), RectF(0f, .5f, 1f, 1f))
            else -> return places(if (inner) "columns" else "rows", n, inner)
        }
        val over = when (n - split.size) {
            1 -> listOf(if (inner) RectF(.29f, .4f, .71f, .9f) else RectF(.18f, .3f, .82f, .72f))
            2 -> if (inner) listOf(RectF(.06f, .4f, .47f, .9f), RectF(.53f, .4f, .94f, .9f)) else listOf(RectF(.03f, .18f, .65f, .5f), RectF(.35f, .52f, .97f, .84f))
            else -> emptyList()
        }
        return split.map { Place(it) } + over.map { Place(it, true) }
    }

    /** [p] on the real screen, for a pop-up. */
    fun bounds(c: Context, p: Place): Rect {
        val m = c.getSystemService(WindowManager::class.java).maximumWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val r = Rect(m.bounds).apply { left += i.left; top += i.top; right -= i.right; bottom -= i.bottom; inset(c.dp(4), c.dp(4)) }
        return Rect((r.left + p.at.left * r.width()).toInt(), (r.top + p.at.top * r.height()).toInt(),
            (r.left + p.at.right * r.width()).toInt(), (r.top + p.at.bottom * r.height()).toInt()).apply { inset(c.dp(4), c.dp(4)) }
    }

    // ---- In a folder, a pair is one entry among the apps, with all of it in its key ----
    private const val KEY = "pair:"
    fun isKey(k: String) = k.startsWith(KEY)
    fun key(i: Item) = KEY + org.json.JSONObject().put("a", org.json.JSONArray(i.apps)).put("o", i.way).put("n", i.title)
    fun item(key: String): Item {
        val o = runCatching { org.json.JSONObject(key.removePrefix(KEY)) }.getOrDefault(org.json.JSONObject())
        val a = o.optJSONArray("a") ?: org.json.JSONArray()
        return Item(Item.PAIR, title = o.optString("n"), apps = MutableList(a.length()) { a.getString(it) }).apply { way = o.optString("o") }
    }
    /** A folder's entry as something of its own on the home screen. */
    fun loose(entry: String) = if (isKey(entry)) item(entry) else Item(Item.APP, key = entry)
    /** [key] without apps that are gone: the same, a smaller pair, a lone app, or nothing. */
    fun trim(key: String): String? {
        val i = item(key); val left = i.apps.filter { Apps[it] != null }
        if (left.size == i.apps.size && left.size > 1) return key
        if (left.size < 2) return left.firstOrNull()
        i.apps.clear(); i.apps += left
        return key(i)
    }
    /** Lets a pair be shown wherever a folder shows an app. */
    fun face(c: Context, key: String): AppInfo? {
        val i = item(key); val l = i.apps.mapNotNull { Apps[it] }
        if (l.size < 2) return null
        return AppInfo(android.content.ComponentName("pair", "pair"), android.os.Process.myUserHandle(), key, name(i), icon(c, i), "", 0).apply { pair = l.map { it.pkg } }
    }

    fun name(i: Item) = i.title.ifEmpty { i.apps.mapNotNull { Apps[it]?.label }.joinToString(" + ") }

    fun icon(c: Context, i: Item, tile: Boolean = true): Bitmap {
        val s = c.dp(60)
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.color = Palette(c).raised; p.alpha = 215
        if (tile) cv.drawRoundRect(1f, 1f, s - 1f, s - 1f, s * 0.32f, s * 0.32f, p)
        p.alpha = 255
        val w = way(c, i.way, i.apps.size); val row = w == ThreeRow.WAY && i.apps.size == 3
        val m = s * if (row) 0.3f else 0.42f; val near = s * 0.07f; val far = s - near - m; val mid = (s - m) / 2
        val l = i.apps.mapNotNull { Apps[it] }.take(MOST)
        val spots = when {
            l.size > 3 -> listOf(near to near, far to near, near to far, far to far)
            row && l.size == 3 -> listOf(s * .03f to mid, mid to mid, s * .67f to mid)
            l.size == 3 && w == "left" -> listOf(near to mid, far to near, far to far)
            l.size == 3 && w == "right" -> listOf(near to near, near to far, far to mid)
            l.size == 3 -> listOf(near to near, far to near, mid to far)
            w == "above" || w == "rows" -> listOf(mid to near, mid to far)
            else -> listOf(near to mid, far to mid)
        }
        l.zip(spots).forEach { (a, at) -> cv.drawBitmap(a.icon, null, RectF(at.first, at.second, at.first + m, at.second + m), p) }
        return b
    }

    fun open(c: Context, i: Item) {
        val l = i.apps.mapNotNull { Apps[it] }.take(MOST)
        if (l.size < 2) { l.firstOrNull()?.let { Apps.launch(c, it) }; return }
        val w = way(c, i.way, l.size)
        when {
            w == "beside" || w == "above" || w == "grid" -> Apps.launchPopups(c, l, places(w, l.size, c.isInner))
            w == ThreeRow.WAY && c.isInner -> ThreeRow.open(c, i)
            real(w) && c.isInner && Panes.can(c, l.take(3)) -> { TaskbarService.instance?.splitting(i); Panes.open(c, l, w) }
            // Without real panes, the nearest thing is two split with the rest over them.
            w == "columns" || real(w) && c.isInner -> Apps.launchSplit(c, l[0], l[1], SplitActivity.RIGHT, l.drop(2), i)
            w == "rows" -> Apps.launchSplit(c, l[0], l[1], SplitActivity.BOTTOM, l.drop(2), i)
            else -> Apps.launchSplit(c, l[0], l[1], 0, l.drop(2), i)
        }
    }

    /** A small picture of the phone, with each app where it will open. */
    @SuppressLint("ViewConstructor")
    private class Preview(c: Context, val tap: (Int) -> Unit) : FrameLayout(c) {
        private val pal = Palette(c)
        private fun box(color: Int, r: Float, edge: Int, w: Int = 1) = GradientDrawable().apply { setColor(color); cornerRadius = r; setStroke(context.dp(w), edge) }
        fun show(apps: List<String>, way: String, chosen: Int) {
            removeAllViews()
            // Three panes only fit the wide screen, so that is the one to show.
            val inner = context.isInner || real(way) || way == ThreeRow.WAY
            val m = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val shape = if (inner && !context.isInner) .84f else (m.width().toFloat() / m.height()).coerceIn(.4f, 1.6f)
            val h = context.dp(if (shape > 1) 150 else 190); val w = (h * shape).toInt(); val edge = context.dp(5)
            val phone = FrameLayout(context).apply { background = box(pal.raised, context.dp(16).toFloat(), pal.text, 2); clipChildren = false }
            addView(phone, LayoutParams(w + edge * 2, h + edge * 2, Gravity.CENTER))
            val gap = context.dp(1)
            val spots = places(way, apps.size, inner)
            // Beside a floating app's place, or it would hide them.
            val aside = spots.any { it.floats } && spots.any { !it.floats }
            spots.forEachIndexed { n, p ->
                val a = Apps[apps[n]]
                val pw = (p.at.width() * w).toInt() - gap * 2; val ph = (p.at.height() * h).toInt() - gap * 2
                val icon = minOf(context.dp(38), pw - context.dp(6), ph - context.dp(6))
                phone.addView(FrameLayout(context).apply {
                    background = box(if (n == chosen) pal.iconBg else pal.surface, context.dp(if (p.floats) 8 else 10).toFloat(), if (n == chosen) pal.accent else pal.faint, if (n == chosen) 2 else 1)
                    if (p.floats) elevation = context.dp(6).toFloat()
                    contentDescription = "${a?.label}, " + where(p); isSelected = n == chosen
                    addView(ImageView(context).apply { setImageBitmap(a?.icon); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, if (aside && !p.floats) LayoutParams(icon * 3 / 4, icon * 3 / 4, (if (p.at.top > 0) Gravity.BOTTOM else Gravity.TOP) or if (p.at.left > 0) Gravity.END else Gravity.START).apply { val e = context.dp(4); setMargins(e, e, e, e) }
                        else LayoutParams(icon, icon, Gravity.CENTER))
                    setOnClickListener { tap(n) }
                }, LayoutParams(pw, ph).apply { leftMargin = edge + (p.at.left * w).toInt() + gap; topMargin = edge + (p.at.top * h).toInt() + gap })
            }
        }
        private fun where(p: Place): String {
            val x = p.at.centerX(); val y = p.at.centerY()
            val s = listOfNotNull(if (y < .45f) "top" else if (y > .55f) "bottom" else null, if (x < .45f) "left" else if (x > .55f) "right" else null).joinToString(" ").ifEmpty { "middle" }
            return if (p.floats) "$s, floating" else s
        }
    }

    /** Name, order and how to open. [then] runs once [i] has been changed. */
    @SuppressLint("SetTextI18n")
    fun edit(a: Activity, i: Item, new: Boolean, then: () -> Unit) {
        val pal = Palette(a)
        val apps = i.apps.toMutableList(); var way = way(a, i.way, i.apps.size); var chosen = -1
        fun text(s: String, size: Float, color: Int) = TextView(a).apply { text = s; textSize = size; setTextColor(color) }
        fun button(s: String, go: () -> Unit) = text(s, 15f, pal.accent).apply { gravity = Gravity.CENTER; setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12)); setOnClickListener { go() } }
        val name = EditText(a).apply { setText(i.title); isSingleLine = true; contentDescription = "Name"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val hint = text("", 13f, pal.faint).apply { gravity = Gravity.CENTER }
        val note = text("", 13f, pal.faint)
        lateinit var draw: () -> Unit
        val setup = button("Set it up") { Panes.explain(a) { draw() } }.apply { setPadding(0, a.dp(8), 0, a.dp(8)); gravity = Gravity.START }
        val radios = RadioGroup(a)
        val picture = Preview(a) { n ->
            if (chosen < 0) chosen = n else { if (chosen != n) java.util.Collections.swap(apps, chosen, n); chosen = -1 }
            draw()
        }
        val add = button("Add an app") {
            val from = Apps.visible(a).filter { it.key !in apps && it.user == android.os.Process.myUserHandle() }
            AlertDialog.Builder(a).setTitle("Add an app").setItems(from.map { it.label }.toTypedArray()) { _, n -> apps += from[n].key; chosen = -1; draw() }.setNegativeButton("Cancel", null).show()
        }
        val drop = button("Remove") { if (chosen >= 0 && apps.size > 2) apps.removeAt(chosen); chosen = -1; draw() }
        var shown = 0
        draw = {
            val can = ways(a, apps.size); if (way !in can) way = ""
            picture.show(apps, way, chosen)
            hint.text = if (chosen < 0) "Tap two apps to swap them" else "Now tap the app to swap ${Apps[apps[chosen]]?.label} with"
            add.visibility = if (apps.size < MOST) View.VISIBLE else View.GONE
            drop.visibility = if (chosen >= 0 && apps.size > 2) View.VISIBLE else View.GONE
            name.hint = apps.mapNotNull { Apps[it]?.label }.joinToString(" + ")
            val ready = Panes.ready(a)
            note.text = when {
                real(way) && !Panes.samsung -> "Only works on Samsung phones. Here, two are split and the rest float"
                real(way) && !ready -> "Needs a one-time setup, with Shizuku or a computer. Until then, and on the cover screen, two are split and the rest float"
                real(way) -> "On the cover screen, two are split and the rest float"
                (way == "columns" || way == "rows") && !Panes.samsung -> "Only Samsung phones follow this, so yours may split the other way"
                way == ThreeRow.WAY -> "The first app stays. The other two take turns on the right: tap the tab at the edge to swap them. On the cover screen, two are split and the third floats"
                way == "" -> "Your phone picks left and right or top and bottom"
                else -> ""
            }
            note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
            setup.visibility = if (real(way) && Panes.samsung && !ready) View.VISIBLE else View.GONE
            if (shown != apps.size) {
                shown = apps.size; radios.removeAllViews()
                can.forEach { (k, v) -> radios.addView(RadioButton(a).apply { text = v; textSize = 16f; id = View.generateViewId(); minHeight = a.dp(46); tag = k
                    setOnClickListener { way = k; chosen = -1; draw() } }) }
            }
            radios.findViewWithTag<RadioButton>(way)?.let { radios.check(it.id) }
        }
        draw()
        val rest = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(a.dp(22), 0, a.dp(22), a.dp(4))
            addView(note, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(4) }); addView(setup, LinearLayout.LayoutParams(-2, -2))
            addView(radios); addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(4) })
        }
        // The picture stays in view while the choices scroll.
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(10), 0, 0)
            addView(picture, LinearLayout.LayoutParams(-1, -2)); addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) })
            addView(LinearLayout(a).apply { gravity = Gravity.CENTER; addView(add); addView(drop) }, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(a).apply {
                addView(rest)
                // Starts at the current choice, which may be further down.
                post { radios.findViewWithTag<View>(way)?.let { scrollTo(0, (radios.top + it.bottom + a.dp(12) - height).coerceAtLeast(0)) } }
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        AlertDialog.Builder(a).setTitle("App pair").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton(if (new) "Add" else "Save") { _, _ ->
                i.apps.clear(); i.apps += apps; i.way = way; i.title = name.text.toString().trim(); then()
            }.show()
    }
}

/**
 * Samsung's real three-way split. One UI only opens it for its own launcher, but its window manager also takes commands
 * from anyone holding two permissions that only Shizuku or a computer can grant.
 */
object Panes {
    val samsung = android.os.Build.MANUFACTURER.equals("samsung", true)
    val needs = listOf(android.Manifest.permission.DUMP, android.Manifest.permission.PACKAGE_USAGE_STATS)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var busy = false
    // One UI's sides of the screen, added together for a corner.
    const val LEFT = 8; const val TOP = 16; const val RIGHT = 32; const val BOTTOM = 64

    fun ready(c: Context) = needs.all { c.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }

    /** The command takes package names and crashes on a bad one, so only apps that open the usual way will do. */
    fun can(c: Context, l: List<AppInfo>) = samsung && ready(c) && l.size in 2..3 && l.distinctBy { it.pkg }.size == l.size && l.all { plain(c, it) }
    /** Whether [a] can be added to two apps that are on screen. */
    fun joins(c: Context, a: AppInfo) = samsung && ready(c) && plain(c, a)
    private fun plain(c: Context, it: AppInfo) =
        it.user == android.os.Process.myUserHandle() && it.pkg.matches(Regex("[A-Za-z0-9_.]+")) && c.packageManager.getLaunchIntentForPackage(it.pkg)?.component == it.component

    /** Opens the first three of [l] in panes, and a fourth over them. */
    fun open(c: Context, l: List<AppInfo>, way: String) {
        if (busy) return
        busy = true
        val app = c.applicationContext
        kotlin.concurrent.thread {
            val (a, b, d) = l.map { it.pkg }
            // The second name is the one that lands on the left.
            val done = when (way) {
                "three" -> tell("startIntents", b, a, d, "0", "true")
                "left" -> two(a, b) { third(d, RIGHT + BOTTOM, it) }
                else -> two(a, d) { third(b, LEFT + BOTTOM, it) }
            }
            main.postDelayed({
                busy = false
                // Null means it may still have worked, so opening everything again would only get in the way.
                if (done == false) Apps.stones(c, l[0], l[1], SplitActivity.RIGHT, l.drop(2), true)
                else l.getOrNull(3)?.let { Apps.popup(app, it, Pairs.bounds(app, Pairs.places(way, 4, true)[3])) }
            }, if (done == false) 0 else 900)
        }
    }

    /**
     * Opens [left] and [right] side by side, straight from what is on screen. [other] runs instead if the phone wouldn't,
     * and [then] once they are there.
     */
    fun split(left: AppInfo, right: AppInfo, then: () -> Unit, other: () -> Unit) {
        if (busy) return
        busy = true
        kotlin.concurrent.thread {
            val done = two(left.pkg, right.pkg) { true }
            android.util.Log.d("FoldDock", "panes split done=$done")
            main.post { busy = false; if (done == false) other() else then() }
        }
    }

    /** When each app last came to the front, as the taskbar service saw it. */
    val came = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Splits [left] and [right], waits for both to be there, then runs [next] with whether they were really seen.
     * False only when nothing opened at all. Not every phone lists its panes in a way that can be read here, and opening
     * it all again over a split that worked is worse than not trying.
     */
    private fun two(left: String, right: String, next: (Boolean) -> Boolean?): Boolean? {
        val home = HomeActivity.visible
        val before = now()?.map { it.pkg }.orEmpty()
        val start = android.os.SystemClock.uptimeMillis()
        if (tell("startIntents", right, left, "0") != true) return false
        var opened = false
        for (n in 0 until 20) {
            Thread.sleep(200)
            val now = now()
            val panes = now.orEmpty().filter { it.split }.map { it.pkg }
            if (left in panes && right in panes) { Thread.sleep(500); return next(true) ?: true }
            if (home && !HomeActivity.visible || panes.size > 1 ||
                listOf(left, right).any { p -> p !in before && (now.orEmpty().any { it.pkg == p } || (came[p] ?: 0) > start) }) opened = true
            if (now == null && n > 4 || opened && n > 9) break
        }
        android.util.Log.d("FoldDock", "panes not seen, opened=$opened")
        missed = "Asked for $left and $right, opened=$opened, android ${android.os.Build.VERSION.SDK_INT}, ${android.os.Build.DISPLAY}\n" + listed()
        return if (opened) next(false) ?: true else if (now() == null) null else false
    }

    /**
     * Adds [pkg] in the corner [at]. One UI drops this without a word while it is still busy with the other two, so look,
     * and ask again. Only where looking works ([sure]), or it would open over and over.
     */
    private fun third(pkg: String, at: Int, sure: Boolean): Boolean? {
        for (n in 0 until 4) {
            val start = android.os.SystemClock.uptimeMillis()
            val said = tell("startIntentToCell", pkg, "$at")
            if (said != true || !sure) return said
            for (t in 0 until 5) {
                Thread.sleep(300)
                val now = now()?.filter { it.split } ?: return true
                // Gone home meanwhile: leave it.
                if (now.size > 2 || now.isEmpty() || now.any { it.pkg == pkg } || (came[pkg] ?: 0) > start) return true
            }
            android.util.Log.d("FoldDock", "panes third missing, try $n")
        }
        return true
    }

    /** Adds [a] to the two apps on screen, in the corner [at]. [then] gets false if the phone wouldn't. */
    fun add(a: AppInfo, at: Int, then: (Boolean) -> Unit) {
        if (busy) return
        busy = true
        kotlin.concurrent.thread { val ok = third(a.pkg, at, true) != false; main.post { busy = false; then(ok) } }
    }

    /** An app on screen: the packages of its screens, front one first, where it is, and whether it is part of a split. */
    class Pane(val all: MutableList<String>, val at: Rect, val split: Boolean) { val pkg get() = all.first() }
    private val name = Regex("ActivityRecord\\{\\S+ u\\d+ (\\S+)/")
    private val place = Regex("winConfig=\\{ ?mBounds=Rect\\((-?\\d+), (-?\\d+) - (-?\\d+), (-?\\d+)\\)")

    /** How the phone listed its windows the last time a split couldn't be seen, for working out why. Kept until FoldDock closes. */
    @Volatile var missed: String? = null; private set
    private fun listed() = dumpsys("activity", "activities")?.lineSequence()
        ?.filter { "Task{" in it || "* Hist " in it || "ResumedActivity" in it }?.map { it.trim().take(300) }?.take(60)?.joinToString("\n") ?: "No answer"

    private val mode = Regex(" mode=(\\S+)")
    private val whole = setOf("fullscreen", "freeform", "pinned", "undefined")

    /**
     * The apps on screen. Not the list of open apps, where those from a split that was left earlier still count as split.
     * Null when the phone won't say.
     */
    fun now(): List<Pane>? {
        val out = dumpsys("activity", "activities") ?: return null
        if ("* Task{" !in out || " visible=" !in out) return null
        val l = ArrayList<Pane>()
        // The part being read, and whether its place is still to come.
        var pane: Pane? = null; var inside = false; var placed = false; var split = false
        for (line in out.lineSequence()) {
            if ("* Task{" in line) { pane = null; inside = "type=standard" in line && " visible=true" in line
                split = mode.find(line)?.groupValues?.get(1).let { it != null && it.lowercase() !in whole } }
            // Its front screen comes first.
            else if (inside && "* Hist " in line) name.find(line)?.groupValues?.get(1)?.let { p ->
                pane?.all?.add(p) ?: Pane(mutableListOf(p), Rect(), split).let { pane = it; l += it; placed = false }
            }
            else if (inside && !placed && "mOverrideConfig=" in line) place.find(line)?.let { m ->
                val (x, y, r, b) = m.destructured; pane?.at?.set(x.toInt(), y.toInt(), r.toInt(), b.toInt()); placed = true
            }
        }
        return l
    }

    /** The app that is in use, or the launcher when that or its recent apps are up. Null when the phone won't say. */
    fun front(): String? = dumpsys("activity", "activities")?.let { resumed.find(it) }?.groupValues?.get(1)
    private val resumed = Regex("""ResumedActivity[:=] ?ActivityRecord\{\S+ \S+ ([^/\s]+)/""")

    /** The parts of a split in the order [Pairs.places] has them, and which of [Pairs.ways] it is. */
    fun shape(l: List<Pane>): Pair<List<Pane>, String> {
        val across = l.sortedWith(compareBy({ it.at.left }, { it.at.top }))
        val columns = l.map { it.at.left }.distinct().size; val rows = l.map { it.at.top }.distinct().size
        return when {
            l.size == 2 && columns == 2 -> across to "columns"
            l.size == 2 -> l.sortedBy { it.at.top } to if (rows == 2) "rows" else ""
            l.size > 3 -> across to ""
            columns == 3 -> across to "three"
            columns == 2 -> across to if (across[0].at.left == across[1].at.left) "right" else "left"
            else -> l.sortedBy { it.at.top } to ""
        }
    }

    /** False when the phone doesn't know the command, null when it never answered. */
    private fun tell(vararg s: String): Boolean? {
        val out = dumpsys("activity", "service", "SystemUIService", "WMShell", "splitscreen", *s) ?: return null
        val ok = "WMShell" in out && listOf("Permission Denial", "Invalid command", "Error:", "Exception").none { it in out }
        android.util.Log.d("FoldDock", "panes ${s[0]} ok=$ok")
        return ok
    }

    private fun dumpsys(vararg s: String): String? = runCatching {
        val p = ProcessBuilder(listOf("dumpsys") + s).redirectErrorStream(true).start()
        val stop = Runnable { p.destroyForcibly() }
        main.postDelayed(stop, 5000)
        val out = p.inputStream.bufferedReader().use { it.readText() }
        main.removeCallbacks(stop)
        // Killed from here means it hung.
        if (p.waitFor() > 128) null else out
    }.getOrElse { "" }

    /** [then] runs if it gets set up from here. */
    fun explain(a: Activity, then: () -> Unit) {
        val lines = needs.joinToString("\n") { "adb shell pm grant ${a.packageName} $it" }
        val b = AlertDialog.Builder(a).setTitle("Three apps side by side")
        if (ready(a)) { b.setMessage("This is set up. Pairs of three or four apps can use Samsung's three-way split on the inner screen.").setPositiveButton("OK", null).show(); return }
        val shizuku = ShizukuHelp.installed(a)
        b.setMessage("Samsung keeps its three-way split for its own launcher. FoldDock can use it with two extra permissions, given once.\n\n" +
            (if (shizuku) "Shizuku can give them now, or run" else "With the Shizuku app, this is one tap. Without it, run") +
            " these on a computer, with USB debugging on and the phone plugged in:\n\n$lines\n\n" +
            "They let FoldDock read the phone's system status and which apps are used. FoldDock only uses them to open the split, and to see which apps are split so the taskbar can list them together. It keeps nothing. Uninstalling FoldDock undoes them.")
            .setNeutralButton("Copy commands") { _, _ -> a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Commands", lines)) }
        if (shizuku) b.setPositiveButton("Use Shizuku") { _, _ -> ShizukuHelp.grant(a, needs, "Three-way split is ready", then) }.setNegativeButton("Cancel", null) else b.setPositiveButton("OK", null)
        b.show()
    }
}
