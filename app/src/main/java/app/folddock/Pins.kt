package app.folddock

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.UserManager
import android.util.Log
import android.widget.Toast
import org.json.JSONArray

/**
 * Shortcuts other apps put on the home screen: a website, a chat, a playlist. Android keeps what each one opens, and gives it
 * only to the default home app. Here one is known by a key, and goes wherever an app can.
 */
object Pins {
    private const val KEY = "pin:"
    fun isKey(k: String) = k.startsWith(KEY)
    private fun key(user: Long, pkg: String, id: String) = "$KEY$user:$pkg/$id"
    fun key(c: Context, s: ShortcutInfo) = key(c.getSystemService(UserManager::class.java).getSerialNumberForUser(s.userHandle), s.`package`, s.id)
    private fun pkg(key: String) = key.removePrefix(KEY).substringAfter(':').substringBefore('/')
    private fun id(key: String) = key.substringAfter('/')
    private fun serial(key: String) = key.removePrefix(KEY).substringBefore(':').toLongOrNull()

    fun label(s: ShortcutInfo) = (s.shortLabel?.ifBlank { null } ?: s.longLabel?.ifBlank { null } ?: s.id).toString()

    /** Drawn once for each version of a shortcut. Chat apps report changes to theirs with every message. */
    private val drawn = HashMap<String, Pair<Long, AppInfo>>()

    /** All that Android holds for us, by key. Null when it won't say, as when another home app is in charge. Runs on the worker. */
    fun load(c: Context, apps: List<AppInfo>, icons: () -> IconFactory, anew: Boolean): Map<String, AppInfo>? = runCatching {
        val la = c.getSystemService(LauncherApps::class.java)
        if (!la.hasShortcutHostPermission()) return null
        if (anew) drawn.clear()
        val m = LinkedHashMap<String, AppInfo>()
        la.profiles.forEach { user ->
            val q = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            runCatching { la.getShortcuts(q, user) }.getOrNull().orEmpty().forEach { s ->
                val app = apps.firstOrNull { it.pkg == s.`package` && it.user == user } ?: return@forEach
                val k = key(c, s)
                val old = drawn[k]?.takeIf { it.first == s.lastChangedTimestamp && it.second.component == app.component }?.second
                // A picked icon is left as it is, without the badge.
                m[k] = old ?: AppInfo(app.component, user, k, Own.name(c, k) ?: label(s), Own.icon(c, k)?.let { icons().own(it) } ?: face(c, s, app, icons()), "", 0)
                    .apply { pin = true }.also {
                        drawn[k] = s.lastChangedTimestamp to it
                        Prefs.of(c).run { val l = label(s); if (getString(NAME + k, l) != l) edit().putString(NAME + k, l).apply() }
                    }
            }
        }
        drawn.keys.retainAll(m.keys)
        m
    }.onFailure { Log.w("FoldDock", "shortcuts", it) }.getOrNull()

    private fun face(c: Context, s: ShortcutInfo, app: AppInfo, icons: IconFactory) = icons.shortcut(
        runCatching { c.getSystemService(LauncherApps::class.java).getShortcutIconDrawable(s, c.resources.displayMetrics.densityDpi) }.getOrNull(), app.icon)

    /** How it looks without a picked icon. */
    fun original(c: Context, a: AppInfo, icons: IconFactory): android.graphics.Bitmap {
        val app = Apps.all.firstOrNull { it.pkg == a.pkg && it.user == a.user } ?: return a.icon
        val q = LauncherApps.ShortcutQuery().setPackage(a.pkg).setShortcutIds(listOf(id(a.key))).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        val s = runCatching { c.getSystemService(LauncherApps::class.java).getShortcuts(q, a.user) }.getOrNull()?.firstOrNull() ?: return app.icon
        return face(c, s, app, icons)
    }

    /** Stands in for one Android doesn't have, or won't show just now. Null once its app is gone. */
    fun missing(c: Context, key: String): AppInfo? {
        val um = c.getSystemService(UserManager::class.java)
        val user = serial(key)?.let { um.getUserForSerialNumber(it) } ?: return null
        val app = Apps.all.firstOrNull { it.pkg == pkg(key) && it.user == user } ?: return null
        return AppInfo(app.component, user, key, Own.name(c, key) ?: Prefs.of(c).getString(NAME + key, null) ?: app.label,
            Own.icon(c, key)?.let { IconFactory(c).own(it) } ?: app.icon, "", 0).apply { pin = true }
    }
    private const val NAME = "n_pin_"

    fun open(c: Context, a: AppInfo) {
        try { c.getSystemService(LauncherApps::class.java).startShortcut(a.pkg, id(a.key), null, null, a.user) }
        catch (e: Exception) {
            Log.w("FoldDock", "shortcut ${a.pkg}", e)
            Toast.makeText(c, why(c, a), Toast.LENGTH_LONG).show()
        }
    }

    /** What is wrong with one that wouldn't open. */
    private fun why(c: Context, a: AppInfo): String {
        val app = Apps.all.firstOrNull { it.pkg == a.pkg && it.user == a.user }?.label ?: "its app"
        val la = c.getSystemService(LauncherApps::class.java)
        if (!la.hasShortcutHostPermission()) return "Shortcuts only open while FoldDock is the default home app"
        val q = LauncherApps.ShortcutQuery().setPackage(a.pkg).setShortcutIds(listOf(id(a.key))).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        // Asking throws while the profile is locked. One that is gone was lost when its app was reinstalled or cleared.
        val now = runCatching { la.getShortcuts(q, a.user) }.getOrNull() ?: return "Android won't open shortcuts right now. Try again in a moment"
        val s = now.firstOrNull() ?: return "Android no longer has this shortcut. Add it again from $app"
        if (!s.isEnabled) return "$app has turned this shortcut off" + (s.disabledMessage?.ifBlank { null }?.let { ": $it" } ?: ". Add it again from $app")
        return "$app didn't open this shortcut. Try again, or add it again from $app"
    }

    /** Puts [s] in the first free place from [page] on. [hold] asks Android to keep it, and says whether it will. */
    fun place(c: Context, s: ShortcutInfo, l: Layout, page: Int, hold: () -> Boolean): Boolean {
        if (!runCatching(hold).onFailure { Log.w("FoldDock", "pin", it) }.getOrDefault(false)) return false
        l.placeAnywhere(Item(Item.APP, key = keep(c, s) ?: return false), page)
        l.save()
        return true
    }

    /** Keeps [s] for somewhere other than the home screen. Its key, or null when the app won't have it. */
    fun keep(c: Context, s: ShortcutInfo): String? {
        if (!runCatching { hold(c, s) }.onFailure { Log.w("FoldDock", "pin", it) }.getOrDefault(false)) return null
        val k = key(c, s)
        Prefs.of(c).edit().putString(NAME + k, label(s)).apply()
        Apps.reload(c, setOf(s.`package`))
        return k
    }

    /** Asks Android to keep [s], along with those it already keeps, which it would otherwise let go. */
    fun hold(c: Context, s: ShortcutInfo): Boolean {
        val la = c.getSystemService(LauncherApps::class.java)
        la.pinShortcuts(s.`package`, (held(la, s.`package`, s.userHandle) ?: return false).filter { it != s.id } + s.id, s.userHandle)
        return true
    }
    private fun held(la: LauncherApps, pkg: String, user: android.os.UserHandle) =
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(pkg).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), user)?.map { it.id }

    /** Lets go of shortcuts that were taken off every home screen, and that no swipe opens. */
    fun sweep(c: Context) {
        val here = Apps.pins.values.toList(); if (here.isEmpty()) return
        val used = HashSet<String>()
        val read = runCatching {
            Prefs.of(c).all.forEach { (k, v) ->
                if (k.startsWith(SwipeUp.KEY) && v is String) used += v
                if (k.startsWith("layout_") && v is String) JSONArray(v).let { a -> for (n in 0 until a.length()) Item.from(a.getJSONObject(n)).let { i -> i.key?.let { used += it }; used += i.apps } }
            }
        }
        val gone = here.filter { it.key !in used }
        if (read.isFailure || gone.isEmpty()) return
        val la = c.getSystemService(LauncherApps::class.java)
        gone.groupBy { it.pkg to it.user }.forEach { (of, l) ->
            runCatching { val drop = l.map { id(it.key) }; held(la, of.first, of.second)?.let { la.pinShortcuts(of.first, it - drop.toSet(), of.second) } }
                .onFailure { Log.w("FoldDock", "unpin", it) }
        }
        Prefs.of(c).edit().apply { gone.forEach { remove(NAME + it.key) } }.apply()
        gone.forEach { Own.forget(c, it.key) }
        Apps.reload(c, gone.map { it.pkg }.toSet())
    }
}
