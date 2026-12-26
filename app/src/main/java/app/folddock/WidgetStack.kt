package app.folddock

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Several widgets in one spot. Swipe sideways to turn through them, round and round. */
@SuppressLint("ViewConstructor")
class WidgetStack(
    c: Context, private val views: List<View>, start: Int, private val every: Int,
    /** Now showing this one; true when a finger turned it. */
    private val onTurn: (Int, Boolean) -> Unit,
) : FrameLayout(c) {
    private val n = views.size
    /** Whole numbers are widgets at rest. Runs past either end and wraps. */
    private var pos = start.toFloat()
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var x0 = 0f; private var y0 = 0f; private var from = 0f
    private var way = 0
    private var vt: VelocityTracker? = null
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glow = 1f
    private val fade = Runnable { ValueAnimator.ofFloat(glow, 0.45f).setDuration(400).apply { addUpdateListener { glow = it.animatedValue as Float; invalidate() } }.start() }
    private val tick = object : Runnable {
        override fun run() { if (way == 0) settle(pos.roundToInt() + 1, false); postDelayed(this, every * 1000L) }
    }

    init {
        clipChildren = true
        views.forEach { addView(it, LayoutParams(-1, -1)) }
        contentDescription = "Widget stack"
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(ch, l, t, r, b); arrange() }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(fade, 1500); timer() }
    override fun onDetachedFromWindow() { removeCallbacks(tick); removeCallbacks(fade); anim?.cancel(); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); timer() }
    private fun timer() { removeCallbacks(tick); if (every > 0 && windowVisibility == VISIBLE) postDelayed(tick, every * 1000L) }

    private fun arrange() {
        views.forEachIndexed { i, v ->
            // Shortest way round, so the last one sits just left of the first.
            var d = (i - pos).mod(n.toFloat())
            if (d > n / 2f) d -= n
            // With two widgets each is both the next and the last.
            if (n == 2 && d == 1f && pos < from) d = -1f
            v.visibility = if (abs(d) < 1f) VISIBLE else INVISIBLE
            v.translationX = d * width
        }
        invalidate()
    }

    private fun settle(to: Int, byHand: Boolean) {
        anim?.cancel()
        removeCallbacks(fade); glow = 1f
        anim = ValueAnimator.ofFloat(pos, to.toFloat()).setDuration(260).apply {
            interpolator = DecelerateInterpolator()
            addUpdateListener { pos = it.animatedValue as Float; arrange() }
            start()
        }
        onTurn(to.mod(n), byHand)
        postDelayed(fade, 1500)
    }

    // The home screen's pages and drawer also want swipes, so hold them off until the direction is clear.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.rawX; y0 = e.rawY; way = 0
                parent.requestDisallowInterceptTouchEvent(true); timer()
            }
            MotionEvent.ACTION_MOVE -> if (way == 0) {
                val dx = abs(e.rawX - x0); val dy = abs(e.rawY - y0)
                if (dy > slop && dy >= dx) { way = 2; parent.requestDisallowInterceptTouchEvent(false) }
                else if (dx > slop) {
                    way = 1; anim?.end(); pos = pos.roundToInt().mod(n).toFloat(); from = pos; x0 = e.rawX
                    vt = VelocityTracker.obtain(); removeCallbacks(fade); glow = 1f
                }
            }
        }
        val done = super.dispatchTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) way = 0
        return done
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = way == 1

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (way != 1) return true
        val raw = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
        vt?.addMovement(raw); raw.recycle()
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { pos = from - ((e.rawX - x0) / width.coerceAtLeast(1)).coerceIn(-1f, 1f); arrange() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val v = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                val moved = pos - from
                val step = when {
                    e.actionMasked == MotionEvent.ACTION_CANCEL -> 0
                    v < -600 && moved > 0 || moved > 0.4f -> 1
                    v > 600 && moved < 0 || moved < -0.4f -> -1
                    else -> 0
                }
                settle(from.roundToInt() + step, true)
            }
        }
        return true
    }

    override fun dispatchDraw(cv: Canvas) {
        super.dispatchDraw(cv)
        val r = dp(3).toFloat(); val gap = dp(10).toFloat()
        val y = height - dp(9).toFloat(); val left = width / 2f - (n - 1) * gap / 2
        val now = pos.roundToInt().mod(n)
        for (i in 0 until n) {
            paint.color = 0xFF000000.toInt(); paint.alpha = (70 * glow).toInt()
            cv.drawCircle(left + i * gap, y, r + dp(1), paint)
            paint.color = 0xFFFFFFFF.toInt(); paint.alpha = ((if (i == now) 255 else 110) * glow).toInt()
            cv.drawCircle(left + i * gap, y, r, paint)
        }
    }
}
