package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * The sliders under the home screen while it is being resized. In a window of its own, because some changes build
 * the home screen anew and would take a slider away from under the finger.
 */
@SuppressLint("SetTextI18n")
class Resize(
    private val a: Activity,
    /** A slider moved. True when only the empty space changed. */
    private val onChange: (Boolean) -> Unit,
    /** How many pixels the panel takes from the bottom. */
    private val onHeight: (Int) -> Unit,
    private val onDone: () -> Unit,
) {
    private class Knob(val name: String, val key: String, val def: () -> Int, val min: Int, val max: Int, val by: Int, val unit: String, val space: Boolean)

    private val p = Prefs.of(a)
    private val pal = Palette(a)
    private val screen = if (a.isInner) "inner" else "cover"
    private val knobs = listOf(
        Knob("Size", "scale_$screen", { Prefs.defScale(screen) }, 70, 100, 5, "%", false),
        Knob("Icons", "icon_scale", { 100 }, 60, 140, 5, "%", false),
    ) + listOf(Triple("side", "Sides", if (a.isInner) 160 else 80), Triple("top", "Top", 200), Triple("bottom", "Bottom", 120)).map { (at, name, most) ->
        Knob(name, Prefs.edgeKey(a, at), { Prefs.usualEdge(a, at) }, 0, most, 2, " dp", true)
    }
    /** To go back to. Null was never set. */
    private val before = knobs.associate { it.key to if (p.contains(it.key)) p.getInt(it.key, 0) else null }
    private var now = knobs[0]
    private val dialog = Dialog(a, android.R.style.Theme_DeviceDefault_DayNight)
    private val chips = LinearLayout(a)
    private val value = text("", 15f, pal.accent)
    private val bar = SeekBar(a)

    private fun text(s: String, size: Float, color: Int) = TextView(a).apply { text = s; textSize = size; setTextColor(color) }
    private fun button(s: String, strong: Boolean, go: () -> Unit) = text(s, 15f, if (strong) pal.surface else pal.accent).apply {
        gravity = Gravity.CENTER; setPadding(a.dp(18), 0, a.dp(18), 0); setOnClickListener { go() }
        if (strong) background = rounded(pal.accent, a.dp(22).toFloat())
    }

    fun show() {
        val panel = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(pal.surface, a.dp(28).toFloat()); setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(12))
            addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(bar, LinearLayout.LayoutParams(0, a.dp(48), 1f))
                addView(value.apply { gravity = Gravity.END }, LinearLayout.LayoutParams(a.dp(58), -2).apply { marginEnd = a.dp(8) })
            })
            addView(LinearLayout(a).apply {
                addView(button("Cancel", false) { cancel() }, LinearLayout.LayoutParams(-2, a.dp(44)))
                addView(button("Reset", false) { p.edit().remove(now.key).apply(); pick(now); onChange(now.space) }, LinearLayout.LayoutParams(-2, a.dp(44)))
                addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
                addView(button("Confirm", true) { close() }, LinearLayout.LayoutParams(-2, a.dp(44)))
            })
        }
        bar.apply {
            progressTintList = ColorStateList.valueOf(pal.accent); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, n: Int, user: Boolean) {
                    val v = now.min + n * now.by
                    value.text = "$v${now.unit}"
                    if (user) { p.edit().putInt(now.key, v).apply(); onChange(now.space) }
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(panel, LinearLayout.LayoutParams(minOf(a.resources.displayMetrics.widthPixels - a.dp(16), a.dp(560)), -2).apply { bottomMargin = a.dp(8) })
            setOnApplyWindowInsetsListener { v, wi -> v.setPadding(0, 0, 0, wi.getInsets(WindowInsets.Type.systemBars()).bottom); WindowInsets.CONSUMED }
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> onHeight(v.height) }
        })
        dialog.window!!.apply {
            setDecorFitsSystemWindows(false); setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setLayout(-1, -2); setGravity(Gravity.BOTTOM)
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { cancel() }
        pick(now); dialog.show()
    }

    private fun pick(k: Knob) {
        now = k
        chips.removeAllViews()
        knobs.forEach { o ->
            chips.addView(text(o.name, 14f, if (o === k) pal.surface else pal.text).apply {
                background = rounded(if (o === k) pal.accent else pal.raised, a.dp(19).toFloat()); setPadding(a.dp(15), a.dp(9), a.dp(15), a.dp(9))
                isSelected = o === k; setOnClickListener { pick(o) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = a.dp(6) })
        }
        val v = p.getInt(k.key, k.def())
        bar.contentDescription = k.name
        bar.max = (k.max - k.min) / k.by; bar.progress = (v - k.min) / k.by
        value.text = "$v${k.unit}"
    }

    private fun cancel() {
        p.edit().apply { before.forEach { (k, v) -> if (v == null) remove(k) else putInt(k, v) } }.apply()
        close()
    }
    /** Keeps the changes and goes back to the settings. */
    private fun close() { drop(); onDone() }
    /** Keeps the changes and only goes away, when the phone is folded or left. */
    fun drop() { dialog.setOnCancelListener(null); runCatching { dialog.dismiss() } }
}
