package app.folddock

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** Names and icons chosen for single apps. An icon is "pack:<package>/<drawable>" or "file:<name>". */
object Own {
    fun name(c: Context, key: String) = Prefs.of(c).getString("own_name_$key", null)
    fun icon(c: Context, key: String) = Prefs.of(c).getString("own_icon_$key", null)
    fun file(c: Context, name: String) = File(File(c.filesDir, "icons").apply { mkdirs() }, name)

    fun set(c: Context, key: String, name: String?, icon: String?) {
        icon(c, key)?.takeIf { it != icon && it.startsWith("file:") }?.let { file(c, it.drop(5)).delete() }
        Prefs.of(c).edit().putString("own_name_$key", name).putString("own_icon_$key", icon).apply()
        Apps.reload(c)
    }

    /** For something that is gone for good. */
    fun forget(c: Context, key: String) {
        icon(c, key)?.takeIf { it.startsWith("file:") }?.let { file(c, it.drop(5)).delete() }
        Prefs.of(c).edit().remove("own_name_$key").remove("own_icon_$key").apply()
    }

    /** Copies a picture in, cut square and small. */
    fun keep(c: Context, from: Uri): String? = runCatching {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, from)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width; val h = info.size.height; val k = 288f / minOf(w, h)
            val tw = (w * k).toInt().coerceAtLeast(288); val th = (h * k).toInt().coerceAtLeast(288)
            d.setTargetSize(tw, th)
            d.crop = android.graphics.Rect((tw - 288) / 2, (th - 288) / 2, (tw - 288) / 2 + 288, (th - 288) / 2 + 288)
        }
        val name = "${System.currentTimeMillis()}.png"
        file(c, name).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        "file:$name"
    }.getOrNull()
}

/** Renames one app or shortcut or gives it another icon. [onPhoto] asks for a picture, and [picked] gets the answer. */
@SuppressLint("SetTextI18n")
class AppEdit(private val a: Activity, private val app: AppInfo, private val onPhoto: () -> Unit) {
    private val pal = Palette(a)
    private var icon = Own.icon(a, app.key)
    private val face = ImageView(a).apply { setImageBitmap(app.icon) }
    private val name = EditText(a).apply {
        setText(app.label); isSingleLine = true; setSelection(text.length); contentDescription = "Name"
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
    }

    fun show() {
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(a.dp(22), a.dp(14), a.dp(22), 0)
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(face, LinearLayout.LayoutParams(a.dp(60), a.dp(60)).apply { marginEnd = a.dp(16) })
                addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            })
            fun link(s: String, go: () -> Unit) = addView(TextView(a).apply {
                text = s; textSize = 16f; setTextColor(pal.accent); setPadding(a.dp(4), a.dp(13), 0, a.dp(13)); setOnClickListener { go() }
            }, LinearLayout.LayoutParams(-1, -2))
            IconPack.installed(a).forEach { (pkg, label) -> link("Icon from $label") { fromPack(pkg, label) } }
            link("Icon from a picture") { onPhoto() }
            link("Original icon") { icon = null; face.setImageBitmap(IconFactory(a).original(app)) }
        }
        AlertDialog.Builder(a).setTitle(if (app.pin) "Edit shortcut" else "Edit app").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim()
                // Emptying the name brings the app's own one back.
                Own.set(a, app.key, if (n.isEmpty()) null else if (n == app.label) Own.name(a, app.key) else n, icon)
            }.show()
    }

    fun picked(uri: Uri) {
        val kept = Own.keep(a, uri)
        if (kept == null) { Toast.makeText(a, "Couldn't use that picture", Toast.LENGTH_SHORT).show(); return }
        choose(kept)
    }

    private fun choose(s: String) { icon = s; IconFactory(a).own(s)?.let { face.setImageBitmap(it) } }

    private fun fromPack(pkg: String, label: String) {
        val pack = IconPack.load(a, pkg) ?: return
        val all = pack.names
        // Start with whatever sounds like this app.
        var shown = all
        val d = Dialog(a, android.R.style.Theme_DeviceDefault_DayNight)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val grid = RecyclerView(a).apply { layoutManager = GridLayoutManager(a, if (a.isInner) 9 else 5) }
        val ad = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = shown.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(ImageView(a).apply {
                setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8)); layoutParams = RecyclerView.LayoutParams(-1, a.dp(72))
            }) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val n = shown[i]
                (h.itemView as ImageView).apply { setImageDrawable(pack.drawable(n)); contentDescription = n; setOnClickListener { choose("pack:$pkg/$n"); d.dismiss() } }
            }
        }
        grid.adapter = ad
        val find = EditText(a).apply {
            hint = "Search $label"; isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
                override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s.toString().trim().lowercase().replace(' ', '_')
                    shown = all.filter { q in it.lowercase() }; ad.notifyDataSetChanged()
                }
            })
        }
        d.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(pal.surface)
            addView(find, LinearLayout.LayoutParams(-1, a.dp(56)).apply { setMargins(a.dp(16), a.dp(8), a.dp(16), a.dp(8)) })
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        val guess = app.label.lowercase().replace(' ', '_')
        if (all.any { guess in it.lowercase() }) find.setText(app.label)
        d.show()
        val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        d.window?.insetsController?.setSystemBarsAppearance(if (a.isDark) 0 else light, light)
    }

    companion object {
        @Suppress("DEPRECATION")
        fun askPhoto(a: Activity, req: Int) = runCatching { a.startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES), req) }
    }
}
