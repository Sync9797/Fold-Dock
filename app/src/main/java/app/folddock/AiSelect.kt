package app.folddock

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ComponentInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.widget.Toast

/**
 * Samsung's AI Select, once called Smart Select. It is part of Samsung Capture, and Samsung doesn't document how to open it,
 * so this looks for what the phone lets a home app start.
 */
object AiSelect {
    private const val CAPTURE = "com.samsung.android.app.smartcapture"
    private val word = Regex("select|smartclip", RegexOption.IGNORE_CASE)
    /** Parts of it that make no sense opened alone. */
    private val part = Regex("setting|permission|preview|result|dialog|policy|tile|provider", RegexOption.IGNORE_CASE)

    class Way(val name: String, val service: Boolean = false, val open: (Context) -> Boolean)

    fun here(c: Context) = runCatching { c.packageManager.getPackageInfo(CAPTURE, 0) }.isSuccess

    private fun shortcuts(c: Context): List<ShortcutInfo> = runCatching {
        val la = c.getSystemService(LauncherApps::class.java)
        if (!la.hasShortcutHostPermission()) return emptyList()
        la.getShortcuts(LauncherApps.ShortcutQuery().setPackage(CAPTURE).setQueryFlags(
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED),
            Process.myUserHandle()).orEmpty().filter { it.isEnabled }.distinctBy { it.id }
    }.getOrDefault(emptyList())
    private fun info(c: Context) = runCatching { c.packageManager.getPackageInfo(CAPTURE, PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES) }.getOrNull()
    private fun mayStart(c: Context, i: ComponentInfo, permission: String?) =
        i.exported && i.isEnabled && (permission == null || c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)

    /** Everything that might open it, likeliest first: Samsung's own shortcut, then its service, then a screen. */
    fun ways(c: Context): List<Way> {
        val p = info(c)
        fun short(n: String) = n.substringAfterLast('.')
        return shortcuts(c).filter { word.containsMatchIn(it.id) || word.containsMatchIn(Pins.label(it)) }.map { s ->
            Way("${Pins.label(s)} shortcut") { it.getSystemService(LauncherApps::class.java).startShortcut(s, null, null); true }
        } + p?.services.orEmpty().filter { word.containsMatchIn(short(it.name)) && !part.containsMatchIn(short(it.name)) && mayStart(c, it, it.permission) }
            .sortedByDescending { short(it.name).contains("Main") }.map { s ->
                Way(short(s.name), true) { it.startService(Intent().setComponent(ComponentName(CAPTURE, s.name))
                    .putExtra("displayId", it.display0()).putExtra("select_mode", "RECTANGLE")) != null }
            } + p?.activities.orEmpty().filter { word.containsMatchIn(short(it.name)) && !part.containsMatchIn(short(it.name)) && mayStart(c, it, it.permission) }
            .map { a -> Way(short(a.name)) { it.startActivity(Intent(Intent.ACTION_MAIN).setComponent(ComponentName(CAPTURE, a.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } }
    }
    private fun Context.display0() = runCatching { display?.displayId }.getOrNull() ?: 0

    /** False when nothing would start. Android lets only an app on the screen start another's service, so [Relay] steps in for the taskbar. */
    fun open(c: Context): Boolean {
        val all = ways(c); val picked = Prefs.of(c).getString("select_via", "")!!
        return all.sortedByDescending { it.name == picked }.any { w ->
            runCatching { if (w.service && c !is Activity) true.also { c.startActivity(Intent(c, Relay::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) } else w.open(c) }.onFailure { Log.w("FoldDock", "AI Select by ${w.name}", it) }.getOrDefault(false)
        }
    }

    fun sorry(c: Context) = Toast.makeText(c, if (here(c)) "This phone didn't let FoldDock open AI Select. See Settings, Taskbar" else "AI Select isn't on this phone", Toast.LENGTH_LONG).show()

    /** Names of Samsung Capture's parts and whether they may be opened. Nothing personal. */
    fun details(c: Context): String {
        val p = info(c)
        fun line(kind: String, i: ComponentInfo, permission: String?) =
            "$kind ${i.name.removePrefix(CAPTURE)} ${if (mayStart(c, i, permission)) "open" else "closed"} ${permission.orEmpty()}"
        return "Samsung Capture ${p?.versionName} on ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}\n" +
            (shortcuts(c).map { "shortcut ${it.id}" } + p?.services.orEmpty().map { line("service", it, it.permission) } +
                p?.activities.orEmpty().map { line("screen", it, it.permission) }).joinToString("\n")
    }
}

/** Never seen. Puts FoldDock in front for the moment it takes to start AI Select. */
class Relay : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!AiSelect.open(this)) AiSelect.sorry(this)
        finish()
    }
}
