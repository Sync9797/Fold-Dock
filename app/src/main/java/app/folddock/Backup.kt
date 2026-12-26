package app.folddock

import android.appwidget.AppWidgetManager
import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Every setting and both layouts in one JSON file, saved wherever the user picks. */
object Backup {
    fun write(c: Context, to: Uri) {
        val d = JSONObject()
        Prefs.of(c).all.forEach { (k, v) -> d.put(k, if (v is Set<*>) JSONArray(v) else v) }
        val out = c.contentResolver.openOutputStream(to, "wt") ?: error("can't open")
        out.use { it.write(JSONObject().put("folddock", 1).put("settings", d).toString(1).toByteArray()) }
    }

    /** Checks the whole file before touching anything, so a bad one changes nothing. */
    fun read(c: Context, from: Uri) {
        val text = c.contentResolver.openInputStream(from)?.use { it.readBytes().decodeToString() } ?: error("can't open")
        val o = JSONObject(text)
        require(o.getInt("folddock") == 1)
        val d = o.getJSONObject("settings")
        val now = Prefs.of(c).all
        val e = Prefs.of(c).edit().clear()
        val wm = AppWidgetManager.getInstance(c)
        for (k in d.keys()) {
            val v = d.get(k)
            when {
                k.startsWith("layout_") -> {
                    val a = JSONArray(v as String)
                    // Widgets belong to one installation. Any this one doesn't own would show as blanks.
                    val keep = (0 until a.length()).map { a.getJSONObject(it) }
                        .mapNotNull { o ->
                            val i = Item.from(o)
                            val mine = i.stack.filter { wm.getAppWidgetInfo(it) != null }
                            if (i.type != Item.WIDGET) o else if (mine.isEmpty()) null else { i.stack = mine; i.json() }
                        }
                    e.putString(k, JSONArray(keep).toString())
                }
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
