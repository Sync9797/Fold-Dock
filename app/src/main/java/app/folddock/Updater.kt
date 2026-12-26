package app.folddock

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Finds newer versions on GitHub and hands them to Android's installer. The only part of FoldDock that uses the internet.
 * Android itself refuses an update that isn't signed with the same key as the installed app.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/Sync9797/Fold-Dock/releases/latest"
    private const val HOUR = 3_600_000L

    class Release(val version: String, val url: String, val notes: String)

    /** What the last check found, or null when there is nothing newer. */
    var ready: Release? = null; private set
    var note = ""; private set
    /** Download progress from 0 to 100, or -1 when nothing is downloading. */
    var progress = -1; private set
    var checking = false; private set
    var onChange: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun changed() { main.post { onChange?.invoke() } }

    fun version(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).versionName.orEmpty()
    fun onStart(c: Context) = prefs(c).getBoolean("on_start", true)
    fun setOnStart(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on_start", on).apply()

    /** Compares number by number, so 0.10 is newer than 0.9. */
    fun newer(a: String, b: String): Boolean {
        fun parts(s: String) = s.trim().removePrefix("v").split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    /** Settings opened: looks quietly, a few times a day at most. */
    fun maybeCheck(c: Context) {
        if (onStart(c) && System.currentTimeMillis() - prefs(c).getLong("at", 0) > 6 * HOUR) check(c, quiet = true)
    }

    fun check(c: Context, quiet: Boolean = false) {
        if (checking || progress >= 0) return
        val app = c.applicationContext
        checking = true; if (!quiet) note = "Checking…"; changed()
        thread {
            var found = ready
            val said = try {
                val h = open(LATEST).apply { setRequestProperty("Accept", "application/vnd.github+json") }
                try {
                    when (val code = h.responseCode) {
                        200 -> {
                            found = parse(h.inputStream.use { it.readBytes().decodeToString() })
                            prefs(app).edit().putLong("at", System.currentTimeMillis()).apply()
                            if (found == null) "The latest version has no app file yet. Try again in a few minutes"
                            else if (newer(found.version, version(app))) "" else { found = null; "You have the latest version" }
                        }
                        404 -> { found = null; "No version has been published yet" }
                        else -> "GitHub said $code. Try again later"
                    }
                } finally { h.disconnect() }
            } catch (_: IOException) { "Couldn't reach GitHub. Check your internet connection" }
            catch (_: org.json.JSONException) { "GitHub's answer didn't make sense. Try again later" }
            main.post { ready = found; checking = false; note = if (quiet && found == null) "" else said; onChange?.invoke() }
        }
    }

    private fun parse(s: String): Release? {
        val o = JSONObject(s); val files = o.getJSONArray("assets")
        val apk = (0 until files.length()).map { files.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
        return Release(o.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"), if (o.isNull("body")) "" else o.optString("body").trim())
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000; readTimeout = 30_000; setRequestProperty("User-Agent", "FoldDock")
    }

    /** Downloads straight into the installer, so no file is left behind. Android then asks before installing. */
    fun install(c: Context) {
        val r = ready ?: return
        if (progress >= 0) return
        val app = c.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(app, "Allow FoldDock to install its updates, then come back", Toast.LENGTH_LONG).show()
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
            return
        }
        progress = 0; note = ""; changed()
        thread {
            val inst = app.packageManager.packageInstaller
            var id = -1
            val why = try {
                inst.mySessions.forEach { runCatching { inst.abandonSession(it.sessionId) } }
                id = inst.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName) })
                inst.openSession(id).use { s ->
                    val h = open(r.url)
                    try {
                        if (h.responseCode != 200) throw IOException("GitHub said ${h.responseCode}")
                        val total = h.contentLengthLong
                        s.openWrite("base.apk", 0, total).use { out ->
                            h.inputStream.use { from ->
                                val b = ByteArray(65536); var done = 0L
                                while (true) {
                                    val n = from.read(b); if (n < 0) break
                                    out.write(b, 0, n); done += n
                                    if (total > 0) (done * 100 / total).toInt().let { if (it != progress) { progress = it; changed() } }
                                }
                                if (total > 0 && done != total) throw IOException("cut short")
                            }
                            s.fsync(out)
                        }
                    } finally { h.disconnect() }
                    s.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java),
                        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
                }
                ""
            } catch (e: Exception) {
                if (id >= 0) runCatching { inst.abandonSession(id) }
                if (e is IOException) "The download didn't finish. Try again" else "Android couldn't start the update (${e.message})"
            }
            main.post { progress = -1; note = why; onChange?.invoke() }
        }
    }

    fun failed(why: String) { note = why; changed() }
}

/** Hears from the installer: shows its question, or says why an update failed. On success the app restarts as the new version. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                ?.let { runCatching { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Updater.failed("The update didn't install: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown reason"}")
        }
    }
}
