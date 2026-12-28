package app.folddock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * One UI style drop areas, shown while an app is dragged out of the taskbar. Only the area under the
 * finger is drawn. With two apps side by side there are more: the top and bottom of each, to add a third. [barTop] is where the taskbar starts; letting go there, or on Cancel, does nothing.
 */
class DropZones(c: Context, private val icon: Bitmap, private val barTop: Float) : View(c) {
    var target = NONE; private set
    private val pal = Palette(c)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = dp(14).toFloat(); color = pal.text
    }
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    // Android picks the split direction itself: side by side when unfolded, stacked on the cover screen.
    private val sideBySide = c.isInner
    /** Where the second of two apps begins that a third can join, or 0. */
    var cut = 0
        set(v) { field = v; if (x >= 0) move(x, y) }
    private var x = -1f; private var y = -1f

    private fun cancel() = RectF(width / 2f - dp(56), barTop - dp(52), width / 2f + dp(56), barTop - dp(12))
    private fun popup() = RectF(width * 0.4f, height * 0.37f, width * 0.6f, height * 0.63f)
    /** Easier to hit than it looks. */
    private fun popupHit() = RectF(width * 0.33f, height * 0.33f, width * 0.67f, height * 0.67f)

    fun move(px: Float, py: Float) {
        x = px; y = py
        val along = if (sideBySide) px / width else py / height
        val now = when {
            width == 0 || py > barTop - dp(6) || cancel().contains(px, py) -> NONE
            popupHit().contains(px, py) -> POPUP
            // Their middle still replaces them.
            cut > 0 && (py < height * 0.36f || py > height * 0.64f) -> if (px < cut) { if (py < height / 2f) LEFT_TOP else LEFT_BOTTOM } else if (py < height / 2f) RIGHT_TOP else RIGHT_BOTTOM
            (if (cut > 0) px < cut else along < 0.5f) -> FIRST
            else -> SECOND
        }
        if (now != target) { target = now; performHapticFeedback(android.view.HapticFeedbackConstants.SEGMENT_TICK) }
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val m = if (cut > 0) cut.toFloat() else w / 2
        val open = if (cut > 0) "Drop here to replace" else "Drop here to open"
        when (target) {
            LEFT_TOP -> area(cv, RectF(0f, 0f, m, h / 2), "Drop here to open", null, 0f)
            LEFT_BOTTOM -> area(cv, RectF(0f, h / 2, m, h), "Drop here to open", null, 0f)
            RIGHT_TOP -> area(cv, RectF(m, 0f, w, h / 2), "Drop here to open", null, 0f)
            RIGHT_BOTTOM -> area(cv, RectF(m, h / 2, w, h), "Drop here to open", null, 0f)
            POPUP -> area(cv, popup(), "Drop here for", "pop-up view", dp(14).toFloat())
            FIRST -> area(cv, if (sideBySide) RectF(0f, 0f, m, h) else RectF(0f, 0f, w, h / 2), open, null, 0f)
            SECOND -> area(cv, if (sideBySide) RectF(m, 0f, w, h) else RectF(0f, h / 2, w, h), open, null, 0f)
        }
        val c = cancel()
        fill.color = pal.raised
        cv.drawRoundRect(c, c.height() / 2, c.height() / 2, fill)
        cv.drawText("✕  Cancel", c.centerX(), c.centerY() + label.textSize * 0.35f, label)
        if (x >= 0) { val r = dp(28).toFloat(); cv.drawBitmap(icon, null, RectF(x - r, y - r, x + r, y + r), image) }
    }

    private fun area(cv: Canvas, r: RectF, line1: String, line2: String?, radius: Float) {
        fill.color = pal.surface; fill.alpha = 235
        cv.drawRoundRect(r, radius, radius, fill)
        fill.alpha = 255
        cv.drawText(line1, r.centerX(), r.centerY(), label)
        line2?.let { cv.drawText(it, r.centerX(), r.centerY() + label.textSize * 1.35f, label) }
    }

    companion object { const val NONE = 0; const val FIRST = 1; const val SECOND = 2; const val POPUP = 3
        const val LEFT_TOP = 4; const val LEFT_BOTTOM = 5; const val RIGHT_TOP = 6; const val RIGHT_BOTTOM = 7 }
}
