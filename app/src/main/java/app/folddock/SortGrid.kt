package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ScrollView

/** The apps of an open folder. While one is dragged over it, the others move aside to make room. */
@SuppressLint("ViewConstructor")
class SortGrid(c: Context, private val cols: Int) : GridLayout(c) {
    /** The apps in the order they show. */
    val keys = ArrayList<String>()
    private val views = LinkedHashMap<String, View>()
    /** What a finger may roam over before it counts as leaving the folder. */
    var card: View? = null
    private val cw = dp(78); private val ch = dp(98)
    private var lifted: View? = null

    init { columnCount = cols }

    fun add(key: String, v: View) { keys += key; views[key] = v; addView(v, ViewGroup.LayoutParams(cw, ch)) }

    fun lift(key: String) { lifted = views[key]?.apply { alpha = 0.25f } }
    fun settle() { lifted?.alpha = 1f; lifted = null }

    /** Whether this place on the screen is on the folder, or as good as. */
    fun holds(x: Float, y: Float): Boolean {
        val v = card ?: this; val a = IntArray(2).also { v.getLocationOnScreen(it) }; val m = dp(12)
        return x > a[0] - m && x < a[0] + v.width + m && y > a[1] - m && y < a[1] + v.height + m
    }

    /** Moves [key] to the cell under this place on the screen. */
    fun move(key: String, x: Float, y: Float) {
        (parent as? ScrollView)?.let { s ->
            val top = IntArray(2).also { s.getLocationOnScreen(it) }[1]
            if (y < top + dp(30)) s.scrollBy(0, -dp(12)) else if (y > top + s.height - dp(30)) s.scrollBy(0, dp(12))
        }
        val a = IntArray(2).also { getLocationOnScreen(it) }
        val col = ((x - a[0]) / cw).toInt().coerceIn(0, cols - 1); val row = ((y - a[1]) / ch).toInt().coerceAtLeast(0)
        val to = (row * cols + col).coerceIn(0, keys.lastIndex)
        val from = keys.indexOf(key)
        if (from < 0 || from == to) return
        keys.add(to, keys.removeAt(from))
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        // Views keep their own cells and are only shifted, so nothing has to be laid out again mid-drag.
        views.entries.forEachIndexed { home, (k, v) ->
            val at = keys.indexOf(k)
            v.animate().translationX((at % cols - home % cols) * cw.toFloat()).translationY((at / cols - home / cols) * ch.toFloat()).setDuration(160).start()
        }
    }
}
