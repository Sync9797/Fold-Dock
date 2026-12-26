package app.folddock

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** What holding an empty spot on the home screen opens: every page as a card, and the way into everything else. */
@SuppressLint("ViewConstructor", "SetTextI18n")
class HomeEdit(
    c: Context, private val cells: Layout, private var at: Int,
    /** The widget as last drawn on its page, if it has been. */
    private val live: (Int) -> View?,
    private val shape: () -> Pair<Int, Int>,
    /** How much enlarged folders are shrunk on the real page. */
    private val shrink: () -> Float,
    private val onOpen: (Int) -> Unit, private val onSwap: (Int, Int) -> Unit, private val onRemove: (Int) -> Unit, private val onAdd: () -> Unit,
    private val onClose: () -> Unit, actions: List<Act>,
) : LinearLayout(c) {
    private val strip = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
    /** Comes to rest on a card, and a flick goes one card along. */
    private inner class Cards(c: Context) : HorizontalScrollView(c) {
        private var flung = false
        fun near() = (0 until strip.childCount).minByOrNull { val v = strip.getChildAt(it); kotlin.math.abs((v.left + v.right) / 2 - scrollX - width / 2) } ?: 0
        fun to(i: Int) = strip.getChildAt(i.coerceIn(0, strip.childCount - 1))?.let { smoothScrollTo((it.left + it.right - width) / 2, 0) }
        private var start = 0
        override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean { if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) start = near(); return super.onInterceptTouchEvent(e) }
        override fun fling(v: Int) { flung = true; to(start + if (v > 0) 1 else -1) }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) start = near()
            flung = false
            val r = super.onTouchEvent(e)
            if ((e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) && !flung) to(near())
            return r
        }
    }
    /** Goes to the page in the middle. */
    fun openNear() = onOpen(scroll.near().coerceAtMost(cells.pages - 1))
    /** What grows and shrinks as this opens and closes. */
    val zoom: View get() = scroll
    private val scroll = Cards(c).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; addView(strip); isFillViewport = true }
    private val dots = PageDots(c)

    init {
        orientation = VERTICAL; isClickable = true; setBackgroundColor(0x4D000000); setOnClickListener { onClose() }
        addView(scroll, LayoutParams(-1, 0, 1f))
        addView(dots, LayoutParams(-1, dp(24)))
        addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER
            actions.forEach { a ->
                addView(LinearLayout(c).apply {
                    orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = a.name; setOnClickListener { a.go() }
                    addView(ImageView(c).apply { setImageResource(a.icon); setColorFilter(-1) }, LayoutParams(dp(28), dp(28)))
                    addView(TextView(c).apply { text = a.name; textSize = 13f; setTextColor(-1); gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                }, LayoutParams(if (c.isInner) dp(130) else 0, -2, if (c.isInner) 0f else 1f))
            }
        }, LayoutParams(-1, -2).apply { topMargin = dp(18); bottomMargin = dp(26) })
        // A card's position decides which dot is lit.
        scroll.setOnScrollChangeListener { _, x, _, _, _ ->
            val mid = x + scroll.width / 2
            dots.current = (0 until strip.childCount).minByOrNull { val v = strip.getChildAt(it); kotlin.math.abs((v.left + v.right) / 2 - mid) } ?: 0
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { fill() } }

    fun fill() {
        val (gw, gh) = shape()
        if (scroll.height == 0 || gw == 0 || gh == 0) return
        val room = scroll.height - dp(56 + 40)
        val k = minOf(room / gh.toFloat(), scroll.width * (if (context.isInner) 0.46f else 0.68f) / gw)
        val w = (gw * k).toInt(); val h = (gh * k).toInt(); val n = cells.pages; val free = !Prefs.locked(context)
        at = at.coerceIn(0, n - 1)
        strip.removeAllViews()
        val side = ((scroll.width - w) / 2 - dp(10)).coerceAtLeast(0)
        strip.setPadding(side, 0, side, 0)
        for (p in 0 until n) strip.addView(LinearLayout(context).apply {
            orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                fun b(icon: Int, turn: Float, name: String, ok: Boolean, go: () -> Unit) = addView(ImageView(context).apply {
                    setImageResource(icon); setColorFilter(-1); rotation = turn; contentDescription = name; setPadding(dp(12), dp(12), dp(12), dp(12))
                    visibility = if (ok && free) View.VISIBLE else View.INVISIBLE; setOnClickListener { go() }
                }, LayoutParams(dp(48), dp(48)))
                b(R.drawable.set_up, -90f, "Move page ${p + 1} left", p > 0) { at = p - 1; onSwap(p, p - 1); fill() }
                val home = p == cells.home
                b(if (home) R.drawable.act_home_on else R.drawable.act_home, 0f, if (home) "Page ${p + 1} is the default" else "Make page ${p + 1} the default", true) { at = p; cells.home = p; fill() }
                getChildAt(childCount - 1).apply { alpha = if (home) 1f else 0.55f; if (home) visibility = View.VISIBLE; isClickable = free && !home }
                b(R.drawable.act_trash, 0f, "Remove page ${p + 1}", cells.items.any { it.page == p }) { ask(p) }
                b(R.drawable.set_up, 90f, "Move page ${p + 1} right", p < n - 1) { at = p + 1; onSwap(p, p + 1); fill() }
            }, LayoutParams(-1, dp(56)))
            addView(Card(p, gw, gh).apply { contentDescription = "Page ${p + 1}"; setOnClickListener { onOpen(p) } }, LayoutParams(w, h))
        }, LayoutParams(w, -2).apply { marginStart = dp(10); marginEnd = dp(10) })
        // One past the last page.
        if (free) strip.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(View(context), LayoutParams(-1, dp(56)))
            addView(FrameLayout(context).apply {
                background = rounded(0x33FFFFFF, dp(24).toFloat()); contentDescription = "Add a page"
                addView(ImageView(context).apply { setImageResource(R.drawable.act_plus); setColorFilter(-1) }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
                setOnClickListener { onAdd(); at = cells.pages - 1; fill() }
            }, LayoutParams(w, h))
        }, LayoutParams(w, -2).apply { marginStart = dp(10); marginEnd = dp(10) })
        dots.count = strip.childCount
        scroll.post { strip.getChildAt(at)?.let { scroll.scrollTo((it.left + it.right - scroll.width) / 2, 0) }; dots.current = at }
    }

    private fun ask(p: Int) {
        val n = cells.stacked(p).size
        if (n == 0) { onRemove(p); fill(); return }
        AlertDialog.Builder(context).setTitle("Remove page ${p + 1}?")
            .setMessage("${if (n == 1) "Its one icon or widget leaves" else "Its $n icons and widgets leave"} the home screen. The apps stay installed.")
            .setNegativeButton("Cancel", null).setPositiveButton("Remove") { _, _ -> onRemove(p); fill() }.show()
    }

    /** A picture of one page. [gw] and [gh] are the real page's size. */
    private inner class Card(val page: Int, val gw: Int, val gh: Int) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val views = cells.stacked(page).associateWith { i ->
            // Drawn through a Picture, which copes with widgets whose images live on the graphics chip.
            if (i.type != Item.WIDGET) null else live(i.widget)?.takeIf { it.width > 0 && it.height > 0 }?.let { v -> runCatching {
                val pic = Picture(); v.draw(pic.beginRecording(v.width, v.height)); pic.endRecording(); Bitmap.createBitmap(pic)
            }.getOrNull() }
        }
        /** An enlarged folder, the way [FolderTile] lays it out. */
        private fun folder(c: Canvas, i: Item, r: RectF, k: Float) {
            val d = resources.displayMetrics.density * k * shrink()
            val e = FolderTile.space(context, i.around); val s0 = k * shrink()
            r.set(r.left + e.left * s0, r.top + e.top * s0, r.right - e.right * s0, r.bottom - e.bottom * s0)
            p.color = FolderTile.color(context); c.drawRoundRect(r, 26 * d, 26 * d, p); p.color = -1
            r.inset(i.inside * d, i.inside * d)
            val apps = i.apps.mapNotNull { Apps[it] }
            val (cols, rows) = folderGrid(apps.size, r.width() / d, r.height() / d)
            val w = r.width() / cols; val h = r.height() / rows; val s = minOf(Prefs.tileIcon(context) * d, w - 4 * d, h - 2 * d)
            apps.take(cols * rows).forEachIndexed { n, a ->
                val x = r.left + (n % cols + 0.5f) * w; val y = r.top + (n / cols + 0.5f) * h
                val icon = if (n == cols * rows - 1 && apps.size > cols * rows) folderBitmap(context, apps.drop(n).map { it.key }) else a.icon
                c.drawBitmap(icon, null, RectF(x - s / 2, y - s / 2, x + s / 2, y + s / 2), p)
            }
        }

        override fun onDraw(c: Canvas) {
            p.color = 0x33FFFFFF
            val r0 = dp(24).toFloat(); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r0, r0, p)
            p.color = -1
            val k = width / gw.toFloat(); val cw = width / cells.cols.toFloat(); val ch = height / cells.rows.toFloat()
            for ((i, pic) in views) {
                val r = i.rect().let { RectF(it.left * cw, it.top * ch, it.right * cw, it.bottom * ch) }
                if (i.enlarged) { folder(c, i, r, k); continue }
                val icon = when (i.type) {
                    Item.FOLDER -> folderBitmap(context, i.apps, true)
                    Item.WIDGET -> null
                    Item.PAIR -> Pairs.icon(context, i)
                    else -> Apps[i.key]?.icon
                }
                if (pic != null) c.drawBitmap(pic, null, r, p)
                else if (icon != null) {
                    val s = minOf(dp(Prefs.homeIcon(context)) * k, cw * 0.9f, ch * 0.9f)
                    c.drawBitmap(icon, null, RectF(r.centerX() - s / 2, r.centerY() - s / 2, r.centerX() + s / 2, r.centerY() + s / 2), p)
                } else if (i.type == Item.WIDGET) { p.color = 0x40FFFFFF; r.inset(3f, 3f); c.drawRoundRect(r, r0 / 2, r0 / 2, p); p.color = -1 }
            }
        }
    }
}
