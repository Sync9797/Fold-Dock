package app.folddock

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract.Contacts
import android.provider.Settings
import android.util.Log

/** Something besides an app that the app search came up with. */
class Find(val title: String, val sub: String, val icon: Drawable?, val go: (Context) -> Boolean)

/** Searches contacts, apps' shortcuts and the phone's settings, on the phone itself. Each can be turned off, and contacts start off. */
object Finds {
    fun settings(c: Context) = Prefs.of(c).getBoolean("find_settings", true)
    fun shortcuts(c: Context) = Prefs.of(c).getBoolean("find_shortcuts", true)
    fun mayRead(c: Context) = c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    fun contacts(c: Context) = Prefs.of(c).getBoolean("find_contacts", false) && mayRead(c)
    fun any(c: Context) = settings(c) || shortcuts(c) || contacts(c)

    /** How well [text] matches [q]: from its start, from the start of a word, or not at all. */
    private fun rank(text: String, q: String) = when {
        text.startsWith(q, true) -> 0
        text.contains(" $q", true) -> 1
        else -> 9
    }

    /** Best run away from the main thread. */
    fun look(c: Context, q: String): List<Find> {
        if (q.length < 2) return emptyList()
        fun part(name: String, on: Boolean, how: () -> List<Find>) = if (!on) emptyList() else
            runCatching(how).onFailure { Log.w("FoldDock", "search $name", it) }.getOrDefault(emptyList())
        val short = part("shortcuts", shortcuts(c)) { short(c, q) }
        // The phone's settings have shortcuts of their own.
        return part("contacts", contacts(c)) { people(c, q) } + short + part("settings", settings(c)) { phone(c, q) }.filter { s -> short.none { it.title.equals(s.title, true) } }
    }

    private fun people(c: Context, q: String): List<Find> {
        val out = ArrayList<Find>()
        val want = arrayOf(Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY, Contacts.PHOTO_THUMBNAIL_URI)
        c.contentResolver.query(Uri.withAppendedPath(Contacts.CONTENT_FILTER_URI, Uri.encode(q)), want, null, null, null)?.use { r ->
            while (r.moveToNext() && out.size < 3) {
                val at = Contacts.getLookupUri(r.getLong(0), r.getString(1) ?: continue) ?: ContentUris.withAppendedId(Contacts.CONTENT_URI, r.getLong(0))
                val face = r.getString(3)?.let { u -> runCatching { c.contentResolver.openInputStream(Uri.parse(u))?.use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull() }
                    ?.let { b -> androidx.core.graphics.drawable.RoundedBitmapDrawableFactory.create(c.resources, b).apply { isCircular = true } }
                out += Find(r.getString(2) ?: continue, "Contact", face ?: own(c, R.drawable.pick_person)) { it.open(Intent(Intent.ACTION_VIEW, at)) }
            }
        }
        return out
    }

    /** Read again after a while, as apps change theirs. */
    private var known: List<ShortcutInfo> = emptyList()
    private var knownAt = 0L
    private fun short(c: Context, q: String): List<Find> {
        val la = c.getSystemService(LauncherApps::class.java)
        if (!la.hasShortcutHostPermission()) return emptyList()
        if (knownAt == 0L || SystemClock.elapsedRealtime() - knownAt > 60_000) {
            val ask = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)
            known = la.profiles.flatMap { u -> runCatching { la.getShortcuts(ask, u) }.getOrNull().orEmpty() }.filter { it.isEnabled }.distinctBy { Triple(it.userHandle, it.`package`, it.id) }
            knownAt = SystemClock.elapsedRealtime()
        }
        // Those of hidden apps stay hidden too.
        val apps = Apps.visible(c)
        return known.map { it to minOf(rank(Pins.label(it), q), it.longLabel?.let { l -> rank(l.toString(), q) } ?: 9) }.filter { it.second < 9 }.sortedBy { it.second }
            .mapNotNull { (s, _) -> apps.firstOrNull { it.pkg == s.`package` && it.user == s.userHandle }?.let { s to it } }.take(4).map { (s, a) ->
                Find(Pins.label(s), a.label, runCatching { la.getShortcutIconDrawable(s, c.resources.displayMetrics.densityDpi) }.getOrNull() ?: android.graphics.drawable.BitmapDrawable(c.resources, a.icon)) {
                    runCatching { la.startShortcut(s, null, null) }.isSuccess
                }
            }
    }

    private fun Context.open(i: Intent) = runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    /** One of our own signs, in the circle settings use. */
    private fun own(c: Context, icon: Int): Drawable {
        val pal = Palette(c, Prefs.drawerDark(c)); val m = c.dp(8)
        return android.graphics.drawable.LayerDrawable(arrayOf(rounded(pal.iconBg, c.dp(18).toFloat()), c.getDrawable(icon)!!.mutate().apply { setTint(pal.iconFg) })).apply { setLayerInset(1, m, m, m, m) }
    }

    /** A page of the phone's settings, and other words people may look for it by. */
    private class Page(val name: String, val action: String, val words: String = "")
    private val pages = listOf(
        Page("Wi-Fi", Settings.ACTION_WIFI_SETTINGS, "wifi internet network wlan"),
        Page("Bluetooth", Settings.ACTION_BLUETOOTH_SETTINGS, "headphones pairing devices"),
        Page("Mobile network", Settings.ACTION_NETWORK_OPERATOR_SETTINGS, "sim data 5g carrier cellular"),
        Page("Data usage", Settings.ACTION_DATA_USAGE_SETTINGS, "mobile"),
        Page("Aeroplane mode", Settings.ACTION_AIRPLANE_MODE_SETTINGS, "airplane flight"),
        Page("Connections", Settings.ACTION_WIRELESS_SETTINGS, "network internet hotspot tethering"),
        Page("VPN", Settings.ACTION_VPN_SETTINGS, "network"),
        Page("NFC", Settings.ACTION_NFC_SETTINGS, "contactless payment tap pay"),
        Page("Cast", Settings.ACTION_CAST_SETTINGS, "screen mirroring smart view tv"),
        Page("Print", Settings.ACTION_PRINT_SETTINGS, "printer printing"),
        Page("Display", Settings.ACTION_DISPLAY_SETTINGS, "screen brightness dark mode timeout font refresh"),
        Page("Night light", Settings.ACTION_NIGHT_DISPLAY_SETTINGS, "eye comfort blue"),
        Page("Auto-rotate", Settings.ACTION_AUTO_ROTATE_SETTINGS, "rotation"),
        Page("Sound", Settings.ACTION_SOUND_SETTINGS, "volume ringtone vibration audio"),
        Page("Do not disturb", Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS, "dnd quiet silent"),
        Page("Notifications", "android.settings.NOTIFICATION_SETTINGS", "alerts"),
        Page("Battery", Intent.ACTION_POWER_USAGE_SUMMARY, "power charge"),
        Page("Battery saver", Settings.ACTION_BATTERY_SAVER_SETTINGS, "power saving"),
        Page("Storage", Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "space memory files"),
        Page("Apps", Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, "applications uninstall permissions"),
        Page("Default apps", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, "browser home launcher assistant"),
        Page("Location", Settings.ACTION_LOCATION_SOURCE_SETTINGS, "gps"),
        Page("Security", Settings.ACTION_SECURITY_SETTINGS, "lock fingerprint face pin password"),
        Page("Fingerprint and face", Settings.ACTION_BIOMETRIC_ENROLL, "biometrics unlock"),
        Page("Privacy", Settings.ACTION_PRIVACY_SETTINGS, "permissions camera microphone"),
        Page("Accounts", Settings.ACTION_SYNC_SETTINGS, "google sync users"),
        Page("Accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS, "vision hearing talkback"),
        Page("Language", Settings.ACTION_LOCALE_SETTINGS, "region"),
        Page("Keyboard", Settings.ACTION_INPUT_METHOD_SETTINGS, "input typing"),
        Page("Date and time", Settings.ACTION_DATE_SETTINGS, "clock timezone zone"),
        Page("Developer options", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, "usb debugging adb"),
        Page("About phone", Settings.ACTION_DEVICE_INFO_SETTINGS, "version model imei device"),
        Page("System update", "android.settings.SYSTEM_UPDATE_SETTINGS", "software update"),
        Page("Phone settings", Settings.ACTION_SETTINGS),
    )
    private fun phone(c: Context, q: String): List<Find> = pages.map { p -> p to rank(p.name, q).let { if (it < 9) it else if (" ${p.words}".contains(" $q", true)) 2 else 9 } }
        .filter { it.second < 9 }.sortedBy { it.second }.map { it.first }.filter { c.packageManager.resolveActivity(Intent(it.action), 0) != null }.take(3)
        .map { p -> Find(p.name, "Phone settings", own(c, R.drawable.act_gear)) { it.open(Intent(p.action)) } }
}
