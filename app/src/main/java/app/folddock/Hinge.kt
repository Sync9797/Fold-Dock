package app.folddock

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import rikka.shizuku.Shizuku
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * How far the phone is open, for every frame. Samsung only tells apps 0, 90 and 180 degrees, but its sensor driver writes a line
 * to the system log each time either of its two hinge sensors has moved ten degrees or so. With Shizuku those lines can be
 * read, and what lies between them is worked out from the speed. Without it, the angle glides from one stop to the next.
 */
class Hinge(private val c: Context, private val onMove: () -> Unit) : SensorEventListener {
    private class Track { var angle = Float.NaN; var at = 0L }
    private val main = Handler(Looper.getMainLooper())
    private val sensors = c.getSystemService(SensorManager::class.java)
    private val tracks = Array(2) { Track() }
    /** Last reading, when it was taken, and degrees per millisecond at that time. */
    private var last = Float.NaN; private var at = 0L; private var speed = 0f
    /** Only ever 0, 90 or 180 so far, so what is between has to be made up. */
    private var stops = true
    private var fine = 0L
    private var shown = Float.NaN; private var drawn = 0L

    val known get() = !last.isNaN()
    /** When it last moved. */
    val moved get() = at
    /** Above 0 while opening, below while closing. */
    val way get() = speed
    /** Real angles are coming in, and not just stops. */
    val live get() = !stops || fine > 0 && SystemClock.uptimeMillis() - fine < 4000

    fun start() {
        sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, main) }
        listen()
    }
    fun stop() { sensors.unregisterListener(this); unlisten() }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values[0]
        if (v < 0 || v > 360) return
        if (listOf(0f, 90f, 180f).none { abs(it - v) < 0.5f }) stops = false
        // The log says it better, except that the ends are certain.
        if (stops && fine > 0 && SystemClock.uptimeMillis() - fine < 1500 && v == 90f) return
        read(v.coerceAtMost(180f), SystemClock.uptimeMillis(), null)
    }

    /** [from] is which of the two sensors in the log it came from. */
    private fun read(v: Float, time: Long, from: Int?) {
        val old = last; val was = at
        if (from != null) {
            fine = SystemClock.uptimeMillis()
            val t = tracks[from]
            // Each sensor only against itself, as the two differ by a few degrees.
            val gap = time - t.at
            speed = if (!t.angle.isNaN() && gap in 5..900) (v - t.angle) / gap else 0f
            t.angle = v; t.at = time
        } else {
            val gap = time - was
            speed = if (!stops && !old.isNaN() && gap in 1..300) (v - old) / gap else 0f
        }
        speed = speed.coerceIn(-0.6f, 0.6f)
        last = v; at = time
        if (shown.isNaN()) shown = v
        // The first reading after switching on is only where it stands.
        if (!old.isNaN() && old != v) onMove() else if (old.isNaN()) at = 0
    }

    /** Where it is about now. Moves smoothly from call to call. */
    fun angle(): Float {
        val now = SystemClock.uptimeMillis()
        if (last.isNaN()) return Float.NaN
        // Never further than the next line in the log would have been.
        val ahead = (speed * (now - at)).let { if (abs(it) > 9f) 9f * sign(it) else it }
        val goal = (last + ahead).coerceIn(0f, 180f)
        val slow = if (live) 45f else 230f
        val dt = (now - drawn).coerceIn(0, 60); drawn = now
        shown += (goal - shown) * (1 - exp(-dt / slow))
        return shown
    }
    /** Starts again from [v], when nobody has seen where it was. */
    fun jump(v: Float) { shown = v; drawn = SystemClock.uptimeMillis() }

    // ---- The system log, by way of Shizuku ----

    private var link: ServiceConnection? = null
    private val args by lazy { args(c) }
    private val ear = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HingeReader.HEARD) return super.onTransact(code, data, reply, flags)
            // Only Shizuku's side, which runs as the shell or as root.
            if (Binder.getCallingUid() != 2000 && Binder.getCallingUid() != 0) return false
            val v = data.readFloat(); val from = data.readInt(); val age = data.readLong()
            main.post { if (link != null) read(v, SystemClock.uptimeMillis() - age, from) }
            return true
        }
    }

    fun listen() {
        if (link != null || !allowed(c)) return
        link = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) {
                val d = Parcel.obtain()
                runCatching { d.writeStrongBinder(ear); b.transact(HingeReader.LISTEN, d, null, IBinder.FLAG_ONEWAY) }.onFailure { Log.w("FoldDock", "hinge", it) }
                d.recycle()
            }
            override fun onServiceDisconnected(n: ComponentName) { link = null }
        }
        runCatching { Shizuku.bindUserService(args, link!!) }.onFailure { Log.w("FoldDock", "hinge", it); link = null }
    }
    private fun unlisten() { link?.let { l -> runCatching { Shizuku.unbindUserService(args, l, true) } }; link = null }

    companion object {
        private fun args(c: Context) = Shizuku.UserServiceArgs(ComponentName(c, HingeReader::class.java)).daemon(false).processNameSuffix("hinge").tag("hinge").version(1)
        /** Shizuku runs and FoldDock may use it for this. */
        fun allowed(c: Context) = Prefs.of(c).getBoolean("glass_live", false) && ShizukuHelp.running() &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

        /** Hands [then] the latest lines about the hinge, or null. */
        fun details(c: Context, then: (String?) -> Unit) {
            val main = Handler(Looper.getMainLooper()); var over = false
            // Apart from the one that listens, which may be running.
            val a = Shizuku.UserServiceArgs(ComponentName(c, HingeReader::class.java)).daemon(false).processNameSuffix("hingelog").tag("hingelog").version(1)
            lateinit var l: ServiceConnection
            fun end(s: String?) { if (!over) { over = true; runCatching { Shizuku.unbindUserService(a, l, true) }; then(s) } }
            l = object : ServiceConnection {
                override fun onServiceConnected(n: ComponentName, b: IBinder) { kotlin.concurrent.thread {
                    val d = Parcel.obtain(); val r = Parcel.obtain()
                    val s = runCatching { b.transact(HingeReader.LATEST, d, r, 0); r.readString() }.getOrNull()
                    d.recycle(); r.recycle(); main.post { end(s) }
                } }
                override fun onServiceDisconnected(n: ComponentName) { main.post { end(null) } }
            }
            runCatching { Shizuku.bindUserService(a, l) }.onFailure { end(null) }
            main.postDelayed({ end(null) }, 8000)
        }
    }
}

/** Started by Shizuku with a computer's access. All it does is pass on the lines of the system log about the hinge. */
class HingeReader : Binder() {
    @Volatile private var log: Process? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            LISTEN -> { val to = data.readStrongBinder(); end(); kotlin.concurrent.thread { follow(to) } }
            LATEST -> reply!!.writeString(runCatching {
                ProcessBuilder("logcat", "-d", "-v", "time", "-e", "$FOLDING|$LID").redirectErrorStream(true).start().inputStream.bufferedReader().readLines().takeLast(50).joinToString("\n") { it.take(220) }
            }.getOrElse { "$it" })
            // Shizuku's way of saying it's done.
            16777115 -> { end(); kotlin.system.exitProcess(0) }
            else -> return super.onTransact(code, data, reply, flags)
        }
        return true
    }

    private fun end(p: Process? = log) { runCatching { p?.outputStream?.close() } }

    private fun follow(to: IBinder) {
        runCatching {
            // It ends when its input closes, which also happens if this process is stopped. Otherwise it would go on by itself.
            val p = ProcessBuilder("sh", "-c", "logcat -v epoch -T 1 -e '$FOLDING|$LID' & p=\$!; read x; kill -9 \$p").redirectErrorStream(true).start()
            synchronized(this) { end(); log = p }
            to.linkToDeath({ end(p) }, 0)
            p.inputStream.bufferedReader().forEachLine { line ->
                val (v, from) = parse(line) ?: return@forEachLine
                val age = line.trim().substringBefore(' ').toDoubleOrNull()?.let { System.currentTimeMillis() - (it * 1000).toLong() } ?: return@forEachLine
                // The first ones may be from long ago.
                if (age !in -200..1500) return@forEachLine
                val d = Parcel.obtain()
                try { d.writeFloat(v); d.writeInt(from); d.writeLong(age.coerceAtLeast(0)); to.transact(HEARD, d, null, IBinder.FLAG_ONEWAY) } finally { d.recycle() }
            }
        }
    }

    companion object {
        const val LISTEN = IBinder.FIRST_CALL_TRANSACTION; const val LATEST = LISTEN + 1; const val HEARD = LISTEN + 2
        private const val FOLDING = "folding_angle"; private const val LID = "lid_angle_fusion"
        // Such as "folding_angle ts=123 ns value [ 89/0]" and "lid_angle_fusion ts=123 ns value [2/ 82/3]".
        private val folding = Regex("$FOLDING\\b.*?value\\s*\\[\\s*(\\d+)")
        private val lid = Regex("$LID\\b.*?value\\s*\\[\\s*\\d+/\\s*(\\d+)")
        /** The angle in a line, and which of the two sensors it is from. */
        fun parse(line: String): Pair<Float, Int>? {
            val a = folding.find(line)?.let { it to 0 } ?: lid.find(line)?.let { it to 1 } ?: return null
            return a.first.groupValues[1].toFloatOrNull()?.takeIf { it in 0f..180f }?.let { it to a.second }
        }
    }
}
