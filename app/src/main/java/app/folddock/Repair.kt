package app.folddock

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Turns the taskbar's own accessibility switch off and on again when Android has stopped the service behind it. That takes a
 * permission only Shizuku or a computer can grant. Other apps' switches are left as they are, and one that is off stays off.
 */
object Repair {
    const val NEEDS = Manifest.permission.WRITE_SECURE_SETTINGS
    private const val LIST = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    private const val AGAIN = 600_000L
    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    fun ready(c: Context) = c.checkSelfPermission(NEEDS) == PackageManager.PERMISSION_GRANTED
    fun on(c: Context) = ready(c) && Prefs.of(c).getBoolean("self_repair", true)
    /** Kept out of backups. */
    private fun state(c: Context) = c.getSharedPreferences("repair", Context.MODE_PRIVATE)

    private fun mine(c: Context) = ComponentName(c, TaskbarService::class.java)
    private fun switches(c: Context) = Settings.Secure.getString(c.contentResolver, LIST).orEmpty().split(':').filter { it.isNotBlank() }
    private fun put(c: Context, l: List<String>) = Settings.Secure.putString(c.contentResolver, LIST, l.joinToString(":"))
    private fun add(c: Context) {
        if (!TaskbarService.on(c)) put(c, switches(c) + mine(c).flattenToString())
        Settings.Secure.putInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        state(c).edit().remove("half").commit()
    }

    /** Puts the switch back on if FoldDock was closed halfway through a repair. */
    fun finish(c: Context) {
        if (!busy && state(c).getBoolean("half", false) && ready(c)) runCatching { add(c) }.onFailure { Log.w("FoldDock", "repair", it) }
    }

    /** Whether a repair is worth trying: allowed, needed, and not just tried without success. */
    fun can(c: Context) = on(c) && !busy && TaskbarService.stuck(c) && System.currentTimeMillis() - state(c).getLong("failed", 0) !in 0..AGAIN

    /** [done] hears whether the taskbar runs again. */
    fun run(context: Context, done: (Boolean) -> Unit) {
        val c = context.applicationContext
        if (busy) return
        busy = true
        fun end(ok: Boolean) {
            busy = false; Log.d("FoldDock", "repair ok=$ok")
            state(c).edit().apply { if (ok) remove("failed") else putLong("failed", System.currentTimeMillis()) }.apply()
            done(ok)
        }
        val off = runCatching {
            state(c).edit().putBoolean("half", true).commit()
            put(c, switches(c).filter { ComponentName.unflattenFromString(it) != mine(c) })
        }.onFailure { Log.w("FoldDock", "repair", it); state(c).edit().remove("half").apply() }.isSuccess
        if (!off) { end(false); return }
        main.postDelayed({
            // The list is read again, as another app's switch may have changed meanwhile.
            runCatching { add(c) }.onFailure { Log.w("FoldDock", "repair", it) }
            main.postDelayed({ end(TaskbarService.on(c) && !TaskbarService.stuck(c)) }, 2500)
        }, 800)
    }

    /** [then] runs if it gets set up from here. */
    fun explain(a: Activity, then: () -> Unit) {
        val line = "adb shell pm grant ${a.packageName} $NEEDS"
        val shizuku = ShizukuHelp.installed(a)
        val b = AlertDialog.Builder(a).setTitle("Let the taskbar repair itself")
            .setMessage("Now and then Android stops the taskbar while its switch is still on. With one extra permission, given once, FoldDock can turn that switch off and on again for you.\n\n" +
                (if (shizuku) "Shizuku can give it now, or run" else "With the Shizuku app, this is one tap. Without it, run") +
                " this on a computer, with USB debugging on and the phone plugged in:\n\n$line\n\n" +
                "It is a powerful permission: it covers all of Android's protected settings. FoldDock only uses it for its own taskbar switch. Uninstalling FoldDock undoes it.")
            .setNeutralButton("Copy command") { _, _ -> a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Command", line)) }
        if (shizuku) b.setPositiveButton("Use Shizuku") { _, _ -> ShizukuHelp.grant(a, listOf(NEEDS), "The taskbar can now repair itself", then) }.setNegativeButton("Cancel", null)
        else b.setPositiveButton("OK", null)
        b.show()
    }
}

/** After an update, when Android is likeliest to forget to start the taskbar again. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Repair.finish(c)
        if (!Repair.on(c)) return
        val wait = goAsync()
        // Android gets the chance to do it first.
        Handler(Looper.getMainLooper()).postDelayed({
            if (Repair.can(c)) Repair.run(c) { wait.finish() } else wait.finish()
        }, 6000)
    }
}
