package app.folddock

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import java.text.Normalizer
import kotlin.math.exp

/**
 * Letters down the right edge of the app list. Out of sight until the edge is brushed, then they bend away from the finger.
 * [names] run from top to bottom.
 */
class LetterWave(private val v: View, private val pal: Palette) {
    companion object {
        /** What an app is filed under. Accents don't count, and digits and signs share one place. */
        fun of(label: String): String {
            val ch = Normalizer.normalize(label.trim().take(2), Normalizer.Form.NFD).firstOrNull() ?: return "#"
            return if (ch.isLetter()) ch.uppercaseChar().toString() else "#"
        }
        const val STAR = "★"
    }

    var names: List<String> = emptyList()
    var brushing = false; private set
    private var top = 0f; private var cell = 0f
    private var x = 0f; private var y = 0f
    /** 0 is out of sight, 1 is fully out. */
    private var out = 0f
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** Moves to [x], [y], with the letters between [from] and [to]. Gives where that is among them: 1.5 is halfway from the second to the third. */
    fun move(x: Float, y: Float, from: Float, to: Float): Float {
        cell = minOf((to - from) / names.size, v.dp(28).toFloat())
        top = (from + to - cell * names.size) / 2
        this.x = x; this.y = y.coerceIn(top, top + cell * names.size)
        if (!brushing) { brushing = true; show(1f, 140) }
        v.invalidate()
        return ((this.y - top) / cell - .5f).coerceIn(0f, names.size - 1f)
    }

    fun end() { if (brushing) { brushing = false; show(0f, 220) } }

    private fun show(to: Float, ms: Long) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(out, to).setDuration(ms).apply { addUpdateListener { out = it.animatedValue as Float; v.invalidate() }; start() }
    }

    fun draw(cv: Canvas) {
        if (out == 0f || names.isEmpty()) return
        val edge = v.width - v.dp(15).toFloat()
        // Always clear of the finger, however far in it is.
        val bend = (v.width - x + v.dp(34)).coerceIn(v.dp(58).toFloat(), v.dp(130).toFloat()) * out
        val at = ((y - top) / cell).toInt().coerceIn(0, names.size - 1)
        // Too many to read are thinned out. The bubble still names each one.
        val every = kotlin.math.ceil(v.dp(11) / cell).toInt().coerceAtLeast(1)
        fun middle(p: Paint) = (p.descent() + p.ascent()) / 2
        // Some of them lie over bright icons.
        paint.setShadowLayer(v.dp(4).toFloat(), 0f, 0f, pal.surface)
        names.forEachIndexed { i, s ->
            if (i % every != 0 && i != at) return@forEachIndexed
            val cy = top + cell * (i + .5f)
            val near = exp(-((cy - y) / v.dp(80)).let { it * it })
            paint.textSize = minOf(cell * .8f * every, v.dp(14).toFloat()) * (1 + .25f * near)
            paint.typeface = if (i == at) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium", 0)
            paint.color = if (i == at) pal.accent else pal.text
            paint.alpha = (255 * out).toInt()
            cv.drawText(s, edge - bend * near, cy - middle(paint), paint)
        }
        paint.clearShadowLayer()
        val r = v.dp(24) * out
        val bx = edge - bend - v.dp(40); val by = y
        paint.color = pal.accent; paint.alpha = (255 * out).toInt()
        cv.drawCircle(bx, by, r, paint)
        paint.color = pal.surface; paint.alpha = (255 * out).toInt(); paint.textSize = r; paint.typeface = Typeface.DEFAULT_BOLD
        cv.drawText(names[at], bx, by - middle(paint), paint)
    }
}
