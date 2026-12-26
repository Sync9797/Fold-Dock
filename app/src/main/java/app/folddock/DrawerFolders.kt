package app.folddock

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A folder in the drawer. Its apps show only in it, and not in any section by themselves. It shows in one [section], the one it was made in.
 * Null, when it was made among all apps, means the section most of its apps are in.
 */
class DrawerFolder(var name: String, val apps: MutableList<String>, var section: String? = null)

/** The drawer's folders, by name. They are separate from the ones on the home screen. An app is in one at most. */
object DrawerFolders {
    fun list(c: Context): MutableList<DrawerFolder> = runCatching {
        val a = JSONArray(Prefs.of(c).getString("drawer_folders", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val k = o.getJSONArray("a")
            DrawerFolder(o.getString("n"), (0 until k.length()).map { k.getString(it) }.toMutableList(), if (o.isNull("s")) null else o.getString("s"))
        }.sortedBy { it.name.lowercase() }.toMutableList()
    }.getOrDefault(mutableListOf())

    /** Folders left with no apps go away. */
    fun save(c: Context, l: List<DrawerFolder>) = Prefs.of(c).edit().putString("drawer_folders",
        JSONArray(l.filter { it.apps.isNotEmpty() }.map { JSONObject().put("n", it.name).put("a", JSONArray(it.apps)).put("s", it.section) }).toString()).apply()

    fun holds(c: Context, key: String) = list(c).any { key in it.apps }

    /** Makes [keys] the apps of [f], one of [all], taking them out of any other folder. */
    fun fill(c: Context, all: List<DrawerFolder>, f: DrawerFolder, keys: List<String>) {
        all.forEach { if (it !== f) it.apps -= keys.toSet() }
        // Those already there keep their order.
        val kept = f.apps.filter { it in keys }
        f.apps.clear(); f.apps += kept + (keys - kept.toSet())
        save(c, if (all.any { it === f }) all else all + f)
    }
}
