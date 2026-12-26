package app.folddock

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Every setting, both layouts, the app sections and folders in one JSON file, saved wherever the user picks. */
object Backup {
    /** A widget to add again, because the one saved belongs to another installation or is gone. */
    class Want(val old: Int, val provider: ComponentName, val user: UserHandle)

    /** A backup that was read and checked, but not put in place yet. */
    class Plan(val settings: JSONObject, val pictures: Map<String, ByteArray>, val saved: String?) {
        /** What each saved widget is called here. Those missing from it are left out of the layouts. */
        val ids = HashMap<Int, Int>()
        val wanted = ArrayDeque<Want>()
        /** Widgets that can't come back, as their app isn't here or they weren't allowed. */
        var lost = 0
    }

    /** The one being restored. Kept here because folding the phone while Android asks about a widget restarts the settings. */
    var plan: Plan? = null
    /** The new widget Android is asking about, and whether that was on the inner screen. */
    var asking = 0
    var askedInner = false

    private val picture = Regex("[0-9]+\\.png")

    fun write(c: Context, to: Uri) {
        val all = Prefs.of(c).all
        val d = JSONObject()
        all.forEach { (k, v) -> d.put(k, if (v is Set<*>) JSONArray(v) else v) }
        val wm = AppWidgetManager.getInstance(c); val um = c.getSystemService(UserManager::class.java)
        val widgets = JSONObject()
        stacks(d).forEach { id ->
            wm.getAppWidgetInfo(id)?.let { widgets.put("$id", "${it.provider.flattenToString()}#${um.getSerialNumberForUser(it.profile)}") }
        }
        val pictures = JSONObject()
        all.forEach { (k, v) ->
            if (k.startsWith("own_icon_") && v is String && v.startsWith("file:")) Own.file(c, v.drop(5)).takeIf { it.isFile }
                ?.let { pictures.put(it.name, Base64.encodeToString(it.readBytes(), Base64.NO_WRAP)) }
        }
        val o = JSONObject().put("folddock", 1).put("saved", java.time.LocalDate.now().toString())
            .put("settings", d).put("widgets", widgets).put("pictures", pictures)
        val out = c.contentResolver.openOutputStream(to, "wt") ?: error("can't open")
        out.use { it.write(o.toString(1).toByteArray()) }
    }

    private fun layouts(d: JSONObject) = d.keys().asSequence().filter { it.startsWith("layout_") }.toList()
    private fun items(d: JSONObject, k: String) = JSONArray(d.getString(k)).let { a -> (0 until a.length()).map { Item.from(a.getJSONObject(it)) } }
    private fun stacks(d: JSONObject) = layouts(d).flatMap { items(d, it) }.flatMap { it.stack }.distinct()

    /** Reads the whole file and changes nothing, so a bad one does no harm. */
    fun read(c: Context, from: Uri): Plan {
        val text = c.contentResolver.openInputStream(from)?.use { it.readBytes().decodeToString() } ?: error("can't open")
        val o = JSONObject(text)
        require(o.getInt("folddock") == 1)
        val pics = o.optJSONObject("pictures")?.let { p -> p.keys().asSequence().filter { picture.matches(it) }
            .associateWith { Base64.decode(p.getString(it), Base64.DEFAULT) } }.orEmpty()
        val plan = Plan(o.getJSONObject("settings"), pics, o.optString("saved").ifEmpty { null })
        val wm = AppWidgetManager.getInstance(c); val um = c.getSystemService(UserManager::class.java)
        // Backups from before 0.12 don't say which widgets they had, so only those still here can stay.
        val widgets = o.optJSONObject("widgets")
        // Widgets already here are used again, so restoring twice doesn't ask twice.
        val saved = stacks(plan.settings)
        val spare = Widgets.host(c).appWidgetIds.filter { it !in saved }.toMutableList()
        saved.forEach { id ->
            val here = wm.getAppWidgetInfo(id)
            if (widgets == null) { if (here != null) plan.ids[id] = id else plan.lost++; return@forEach }
            val was = widgets.optString("$id")
            val provider = ComponentName.unflattenFromString(was.substringBeforeLast('#'))
            val user = was.substringAfterLast('#').toLongOrNull()?.let { um.getUserForSerialNumber(it) } ?: Process.myUserHandle()
            when {
                provider == null -> plan.lost++
                here != null && here.provider == provider && here.profile == user -> plan.ids[id] = id
                spare.any { fits(wm, it, provider, user) } -> plan.ids[id] = spare.removeAt(spare.indexOfFirst { fits(wm, it, provider, user) })
                runCatching { wm.getInstalledProvidersForProfile(user) }.getOrDefault(emptyList()).any { it.provider == provider } ->
                    plan.wanted += Want(id, provider, user)
                else -> plan.lost++
            }
        }
        return plan
    }

    private fun fits(wm: AppWidgetManager, id: Int, p: ComponentName, u: UserHandle) = wm.getAppWidgetInfo(id)?.let { it.provider == p && it.profile == u } == true

    /** Puts a checked backup in place of the current settings. */
    fun apply(c: Context, plan: Plan) {
        plan.pictures.forEach { (name, bytes) -> Own.file(c, name).writeBytes(bytes) }
        val d = plan.settings
        val now = Prefs.of(c).all
        val e = Prefs.of(c).edit().clear()
        for (k in d.keys()) {
            val v = d.get(k)
            when {
                k.startsWith("layout_") -> e.putString(k, JSONArray(items(d, k).mapNotNull { i ->
                    if (i.type != Item.WIDGET) return@mapNotNull i.json()
                    val top = plan.ids[i.widget]; val mine = i.stack.mapNotNull { plan.ids[it] }
                    if (mine.isEmpty()) null else { i.widget = top ?: mine.first(); i.stack = mine; i.json() }
                }).toString())
                k.startsWith("own_keep_") -> k.drop(9).toIntOrNull()?.let { plan.ids[it] }?.let { if (v is Boolean) e.putBoolean("own_keep_$it", v) }
                now[k] != null && (now[k] is Set<*>) != (v is JSONArray) -> continue
                now[k] != null && v !is JSONArray && now[k]!!::class != v::class -> continue
                v is JSONArray -> e.putStringSet(k, (0 until v.length()).map { v.getString(it) }.toSet())
                v is Boolean -> e.putBoolean(k, v)
                v is Int -> e.putInt(k, v)
                v is String -> e.putString(k, v)
            }
        }
        // Never let a backup switch the lock on hidden apps off.
        if (now["hidden_lock"] == true) e.putBoolean("hidden_lock", true)
        e.apply()
    }
}
