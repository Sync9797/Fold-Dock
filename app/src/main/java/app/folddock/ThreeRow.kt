package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs

/**
 * Three apps, two of them on screen. The first stays on the left. The other two take turns on the right: the one that waits is a
 * tab at the edge, and tapping that swaps them. No app ever changes sides, as Android keeps an open app in the half it is in.
 * Works with any phone's split screen of two.
 */
object ThreeRow {
    const val WAY = "row"
    const val KEY = "third_app"
    fun on(c: Context) = Prefs.of(c).getBoolean(KEY, true)
    fun isRow(i: Item) = i.way == WAY && i.apps.size == 3

    /** [i]'s first two apps split, and the third waiting. */
    fun open(c: Context, i: Item) {
        val l = i.apps.mapNotNull { Apps[it] }
        if (l.size == 3) Apps.launchSplit(c, l[0], l[1], SplitActivity.RIGHT, of = i)
    }
    /** The same three with the last two swapped. */
    fun turn(i: Item) = Item(Item.PAIR, title = i.title, apps = mutableListOf(i.apps[0], i.apps[2], i.apps[1])).apply { way = WAY }
}

/** The tab, in a window of its own. [wm] is the taskbar's. */
@SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
class RowTab(private val ctx: Context, private val wm: WindowManager, val item: Item, private val go: () -> Unit, private val menu: (RowTab) -> Unit) {
    val app = Apps[item.apps[2]]
    private val main = Handler(Looper.getMainLooper())
    private val pal = Palette(ctx)
    private val high = ctx.dp(92)
    private val room = wm.maximumWindowMetrics.bounds.height() - high
    private val lp = LayoutParams(ctx.dp(34), high, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.RIGHT
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; fitInsetsTypes = 0
        title = "FoldDock row"; y = (Prefs.of(ctx).getFloat("row_tab_y", 0.5f) * room).toInt()
    }
    /** Where the menu goes. */
    val middle get() = lp.y + high / 2

    private val view = object : FrameLayout(ctx) {
        // Swiping it in mustn't go back.
        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(c, l, t, r, b); systemGestureExclusionRects = listOf(Rect(0, 0, width, height)) }
    }.apply {
        val r = ctx.dp(16).toFloat()
        addView(FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(pal.surface); setStroke(ctx.dp(1), pal.faint)
                cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) }
            addView(ImageView(ctx).apply { setImageBitmap(app?.icon) }, FrameLayout.LayoutParams(ctx.dp(24), ctx.dp(24), Gravity.CENTER))
        }, FrameLayout.LayoutParams(ctx.dp(30), -1, Gravity.RIGHT))
        contentDescription = "${app?.label}, the third app. Tap to swap it in, hold for more"
        setOnClickListener { tapped() }; setOnLongClickListener { menu(this@RowTab); true }
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var x = 0f; var y0 = 0f; var from = 0; var moved = false; var done = false
        val hold = Runnable { done = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); menu(this@RowTab) }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.rawX; y0 = e.rawY; from = lp.y; moved = false; done = false; main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong()) }
                MotionEvent.ACTION_MOVE -> if (!done) {
                    val dx = x - e.rawX; val dy = e.rawY - y0
                    if (!moved && dx > ctx.dp(24) && dx > abs(dy)) { done = true; main.removeCallbacks(hold); tapped() }
                    // Up and down puts it where it is in nobody's way.
                    else if (moved || abs(dy) > slop) { moved = true; main.removeCallbacks(hold); lp.y = (from + dy).toInt().coerceIn(ctx.dp(24), room - ctx.dp(24)); runCatching { wm.updateViewLayout(this, lp) } }
                }
                MotionEvent.ACTION_UP -> { main.removeCallbacks(hold); if (moved) Prefs.of(ctx).edit().putFloat("row_tab_y", lp.y / room.toFloat()).apply() else if (!done) tapped() }
                MotionEvent.ACTION_CANCEL -> main.removeCallbacks(hold)
            }
            true
        }
    }
    private fun tapped() { view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); go() }

    fun show(): Boolean {
        val ok = runCatching { wm.addView(view, lp) }.isSuccess
        view.translationX = ctx.dp(34).toFloat(); view.animate().translationX(0f).setDuration(220).start()
        return ok
    }
    fun hide() { main.removeCallbacksAndMessages(null); runCatching { wm.removeViewImmediate(view) } }
}
