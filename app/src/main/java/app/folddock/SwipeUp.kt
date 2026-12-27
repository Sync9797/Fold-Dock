package app.folddock

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Process
import android.widget.Toast

/** A second thing each app's icon can do, by swiping up on it. For the home screen and its app list, not the taskbar. */
object SwipeUp {
    /** Followed by the app's key. Holds what to open: an app, pair or shortcut by its key, or [POPUP] for the app itself in one. */
    const val KEY = "up_"
    private const val POPUP = "popup"

    fun of(c: Context, a: AppInfo): String? = Prefs.of(c).getString(KEY + a.key, null)
    private fun set(c: Context, a: AppInfo, what: String?) = Prefs.of(c).edit().run { if (what == null) remove(KEY + a.key) else putString(KEY + a.key, what) }.apply()

    fun go(c: Context, a: AppInfo) {
        val what = of(c, a) ?: return
        if (what == POPUP) { Apps.launchPopup(c, a); return }
        val to = Apps[what]
        if (to == null) Toast.makeText(c, "What this opened is no longer installed", Toast.LENGTH_SHORT).show() else Apps.launch(c, to)
    }

    /** Asks what swiping up on [a] should do. */
    fun ask(c: Activity, a: AppInfo) {
        val now = of(c, a)
        val rows = ArrayList<Pair<String, () -> Unit>>()
        fun put(what: String?, said: String?) { set(c, a, what); if (said != null) Toast.makeText(c, "Swiping up on ${a.label} opens $said", Toast.LENGTH_SHORT).show() }
        rows += "Nothing" to { put(null, null) }
        if (!a.pin && a.user == Process.myUserHandle()) rows += "${a.label} in a pop-up" to { put(POPUP, "it in a pop-up") }
        if (!a.pin) shortcuts(c, c.getSystemService(android.content.pm.LauncherApps::class.java), a).forEach { (s, _, _) ->
            rows += "${a.label}: ${Pins.label(s)}" to {
                val k = Pins.keep(c, s)
                if (k == null) Toast.makeText(c, "The app doesn't allow that one", Toast.LENGTH_SHORT).show() else put(k, Pins.label(s))
            }
        }
        rows += "Another app…" to {
            val l = Apps.visible(c).filter { it.key != a.key }
            AlertDialog.Builder(c).setTitle("Open which app?").setItems(l.map { it.label }.toTypedArray()) { _, n -> put(l[n].key, l[n].label) }.show(); Unit
        }
        rows += "An app pair…" to { pair(c) { i -> put(Pairs.key(i), Pairs.name(i)) } }
        val sub = when { now == null -> null; now == POPUP -> "a pop-up"; else -> Apps[now]?.label ?: "something no longer installed" }
        AlertDialog.Builder(c).setTitle(if (sub == null) "Swiping up on ${a.label}" else "Swiping up on ${a.label} opens $sub")
            .setItems(rows.map { it.first }.toTypedArray()) { _, n -> rows[n].second() }.setNegativeButton("Cancel", null).show()
    }

    private fun pair(c: Activity, then: (Item) -> Unit) {
        val from = Apps.visible(c).filter { it.user == Process.myUserHandle() }; val on = BooleanArray(from.size)
        AlertDialog.Builder(c).setTitle("Apps to open together").setMultiChoiceItems(from.map { it.label }.toTypedArray(), on) { _, i, v -> on[i] = v }
            .setNegativeButton("Cancel", null).setPositiveButton("Next") { _, _ ->
                val l = from.filterIndexed { i, _ -> on[i] }
                if (l.size !in 2..Pairs.MOST) Toast.makeText(c, "Tick two, three or four apps", Toast.LENGTH_SHORT).show()
                else Item(Item.PAIR, apps = l.map { it.key }.toMutableList()).let { i -> Pairs.edit(c, i, true) { then(i) } }
            }.show()
    }
}
