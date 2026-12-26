package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Insets
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** A panel over a dimmed screen. Drag its handle up for full height, down to close; tapping outside closes it too. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Sheet(c: Context, body: View, pal: Palette, private var opening: Boolean, private val gone: () -> Unit) : FrameLayout(c) {
    private val shade = View(c).apply { setBackgroundColor(0x73000000); setOnClickListener { close() }; contentDescription = "Close settings" }
    private val card = LinearLayout(c)
    private var top = 0
    private var tall = false
    private var typing = false
    private var closing = false

    init {
        addView(shade, LayoutParams(-1, -1))
        val handle = FrameLayout(c).apply {
            contentDescription = "Drag to resize"
            addView(View(c).apply { background = rounded(pal.faint, dp(2).toFloat()); alpha = 0.6f }, LayoutParams(dp(36), dp(4), Gravity.CENTER))
        }
        card.apply {
            orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
            // Rounded at the bottom too, where the curve runs off the screen.
            background = rounded(pal.surface, dp(30).toFloat())
            addView(handle, LinearLayout.LayoutParams(-1, dp(30)))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        addView(card, LayoutParams(-1, 0, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        var y0 = 0f; var h0 = 0; var vt: VelocityTracker? = null
        handle.setOnTouchListener { _, e ->
            // The handle moves with the sheet, so speed is measured against the screen.
            val m = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; h0 = card.height; vt = VelocityTracker.obtain() }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(m)
                    val h = h0 - (e.rawY - y0)
                    if (h >= rest()) { card.translationY = 0f; size(h.toInt().coerceAtMost(full())) }
                    else { size(rest()); card.translationY = rest() - h }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.computeCurrentVelocity(1000); val v = vt?.yVelocity ?: 0f; vt?.recycle(); vt = null
                    if (card.translationY > rest() * 0.25f || card.translationY > 0 && v > 1200) close()
                    else {
                        tall = if (v < -800) true else if (v > 800) false else card.height > (rest() + full()) / 2
                        card.animate().translationY(0f).setDuration(180).start(); grow(if (tall) full() else rest())
                    }
                }
            }
            m.recycle(); true
        }
    }

    private fun full() = height - top - dp(6)
    private fun rest() = (height * if (context.isInner) 0.8f else 0.72f).toInt().coerceAtMost(full())
    private fun size(h: Int) { val lp = card.layoutParams; if (lp.height != h) { lp.height = h; card.requestLayout() } }
    private fun grow(h: Int) = android.animation.ValueAnimator.ofInt(card.height, h).apply {
        duration = 200; addUpdateListener { size(it.animatedValue as Int) }
    }.start()

    fun fit(bars: Insets, keyboard: Boolean) { top = bars.top; typing = keyboard; if (height > 0) settle() }
    private fun settle() { size(if (typing || tall) full() else rest()) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        card.layoutParams.width = minOf(w, dp(700))
        post {
            settle()
            if (opening) {
                opening = false
                card.translationY = rest().toFloat(); shade.alpha = 0f; card.visibility = View.VISIBLE
                card.animate().translationY(0f).setDuration(260).setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
                shade.animate().alpha(1f).setDuration(220).start()
            }
        }
        if (opening) { card.visibility = View.INVISIBLE; shade.alpha = 0f }
    }

    fun close() {
        if (closing) return
        closing = true
        shade.animate().alpha(0f).setDuration(200).start()
        card.animate().translationY(card.height.toFloat()).setDuration(200).withEndAction(gone).start()
    }
}
