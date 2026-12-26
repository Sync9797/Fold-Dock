package app.folddock

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.view.View

/**
 * One UI's own blur. Samsung turns Android's window blur off and gives apps this instead, which only exists on its
 * phones and isn't documented, so it is looked up by name. Anything missing means no blur, never a crash.
 */
@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
object Glass {
    /** Blurs what is behind the window. */
    private const val WINDOW = 0
    private val info by lazy { runCatching { Class.forName("android.view.SemBlurInfo") }.getOrNull() }
    private val builder by lazy { runCatching { Class.forName("android.view.SemBlurInfo\$Builder") }.getOrNull() }
    private val set by lazy { runCatching { View::class.java.getDeclaredMethod("hidden_semSetBlurInfo", info!!).apply { isAccessible = true } }.getOrNull() }

    /** Samsung's accessibility switch for less see-through menus. */
    private fun reduced(c: Context) = runCatching {
        val name = Settings.System::class.java.getDeclaredMethod("hidden_SEM_ACCESSIBILITY_REDUCE_TRANSPARENCY").apply { isAccessible = true }.invoke(null) as String
        Settings.System.getInt(c.contentResolver, name, 0) == 1
    }.getOrDefault(false)

    fun here(c: Context) = builder != null && set != null && !reduced(c)

    /** Puts blur behind [v], tinted with [color]. False when this phone can't. */
    fun put(v: View, strength: Int, color: Int, corner: Float): Boolean = here(v.context) && strength > 0 && runCatching {
        val b = builder!!.getConstructor(Integer.TYPE).newInstance(WINDOW)
        fun call(name: String, type: Class<*>, value: Any) = builder!!.getDeclaredMethod(name, type).apply { isAccessible = true }.invoke(b, value)
        call("hidden_setRadius", Integer.TYPE, strength)
        call("hidden_setBackgroundColor", Integer.TYPE, color)
        call("hidden_setBackgroundCornerRadius", java.lang.Float.TYPE, corner)
        set!!.invoke(v, builder!!.getDeclaredMethod("hidden_build").apply { isAccessible = true }.invoke(b))
        true
    }.getOrDefault(false)
}
