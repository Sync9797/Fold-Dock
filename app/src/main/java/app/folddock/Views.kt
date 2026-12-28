package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

/** Background shared by the taskbar and the dock. */
fun glass(c: Context, radius: Int) = rounded(Palette(c).glass, c.dp(radius).toFloat())
    .apply { setStroke(c.dp(1).coerceAtLeast(1), Palette(c).glassEdge) }

/** Gives [v] the taskbar's look, with Samsung's blur behind it on phones where only that works. */
fun frost(v: View, radius: Int) {
    val c = v.context
    v.background = glass(c, radius)
    if (Prefs.blur(c) == 0 && Prefs.barSolid(c) < 100) Glass.put(v, Prefs.of(c).getInt("drawer_blur", 60) * 2, Palette(c).glass and 0xFFFFFF or (0x33 shl 24), c.dp(radius).toFloat())
}

/** One UI's notification dot. */
const val DOT = 0xFFF2791E.toInt()
private const val TICK = 0xFF1A73E8.toInt()

class IconView(c: Context, private val maxIcon: Int, showLabel: Boolean, onWallpaper: Boolean) : TextView(c) {
    var dot = false
        set(v) { field = v; invalidate() }
    /** Null outside selection; otherwise whether this one is ticked. */
    var picked: Boolean? = null
        set(v) { field = v; isSelected = v == true; invalidate() }
    /** The app this shows in the drawer, for finding what a dragged app is over. */
    var app: String? = null
    /** Shown inside the dot when above 0. */
    private var number = 0
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT }
    private var iconSize = maxIcon

    /** Asked when a finger comes down here: what swiping up does, or null for nothing. */
    var up: ((android.view.MotionEvent) -> (() -> Unit)?)? = null
    private var swipe: (() -> Unit)? = null
    private var ux = 0f; private var uy = 0f; private var going = false
    override fun performLongClick(): Boolean { swipe = null; return super.performLongClick() }
    override fun performLongClick(x: Float, y: Float): Boolean { swipe = null; return super.performLongClick(x, y) }

    /** Whatever holds this scrolls or opens the app list on a swipe up, so it has to wait until the swipe turns out to be something else. */
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                swipe = up?.invoke(e); going = false; ux = e.rawX; uy = e.rawY
                if (swipe != null) parent?.requestDisallowInterceptTouchEvent(true)
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN -> if (swipe != null && !going) letGo()
            android.view.MotionEvent.ACTION_MOVE -> swipe?.let { go ->
                val by = uy - e.rawY; val dx = kotlin.math.abs(e.rawX - ux); val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                if (!going && (dx > slop || kotlin.math.abs(by) > slop)) {
                    if (by <= dx * 1.3f) letGo() else {
                        going = true
                        val c = android.view.MotionEvent.obtain(e).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(c); c.recycle()
                    }
                }
                if (going && by > dp(32)) { swipe = null; performHapticFeedback(android.view.HapticFeedbackConstants.GESTURE_END); go() }
            }
        }
        if (going) {
            // It follows a little, so that the swipe is felt.
            val over = e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL
            if (over) { going = false; swipe = null; animate().translationY(0f).setDuration(140).start() } else translationY = -(uy - e.rawY).coerceIn(0f, dp(32).toFloat()) / 2
            return true
        }
        return super.dispatchTouchEvent(e)
    }
    private fun letGo() { swipe = null; parent?.requestDisallowInterceptTouchEvent(false) }

    init {
        gravity = Gravity.CENTER_HORIZONTAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showLabel) Prefs.nameSize(c) else 0f)
        Prefs.font(c)?.let { typeface = it }
        includeFontPadding = false
        compoundDrawablePadding = if (showLabel) dp(5) else 0
        if (onWallpaper) {
            setTextColor(0xFFFFFFFF.toInt()); setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), 0x99000000.toInt())
        } else setTextColor(Palette(c).text)
    }

    override fun onMeasure(w: Int, h: Int) {
        // Centre icon + label vertically inside fixed-height cells.
        if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) {
            val text = if (textSize > 0) compoundDrawablePadding + lineHeight else 0
            // Dense grids shrink the icon rather than cutting off its name.
            iconSize = minOf(maxIcon, MeasureSpec.getSize(w) - dp(4), MeasureSpec.getSize(h) - text - dp(2)).coerceAtLeast(dp(16))
            compoundDrawables[1]?.let { d ->
                if (d.bounds.width() != iconSize) { d.setBounds(0, 0, iconSize, iconSize); setCompoundDrawables(null, d, null, null) }
            }
            val content = iconSize + if (textSize > 0) compoundDrawablePadding + lineHeight else 0
            setPadding(paddingLeft, ((MeasureSpec.getSize(h) - content) / 2).coerceAtLeast(0), paddingRight, 0)
        }
        super.onMeasure(w, h)
    }

    /** The apps this shows a dot for, and whether it can say how many. */
    private var dotsFor: List<AppInfo> = emptyList()
    private var counts = false
    init { Apps.icons += this }

    /** Dots come and go often, so they are changed in place rather than by drawing whole pages again. */
    fun redot() {
        val n = if (counts) dotsFor.sumOf { Apps.counts[it.dotKey] ?: 0 } else 0; val on = dotsFor.any { it.dot }
        if (n != number || on != dot) { number = n; dot = on }
    }

    fun bind(label: CharSequence, bmp: Bitmap, dots: List<AppInfo> = emptyList(), count: Boolean = false) {
        dotsFor = dots; counts = count
        text = if (textSize > 0) label else ""
        contentDescription = label
        val d = BitmapDrawable(resources, bmp).apply { setBounds(0, 0, iconSize, iconSize) }
        setCompoundDrawables(null, d, null, null)
        redot()
    }

    override fun onDraw(cv: Canvas) {
        super.onDraw(cv)
        if (dot && number > 0) {
            val x = width / 2f + iconSize * 0.38f; val y = paddingTop + iconSize * 0.1f; val h = dp(9).toFloat()
            val s = if (number > 99) "99+" else "$number"
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = dp(11).toFloat(); textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            val w = maxOf(h, p.measureText(s) / 2 + dp(5))
            cv.drawRoundRect(x - w, y - h, x + w, y + h, h, h, dotPaint)
            cv.drawText(s, x, y - (p.ascent() + p.descent()) / 2, p)
        } else if (dot) cv.drawCircle(width / 2f + iconSize * 0.4f, paddingTop + iconSize * 0.06f, dp(4).toFloat(), dotPaint)
        val on = picked ?: return
        val x = width / 2f - iconSize * 0.4f; val y = paddingTop + iconSize * 0.1f; val r = dp(10).toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (on) TICK else 0x99000000.toInt(); cv.drawCircle(x, y, r, p)
        p.style = Paint.Style.STROKE; p.color = -1; p.strokeWidth = dp(1.5f).toFloat(); cv.drawCircle(x, y, r, p)
        if (on) { p.strokeWidth = dp(2).toFloat(); p.strokeCap = Paint.Cap.ROUND
            cv.drawLine(x - r * .42f, y + r * .02f, x - r * .1f, y + r * .36f, p); cv.drawLine(x - r * .1f, y + r * .36f, x + r * .45f, y - r * .3f, p) }
    }
}

/** Fixed grid whose children are positioned by the [Item] in their tag. */
class CellGrid(c: Context, var cols: Int, var rows: Int) : ViewGroup(c) {
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x669AA0A6 }
    private var hover: RectF? = null
    /** An item being resized and the size it has under the finger, in cells. Nothing is stored until it is let go. */
    var trial: Pair<Item, RectF>? = null; set(v) { if (v != field) { field = v; requestLayout() } }
    private fun frameOf(i: Item) = trial?.takeIf { it.first === i }?.second ?: i.frame
    val cellW get() = width.toFloat() / cols
    val cellH get() = height.toFloat() / rows

    fun cellAt(px: Float, py: Float) =
        (px / cellW).toInt().coerceIn(0, cols - 1) to (py / cellH).toInt().coerceIn(0, rows - 1)

    fun showHover(x: Int, y: Int, w: Int, h: Int) = showHover(RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()))
    /** [r] is in cells. */
    fun showHover(r: RectF) {
        hover = RectF(r.left * cellW, r.top * cellH, r.right * cellW, r.bottom * cellH).apply { inset(dp(4).toFloat(), dp(4).toFloat()) }
        invalidate()
    }

    /** Marks the gap before cell [i]. */
    fun showInsert(i: Int) {
        val x = (i * cellW).coerceIn(dp(3).toFloat(), (width - dp(3)).toFloat().coerceAtLeast(dp(3).toFloat()))
        hover = RectF(x - dp(2), dp(10).toFloat(), x + dp(2), (height - dp(10)).toFloat())
        invalidate()
    }

    fun clearHover() { if (hover != null) { hover = null; invalidate() } }

    override fun dispatchDraw(cv: Canvas) {
        hover?.let { cv.drawRoundRect(it, dp(20).toFloat(), dp(20).toFloat(), hint) }
        super.dispatchDraw(cv)
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            val v = getChildAt(i); val it = v.tag as Item
            val f = frameOf(it)
            v.measure(MeasureSpec.makeMeasureSpec(if (f != null) (w * f.width() / cols).toInt() else w * it.w / cols, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(if (f != null) (h * f.height() / rows).toInt() else h * it.h / rows, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val v = getChildAt(i); val it = v.tag as Item
            val x = ((frameOf(it)?.left ?: it.x.toFloat()) * cellW).toInt(); val y = ((frameOf(it)?.top ?: it.y.toFloat()) * cellH).toInt()
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
    }
}

/** A row that turns a full page at a time, so nothing in it is ever cut off. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PageStrip(c: Context, private val onPage: (Int) -> Unit) : android.widget.HorizontalScrollView(c) {
    private var from = 0; private var flung = false
    val page get() = if (width == 0) 0 else Math.round(scrollX / width.toFloat())
    init { isHorizontalScrollBarEnabled = false; isFillViewport = true; overScrollMode = OVER_SCROLL_NEVER }

    fun turn(to: Int) { smoothScrollTo(to.coerceAtLeast(0) * width, 0) }
    override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean { if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) from = page; return super.onInterceptTouchEvent(e) }
    override fun fling(v: Int) { flung = true; turn(from + if (v > 0) 1 else -1) }
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        flung = false
        val r = super.onTouchEvent(e)
        if (!flung && (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL)) {
            // A quarter of the way is enough to mean it.
            val by = scrollX - from * width
            turn(from + if (by > width / 4) 1 else if (by < -width / 4) -1 else 0)
        }
        return r
    }
    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); onPage(page) }
}

/** Which page is showing: a dot for each, and the current one stretched to a pill that glides along as pages turn. */
@SuppressLint("ViewConstructor")
class PageDots(c: Context, private val rgb: Int = 0xFFFFFF, private val accent: Int = c.getColor(android.R.color.system_accent1_100)) : View(c) {
    var count = 1; set(v) { if (v != field) { field = v; invalidate(); wake() } }
    var current = 0; set(v) { if (v != field) { field = v; glide(); wake() } }
    /** Where the pill is, which is between two pages while it moves. */
    private var at = 0f
    private var move: android.animation.ValueAnimator? = null
    private fun glide() {
        move?.cancel(); move = null
        if (!isAttachedToWindow) { at = current.toFloat(); invalidate(); return }
        move = android.animation.ValueAnimator.ofFloat(at, current.toFloat()).apply {
            duration = 300; interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { at = it.animatedValue as Float; invalidate() }; start()
        }
    }
    /** Fade out a moment after the last page turn. */
    var fades = false
    var stay = 2000L
    private val rest = Runnable { animate().alpha(0f).setDuration(400).start() }
    fun wake() {
        if (!fades) return
        removeCallbacks(rest); animate().cancel(); alpha = 1f
        if (isAttachedToWindow) postDelayed(rest, stay)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); wake() }
    override fun onDetachedFromWindow() { removeCallbacks(rest); move?.end(); super.onDetachedFromWindow() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mix = android.animation.ArgbEvaluator()
    override fun onDraw(cv: Canvas) {
        if (count < 2) return
        val small = height < dp(12)
        val dot = dp(if (small) 5 else 7).toFloat(); val pill = dp(if (small) 14 else 20).toFloat(); val gap = dp(if (small) 4 else 6).toFloat()
        var x = (width - dot * (count - 1) - pill - gap * (count - 1)) / 2f; val y = (height - dot) / 2f
        for (i in 0 until count) {
            val on = (1 - kotlin.math.abs(i - at)).coerceIn(0f, 1f); val w = dot + (pill - dot) * on
            p.color = mix.evaluate(on, rgb and 0xFFFFFF or (0x73 shl 24), accent or (0xFF shl 24)) as Int
            cv.drawRoundRect(x, y, x + w, y + dot, dot / 2, dot / 2, p)
            x += w + gap
        }
    }
}

/**
 * Columns and rows for [n] apps in an enlarged folder [w] by [h] dp: whichever way makes the icons biggest,
 * or as many as fit when there are too many.
 */
fun folderGrid(n: Int, w: Float, h: Float): Pair<Int, Int> {
    val least = 36f
    val mc = (w / least).toInt().coerceAtLeast(1); val mr = (h / least).toInt().coerceAtLeast(1)
    return (1..mc).map { it to (n + it - 1) / it }.filter { it.second in 1..mr }.maxByOrNull { (c, r) -> minOf(w / c, h / r) } ?: (mc to mr)
}

/** A folder larger than one cell. Its apps open straight from the tile; anywhere else opens the folder. */
@SuppressLint("ViewConstructor")
class FolderTile(c: Context, private val keys: List<String>, private val maxIcon: Int, around: Int, inside: Int, private val app: (AppInfo, IconView) -> Unit, private val more: (View) -> Unit) : ViewGroup(c) {
    companion object {
        fun color(c: Context) = Palette(c).raised and 0xFFFFFF or (0x8C shl 24)
        /** The space this phone leaves around widgets, so folders line up with them, and [more] dp on every side. */
        fun space(c: Context, more: Int): android.graphics.Rect =
            android.appwidget.AppWidgetHostView.getDefaultPaddingForWidget(c, android.content.ComponentName(c, HomeActivity::class.java), null).apply {
                val m = c.dp(more)
                set((left + m).coerceAtLeast(0), (top + m).coerceAtLeast(0), (right + m).coerceAtLeast(0), (bottom + m).coerceAtLeast(0))
            }
    }
    private var cols = 1; private var rows = 1
    private var made: Pair<Int, Int>? = null
    private val edge = space(c, around)
    private val pad = edge.let { val m = dp(inside); android.graphics.Rect(it.left + m, it.top + m, it.right + m, it.bottom + m) }

    init { background = android.graphics.drawable.InsetDrawable(rounded(color(c), dp(26).toFloat()), edge.left, edge.top, edge.right, edge.bottom) }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
        setMeasuredDimension(w, h)
        val d = resources.displayMetrics.density
        val iw = (w - pad.left - pad.right).coerceAtLeast(1); val ih = (h - pad.top - pad.bottom).coerceAtLeast(1)
        val apps = keys.mapNotNull { Apps[it] }
        val g = folderGrid(apps.size, iw / d, ih / d)
        if (g != made) {
            made = g; cols = g.first; rows = g.second
            removeAllViewsInLayout()
            val room = cols * rows
            val shown = if (apps.size > room) apps.take(room - 1) else apps
            fun icon() = IconView(context, maxIcon, false, true)
            shown.forEach { a -> addViewInLayout(icon().apply { bind(a.label, a.icon, listOf(a), true); app(a, this) }, -1, LayoutParams(-1, -1)) }
            // The last place holds a small preview of the apps there was no room for.
            if (apps.size > room) addViewInLayout(icon().apply {
                val rest = apps.drop(room - 1)
                bind("${rest.size} more", folderBitmap(context, rest.map { it.key }), rest); more(this)
            }, -1, LayoutParams(-1, -1))
        }
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(iw / cols, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ih / rows, MeasureSpec.EXACTLY))
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = (r - l - pad.left - pad.right).coerceAtLeast(1) / cols; val h = (b - t - pad.top - pad.bottom).coerceAtLeast(1) / rows
        for (i in 0 until childCount) { val x = pad.left + i % cols * w; val y = pad.top + i / cols * h; getChildAt(i).layout(x, y, x + w, y + h) }
    }
}

/** A folder's preview: up to four mini icons on a rounded tile. */
fun folderBitmap(c: Context, keys: List<String>, tile: Boolean = true): Bitmap {
    val s = c.dp(60)
    val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
    val cv = Canvas(b)
    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    p.color = Palette(c).raised; p.alpha = 215
    if (tile) cv.drawRoundRect(1f, 1f, s - 1f, s - 1f, s * 0.32f, s * 0.32f, p)
    p.alpha = 255
    val m = s * if (tile) 0.36f else 0.42f; val pad = s * if (tile) 0.12f else 0.05f; val gap = s * if (tile) 0.04f else 0.06f
    keys.mapNotNull { Apps[it] }.take(4).forEachIndexed { i, a ->
        val x = pad + (i % 2) * (m + gap); val y = pad + (i / 2) * (m + gap)
        cv.drawBitmap(a.icon, null, RectF(x, y, x + m, y + m), p)
    }
    return b
}

/** Rounded vertical list of actions, used for long-press menus on home and in the taskbar. */
fun menuView(c: Context, rows: List<Pair<String, () -> Unit>>): LinearLayout {
    val pal = Palette(c)
    return LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(pal.raised, c.dp(22).toFloat())
        elevation = c.dp(6).toFloat()
        setPadding(0, c.dp(8), 0, c.dp(8))
        minimumWidth = c.dp(200)
        rows.forEach { (label, action) ->
            addView(TextView(c).apply {
                text = label; setTextColor(pal.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(c.dp(20), c.dp(12), c.dp(20), c.dp(12))
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = c.dp(280)
                val tv = TypedValue()
                c.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                if (tv.resourceId != 0) setBackgroundResource(tv.resourceId)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }
}
