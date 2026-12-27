package app.folddock

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ComponentInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

    class Way(val name: String, val service: ComponentName? = null, val open: (Context) -> Boolean)

    fun here(c: Context) = runCatching { c.packageManager.getPackageInfo(CAPTURE, 0) }.isSuccess

    /** How the taskbar offers it: "off", "button", or "hold" for a long press on the Apps button. Up to 0.24 this was a switch. */
    fun choice(c: Context) = Prefs.of(c).run { getString("bar_select_by", if (getBoolean("bar_select", false)) "button" else "off")!! }
    private fun way(c: Context) = choice(c).let { if (it == "off" || !here(c)) "off" else if (it == "hold" && !Prefs.of(c).getBoolean("bar_apps", true)) "button" else it }
    /** Without an Apps button to hold, it gets its own after all. */
    fun button(c: Context) = way(c) == "button"
    fun hold(c: Context) = way(c) == "hold"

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
                Way(short(s.name), ComponentName(CAPTURE, s.name)) { it.startService(Intent().setComponent(ComponentName(CAPTURE, s.name))
                    .putExtra("displayId", it.display0()).putExtra("select_mode", "RECTANGLE")) != null }
            } + p?.activities.orEmpty().filter { word.containsMatchIn(short(it.name)) && !part.containsMatchIn(short(it.name)) && mayStart(c, it, it.permission) }
            .map { a -> Way(short(a.name)) { it.startActivity(Intent(Intent.ACTION_MAIN).setComponent(ComponentName(CAPTURE, a.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } }
    }
    private fun Context.display0() = runCatching { display?.displayId }.getOrNull() ?: 0

    private fun ordered(c: Context) = Prefs.of(c).getString("select_via", "")!!.let { picked -> ways(c).sortedByDescending { it.name == picked } }
    /** The service to start, when that is the likeliest way in. */
    fun service(c: Context) = ordered(c).firstOrNull()?.takeIf { it.service != null }

    /** False when nothing would start. A service may need waking first, which [Relay] does. */
    fun open(c: Context): Boolean {
        val all = ordered(c)
        // Android hides messages from apps that aren't on the screen, so the taskbar leaves saying sorry to [Relay].
        if (all.isEmpty() && c !is Activity) return runCatching { c.startActivity(Intent(c, Relay::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.isSuccess
        return all.any { w ->
            runCatching { if (w.service != null && c !is Relay) true.also { c.startActivity(Intent(c, Relay::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) } else w.open(c) }.onFailure { Log.w("FoldDock", "AI Select by ${w.name}", it) }.getOrDefault(false)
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

/**
 * Clear, and gone at once. Android doesn't start a service in an app that is asleep, but connecting to it from a screen
 * wakes that app, and then it may be started.
 */
class Relay : Activity(), ServiceConnection {
    private val main = Handler(Looper.getMainLooper())
    private var begun = false
    private var bound = false
    private var over = false
    private val late = Runnable { end() }

    override fun onResume() {
        super.onResume()
        if (begun) return
        begun = true
        val w = AiSelect.service(this)
        if (w == null || runCatching { w.open(this) }.getOrDefault(false)) { end(w != null); return }
        // Has to be undone even when it says no.
        bound = true
        if (runCatching { bindService(Intent().setComponent(w.service), this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)) main.postDelayed(late, 1500) else end()
    }
    override fun onServiceConnected(n: ComponentName?, b: IBinder?) = end()
    override fun onNullBinding(n: ComponentName?) = end()
    override fun onServiceDisconnected(n: ComponentName?) {}

    private fun end(done: Boolean = false) {
        if (over) return
        over = true; main.removeCallbacks(late)
        if (!done && !AiSelect.open(this)) AiSelect.sorry(this)
        finish()
    }
    override fun onPause() { super.onPause(); @Suppress("DEPRECATION") overridePendingTransition(0, 0) }
    override fun onDestroy() { over = true; main.removeCallbacks(late); if (bound) runCatching { unbindService(this) }; super.onDestroy() }
}
