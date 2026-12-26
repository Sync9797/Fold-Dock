package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import kotlin.math.hypot

/**
 * Handles around one widget or folder. Drag an edge to resize; tapping elsewhere finishes.
 * The widget follows the finger too, and is stored once on release.
 * With [fine] there is also a grid behind it, corner handles, dragging to move, and a panel with exact steps.
 * Works in grid cells, so it means the same on any screen.
 */
@SuppressLint("ViewConstructor", "SetTextI18n", "UseSwitchCompatOrMaterialCode", "ClickableViewAccessibility")
class WidgetFrame(
    c: Context, private var item: Item, private val cells: Layout, private val fine: Boolean,
    private val grid: () -> CellGrid?,
    /** The item changed size or place. The rectangle is where it was last seen. */
    private val onChange: (Item, RectF) -> Unit,
    /** The item has this size for now, while its edge is dragged. */
    private val onTry: (Item, RectF) -> Unit,
    /** It was let go and goes back to where it was. The rectangle is where it was last seen. */
    private val onBack: (Item, RectF) -> Unit,
    /** The widget itself, to slide along while it is moved. */
    private val view: (Item) -> View?,
    private val onRaise: (Item, Boolean) -> Unit,
    /** A folder's own spacing changed. */
    private val onPadding: (Item) -> Unit,
    private val onClose: () -> Unit,
) : FrameLayout(c) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4DFFFFFF; strokeWidth = dp(1).toFloat() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(1.5f).toFloat() }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x66000000) }
    private val pal = Palette(c)
    private val panel = LinearLayout(c)
    private val layer = TextView(c)
    /** Only for enlarged folders. Widgets draw their own insides. */
    private val spacing = LinearLayout(c)
    private val spaces = TextView(c) to TextView(c)
    private lateinit var up: View; private lateinit var down: View
    private val size = TextView(c)
    private var snap = !fine || Prefs.of(c).getBoolean("widget_snap", false)
    /** Where the panel was dragged to, or null while it places itself. */
    private var panelAt: Pair<Float, Float>? = null

    init {
        setWillNotDraw(false)
        if (fine) { buildPanel(); addView(panel, LayoutParams(dp(264), -2)); refresh() }
    }

    private fun label(s: String) = TextView(context).apply { text = s; textSize = 15f; setTextColor(pal.text) }

    private fun button(icon: Int, turn: Float, name: String, go: () -> Unit) = ImageView(context).apply {
        setImageResource(icon); setColorFilter(pal.text); rotation = turn; contentDescription = name
        background = rounded(pal.raised, dp(13).toFloat()); setPadding(dp(9), dp(9), dp(9), dp(9)); setOnClickListener { go() }
    }

    private fun row(name: View, vararg buttons: View) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3))
        addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.forEach { addView(it, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(5) }) }
    }

    private fun buildPanel() = panel.run {
        orientation = LinearLayout.VERTICAL; isClickable = true; elevation = dp(6).toFloat()
        background = rounded(pal.surface and 0xFFFFFF or (0xF5 shl 24), dp(24).toFloat()); setPadding(dp(16), dp(4), dp(12), dp(10))
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val fold = button(R.drawable.set_up, 0f, "Fold panel") {}.apply { background = null }
        fold.setOnClickListener {
            rows.visibility = if (rows.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            fold.rotation = if (rows.visibility == View.VISIBLE) 0f else 180f
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply { setImageResource(R.drawable.act_drag); setColorFilter(pal.faint); contentDescription = "Move panel" }, LinearLayout.LayoutParams(dp(24), dp(44)))
            addView(size.apply { textSize = 13f; setTextColor(pal.faint); setPadding(dp(10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(fold, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(TextView(context).apply {
                text = "Done"; textSize = 15f; setTextColor(pal.accent); setPadding(dp(10), dp(12), dp(6), dp(12)); setOnClickListener { onClose() }
            })
            var x = 0f; var y = 0f
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { x = e.rawX - panel.x; y = e.rawY - panel.y }
                if (e.actionMasked == MotionEvent.ACTION_MOVE) { panelAt = e.rawX - x to e.rawY - y; placePanel() }
                true
            }
        })
        fun arrow(turn: Float, name: String, dx: Int, dy: Int) = button(R.drawable.set_up, turn, name) { nudge(dx, dy, 0, 0) }
        rows.addView(row(label("Width"), button(R.drawable.act_minus, 0f, "Narrower") { nudge(0, 0, -1, 0) }, button(R.drawable.act_plus, 0f, "Wider") { nudge(0, 0, 1, 0) }))
        rows.addView(row(label("Height"), button(R.drawable.act_minus, 0f, "Shorter") { nudge(0, 0, 0, -1) }, button(R.drawable.act_plus, 0f, "Taller") { nudge(0, 0, 0, 1) }))
        rows.addView(row(label("Move"), arrow(-90f, "Move left", -1, 0), arrow(0f, "Move up", 0, -1), arrow(180f, "Move down", 0, 1), arrow(90f, "Move right", 1, 0)))
        fun space(name: String, now: TextView, range: IntRange, get: () -> Int, set: (Int) -> Unit) {
            fun step(by: Int) { val v = (get() + by).coerceIn(range); if (v != get()) { set(v); onPadding(item); refresh() } }
            spacing.addView(row(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; addView(label(name)); addView(now.apply { textSize = 12f; setTextColor(pal.faint) })
            }, button(R.drawable.act_minus, 0f, "Less $name".lowercase().replaceFirstChar { it.uppercase() }) { step(-2) },
                button(R.drawable.act_plus, 0f, "More $name".lowercase().replaceFirstChar { it.uppercase() }) { step(2) }))
        }
        spacing.orientation = LinearLayout.VERTICAL
        space("Space around", spaces.first, -12..32, { item.around }) { item.around = it }
        space("Padding inside", spaces.second, 0..40, { item.inside }) { item.inside = it }
        rows.addView(spacing)
        up = button(R.drawable.set_up, 0f, "Bring forward") { onRaise(item, true); refresh() }
        down = button(R.drawable.set_down, 0f, "Send back") { onRaise(item, false); refresh() }
        rows.addView(row(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; addView(label("Elevation")); addView(layer.apply { textSize = 12f; setTextColor(pal.faint) })
        }, down, up))
        rows.addView(Switch(context).apply {
            text = "Snap to grid"; textSize = 15f; setTextColor(pal.text); isChecked = snap; minHeight = dp(46)
            setOnCheckedChangeListener { _, v ->
                snap = v; Prefs.of(context).edit().putBoolean("widget_snap", v).apply()
                if (v) put(whole(item.rect()))
            }
        }, LinearLayout.LayoutParams(-1, -2))
        addView(rows)
    }

    /** Where the outline is while dragging, and while it settles. In cells, like the item. */
    private var ghost: RectF? = null
    private var settling: android.animation.ValueAnimator? = null

    private fun put(r: RectF) {
        val old = item.rect(); val seen = ghost ?: old
        cells.setRect(item, r)
        // This may still move it, when there is no room.
        if (item.rect() != old) onChange(item, RectF(seen)) else if (seen != old) onBack(item, RectF(seen))
        val to = item.rect()
        settling?.cancel()
        settling = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SETTLE; interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { val t = it.animatedValue as Float; fun m(a: Float, b: Float) = a + (b - a) * t
                ghost = if (t == 1f) null else RectF(m(seen.left, to.left), m(seen.top, to.top), m(seen.right, to.right), m(seen.bottom, to.bottom)); invalidate() }
            start()
        }
        refresh()
    }
    override fun onDetachedFromWindow() { settling?.cancel(); super.onDetachedFromWindow() }

    /** Moves or grows by single steps: a whole cell with snap on, a tenth of one without. */
    private fun nudge(dx: Int, dy: Int, dw: Int, dh: Int) {
        val by = if (snap) 1f else 0.1f; val r = item.rect()
        val w = (r.width() + dw * by).coerceIn(least, cells.cols.toFloat()); val h = (r.height() + dh * by).coerceIn(least, cells.rows.toFloat())
        val x = (r.left + dx * by).coerceIn(0f, cells.cols - w); val y = (r.top + dy * by).coerceIn(0f, cells.rows - h)
        put(RectF(x, y, x + w, y + h))
    }
    private val least get() = if (snap) 1f else Layout.LEAST

    private fun origin(): FloatArray? {
        val g = grid() ?: return null
        val a = IntArray(2).also { g.getLocationInWindow(it) }; val b = IntArray(2).also { getLocationInWindow(it) }
        return floatArrayOf((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat())
    }

    private fun box(): RectF? {
        val g = grid() ?: return null; val (ox, oy) = origin() ?: return null; val r = ghost ?: item.rect()
        return RectF(ox + r.left * g.cellW, oy + r.top * g.cellH, ox + r.right * g.cellW, oy + r.bottom * g.cellH)
    }

    private fun refresh() {
        invalidate()
        if (!fine) return
        spacing.visibility = if (item.enlarged) View.VISIBLE else View.GONE
        spaces.first.text = item.around.let { if (it == 0) "Same as widgets" else if (it > 0) "+$it" else "−${-it}" }
        spaces.second.text = item.inside.let { if (it == Item.INSIDE) "$it, the usual" else "$it" }
        val pile = cells.pile(item)
        val at = pile.indexOf(item)
        layer.text = if (pile.size < 2) "Nothing overlaps" else "Layer ${at + 1} of ${pile.size}"
        for ((v, on) in listOf(up to (at < pile.size - 1), down to (at > 0))) { v.isEnabled = on; v.alpha = if (on) 1f else 0.35f }
        val r = ghost ?: item.rect()
        fun n(v: Float) = String.format(java.util.Locale.US, "%.1f", v).removeSuffix(".0")
        size.text = "${n(r.width())} × ${n(r.height())}"
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(ch, l, t, r, b); if (fine) placePanel() }

    /** On whichever side of the widget has more room, until it is dragged somewhere. Stays put while the widget moves. */
    private fun placePanel() {
        val at = panelAt ?: run {
            val w = box() ?: return
            val gap = dp(26)
            ((width - panel.width) / 2f to if (w.top > height - w.bottom) w.top - gap - panel.height else w.bottom + gap)
                .also { if (panel.height > 0) panelAt = it }
        }
        panel.x = at.first.coerceIn(0f, (width - panel.width).toFloat().coerceAtLeast(0f))
        panel.y = at.second.coerceIn(dp(40).toFloat(), (height - panel.height - dp(28)).toFloat().coerceAtLeast(dp(40).toFloat()))
    }

    private fun knobs(r: RectF) = listOf(
        Triple(r.left, r.centerY(), LEFT), Triple(r.centerX(), r.top, TOP), Triple(r.right, r.centerY(), RIGHT), Triple(r.centerX(), r.bottom, BOTTOM),
    ) + if (!fine) emptyList() else listOf(
        Triple(r.left, r.top, LEFT or TOP), Triple(r.right, r.top, RIGHT or TOP), Triple(r.left, r.bottom, LEFT or BOTTOM), Triple(r.right, r.bottom, RIGHT or BOTTOM))

    override fun onDraw(cv: Canvas) {
        val g = grid() ?: return; val r = box() ?: return; val (ox, oy) = origin() ?: return
        if (fine) {
            for (i in 0..g.cols) cv.drawLine(ox + i * g.cellW, oy, ox + i * g.cellW, oy + g.height, line)
            for (i in 0..g.rows) cv.drawLine(ox, oy + i * g.cellH, ox + g.width, oy + i * g.cellH, line)
        }
        cv.drawRoundRect(r, dp(22).toFloat(), dp(22).toFloat(), edge)
        if (fine) knobs(r).forEach { (x, y, side) ->
            val corner = side and (side - 1) != 0
            cv.drawCircle(x.coerceIn(dp(9).toFloat(), width - dp(9).toFloat()), y, dp(if (corner) 6 else 8).toFloat(), knob)
        } else {
            val t = dp(2).toFloat(); val lw = barHalf(r.width()); val lh = barHalf(r.height())
            for (x in listOf(r.left.coerceAtLeast(2 * t), r.right.coerceAtMost(width - 2 * t))) cv.drawRoundRect(x - t, r.centerY() - lh, x + t, r.centerY() + lh, t, t, knob)
            for (y in listOf(r.top, r.bottom)) cv.drawRoundRect(r.centerX() - lw, y - t, r.centerX() + lw, y + t, t, t, knob)
        }
    }
    private fun barHalf(side: Float) = (side / 6).coerceIn(dp(10).toFloat(), dp(40).toFloat())

    /** The handle under a finger: with bars, anywhere along that edge will do. */
    private fun grab(x: Float, y: Float, r: RectF): Int {
        if (fine) { val k = knobs(r).minBy { hypot(x - it.first, y - it.second) }; return if (hypot(x - k.first, y - k.second) < dp(28)) k.third else 0 }
        val far = dp(24).toFloat()
        if (x < r.left - far || x > r.right + far || y < r.top - far || y > r.bottom + far) return 0
        // Small widgets keep some middle to hold.
        val inX = minOf(far, r.width() / 4); val inY = minOf(far, r.height() / 4)
        val near = listOf(LEFT to x - r.left, TOP to y - r.top, RIGHT to r.right - x, BOTTOM to r.bottom - y)
            .filter { (s, d) -> d < if (s == LEFT || s == RIGHT) inX else inY }
        return near.minByOrNull { kotlin.math.abs(it.second) }?.first ?: 0
    }

    private var held = 0
    private var x0 = 0f; private var y0 = 0f
    private var from = RectF()
    private var last = RectF()

    private fun whole(r: RectF): RectF {
        val w = Math.round(r.width()).coerceIn(1, cells.cols); val h = Math.round(r.height()).coerceIn(1, cells.rows)
        val x = Math.round(r.left).coerceIn(0, cells.cols - w); val y = Math.round(r.top).coerceIn(0, cells.rows - h)
        return RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
    }

    /** Only the edges being dragged go to whole cells. */
    private fun snapped(r: RectF): RectF {
        fun n(v: Float) = Math.round(v).toFloat()
        if (held == MOVE) return RectF(r).apply { offsetTo(n(r.left).coerceIn(0f, cells.cols - r.width()), n(r.top).coerceIn(0f, cells.rows - r.height())) }
        val o = RectF(r)
        if (held and LEFT != 0) o.left = n(r.left).coerceAtMost((r.right - 1).coerceAtLeast(0f))
        if (held and TOP != 0) o.top = n(r.top).coerceAtMost((r.bottom - 1).coerceAtLeast(0f))
        if (held and RIGHT != 0) o.right = n(r.right).coerceAtLeast((r.left + 1).coerceAtMost(cells.cols.toFloat()))
        if (held and BOTTOM != 0) o.bottom = n(r.bottom).coerceAtLeast((r.top + 1).coerceAtMost(cells.rows.toFloat()))
        return o
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val g = grid() ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val r = box() ?: return true
                settling?.cancel(); ghost = null
                held = grab(e.x, e.y, r).let { if (it != 0) it else if (r.contains(e.x, e.y)) MOVE else 0 }
                if (held == 0) {
                    // Another widget takes over the handles; anywhere else finishes.
                    val (ox, oy) = origin() ?: return true
                    val other = if (!fine) null else cells.stacked(item.page).lastOrNull {
                        (it.type == Item.WIDGET || it.enlarged) && it.rect().contains((e.x - ox) / g.cellW, (e.y - oy) / g.cellH) }
                    if (other == null) onClose() else { item = other; refresh() }
                    return true
                }
                x0 = e.x; y0 = e.y; from = item.rect(); last = RectF(from)
                // See-through while dragging, so what is under it can be seen.
                panel.animate().alpha(0.2f).setDuration(120).start()
            }
            MotionEvent.ACTION_MOVE -> if (held != 0) {
                val dx = (e.x - x0) / g.cellW; val dy = (e.y - y0) / g.cellH
                val cols = cells.cols.toFloat(); val rows = cells.rows.toFloat()
                val r = RectF(from)
                if (held and LEFT != 0) r.left = (from.left + dx).coerceIn(0f, (r.right - least).coerceAtLeast(0f))
                if (held and TOP != 0) r.top = (from.top + dy).coerceIn(0f, (r.bottom - least).coerceAtLeast(0f))
                if (held and RIGHT != 0) r.right = (from.right + dx).coerceIn((r.left + least).coerceAtMost(cols), cols)
                if (held and BOTTOM != 0) r.bottom = (from.bottom + dy).coerceIn((r.top + least).coerceAtMost(rows), rows)
                if (held == MOVE) {
                    r.offsetTo((from.left + dx).coerceIn(0f, cols - r.width()), (from.top + dy).coerceIn(0f, rows - r.height()))
                    // Moving needs no redraw, so the widget can come along.
                    view(item)?.apply { translationX = (r.left - from.left) * g.cellW; translationY = (r.top - from.top) * g.cellH }
                } else onTry(item, r)
                ghost = r
                // A tick for each cell it would land on.
                if (snap) snapped(r).let { if (it != last) { last = it; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } }
                refresh()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (held != 0) {
                panel.animate().alpha(1f).setDuration(120).start()
                val r = ghost
                if (r != null) { view(item)?.apply { translationX = 0f; translationY = 0f }; put(if (e.actionMasked == MotionEvent.ACTION_CANCEL) from else if (snap) snapped(r) else r) }
                held = 0
            }
        }
        return true
    }

    companion object { const val SETTLE = 200L; private const val LEFT = 1; private const val TOP = 2; private const val RIGHT = 4; private const val BOTTOM = 8; private const val MOVE = 16 }
}
