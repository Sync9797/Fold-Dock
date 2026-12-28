package app.folddock

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlin.math.abs

/**
 * One section of the app list sliding out while the next slides in, under a finger or by itself. The next one is the list itself.
 * The one before is only its drawing, recorded before the list changed, which takes no picture and hardly any memory.
 * With [head] above the apps, a section with fewer apps has it lower. It glides there, and the apps stay below it.
 * [way] is 1 when the next one comes from the right, -1 from the left. [title] only shifts a little and fades, as buttons are beside it.
 */
class SectionSlide(private val over: ViewGroup, private val moves: List<View>, private val head: View?, private val title: View?, val way: Int, private val onEnd: (Boolean) -> Unit) {
    private val from = head?.let { box(it) }
    private val body = record(moves)
    private val name = title?.let { record(listOf(it)) }
    /** 0 while the old section is in place, 1 once the new one is. */
    var at = 0f; private set
    private var glide: ValueAnimator? = null
    private var to = 1f; private var ended = false

    /** Where the new section's things end up is only known once they are laid out, which is just before they are drawn. */
    private val before = android.view.ViewTreeObserver.OnPreDrawListener { place(); true }
    init { over.viewTreeObserver.addOnPreDrawListener(before) }

    /** Where [v] is in the list, not counting how it is being moved. */
    private fun box(v: View) = Rect(0, 0, v.width, v.height).also { over.offsetDescendantRectToMyCoords(v, it) }

    private fun record(l: List<View>) = RenderNode("section").apply {
        setPosition(0, 0, over.width, over.height)
        val c = beginRecording()
        for (v in l) if (v.isShown && v.width > 0) {
            val r = box(v)
            c.save(); c.translate(r.left.toFloat(), r.top.toFloat()); c.clipRect(0, 0, v.width, v.height); draw(v, c); c.restore()
        }
        endRecording()
    }
    /** Views that hold others would only be referred to, and then show whatever they are reused for. So each one is drawn itself. */
    private fun draw(v: View, c: Canvas) {
        if (v !is ViewGroup) { v.draw(c); return }
        v.background?.draw(c)
        for (i in 0 until v.childCount) v.getChildAt(i).let { k ->
            if (k.visibility == View.VISIBLE) { c.save(); c.translate(k.left - v.scrollX.toFloat(), k.top - v.scrollY.toFloat()); draw(k, c); c.restore() }
        }
    }

    fun put(p: Float) { at = p.coerceIn(0f, 1f); over.invalidate() }
    /** How far down the heading is from where it was, and where it ends now. */
    private var down = 0f; private var below = 0
    private fun place() {
        val x = way * over.width * (1 - at)
        moves.forEach { it.translationX = x }
        title?.let { it.translationX = way * it.dp(48) * (1 - at); it.alpha = (at * 2 - 1).coerceAtLeast(0f) }
        val h = head ?: return; val to = box(h)
        down = (to.top - from!!.top) * at
        h.translationY = from.top + down - to.top
        below = (to.bottom + h.translationY).toInt()
        moves.forEach { v -> box(v).top.let { t -> v.clipBounds = if (t < below) Rect(0, below - t, v.width, maxOf(v.height, below - t)) else null } }
    }
    /** Goes the rest of the way by itself, or back. */
    fun go(on: Boolean) {
        to = if (on) 1f else 0f
        glide = ValueAnimator.ofFloat(at, to).apply {
            duration = (120 + 200 * abs(to - at)).toLong(); interpolator = PathInterpolator(0.2f, 0.6f, 0.2f, 1f)
            addUpdateListener { put(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) = done() })
            start()
        }
    }
    /** Ends it at once, where it was going. Still under a finger, that is the new section. */
    fun finish() { glide?.end(); done() }
    private fun done() {
        if (ended) return
        ended = true
        over.viewTreeObserver.removeOnPreDrawListener(before)
        moves.forEach { it.translationX = 0f; it.clipBounds = null }
        title?.let { it.translationX = 0f; it.alpha = 1f }; head?.translationY = 0f
        over.invalidate(); onEnd(to == 1f)
    }

    fun draw(cv: Canvas) {
        if (ended || !cv.isHardwareAccelerated) return
        body.translationX = -way * over.width * at
        cv.save(); if (head != null) cv.clipRect(0, below, over.width, over.height); cv.drawRenderNode(body); cv.restore()
        name?.let { it.translationX = -way * over.dp(48) * at; it.translationY = down; it.alpha = (1 - at * 2).coerceAtLeast(0f); cv.drawRenderNode(it) }
    }
}
