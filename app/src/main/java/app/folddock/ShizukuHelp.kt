package app.folddock

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.widget.Toast
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

/** Asks Shizuku, once each, to grant what [Panes] and [Repair] need. It isn't used for anything else, and doesn't have to keep running. */
object ShizukuHelp {
    private const val APP = "moe.shizuku.privileged.api"
    private val main = Handler(Looper.getMainLooper())
    fun running() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
    fun installed(c: Context) = running() || c.packageManager.getLaunchIntentForPackage(APP) != null

    /** Grants [what], some of [Granter.may], and says [ready]. [done] runs once the permissions are there. */
    fun grant(a: Activity, what: List<String>, ready: String, done: () -> Unit) {
        if (!running()) {
            Toast.makeText(a, "Start Shizuku first, then come back", Toast.LENGTH_LONG).show()
            a.packageManager.getLaunchIntentForPackage(APP)?.let { a.startActivity(it) }
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { run(a, what, ready, done); return }
        // After "Deny and don't ask again" it never asks, so say where to change that.
        if (Shizuku.shouldShowRequestPermissionRationale()) { Toast.makeText(a, "Allow FoldDock in Shizuku, under Authorized applications", Toast.LENGTH_LONG).show(); return }
        Shizuku.addRequestPermissionResultListener(object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(code: Int, result: Int) {
                Shizuku.removeRequestPermissionResultListener(this)
                if (result == PackageManager.PERMISSION_GRANTED) run(a, what, ready, done)
            }
        }, main)
        Shizuku.requestPermission(1)
    }

    private fun run(a: Activity, what: List<String>, ready: String, done: () -> Unit) {
        val app = a.applicationContext
        val args = Shizuku.UserServiceArgs(ComponentName(app, Granter::class.java)).daemon(false).processNameSuffix("grant").tag("grant").version(2)
        var over = false
        lateinit var link: ServiceConnection
        fun end() {
            if (over) return
            over = true
            runCatching { Shizuku.unbindUserService(args, link, true) }
            val ok = what.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            Toast.makeText(app, if (ok) ready else "Shizuku couldn't grant it. The way with a computer still works", Toast.LENGTH_LONG).show()
            if (ok) done()
        }
        link = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) { thread {
                val data = Parcel.obtain(); val reply = Parcel.obtain()
                data.writeStringList(what)
                runCatching { b.transact(Granter.GRANT, data, reply, 0) }
                data.recycle(); reply.recycle()
                main.post { end() }
            } }
            override fun onServiceDisconnected(n: ComponentName) { main.post { end() } }
        }
        runCatching { Shizuku.bindUserService(args, link) }.onFailure { end() }
        main.postDelayed({ end() }, 10_000)
    }
}

/** Started by Shizuku with a computer's access. It can grant FoldDock the permissions in [may] and nothing more. */
class Granter : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            GRANT -> data.createStringArrayList().orEmpty().filter { it in may }.forEach { ProcessBuilder("pm", "grant", "app.folddock", it).redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() } }
            // Shizuku's way of saying it's done.
            16777115 -> kotlin.system.exitProcess(0)
            else -> return super.onTransact(code, data, reply, flags)
        }
        return true
    }
    companion object {
        const val GRANT = IBinder.FIRST_CALL_TRANSACTION
        private val may = Panes.needs + Repair.NEEDS
    }
}
