package app.folddock

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** Arithmetic for the search box: + - * / ^ % and brackets. Null when the text is not a sum. */
object Calc {
    fun eval(text: String): String? {
        val s = text.replace('×', '*').replace('÷', '/').replace('−', '-').filterNot { it.isWhitespace() || it == ',' }
        if (s.length > 200 || s.none { it.isDigit() } || s.drop(1).none { it in "+-*/^%" }) return null
        val v = runCatching { Parser(s).run() }.getOrNull() ?: return null
        if (v.isNaN() || v.isInfinite()) return null
        return java.math.BigDecimal(v).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
    }

    private class Parser(val s: String) {
        var i = 0
        fun run() = sum().also { require(i == s.length) }
        private fun eat(c: Char) = (i < s.length && s[i] == c).also { if (it) i++ }
        private fun sum(): Double { var v = product(); while (true) v = if (eat('+')) v + product() else if (eat('-')) v - product() else return v }
        private fun product(): Double { var v = unary(); while (true) v = if (eat('*')) v * unary() else if (eat('/')) v / unary() else return v }
        private fun unary(): Double = if (eat('-')) -unary() else power()
        private fun power(): Double { val b = atom(); return if (eat('^')) Math.pow(b, unary()) else b }
        private fun atom(): Double {
            val v = if (eat('(')) sum().also { require(eat(')')) } else {
                val from = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                s.substring(from, i).toDouble()
            }
            return if (eat('%')) v / 100 else v
        }
    }
}

/** Things outside FoldDock that the search bar and gestures can open. */
object Actions {
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private const val DUCK = "com.duckduckgo.mobile.android"
    private const val FINDER = "com.samsung.android.app.galaxyfinder"

    val names = linkedMapOf(
        "none" to "Nothing", "notifications" to "Notifications", "quick_settings" to "Quick settings", "lock" to "Lock screen",
        "search" to "FoldDock search", "drawer" to "All apps", "finder" to "Samsung Finder", "google" to "Google search", "duck" to "DuckDuckGo search", "discover" to "Google Discover",
        "voice" to "Google voice", "lens" to "Google Lens", "ai_select" to "Samsung AI Select", "recents" to "Recent apps", "screenshot" to "Screenshot", "clock" to "Desk clock",
    )

    private fun go(c: Context, vararg tries: Intent) = tries.any { i ->
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    // Google shows both searches in one window. Starting afresh keeps the last one from coming back instead.
    fun google(c: Context) = go(c, Intent("android.search.action.GLOBAL_SEARCH").setPackage(GOOGLE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK),
        Intent(Intent.ACTION_WEB_SEARCH), Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
    fun hasDuck(c: Context) = c.packageManager.getLaunchIntentForPackage(DUCK) != null
    /** DuckDuckGo's app, or its page in the browser when the app isn't there. With [text], straight to the results. */
    fun duck(c: Context, text: String = ""): Boolean {
        val page = Uri.parse("https://duckduckgo.com/").let { if (text.isEmpty()) it else it.buildUpon().appendQueryParameter("q", text).build() }
        val app = if (text.isEmpty()) listOfNotNull(Intent("$DUCK.NEW_SEARCH").setPackage(DUCK), c.packageManager.getLaunchIntentForPackage(DUCK))
            else listOf(Intent(Intent.ACTION_VIEW, page).setPackage(DUCK))
        return go(c, *app.toTypedArray(), Intent(Intent.ACTION_VIEW, page))
    }
    /** Google's own full-screen Discover page. Embedding it is reserved for system launchers. */
    fun discover(c: Context, o: android.os.Bundle?) = listOf(Intent("com.android.launcher3.WINDOW_OVERLAY").setPackage(GOOGLE),
        c.packageManager.getLaunchIntentForPackage(GOOGLE)).filterNotNull().any { i ->
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o) }.isSuccess
    }
    /** Google's own voice search. The older ways after it go through the phone's assistant, which may be another one. */
    fun voice(c: Context) = go(c, Intent("android.intent.action.VOICE_ASSIST").setPackage(GOOGLE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK),
        Intent().setComponent(ComponentName(GOOGLE, "$GOOGLE.VoiceSearchActivity")),
        Intent("android.speech.action.WEB_SEARCH").setPackage(GOOGLE), Intent(Intent.ACTION_VOICE_COMMAND))
    /**
     * Lens closes itself at once unless it can tell who opened it, which takes asking for a result. All that says is
     * when it closed: straight away means this way in didn't work, and [lensClosed] tries the next.
     */
    fun lens(a: android.app.Activity, from: Int = 0): Boolean {
        val ways = listOfNotNull(Intent(Intent.ACTION_VIEW, Uri.parse("google://lens")).setPackage(GOOGLE),
            a.packageManager.getLaunchIntentForPackage("com.google.ar.lens")?.apply { flags = 0 },
            Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")).setPackage(GOOGLE))
        for (n in from until ways.size) {
            @Suppress("DEPRECATION")
            if (runCatching { a.startActivityForResult(ways[n], LENS) }.isSuccess) { lensWay = n; lensAt = android.os.SystemClock.uptimeMillis(); return true }
        }
        return false
    }
    fun lensClosed(a: android.app.Activity) {
        if (android.os.SystemClock.uptimeMillis() - lensAt < 1000 && !lens(a, lensWay + 1))
            android.widget.Toast.makeText(a, "Google Lens isn't available on this phone", android.widget.Toast.LENGTH_SHORT).show()
    }
    private var lensWay = 0
    private var lensAt = 0L
    const val LENS = 77

    /** Since One UI 6, Finder is a search screen inside Samsung's own launcher. Before that it was an app. */
    private const val ONE_UI = "com.sec.android.app.launcher"

    private class Screen(val name: ComponentName, val open: Boolean, val permission: String?)
    private fun screens(c: Context, pkg: String) = runCatching {
        c.packageManager.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS).activities.orEmpty()
            .filter { pkg == FINDER || listOf("search", "finder").any { w -> it.name.contains(w, true) } }
            .map { Screen(ComponentName(pkg, it.name), it.exported, it.permission) }
    }.getOrDefault(emptyList())

    /** Every Finder screen that Android would let another app open, likeliest first. */
    fun finderScreens(c: Context): List<String> = (screens(c, ONE_UI) + screens(c, FINDER))
        .filter { it.open && (it.permission == null || c.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED) }
        .sortedByDescending { a ->
            val n = a.name.shortClassName.substringAfterLast('.')
            (if (a.name.packageName == ONE_UI && n == "SearchActivity") 20 else 0) +
                listOf("Finder", "Search", "Main").count { it in n } * 2 -
                listOf("Setting", "Permission", "About", "Result", "Dialog", "Policy").count { it in n } * 5
        }.map { it.name.flattenToString() }

    fun finderScreen(c: Context, name: String) = ComponentName.unflattenFromString(name)?.let { n ->
        // Search screens answer to different actions, but naming the screen is what matters.
        go(c, Intent(Intent.ACTION_MAIN).setComponent(n), Intent(Intent.ACTION_SEARCH).setComponent(n)) } ?: false

    /** Names of Finder's screens and whether they may be opened, for working out why it doesn't. Nothing personal. */
    fun finderDetails(c: Context) = "One UI search screens on ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}\n" +
        (screens(c, ONE_UI) + screens(c, FINDER)).joinToString("\n") { "${it.name.flattenToShortString()} ${if (it.open) "open" else "closed"} ${it.permission.orEmpty()}" }

    /**
     * Samsung doesn't document how to open Finder. Uses the screen picked in settings, else tries what the
     * phone lets other apps start. False when nothing opens.
     */
    fun finder(c: Context): Boolean {
        val picked = Prefs.of(c).getString("finder_via", "")!!
        if (picked.isNotEmpty() && finderScreen(c, picked)) return true
        val all = finderScreens(c).filterNot { "Setting" in it }
        return all.filter { it.startsWith(ONE_UI) }.any { finderScreen(c, it) } ||
            go(c, *listOfNotNull(c.packageManager.getLaunchIntentForPackage(FINDER)).toTypedArray(),
                Intent("android.search.action.GLOBAL_SEARCH").setPackage(FINDER), Intent(Intent.ACTION_SEARCH).setPackage(FINDER)) ||
            all.any { finderScreen(c, it) }
    }

    fun hasFinder(c: Context) = finderScreens(c).isNotEmpty() || runCatching { c.packageManager.getPackageInfo(FINDER, 0) }.isSuccess
}
