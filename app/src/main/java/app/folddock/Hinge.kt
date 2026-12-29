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
 * How far the phone is open, for every frame. Samsung only tells apps 0, 90 and 180 degrees, so there are three ways to know more:
 * - Some of its phones write a line to the system log each time a hinge sensor has moved ten degrees or so. Shizuku can read it.
 * - Android's list of recent sensor readings may have the exact angle as well. Shizuku can read that too.
 * - The gyroscope tells how the half it is in turns. Between two stops, that is mostly the phone being folded.
 * Opening it from shut is said by nobody until it is half open. The gyroscope shows it if its half is the one that moves, and
 * the compass if the magnets that hold the halves together are near enough, which is learned from each time it opens ([Parting]).
 */
class Hinge(private val c: Context, private val onMove: () -> Unit) : SensorEventListener {
    private class Track { var angle = Float.NaN; var at = 0L }
    private val main = Handler(Looper.getMainLooper())
    private val sensors = c.getSystemService(SensorManager::class.java)
    private val tracks = Array(3) { Track() }
    /** Last reading, when it was taken, and degrees per millisecond at that time. */
    private var last = Float.NaN; private var at = 0L; private var speed = 0f
    /** Only ever 0, 90 or 180 so far, so what is between has to be made up. */
    private var stops = true
    private var fine = 0L
    private var shown = Float.NaN; private var drawn = 0L

    val known get() = !last.isNaN()
    /** Flat or shut, as last said for certain. */
    val ended get() = last <= 8f || last >= 172f
    /** When it last moved. */
    val moved get() = at
    /** Above 0 while opening, below while closing. */
    val way get() = speed
    /** Real angles are coming in, and not just stops. */
    val live get() = !stops || fine > 0 && link != null
    /** Where the exact angles come from, for the settings. */
    val exact get() = live

    fun start() {
        sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, main) }
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, main) }
        listen()
    }
    fun stop() { sensors.unregisterListener(this); unlisten() }
    /** The compass, and which way up the phone is, only matter while shut. */
    private fun compass(on: Boolean) {
        if (on == compassOn) return
        compassOn = on; parting.forget()
        fun use(type: Int, delay: Int) { sensors.getDefaultSensor(type)?.let { if (on) sensors.registerListener(this, it, delay, main) else sensors.unregisterListener(this, it) } }
        use(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED, SensorManager.SENSOR_DELAY_GAME)
        use(Sensor.TYPE_ACCELEROMETER, SensorManager.SENSOR_DELAY_UI)
    }
    /** The hinge lies level. Tilting the phone to look at it then turns it just as opening it does, so the gyroscope can't tell. */
    private var sideways = false; private var gx = 0f; private var gy = 0f
    private fun weigh(x: Float, y: Float) {
        gx += (x - gx) * 0.3f; gy += (y - gy) * 0.3f
        // Nearly flat, it stays as it was.
        if (maxOf(abs(gx), abs(gy)) < 1.5f) return
        val now = abs(gx) > abs(gy)
        if (now != sideways) { sideways = now; note(if (now) "sideways" else "upright") }
    }
    private var compassOn = false
    private val parting = Parting(c)

    // ---- The gyroscope, for between two stops ----

    /** Where it probably is, or NaN at an end. */
    private var guess = Float.NaN; private var told = 0f
    /** Degrees of folding for each degree this half turns, and which way is opening. 0 if not known. */
    private var turn = Prefs.of(c).getFloat("hinge_turn", 0f)
    /** On its way from shut, with half open not said yet. */
    private var opening = false; private var openedAt = 0L
    /** Degrees turned any other way than folding does, since it was last still. */
    private var other = 0f
    /** Degrees turned since the phone was last still. */
    private var turned = 0f; private var quiet = 0L; private var spun = 0L
    private var stopped = 0L; private var looked = 0L
    /** Android's list doesn't have the angle. */
    private var unlisted = false

    private fun spin(e: SensorEvent) {
        val dt = (e.timestamp - spun) / 1e9f; spun = e.timestamp
        // The hinge runs from top to bottom.
        val w = e.values[1]; val now = SystemClock.uptimeMillis()
        if (dt <= 0f || dt > 0.2f) return
        if (abs(w) > 0.12f) quiet = now else if (now - quiet > 350) { turned = 0f; other = 0f }
        other += Math.toDegrees((kotlin.math.hypot(e.values[0], e.values[2]) * dt).toDouble()).toFloat()
        // Shut as far as anyone says. Without the compass, turning the hinge's way and no other has to do.
        if (last == 0f && !live) {
            val by = turned * sign(turn)
            if (turn != 0f && !parting.sure && !sideways && by > 10f + 4 * wrong && by > other * 1.5f && (opening || abs(w) > 0.7f)) part(8f + by * abs(turn).coerceAtMost(1.3f), now, "gyroscope")
            else if (opening && now - openedAt > 600) shutAfterAll()
        }
        if (abs(w) < 0.04f) return
        val d = Math.toDegrees((w * dt).toDouble()).toFloat()
        turned += d
        if (live) { if (tracks[2].at == 0L) return } else if (!opening && !guess.isNaN() && turn != 0f) {
            guess = (guess + d * turn).coerceIn(28f, 166f)
            if (abs(guess - told) > 1.5f) { told = guess; at = now; onMove() }
        }
        // Being folded, perhaps. Not needed where the log has it.
        if (abs(w) > 0.35f && tracks[0].at == 0L && tracks[1].at == 0L && now - looked > 300) look(now)
    }

    /** It is being opened from shut, and is probably at [angle]. */
    private fun part(angle: Float, now: Long, by: String) {
        if (!opening) { note("opening by $by" + if (sideways) ", sideways" else ""); told = 0f }
        opening = true; openedAt = now
        guess = angle.coerceIn(0f, 62f)
        if (abs(guess - told) > 1.5f) { told = guess; at = now; onMove() }
    }
    /** Nothing came of it. The whole phone was turned, or it was let go again. */
    private fun shutAfterAll() { note("not opened"); opening = false
        if (!parting.sure) doubt(1) else parting.trust(1)
        guess = Float.NaN; at = SystemClock.uptimeMillis() }

    /** Goes up each time the gyroscope took turning the phone for opening it, so that it takes more to believe it. */
    private var wrong = Prefs.of(c).getInt("hinge_wrong", 0)
    private fun doubt(by: Int) { wrong = (wrong + by).coerceIn(0, 6); Prefs.of(c).edit().putInt("hinge_wrong", wrong).apply() }

    /** A stop was reached: 0, 90 or 180. */
    private fun stop(v: Float, from: Float) {
        val now = SystemClock.uptimeMillis()
        stopped = now
        note("stop $v after $turned" + if (opening) ", seen coming" else "")
        if (from == 0f && v == 90f) parting.opened()?.let { note(it) }
        if (opening && v == 90f) { if (!parting.sure) doubt(-2) else parting.trust(-2) }
        opening = false; compass(v == 0f)
        // Woken by being opened, so the rest of the way is still to come.
        if (v == 90f && from.isNaN() && turn != 0f) { guess = 90f; told = 90f; return }
        if (v != 90f || from.isNaN()) guess = Float.NaN else {
            val closing = from > 90f
            // Half open is said well before and after 90. How far this half has turned by then tells which way is which, and
            // whether one half moved or both.
            if (abs(turned) > 8f) turn = (if (closing) -1 else 1) * sign(turned) * (50f / abs(turned)).coerceIn(1f, 2.2f)
            Prefs.of(c).edit().putFloat("hinge_turn", turn).apply()
            guess = if (turn == 0f) 90f else if (closing) 130f else 60f
            told = guess
        }
        look(now)
    }
    private fun look(now: Long) {
        val b = reader ?: return
        if (unlisted) return
        looked = now
        val d = Parcel.obtain()
        runCatching { b.transact(HingeReader.LOOK, d, null, IBinder.FLAG_ONEWAY) }
        d.recycle()
    }

    /** What happened lately, to find out why it doesn't work on some phone. */
    private val story = ArrayDeque<String>()
    private fun note(s: String) { if (story.size > 40) story.removeFirst(); story += "${SystemClock.uptimeMillis() / 100 / 10f} $s"; Log.d("FoldDock", "hinge $s") }
    fun story() = "live=$live stops=$stops fine=${fine > 0} log=${tracks[0].at > 0 || tracks[1].at > 0} list=${tracks[2].at > 0} unlisted=$unlisted reader=${reader != null} turn=$turn guess=$guess wrong=$wrong $parting\n" + story.joinToString("\n")

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) { spin(e); return }
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) { weigh(e.values[0], e.values[1]); return }
        if (e.sensor.type == Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED) {
            val far = parting.read(e.values, e.timestamp / 1_000_000)
            if (last != 0f || live) return
            val now = SystemClock.uptimeMillis()
            if (far > 0f) part(8f + 50f * far, now, "compass") else if (opening && parting.sure && now - openedAt > 400) shutAfterAll()
            return
        }
        val v = e.values[0]
        if (v < 0 || v > 360) return
        if (listOf(0f, 90f, 180f).none { abs(it - v) < 0.5f }) stops = false
        if (stops && v != last) stop(v, last)
        // Known better already, except that the ends are certain.
        if (stops && live && v == 90f) return
        read(v.coerceAtMost(180f), SystemClock.uptimeMillis(), null)
    }

    /** [from] is which of the two sensors in the log it came from. */
    private fun read(v: Float, time: Long, from: Int?) {
        val old = last; val was = at
        if (from != null) {
            // Written before it was said to be flat or shut, but read after. It would stay at that for good.
            if (ended && time < stopped + 150) return
            if (fine == 0L || SystemClock.uptimeMillis() - fine > 400) note("exact $v by $from")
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
        val between = !live && !guess.isNaN()
        val goal = if (between) guess else (last + ahead).coerceIn(0f, 180f)
        // Catches up with a stop gently, and then keeps up.
        val slow = if (live) 45f else if (between && now - stopped > 450) 70f else 200f
        val dt = (now - drawn).coerceIn(0, 60); drawn = now
        shown += (goal - shown) * (1 - exp(-dt / slow))
        return shown
    }
    /** Starts again from [v], when nobody has seen where it was. */
    fun jump(v: Float) { if (!guess.isNaN()) guess = v; shown = v; drawn = SystemClock.uptimeMillis() }

    // ---- The system log, by way of Shizuku ----

    private var link: ServiceConnection? = null
    private var reader: IBinder? = null
    private val args by lazy { args(c) }
    private val ear = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HingeReader.HEARD) return super.onTransact(code, data, reply, flags)
            // Only Shizuku's side, which runs as the shell or as root.
            if (Binder.getCallingUid() != 2000 && Binder.getCallingUid() != 0) return false
            val v = data.readFloat(); val from = data.readInt(); val age = data.readLong()
            main.post { if (link != null) { if (v.isNaN()) { unlisted = true; note("not in the list") } else read(v, SystemClock.uptimeMillis() - age, from) } }
            return true
        }
    }

    fun listen() {
        if (link != null || !allowed(c)) return
        link = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) {
                val d = Parcel.obtain()
                runCatching { d.writeStrongBinder(ear); b.transact(HingeReader.LISTEN, d, null, IBinder.FLAG_ONEWAY) }.onFailure { Log.w("FoldDock", "hinge", it) }
                d.recycle(); reader = b
            }
            override fun onServiceDisconnected(n: ComponentName) { link = null; reader = null }
        }
        runCatching { Shizuku.bindUserService(args, link!!) }.onFailure { Log.w("FoldDock", "hinge", it); link = null }
    }
    private fun unlisten() { link?.let { l -> runCatching { Shizuku.unbindUserService(args, l, true) } }; link = null; reader = null }

    companion object {
        private fun args(c: Context) = Shizuku.UserServiceArgs(ComponentName(c, HingeReader::class.java)).daemon(false).processNameSuffix("hinge").tag("hinge").version(2)
        /** Shizuku runs and FoldDock may use it for this. */
        fun allowed(c: Context) = Prefs.of(c).getBoolean("glass_live", false) && ShizukuHelp.running() &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

        /** Hands [then] the latest lines about the hinge, or null. */
        fun details(c: Context, then: (String?) -> Unit) {
            val main = Handler(Looper.getMainLooper()); var over = false
            // Apart from the one that listens, which may be running.
            val a = Shizuku.UserServiceArgs(ComponentName(c, HingeReader::class.java)).daemon(false).processNameSuffix("hingelog").tag("hingelog").version(2)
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

/**
 * Notices the halves of the phone coming apart, by their magnets. How much the compass changes then, if at all, differs per phone.
 * So it compares just before with half open each time the phone is opened, and is only used once that has been about the same a
 * few times, and is clearly more than what turning the whole phone does.
 */
class Parting(c: Context) {
    private val prefs = Prefs.of(c)
    /** The last few times, in microtesla. */
    private val times = prefs.getString("hinge_parts", "")!!.split(' ').mapNotNull { it.toFloatOrNull() }.toMutableList()
    private class Reading(val t: Long, val x: Float, val y: Float, val z: Float)
    private val lately = ArrayDeque<Reading>()
    private var bias = FloatArray(3)
    /** Goes up each time it took something else for opening, so that it takes more to believe it. In the end it isn't used. */
    private var fooled = prefs.getInt("hinge_fooled", 0)
    fun trust(by: Int) { fooled = (fooled + by).coerceIn(0, 6); prefs.edit().putInt("hinge_fooled", fooled).apply() }
    /** The most that it changed while shut. */
    private var sway = 0f
    private var held = Float.NaN

    private val usual get() = times.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
    private val least get() = maxOf(abs(usual) * (0.3f + 0.07f * fooled), sway * 1.5f, 8f)
    val sure get() = times.size >= 3 && times.all { sign(it) == sign(usual) && abs(it) > abs(usual) * 0.5f } && least < abs(usual) * 0.7f

    private fun size(r: Reading): Float { val x = r.x - bias[0]; val y = r.y - bias[1]; val z = r.z - bias[2]; return kotlin.math.sqrt(x * x + y * y + z * z) }
    /** What it was on average, from [far] to [near] milliseconds before [t]. */
    private fun mean(t: Long, far: Long, near: Long): Float {
        var sum = 0f; var n = 0
        for (r in lately) if (t - r.t in near..far) { sum += size(r); n++ }
        return if (n < 5) Float.NaN else sum / n
    }

    fun forget() { lately.clear(); held = Float.NaN; since = 0 }
    private var since = 0L

    /** How far open it seems, from 0 to 1. */
    fun read(v: FloatArray, t: Long): Float {
        // Shut is said a little early, with the magnets still closing in.
        if (since == 0L) since = t
        if (t - since < 1000) return 0f
        // Android corrects this all along, so readings are compared with the same correction.
        if (v.size >= 6 && held.isNaN()) bias = floatArrayOf(v[3], v[4], v[5])
        val now = Reading(t, v[0], v[1], v[2]); lately += now
        while (t - lately.first().t > 4000) lately.removeFirst()
        // Late, so that an opening isn't taken for swaying.
        lately.firstOrNull { t - it.t <= 1500 }?.let { r -> val m = mean(r.t, 2200, 500); if (!m.isNaN()) sway = maxOf(sway * 0.9995f, abs(size(r) - m)) }
        if (!sure) return 0f
        val from = if (held.isNaN()) mean(t, 2500, 500) else held
        if (from.isNaN()) return 0f
        val by = (size(now) - from) * sign(usual)
        if (by < least * if (held.isNaN()) 1f else 0.6f) { held = Float.NaN; return 0f }
        held = from
        return (by / abs(usual)).coerceIn(0.05f, 1f)
    }

    /** It is half open now. Learns from it, and tells what. */
    fun opened(): String? {
        val t = lately.lastOrNull()?.t ?: return null
        val by = size(lately.last()) - if (held.isNaN()) mean(t, 3000, 1200) else held
        if (by.isNaN()) return null
        times += by; while (times.size > 5) times.removeAt(0)
        prefs.edit().putString("hinge_parts", times.joinToString(" ") { "%.1f".format(java.util.Locale.ROOT, it) }).apply()
        return "compass changed by $by, $this"
    }
    override fun toString() = "compass sure=$sure usual=$usual least=$least fooled=$fooled times=$times"
}

/** Started by Shizuku with a computer's access. All it does is pass on what the system log and Android's list of sensor readings say about the hinge. */
class HingeReader : Binder() {
    @Volatile private var log: Process? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            LISTEN -> { val to = data.readStrongBinder(); ear = to; end(); kotlin.concurrent.thread { follow(to) } }
            LOOK -> look()
            LATEST -> reply!!.writeString(runCatching {
                ProcessBuilder("logcat", "-d", "-v", "time", "-e", "$FOLDING|$LID").redirectErrorStream(true).start().inputStream.bufferedReader().readLines().takeLast(30).joinToString("\n") { it.take(220) } +
                    "\n-- list\n" + list().let { all -> all.filter { about.containsMatchIn(it) && "0x" in it && "perm" in it }.take(12) + Regex("last \\d+ events").let { r ->
                        all.indices.filter { r.containsMatchIn(all[it]) && about.containsMatchIn(all[it]) }.flatMap { i -> all.subList(i, minOf(i + 9, all.size)) } } }.take(60).joinToString("\n") { it.trim().take(200) }
            }.getOrElse { "$it" })
            // Shizuku's way of saying it's done.
            16777115 -> { end(); kotlin.system.exitProcess(0) }
            else -> return super.onTransact(code, data, reply, flags)
        }
        return true
    }

    /** Until when to keep looking at the list. */
    @Volatile private var until = 0L; private var looking = false; private var seen = 0.0
    private fun list() = ProcessBuilder("dumpsys", "sensorservice").redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readLines() }

    /** Looks for a moment, and goes on for as long as the angle changes. */
    private fun look() {
        val to = ear ?: return
        synchronized(this) { until = maxOf(until, SystemClock.elapsedRealtime() + 300); if (looking) return; looking = true }
        kotlin.concurrent.thread {
            runCatching {
                while (true) {
                    synchronized(this) { if (SystemClock.elapsedRealtime() > until) { looking = false; return@thread } }
                    val r = newest(list())
                    if (r == null) { tell(to, Float.NaN, 2, 0); break }
                    val age = SystemClock.elapsedRealtime() - (r.first * 1000).toLong()
                    if (r.first != seen && age in -200..1500) { until = SystemClock.elapsedRealtime() + 900; tell(to, r.second, 2, age.coerceAtLeast(0)) }
                    seen = r.first
                    Thread.sleep(25)
                }
            }
            synchronized(this) { looking = false }
        }
    }
    private fun tell(to: IBinder, v: Float, from: Int, age: Long) {
        val d = Parcel.obtain()
        try { d.writeFloat(v); d.writeInt(from); d.writeLong(age); to.transact(HEARD, d, null, IBinder.FLAG_ONEWAY) } finally { d.recycle() }
    }
    @Volatile private var ear: IBinder? = null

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
                tell(to, v, from, age.coerceAtLeast(0))
            }
        }
    }

    companion object {
        const val LISTEN = IBinder.FIRST_CALL_TRANSACTION; const val LATEST = LISTEN + 1; const val HEARD = LISTEN + 2; const val LOOK = LISTEN + 3
        private const val FOLDING = "folding_angle"; private const val LID = "lid_angle_fusion"
        // Such as "folding_angle ts=123 ns value [ 89/0]" and "lid_angle_fusion ts=123 ns value [2/ 82/3]".
        private val folding = Regex("$FOLDING\\b.*?value\\s*\\[\\s*(\\d+)")
        private val lid = Regex("$LID\\b.*?value\\s*\\[\\s*\\d+/\\s*(\\d+)")
        private val about = Regex("hinge|fold|lid_", RegexOption.IGNORE_CASE)
        private val entry = Regex("\\(ts=([\\d.]+)[^)]*\\)\\s*(.+)")
        /** When the exact angle was last read, in seconds since the phone started, and what it was. Null if the list doesn't have it. */
        fun newest(all: List<String>): Pair<Double, Float>? {
            fun of(name: String, n: Int): Pair<Double, Float>? {
                val i = all.indexOfFirst { l -> l.trimStart().startsWith(name, true) && "INNER" !in l && Regex("last \\d+ events").containsMatchIn(l) }
                if (i < 0) return null
                return all.drop(i + 1).takeWhile { "(ts=" in it }.mapNotNull { l -> entry.find(l)?.let { m ->
                    val v = m.groupValues[2].split(',').getOrNull(n)?.trim()?.toFloatOrNull()?.takeIf { it in 0f..180f }
                    m.groupValues[1].toDoubleOrNull()?.let { t -> v?.let { t to it } } } }.maxByOrNull { it.first }
            }
            return of("folding angle", 0) ?: of("folding_angle", 0) ?: of("lid_angle_fusion", 1)
        }
        /** The angle in a line, and which of the two sensors it is from. */
        fun parse(line: String): Pair<Float, Int>? {
            val a = folding.find(line)?.let { it to 0 } ?: lid.find(line)?.let { it to 1 } ?: return null
            return a.first.groupValues[1].toFloatOrNull()?.takeIf { it in 0f..180f }?.let { it to a.second }
        }
    }
}
