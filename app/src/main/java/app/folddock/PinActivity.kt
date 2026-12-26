package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.ceil

/** Answers another app's "add this to the home screen", for a widget or a shortcut, after asking. */
@SuppressLint("SetTextI18n")
class PinActivity : Activity() {
    private var request: LauncherApps.PinItemRequest? = null
    private lateinit var info: AppWidgetProviderInfo
    /** Set when it is a shortcut. */
    private var short: android.content.pm.ShortcutInfo? = null
    private val host by lazy { Widgets.host(this) }
    private var id = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val r = getSystemService(LauncherApps::class.java).getPinItemRequest(intent)
        val i = r?.getAppWidgetProviderInfo(this)
        val s = r?.takeIf { it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }?.shortcutInfo
        if (r == null || !r.isValid || i == null && s == null) { finish(); return }
        request = r; if (i != null) info = i; short = s; id = b?.getInt("id") ?: 0
        Apps.start(this)

        val pal = Palette(this)
        fun text(s: String, size: Float, color: Int) = TextView(this).apply { text = s; textSize = size; setTextColor(color) }
        val sub = if (s != null) runCatching { packageManager.getApplicationInfo(s.`package`, 0).loadLabel(packageManager) }.getOrDefault("").let { "${Pins.label(s)} · $it" }
            else span().let { (w, h) -> "${info.loadLabel(packageManager)} · $w × $h" }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true
            background = rounded(pal.surface, dp(28).toFloat()); setPadding(dp(24), dp(22), dp(24), dp(14))
            addView(text("Add to Home screen?", 20f, pal.text))
            addView(text(sub, 14f, pal.faint).apply { setPadding(0, dp(4), 0, dp(14)) })
            addView(FrameLayout(context).apply {
                background = rounded(pal.raised, dp(20).toFloat()); setPadding(dp(14), dp(14), dp(14), dp(14))
                // The app may send a picture of exactly this widget; otherwise use its general one.
                val live = r.extras?.let { e -> @Suppress("DEPRECATION") e.getParcelable<android.widget.RemoteViews>(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW) }
                    ?.let { v -> runCatching { v.apply(applicationContext, this) }.getOrNull() }
                if (s != null) addView(ImageView(context).apply {
                    setImageDrawable(runCatching { context.getSystemService(LauncherApps::class.java).getShortcutIconDrawable(s, resources.displayMetrics.densityDpi) }.getOrNull()
                        ?: runCatching { packageManager.getApplicationIcon(s.`package`) }.getOrNull())
                }, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
                else addView(live ?: ImageView(context).apply {
                    setImageDrawable(runCatching { info.loadPreviewImage(context, 0) ?: info.loadIcon(context, 0) }.getOrNull())
                }, FrameLayout.LayoutParams(-1, dp(150), Gravity.CENTER))
            })
            addView(LinearLayout(context).apply {
                gravity = Gravity.END; setPadding(0, dp(12), 0, 0)
                addView(text("Cancel", 16f, pal.accent).apply { setPadding(dp(18), dp(12), dp(18), dp(12)); setOnClickListener { finish() } })
                addView(text("Add", 16f, pal.accent).apply { setPadding(dp(18), dp(12), dp(6), dp(12)); setOnClickListener { isEnabled = false; if (short != null) placeShortcut() else bind() } })
            })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0x80000000.toInt()); setOnClickListener { finish() }
            addView(card, FrameLayout.LayoutParams(minOf(dp(380), resources.displayMetrics.widthPixels - dp(32)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        })
    }

    private fun placeShortcut() {
        val l = Layout(this)
        if (l.isNew) l.seed()
        val ok = Pins.place(this, short!!, l, 0) { request!!.accept() }
        Toast.makeText(this, if (ok) "Added to your home screen" else "That request has expired. Try again from the app", if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("id", id) }

    private fun span(): Pair<Int, Int> {
        val m = resources.displayMetrics
        val cols = Prefs.cols(this); val rows = Prefs.rows(this)
        // The grid shares the screen with the date, search bar and dock.
        return ceil(info.minWidth * cols * Prefs.span(this) / m.widthPixels.toFloat()).toInt().coerceIn(1, cols) to
            ceil(info.minHeight * rows / (m.heightPixels * 0.68f)).toInt().coerceIn(1, rows)
    }

    private fun bind() {
        id = host.allocateAppWidgetId()
        if (AppWidgetManager.getInstance(this).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)) place()
        else @Suppress("DEPRECATION") startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, d: Intent?) {
        if (id == 0) return
        if (res == RESULT_OK) place() else { host.deleteAppWidgetId(id); finish() }
    }

    /** The app that asked sets the widget up itself, so its own settings screen isn't opened here. Configure is in the widget's menu. */
    private fun place() {
        val ok = runCatching { request!!.accept(Bundle().apply { putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id) }) }.getOrDefault(false)
        if (!ok) {
            host.deleteAppWidgetId(id)
            Toast.makeText(this, "That request has expired. Try again from the app", Toast.LENGTH_LONG).show()
        } else {
            val l = Layout(this)
            if (l.isNew) l.seed()
            val (w, h) = span()
            l.placeAnywhere(Item(Item.WIDGET, w = w, h = h, widget = id))
            // The home screen notices the change when it next shows.
            l.save()
            Toast.makeText(this, "Added to your home screen", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
