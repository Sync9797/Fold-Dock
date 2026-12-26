package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.style.BulletSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Says what has changed, once after each update, however the update was installed. The notes come with the app, so this works offline. */
@SuppressLint("SetTextI18n")
object WhatsNew {
    private class Notes(val version: String, val lines: List<String>)

    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
    /** Nothing more to say until the app restarts, which an update makes it do. */
    private var done = false
    private var up: Dialog? = null
    private var since = 0L
    private var on: Activity? = null

    /** Newest first. */
    private fun all(c: Context): List<Notes> = c.assets.open("changes.md").bufferedReader().use { it.readText() }
        .split(Regex("^## ", RegexOption.MULTILINE)).drop(1).map { s ->
            Notes(s.lineSequence().first().trim(), s.lineSequence().drop(1).filter { it.startsWith("- ") }.map { it.drop(2).trim() }.toList())
        }

    /** Shows the changes since the version last used, if there are any. */
    fun maybe(a: Activity) {
        if (done || on === a && up?.isShowing == true) return
        val now = Updater.version(a); val seen = prefs(a).getString("seen", null)
        val news = if (seen == now) emptyList() else runCatching {
            if (seen != null) all(a).filter { Updater.newer(it.version, seen) && !Updater.newer(it.version, now) }
            // Either new here, or updated from a version that didn't keep track.
            else if (a.packageManager.getPackageInfo(a.packageName, 0).run { lastUpdateTime > firstInstallTime }) all(a).filter { it.version == now }
            else emptyList()
        }.getOrDefault(emptyList())
        if (news.isEmpty()) { read(a); return }
        open(a, "FoldDock was updated", news)
    }

    /** This version's changes, for the settings. */
    fun show(a: Activity) = open(a, "What's new", all(a).filter { it.version == Updater.version(a) })

    /** True if it was open here. Marked as read at once, as the home screen resumes before the dialog reports that it closed. */
    fun close(a: Activity): Boolean {
        val d = up
        if (on !== a || d?.isShowing != true) return false
        // An update often ends with the home screen starting twice. That mustn't take this away unread.
        if (android.os.SystemClock.uptimeMillis() - since > 2000) { read(a); d.dismiss() }
        return true
    }

    private fun read(c: Context) { done = true; prefs(c).edit().putString("seen", Updater.version(c)).apply() }
    /** Takes it away without counting it as read. */
    private fun drop() { up?.run { setOnDismissListener(null); dismiss() }; up = null; on = null }

    private fun open(a: Activity, title: String, news: List<Notes>) {
        drop()
        val pal = Palette(a)
        fun text(s: CharSequence, size: Float, color: Int) = TextView(a).apply { text = s; textSize = size; setTextColor(color) }
        val d = Dialog(a, android.R.style.Theme_DeviceDefault_DayNight)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val list = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            news.forEachIndexed { n, v ->
                if (news.size > 1) addView(text(v.version, 14f, pal.accent).apply { typeface = Typeface.DEFAULT_BOLD; setPadding(0, a.dp(if (n == 0) 0 else 10), 0, a.dp(8)) })
                v.lines.forEach { l ->
                    addView(text(SpannableString(l).apply { setSpan(BulletSpan(a.dp(10), pal.accent, a.dp(3)), 0, length, 0) }, 15f, pal.text)
                        .apply { setLineSpacing(0f, 1.1f); setPadding(0, 0, 0, a.dp(12)) })
                }
            }
        }
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = rounded(pal.surface, a.dp(28).toFloat()); setPadding(a.dp(24), a.dp(22), a.dp(24), a.dp(12))
            addView(text(title, 20f, pal.text))
            addView(text(if (news.size > 1) "Now version ${news[0].version}" else "Version ${news[0].version}", 14f, pal.faint).apply { setPadding(0, a.dp(4), 0, a.dp(16)) })
            addView(ScrollView(a).apply { addView(list); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(a.dp(24)) }, LinearLayout.LayoutParams(-1, -2, 1f))
            addView(text("OK", 16f, pal.accent).apply { setPadding(a.dp(18), a.dp(12), a.dp(6), a.dp(12)); setOnClickListener { d.dismiss() } }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        }
        // Measured rather than fixed, so it still fits after folding.
        d.setContentView(object : FrameLayout(a) {
            override fun onMeasure(w: Int, h: Int) {
                val side = maxOf(a.dp(20), (MeasureSpec.getSize(w) - a.dp(440)) / 2)
                setPadding(side, a.dp(56), side, a.dp(56)); super.onMeasure(w, h)
            }
        }.apply { setOnClickListener { d.dismiss() }; addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) })
        d.window?.run {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); setDimAmount(0.45f)
        }
        val watch = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(x: Activity) { if (on === a) drop(); a.unregisterActivityLifecycleCallbacks(this) }
            override fun onActivityCreated(x: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(x: Activity) = Unit
            override fun onActivityResumed(x: Activity) = Unit
            override fun onActivityPaused(x: Activity) = Unit
            override fun onActivityStopped(x: Activity) = Unit
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) = Unit
        }
        a.registerActivityLifecycleCallbacks(watch)
        d.setOnDismissListener { read(a); a.unregisterActivityLifecycleCallbacks(watch); if (up === d) { up = null; on = null } }
        up = d; on = a
        since = android.os.SystemClock.uptimeMillis()
        d.show()
    }
}
