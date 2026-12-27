package app.folddock

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** One button along the bottom of an app's menu. */
class Act(val icon: Int, val name: String, val go: () -> Unit)

/**
 * The menu for holding an app: its name, its own shortcuts, then what the launcher can do with it.
 * Holding one of the shortcuts hands it to [keep]. [close] runs before anything that is picked. A folder has only a [name].
 */
fun appMenuView(c: Context, a: AppInfo?, acts: List<Act>, name: String = a?.label.orEmpty(), keep: ((android.content.pm.ShortcutInfo) -> Unit)? = null, close: () -> Unit): LinearLayout {
    val pal = Palette(c)
    val la = c.getSystemService(LauncherApps::class.java)
    fun press(v: View) { TypedValue().also { c.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        .resourceId.let { if (it != 0) v.setBackgroundResource(it) } }
    fun text(s: String, size: Float) = TextView(c).apply { text = s; textSize = size; setTextColor(pal.text); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    return LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        background = rounded(pal.surface, c.dp(26).toFloat()); clipToOutline = true; elevation = c.dp(8).toFloat()

        addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(20), c.dp(6), c.dp(8), 0); minimumHeight = c.dp(54)
            addView(text(name, 17f).apply { typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (a != null) addView(ImageView(c).apply {
                setImageResource(R.drawable.act_info); setColorFilter(pal.text); contentDescription = "App info"
                setPadding(c.dp(12), c.dp(12), c.dp(12), c.dp(12))
                setOnClickListener { close(); runCatching { la.startAppDetailsActivity(a.component, a.user, null, null) } }
            }, LinearLayout.LayoutParams(c.dp(48), c.dp(48)))
        })

        if (a != null && !a.pin) shortcuts(c, la, a).forEach { (s, icon, go) ->
            val name = Pins.label(s)
            addView(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(20), c.dp(6), c.dp(16), c.dp(6)); press(this)
                addView(ImageView(c).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(c.dp(32), c.dp(32)).apply { marginEnd = c.dp(16) })
                addView(text(name, 15f), LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { close(); go() }
                if (keep != null) setOnLongClickListener { close(); keep(s); true }
            }, LinearLayout.LayoutParams(-1, -2))
        }

        // A few short rows read better than one long one.
        val per = if (acts.size <= 4) acts.size.coerceAtLeast(1) else if (acts.size > 8) 3 else (acts.size + 1) / 2
        addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.raised); setPadding(c.dp(6), c.dp(4), c.dp(6), c.dp(6))
            acts.chunked(per).forEach { line ->
                addView(LinearLayout(c).apply {
                    line.forEach { act ->
                        addView(LinearLayout(c).apply {
                            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, c.dp(8), 0, c.dp(6)); press(this)
                            addView(ImageView(c).apply { setImageResource(act.icon); setColorFilter(pal.text) }, LinearLayout.LayoutParams(c.dp(22), c.dp(22)))
                            addView(text(act.name, 12f).apply { gravity = Gravity.CENTER; setPadding(0, c.dp(4), 0, 0) })
                            setOnClickListener { close(); act.go() }
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                    repeat(per - line.size) { addView(View(c), LinearLayout.LayoutParams(0, 1, 1f)) }
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.dp(8) })
    }
}

/** The app's own shortcuts. Android only hands them to the default home app. */
internal fun shortcuts(c: Context, la: LauncherApps, a: AppInfo): List<Triple<android.content.pm.ShortcutInfo, Drawable?, () -> Unit>> = runCatching {
    if (!la.hasShortcutHostPermission()) return emptyList()
    val q = LauncherApps.ShortcutQuery().setPackage(a.pkg).setActivity(a.component).setQueryFlags(
        LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
    la.getShortcuts(q, a.user).orEmpty().filter { it.isEnabled }
        .sortedWith(compareBy({ !it.isDeclaredInManifest }, { it.rank })).distinctBy { it.id }.take(5).map { s ->
            Triple(s,
                runCatching { la.getShortcutIconDrawable(s, c.resources.displayMetrics.densityDpi) }.getOrNull()) {
                runCatching { la.startShortcut(s, null, null) }
                Unit
            }
        }
}.getOrDefault(emptyList())

/** A titled list of actions with icons. Ones in [danger] are red and sit apart, at the end. */
fun actMenuView(c: Context, title: String, acts: List<Act>, danger: List<Act>, close: () -> Unit): LinearLayout {
    val pal = Palette(c)
    val red = if (c.isDark) 0xFFFF9A94.toInt() else 0xFFC5221F.toInt()
    return LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        background = rounded(pal.surface, c.dp(26).toFloat()); clipToOutline = true; elevation = c.dp(8).toFloat()
        setPadding(0, c.dp(10), 0, c.dp(8))
        addView(TextView(c).apply { text = title; textSize = 14f; setTextColor(pal.faint); setPadding(c.dp(22), c.dp(6), c.dp(22), c.dp(6)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        fun add(a: Act, tint: Int) = addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(22), c.dp(11), c.dp(22), c.dp(11))
            TypedValue().also { c.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId.let { if (it != 0) setBackgroundResource(it) }
            addView(ImageView(c).apply { setImageResource(a.icon); setColorFilter(tint) }, LinearLayout.LayoutParams(c.dp(24), c.dp(24)).apply { marginEnd = c.dp(18) })
            addView(TextView(c).apply { text = a.name; textSize = 16f; setTextColor(tint) })
            setOnClickListener { close(); a.go() }
        }, LinearLayout.LayoutParams(-1, -2))
        acts.forEach { add(it, pal.text) }
        if (acts.isNotEmpty() && danger.isNotEmpty()) addView(View(c).apply { setBackgroundColor(pal.raised) }, LinearLayout.LayoutParams(-1, c.dp(1)).apply { topMargin = c.dp(4); bottomMargin = c.dp(4) })
        danger.forEach { add(it, red) }
    }
}
