package app.folddock

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import android.util.Log
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** Icon outlines, all built in a unit square. */
object Shapes {
    val names = linkedMapOf(
        "squircle" to "One UI squircle", "circle" to "Circle", "rounded" to "Rounded square", "square" to "Square",
        "wide" to "Wide squircle", "teardrop" to "Teardrop", "leaf" to "Leaf", "cylinder" to "Cylinder", "barrel" to "Barrel",
        "pebble" to "Pebble", "pentagon" to "Pentagon", "hexagon" to "Hexagon", "octagon" to "Octagon", "flower" to "Flower",
        "system" to "System default",
    )

    /** A regular polygon with softened corners. */
    private fun sides(p: Path, n: Int, turn: Double) {
        val pts = (0 until n).map { val a = Math.toRadians(turn + 360.0 * it / n); (.5 + .5 * cos(a)).toFloat() to (.5 + .5 * sin(a)).toFloat() }
        fun mix(a: Pair<Float, Float>, b: Pair<Float, Float>, t: Float) = a.first + (b.first - a.first) * t to a.second + (b.second - a.second) * t
        for (i in 0 until n) {
            val now = pts[i]; val a = mix(now, pts[(i + n - 1) % n], .2f); val b = mix(now, pts[(i + 1) % n], .2f)
            if (i == 0) p.moveTo(a.first, a.second) else p.lineTo(a.first, a.second)
            p.quadTo(now.first, now.second, b.first, b.second)
        }
        p.close()
    }

    fun path(shape: String, size: Float): Path {
        val p = Path()
        fun round(vararg r: Float) = p.addRoundRect(RectF(0f, 0f, 1f, 1f), FloatArray(8) { r[it / 2 % r.size] }, Path.Direction.CW)
        when (shape) {
            "circle" -> p.addCircle(.5f, .5f, .5f, Path.Direction.CW)
            "rounded" -> round(.22f)
            "square" -> round(.06f)
            "teardrop" -> round(.5f, .5f, .12f, .5f)
            "leaf" -> round(.5f, .1f, .5f, .1f)
            "pebble" -> p.addRoundRect(RectF(0f, .04f, 1f, .96f), floatArrayOf(.55f, .5f, .45f, .4f, .4f, .5f, .6f, .42f), Path.Direction.CW)
            "barrel" -> { p.moveTo(.08f, .08f); p.quadTo(.5f, -.05f, .92f, .08f); p.quadTo(1.05f, .5f, .92f, .92f)
                p.quadTo(.5f, 1.05f, .08f, .92f); p.quadTo(-.05f, .5f, .08f, .08f); p.close() }
            "pentagon" -> sides(p, 5, -90.0)
            "hexagon" -> sides(p, 6, -90.0)
            "octagon" -> sides(p, 8, 22.5)
            "flower" -> for (i in 0 until 360 step 2) {
                val a = Math.toRadians(i.toDouble()); val r = .455 + .04 * cos(a * 8)
                val x = (.5 + r * cos(a)).toFloat(); val y = (.5 + r * sin(a)).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                if (i == 358) p.close()
            }
            "cylinder" -> p.addRoundRect(RectF(0f, 0f, 1f, 1f), .5f, .2f, Path.Direction.CW)
            "system" -> {
                p.set(AdaptiveIconDrawable(null, null).apply { setBounds(0, 0, 100, 100) }.iconMask)
                p.transform(Matrix().apply { setScale(.01f, .01f) })
            }
            else -> for (i in 0 until 360 step 3) {
                val a = Math.toRadians(i.toDouble())
                fun f(v: Double) = (.5 + .5 * sign(v) * abs(v).pow(2 / 4.5)).toFloat()
                val y = if (shape == "wide") .5f + (f(sin(a)) - .5f) * .84f else f(sin(a))
                if (i == 0) p.moveTo(f(cos(a)), y) else p.lineTo(f(cos(a)), y)
                if (i == 357) p.close()
            }
        }
        // Leave a hairline so antialiased edges are not clipped.
        p.transform(Matrix().apply { setScale(size * .97f, size * .97f); postTranslate(size * .015f, size * .015f) })
        return p
    }
}

/** An installed icon pack in the ADW/Nova format, which nearly every pack ships. */
@SuppressLint("DiscouragedApi")
class IconPack private constructor(c: Context, private val pkg: String) {
    private val res = c.packageManager.getResourcesForApplication(pkg)
    private val icons = HashMap<String, String>()
    private val calendars = HashMap<String, String>()
    val backs = mutableListOf<String>()
    var upon: String? = null; private set
    var mask: String? = null; private set
    var scale = 1f; private set

    init {
        // Some packs have the list in several places, and not always a whole one in each.
        val id = res.getIdentifier("appfilter", "xml", pkg)
        if (id != 0) attempt { res.getXml(id).use { parse(it) } }
        if (icons.isEmpty()) attempt { read(res.assets.open("appfilter.xml").use { it.readBytes() }) }
        if (icons.isEmpty()) res.getIdentifier("appfilter", "raw", pkg).let { raw ->
            if (raw != 0) attempt { read(res.openRawResource(raw).use { it.readBytes() }) }
        }
        check(icons.isNotEmpty() || calendars.isNotEmpty() || backs.isNotEmpty()) { "no icon list" }
    }

    private fun attempt(go: () -> Unit) { runCatching(go).onFailure { Log.w("FoldDock", "icon pack $pkg: $it") } }

    /** Many of these are written by hand. One mistake, such as a bare &, ends the parser, so then the tags are picked out one by one. */
    private fun read(b: ByteArray) {
        runCatching { parse(XmlPullParserFactory.newInstance().newPullParser().apply { setInput(b.inputStream(), null) }) }.onFailure {
            Log.w("FoldDock", "icon pack $pkg has mistakes: $it")
            icons.clear(); calendars.clear(); backs.clear(); upon = null; mask = null; scale = 1f
            TAG.findAll(COMMENT.replace(String(b), "")).forEach { t ->
                val l = ATTR.findAll(t.groupValues[2]).map { a -> a.groupValues[1] to a.groupValues[2] + a.groupValues[3] }.toList()
                tag(t.groupValues[1], l.map { a -> a.second }) { n -> l.firstOrNull { a -> a.first == n }?.second }
            }
        }
    }

    private fun parse(x: XmlPullParser) {
        while (x.next() != XmlPullParser.END_DOCUMENT) if (x.eventType == XmlPullParser.START_TAG)
            tag(x.name, (0 until x.attributeCount).map { x.getAttributeValue(it) }) { x.getAttributeValue(null, it) }
    }

    private fun tag(name: String, all: List<String>, a: (String) -> String?) {
        when (name) {
            "item" -> component(a("component"))?.let { k -> a("drawable")?.let { icons.putIfAbsent(k, it) } }
            "calendar" -> component(a("component"))?.let { k -> a("prefix")?.let { calendars[k] = it } }
            "iconback" -> backs += all
            "iconupon" -> upon = all.firstOrNull()
            "iconmask" -> mask = all.firstOrNull()
            "scale" -> scale = a("factor")?.toFloatOrNull()?.coerceIn(.2f, 1.5f) ?: 1f
        }
    }

    private fun component(s: String?) = s?.substringAfter('{', "")?.substringBefore('}')?.takeIf { it.isNotEmpty() }
        ?.let { ComponentName.unflattenFromString(it)?.flattenToString() }

    fun drawable(name: String?): Drawable? {
        if (name.isNullOrEmpty()) return null
        var id = res.getIdentifier(name, "drawable", pkg)
        if (id == 0) id = res.getIdentifier(name, "mipmap", pkg)
        return if (id == 0) null else runCatching { res.getDrawable(id, null) }.getOrNull()
    }

    /** Every icon in the pack, by drawable name. */
    val names get() = icons.values.distinct().sorted()

    fun icon(c: ComponentName): Drawable? {
        val k = c.flattenToString()
        return calendars[k]?.let { drawable(it + LocalDate.now().dayOfMonth) } ?: drawable(icons[k])
    }

    companion object {
        private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        private val TAG = Regex("<(\\w+)((?:\\s+[\\w:]+\\s*=\\s*(?:\"[^\"]*\"|'[^']*'))+)")
        private val ATTR = Regex("([\\w:]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
        private val actions = listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme")

        /** Package name to label. */
        fun installed(c: Context): Map<String, String> = actions.flatMap { c.packageManager.queryIntentActivities(Intent(it), 0) }
            .associate { it.activityInfo.packageName to it.activityInfo.applicationInfo.loadLabel(c.packageManager).toString() }

        fun load(c: Context, pkg: String): IconPack? = if (pkg.isEmpty()) null else
            runCatching { IconPack(c, pkg) }.onFailure { Log.w("FoldDock", "icon pack $pkg", it) }.getOrNull()
    }
}

/** Draws app icons in the chosen shape, icon pack and theme. */
class IconFactory(private val c: Context) {
    private val size = c.dp(72)
    private val full = RectF(0f, 0f, size.toFloat(), size.toFloat())
    private val pal = Palette(c)
    private val themed = Prefs.themed(c)
    private val density = c.resources.displayMetrics.densityDpi
    private val mask = Shapes.path(Prefs.shape(c), size.toFloat())
    private val pack = IconPack.load(c, Prefs.pack(c))
    private val reshape = Prefs.reshape(c)
    private val reshapePack = Prefs.reshapePack(c)

    /** The chosen pack could be read, or none is chosen. */
    val packRead get() = pack != null || Prefs.pack(c).isEmpty()
    /** How many of the apps drawn so far the pack has an icon for. */
    var fromPack = 0; private set

    private val packs = HashMap<String, IconPack?>()

    /** An icon picked for one app; see [Own]. Null when its pack or picture has gone. */
    fun own(s: String): Bitmap? = runCatching {
        if (s.startsWith("file:")) Drawable.createFromPath(Own.file(c, s.drop(5)).path)?.let { d -> shaped { d.into(it) } }
        else s.removePrefix("pack:").split('/', limit = 2).let { (p, n) -> packs.getOrPut(p) { IconPack.load(c, p) }?.drawable(n) }?.let { d ->
            if (d is AdaptiveIconDrawable) shaped { adaptive(it, d) } else plain(d) }
    }.getOrNull()

    /** A shortcut's own picture, with the app it belongs to in the corner. */
    fun shortcut(d: Drawable?, app: Bitmap): Bitmap {
        if (d == null) return app
        val b = normal(d); val s = size * .42f
        Canvas(b).drawBitmap(app, null, RectF(size - s, size - s, size.toFloat(), size.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return b
    }

    /** What the app or shortcut would look like without a picked icon. */
    fun original(a: AppInfo): Bitmap = if (a.pin) Pins.original(c, a, this) else c.getSystemService(android.content.pm.LauncherApps::class.java).getActivityList(a.pkg, a.user)
        .firstOrNull { it.componentName == a.component }?.let { render(it) } ?: a.icon

    fun render(a: LauncherActivityInfo, chosen: String? = null): Bitmap {
        chosen?.let { own(it) }?.let { return it }
        val own = pack?.icon(a.componentName)
        if (own != null) fromPack++
        val bmp = when {
            own != null -> packed(own)
            else -> matched(a)
                ?: if (pack != null && pack.backs.isNotEmpty()) dressed(pack, a) else normal(a.getIcon(density))
        }
        if (a.user == Process.myUserHandle()) return bmp
        return plain(c.packageManager.getUserBadgedIcon(BitmapDrawable(c.resources, bmp), a.user))
    }

    private fun packed(d: Drawable) = when {
        d is AdaptiveIconDrawable -> shaped { adaptive(it, d) }
        reshapePack -> shaped { onPlate(it, d) }
        else -> plain(d)
    }

    /** How the pack's icons look, or themed ones, for apps those leave out. Null when they have no look in common. */
    private val style by lazy {
        val pack = pack
        if (!Prefs.matchIcons(c)) null
        else if (pack != null) runCatching {
            val names = pack.names; val step = (names.size / 24).coerceAtLeast(1)
            IconStyle.of(names.filterIndexed { i, _ -> i % step == 0 }.take(24).mapNotNull { n -> pack.drawable(n)?.let { packed(it) } })
        }.onFailure { Log.w("FoldDock", "icon style", it) }.getOrNull()
        else if (themed) IconStyle(size, shaped { it.drawColor(pal.iconBg) }, pal.iconBg, pal.iconFg, .5f) else null
    }

    /** Kept between reloads until the app or the look changes. Only icons in one look are kept. */
    private fun matched(a: LauncherActivityInfo): Bitmap? {
        val s = style ?: return null
        val at = runCatching { c.packageManager.getPackageInfo(a.applicationInfo.packageName, 0).lastUpdateTime }.getOrDefault(0)
        val look = "${Prefs.pack(c)} ${Prefs.shape(c)} $themed $reshapePack ${pal.iconBg} ${pal.iconFg}"
        synchronized(kept) {
            if (look != keptLook) { kept.clear(); keptLook = look }
            kept["${a.componentName.flattenToShortString()} $at"]?.let { return it }
        }
        val b = raw(a).takeIf { pack != null || (it as? AdaptiveIconDrawable)?.monochrome == null }?.let { s.draw(it) } ?: return null
        synchronized(kept) { if (look == keptLook) kept.apply { keys.removeAll { it.startsWith("${a.componentName.flattenToShortString()} ") } }["${a.componentName.flattenToShortString()} $at"] = b }
        return b
    }

    private companion object { val kept = HashMap<String, Bitmap>(); var keptLook = "" }

    /** The icon as the app has it. Samsung's themes put what [LauncherActivityInfo.getIcon] gives on a plate of their own. */
    private fun raw(a: LauncherActivityInfo): Drawable = runCatching {
        c.packageManager.getResourcesForApplication(a.applicationInfo).getDrawableForDensity(a.activityInfo.iconResource, density, null)
    }.getOrNull() ?: a.getIcon(density)

    private fun normal(d: Drawable) = when {
        d is AdaptiveIconDrawable -> shaped { adaptive(it, d) }
        reshape -> shaped { onPlate(it, d) }
        else -> plain(d)
    }

    private fun Drawable.into(cv: Canvas, scale: Float = 1f) {
        val i = (size * (1 - scale) / 2).toInt()
        setBounds(i, i, size - i, size - i); draw(cv)
    }

    private fun canvas(draw: (Canvas) -> Unit): Bitmap =
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun plain(d: Drawable) = canvas { d.into(it) }

    /** Path clipping is not antialiased, so cut the shape with a blend mode instead. */
    private fun shaped(content: (Canvas) -> Unit) = canvas { cv ->
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        cv.drawPath(mask, p)
        p.blendMode = BlendMode.SRC_IN
        cv.saveLayer(full, p); content(cv); cv.restore()
    }

    private fun adaptive(cv: Canvas, d: AdaptiveIconDrawable) {
        val s = 1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction()
        val mono = if (themed) d.monochrome else null
        if (mono != null) {
            cv.drawColor(pal.iconBg)
            mono.mutate().apply { setTint(pal.iconFg) }.into(cv, s)
        } else { d.background?.into(cv, s); d.foreground?.into(cv, s) }
    }

    private fun onPlate(cv: Canvas, d: Drawable) { cv.drawColor(if (themed) pal.iconBg else -1); d.into(cv, .7f) }

    /** Packs supply a backing plate, cut-out and overlay for apps they have no icon for. */
    private fun dressed(p: IconPack, a: LauncherActivityInfo) = canvas { cv ->
        val back = p.drawable(p.backs[abs(a.componentName.hashCode()) % p.backs.size])
        cv.saveLayer(full, null)
        // The pack brings the plate, so an older icon doesn't get another.
        val d = if (back != null) raw(a) else a.getIcon(density)
        BitmapDrawable(c.resources, if (back != null && d !is AdaptiveIconDrawable) plain(d) else normal(d)).into(cv, p.scale)
        p.drawable(p.mask)?.let { m ->
            cv.saveLayer(full, Paint().apply { blendMode = BlendMode.DST_OUT }); m.into(cv); cv.restore()
        }
        if (back != null) { cv.saveLayer(full, Paint().apply { blendMode = BlendMode.DST_OVER }); back.into(cv); cv.restore() }
        cv.restore()
        p.drawable(p.upon)?.into(cv)
    }
}
