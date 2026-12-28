package app.folddock

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.View
import android.view.animation.LinearInterpolator
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The time on the desk clock, in one of a few styles. It only draws when the time changes, with a short animation. */
class DeskFace(c: Context) : View(c) {
    var style = Prefs.of(c).getString(KEY, "simple")!!.takeIf { it in names } ?: "simple"
        set(v) { field = v; invalidate() }

    private class Time(val h: String, val m: String, val s: String, val half: String)
    private var now = Time("", "", "", ""); private var was = now
    private var hour = 0; private var minute = 0; private var second = 0
    private var date = ""; private var short = ""; private var seconds = false; private var wide = false
    /** From the last time to this one. */
    private var part = 1f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply { interpolator = LinearInterpolator(); addUpdateListener { part = it.animatedValue as Float; invalidate() } }

    private fun color(id: Int) = context.getColor(id)
    private val p1 = color(android.R.color.system_accent1_200); private val p1Low = color(android.R.color.system_accent1_800); private val p1High = color(android.R.color.system_accent1_100)
    private val p2Low = color(android.R.color.system_accent2_800); private val p2High = color(android.R.color.system_accent2_100)
    private val p3 = color(android.R.color.system_accent3_200)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum" }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = Rect(); private val path = Path(); private val camera = Camera(); private val turn = Matrix()
    private val light = Typeface.create(Typeface.DEFAULT, 300, false)
    private val plain = Typeface.create(Typeface.DEFAULT, 400, false)
    private val medium = Typeface.create(Typeface.DEFAULT, 600, false)
    private val narrow = Typeface.create(Typeface.create("sans-serif-condensed", Typeface.NORMAL), 700, false)
    /** Samsung's own letters, where the phone has them. */
    private val one = Typeface.create(Typeface.create("sec", Typeface.NORMAL), 700, false)

    fun show(at: Long, withSeconds: Boolean) {
        val day = DateFormat.is24HourFormat(context)
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        fun f(s: String) = DateFormat.format(s, cal).toString()
        hour = cal.get(Calendar.HOUR_OF_DAY); minute = cal.get(Calendar.MINUTE); second = cal.get(Calendar.SECOND)
        val t = Time(f(if (day) "HH" else "h"), f("mm"), f("ss"), if (day) "" else f("a").uppercase())
        seconds = withSeconds; wide = day || t.h.length > 1
        date = f(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEMMMMd"))
        short = f(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEd"))
        contentDescription = "${t.h}:${t.m}, $date"
        val moves = now.h.isNotEmpty() && (t.h != now.h || t.m != now.m || seconds && t.s != now.s)
        was = if (moves) now else t; now = t
        anim.cancel()
        if (moves && isAttachedToWindow) { anim.duration = if (t.m == was.m) 420 else 700; anim.start() } else { part = 1f; invalidate() }
    }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(g: Canvas) {
        if (now.h.isEmpty() || width == 0) return
        when (style) {
            "flip" -> flip(g, true); "night" -> flip(g, false)
            "material" -> material(g); "cookie" -> cookie(g); "one" -> one(g)
            else -> simple(g)
        }
    }

    // ---- Tools ----

    private fun dp(n: Float) = n * resources.displayMetrics.density
    /** Sets the size at which [s] is at most [w] wide and its digits [h] high, and returns how high they are. */
    private fun fit(s: String, w: Float, h: Float, face: Typeface): Float {
        text.typeface = face; text.textSize = 100f
        text.getTextBounds("0", 0, 1, r)
        text.textSize = 100f * min(w / text.measureText(s), h / r.height())
        text.getTextBounds("0", 0, 1, r)
        return r.height().toFloat()
    }
    /** The size goes by the widest time there is, so it doesn't change through the day. */
    private fun widest() = (if (wide) "00:00" else "0:00") + if (seconds) ":00" else ""
    private fun line(t: Time) = "${t.h}:${t.m}" + if (seconds) ":${t.s}" else ""
    private fun day(g: Canvas, x: Float, y: Float, size: Float, color: Int, most: Float) {
        text.shader = null; text.alpha = 255; text.typeface = plain; text.color = color; text.textSize = size
        text.textSize *= min(1f, most / text.measureText(date))
        g.drawText(date, x, y, text)
    }
    /** Speeds past the end and comes back. */
    private fun spring(t: Float) = (t - 1).let { it * it * (2.6f * it + 1.6f) + 1 }
    private fun ease(t: Float) = 1 - (1 - t) * (1 - t) * (1 - t)

    // ---- Simple ----

    private fun simple(g: Canvas) {
        val high = fit(widest(), width * .86f, height * .36f, light)
        val small = (text.textSize * .15f).coerceIn(dp(10f), dp(30f)); val gap = small * 1.1f
        val top = (height - high - gap - small) / 2
        text.color = TEXT; g.drawText(line(now), width / 2f, top + high, text)
        day(g, width / 2f, top + high + gap + small * .8f, small, FAINT, width * .86f)
    }

    // ---- One UI: bold, with the date on top ----

    private fun one(g: Canvas) {
        val high = fit(widest(), width * .84f, height * .42f, one)
        val size = text.textSize
        val small = (size * .16f).coerceIn(dp(10f), dp(30f)); val gap = small * 1.2f
        val top = (height - high - gap - small) / 2
        day(g, width / 2f, top + small * .8f, small, 0xFFD5D5DC.toInt(), width * .84f)
        val y = top + small + gap + high
        text.typeface = one; text.textSize = size; text.color = Color.WHITE
        text.shader = LinearGradient(0f, y - high, 0f, y, Color.WHITE, p1, Shader.TileMode.CLAMP)
        // Each digit that changes drops in, the others stay.
        val a = line(was); val b = line(now)
        var x = width / 2f - text.measureText(b) / 2
        b.forEachIndexed { n, ch ->
            val w = text.measureText(ch.toString()); val old = a.getOrNull(n - (b.length - a.length))
            if (old != ch && part < 1f) {
                val t = ease(part)
                text.alpha = (255 * (1 - t)).toInt(); old?.let { g.drawText(it.toString(), x + w / 2, y + high * .35f * t, text) }
                text.alpha = (255 * t).toInt(); g.drawText(ch.toString(), x + w / 2, y - high * .35f * (1 - t), text)
                text.alpha = 255
            } else g.drawText(ch.toString(), x + w / 2, y, text)
            x += w
        }
        text.shader = null
    }

    // ---- Material: hours over minutes, thick and round, on slowly turning shapes ----

    /** A round shape with [n] waves along its edge. */
    private fun wavy(cx: Float, cy: Float, radius: Float, n: Int, deep: Float, turned: Float): Path {
        path.rewind()
        for (k in 0..180) {
            val a = k / 180f * 2 * PI.toFloat(); val d = radius * (1 - deep + deep * cos(n * a))
            val x = cx + d * cos(a + turned); val y = cy + d * sin(a + turned)
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close(); return path
    }
    private fun material(g: Canvas) {
        val small = (min(width, height) * .05f).coerceIn(dp(8f), dp(24f)); val pill = small * 2.2f; val gap = small
        // Above each other where there is the height for it, a little out of line.
        val tall = height > width * 1.25f
        val side = if (tall) min(width * .62f, (height * .84f - pill - gap) / 1.9f) else min(width * .43f, height * .8f - pill - gap)
        val wide = if (tall) side * 1.3f else side * 2.04f; val high2 = if (tall) side * 1.9f else side
        val x0 = (width - wide) / 2; val top = (height - high2 - gap - pill) / 2
        val spin = (minute + ease(part) - 1) * .26f
        val high = fit("00", side * .62f, side * .4f, medium)
        fun block(old: String, s: String, cx: Float, cy: Float, back: Int, front: Int, n: Int, way: Int) {
            fill.shader = null; fill.style = Paint.Style.FILL; fill.color = back
            g.drawPath(wavy(cx, cy, side / 2, n, .045f, spin * way), fill)
            // An outline with round corners makes any letters round.
            text.color = front; text.style = Paint.Style.FILL_AND_STROKE; text.strokeWidth = text.textSize * .055f; text.strokeJoin = Paint.Join.ROUND
            val y = cy + high / 2
            if (old != s && part < 1f) {
                val t = spring(part).coerceAtLeast(0f)
                g.save(); g.clipPath(path)
                g.drawText(old, cx, y - side * ease(part), text); g.drawText(s, cx, y + side * (1 - t), text)
                g.restore()
            } else g.drawText(s, cx, y, text)
            text.style = Paint.Style.FILL
        }
        block(was.h, now.h, x0 + side / 2, top + side / 2, p1Low, p1, 9, 1)
        block(was.m, now.m, x0 + wide - side / 2, top + high2 - side / 2, p1, p1Low, 6, -1)
        val label = if (seconds) "$date  \u00b7  ${now.s}" else date
        text.typeface = medium; text.textSize = small; text.textSize *= min(1f, width * .8f / text.measureText(label))
        val w = text.measureText(label) + pill; val y = top + high2 + gap
        fill.color = p2Low; g.drawRoundRect(width / 2f - w / 2, y, width / 2f + w / 2, y + pill, pill / 2, pill / 2, fill)
        text.color = p2High; g.drawText(label, width / 2f, y + pill / 2 + text.textSize * .36f, text)
    }

    // ---- Cookie: Material's clock with hands ----

    private fun cookie(g: Canvas) {
        val radius = min(width, height) * .42f; val cx = width / 2f; val cy = height / 2f
        val t = spring(part)
        val move = if (was.m != now.m) t - 1 else 0f
        fill.shader = null; fill.style = Paint.Style.FILL; fill.color = p1Low
        g.drawPath(wavy(cx, cy, radius, 12, .04f, (minute + move) * PI.toFloat() / 30), fill)
        // The date, small, on the side where the hands leave most room.
        text.typeface = medium; text.textSize = radius * .1f; text.color = p1
        val at = floatArrayOf((hour % 12 + minute / 60f) / 12f, minute / 60f)
        val side = (0..3).maxBy { k -> at.minOf { a -> kotlin.math.abs(a - k / 4f).let { min(it, 1 - it) } } } / 2f * PI.toFloat()
        g.drawText(short, cx + sin(side) * radius * .55f, cy - cos(side) * radius * .55f + text.textSize * .36f, text)
        fun hand(turned: Float, long: Float, thick: Float, color: Int) {
            fill.style = Paint.Style.STROKE; fill.strokeCap = Paint.Cap.ROUND; fill.strokeWidth = thick; fill.color = color
            val a = (turned * 2 - .5f) * PI.toFloat()
            g.drawLine(cx, cy, cx + cos(a) * long, cy + sin(a) * long, fill)
            fill.style = Paint.Style.FILL
        }
        val m = (minute + move) / 60f
        hand((hour % 12 + minute / 60f) / 12f, radius * .42f, radius * .17f, p1High)
        hand(m, radius * .66f, radius * .1f, p3)
        fill.color = p1Low; g.drawCircle(cx, cy, radius * .025f, fill)
        if (seconds) {
            val a = ((second + (if (was.s != now.s) t - 1 else 0f)) / 30f - .5f) * PI.toFloat()
            fill.color = p2High; g.drawCircle(cx + cos(a) * radius * .8f, cy + sin(a) * radius * .8f, radius * .045f, fill)
        }
    }

    // ---- Flip: two cards whose upper half falls over, as on HTC phones ----

    private val card = RectF()
    private fun flip(g: Canvas, bright: Boolean) {
        val n = if (seconds) 3 else 2
        val small = (min(width, height) * .055f).coerceIn(dp(8f), dp(26f)); val gap = small * 1.3f
        val between = width * .025f
        val w = min((width * .88f - between * (n - 1)) / n, (height * .8f - gap - small) / 1.12f); val h = w * 1.12f
        val top = (height - h - gap - small) / 2; val x0 = (width - w * n - between * (n - 1)) / 2
        fun leaf(old: String, s: String, k: Int, half: String) {
            card.set(x0 + k * (w + between), top, x0 + k * (w + between) + w, top + h)
            val my = card.centerY()
            fun side(t: String, upper: Boolean, shade: Float) {
                g.save()
                if (upper) g.clipRect(card.left, card.top, card.right, my - h * .004f) else g.clipRect(card.left, my + h * .004f, card.right, card.bottom)
                val edge = w * .1f
                fill.style = Paint.Style.FILL; fill.color = Color.BLACK
                fill.shader = if (bright) LinearGradient(0f, card.top, 0f, card.bottom, intArrayOf(0xFFF6F7F9.toInt(), 0xFFD3D6DB.toInt(), 0xFFE9EBEE.toInt(), 0xFFC0C4CA.toInt()), floatArrayOf(0f, .499f, .501f, 1f), Shader.TileMode.CLAMP)
                    else LinearGradient(0f, card.top, 0f, card.bottom, intArrayOf(0xFF303238.toInt(), 0xFF212329.toInt(), 0xFF292B31.toInt(), 0xFF18191D.toInt()), floatArrayOf(0f, .499f, .501f, 1f), Shader.TileMode.CLAMP)
                g.drawRoundRect(card, edge, edge, fill); fill.shader = null
                val high = fit("00", w * .84f, h * .6f, narrow)
                text.color = if (bright) 0xFF1A1C20.toInt() else 0xFFE8E9ED.toInt()
                g.drawText(t, card.centerX(), my + high / 2, text)
                if (half.isNotEmpty() && !upper) {
                    text.textSize = h * .075f; text.textAlign = Paint.Align.LEFT
                    g.drawText(half, card.left + w * .07f, card.bottom - h * .06f, text); text.textAlign = Paint.Align.CENTER
                }
                if (shade > 0) { fill.color = Color.argb((shade * 150).toInt().coerceIn(0, 255), 0, 0, 0); g.drawRoundRect(card, edge, edge, fill) }
                g.restore()
            }
            if (old == s || part >= 1f) { side(s, true, 0f); side(s, false, 0f) } else {
                // It falls faster and faster, and bounces a little at the bottom.
                val t = if (part < .8f) (part / .8f).let { it * it } else 1 - .06f * sin((part - .8f) / .2f * PI.toFloat())
                side(s, true, (1 - t) * .5f); side(old, false, t * .6f)
                g.save()
                camera.save(); camera.setLocation(0f, 0f, -18f)
                camera.rotateX(if (t < .5f) -180 * t else 180 * (1 - t)); camera.getMatrix(turn); camera.restore()
                turn.preTranslate(-card.centerX(), -my); turn.postTranslate(card.centerX(), my)
                g.concat(turn)
                if (t < .5f) side(old, true, t) else side(s, false, 1 - t)
                g.restore()
            }
            // The pins it hangs on.
            fill.color = if (bright) 0xFF8B9098.toInt() else 0xFF45484F.toInt()
            for (x in listOf(card.left - w * .008f, card.right - w * .022f)) g.drawRoundRect(x, my - h * .045f, x + w * .03f, my + h * .045f, w * .01f, w * .01f, fill)
        }
        leaf(was.h, now.h, 0, now.half); leaf(was.m, now.m, 1, "")
        if (seconds) leaf(was.s, now.s, 2, "")
        day(g, width / 2f, top + h + gap + small * .8f, small, FAINT, width * .86f)
    }

    companion object {
        const val KEY = "desk_face"
        val names = linkedMapOf("simple" to "Simple", "flip" to "Flip", "night" to "Dark flip", "material" to "Material", "cookie" to "Cookie", "one" to "One UI")
        private const val TEXT = 0xFFECECF1.toInt()
        private const val FAINT = 0xFF9A9AA5.toInt()
    }
}
