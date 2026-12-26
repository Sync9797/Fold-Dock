package app.folddock

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What a set of icons has in common: an [outline] filled with [back], and the colour of the symbols on it, [ink], with how
 * much of the icon they fill, [fill]. [ink] is null when the symbols are in many colours, [outline] when there is no plate.
 */
class IconStyle(private val size: Int, private val outline: Bitmap?, private val back: Int, private val ink: Int?, private val fill: Float) {
    private val full = RectF(0f, 0f, size.toFloat(), size.toFloat())

    /** Draws [d], an app's own icon, the way the others look. Null when that can't be done well. */
    fun draw(d: Drawable): Bitmap? {
        val art = Art.of(d, size)
        if (ink == null) return plate { cv ->
            val i = size * (1 - fill) / 2
            // Its own background would be a plate on a plate, so the outline is followed again further in.
            cv.drawBitmap(cut(art.picture), null, RectF(i, i, size - i, size - i), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val s = art.symbol()
        if (s == null) return if (art.empty) plate {} else if (outline == null) null else plate { it.drawBitmap(art.twoTone(back, ink), 0f, 0f, null) }
        // Every symbol the same size, wherever and however large it was in its own icon.
        val k = min(size * fill / max(s.box.width(), s.box.height()), 2.2f)
        val w = s.box.width() * k / 2; val h = s.box.height() * k / 2; val m = size / 2f
        return plate { cv ->
            cv.drawBitmap(s.alpha, android.graphics.Rect(s.box.left.toInt(), s.box.top.toInt(), s.box.right.toInt(), s.box.bottom.toInt()),
                RectF(m - w, m - h, m + w, m + h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = android.graphics.BlendModeColorFilter(ink, BlendMode.SRC_IN) })
        }
    }

    private fun plate(content: (Canvas) -> Unit) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
        val cv = Canvas(b)
        if (outline == null) { content(cv); return@also }
        cv.drawBitmap(outline, null, full, null)
        cv.saveLayer(full, Paint().apply { blendMode = BlendMode.SRC_IN }); cv.drawColor(back); content(cv); cv.restore()
    }
    private fun cut(p: Bitmap) = if (outline == null) p else Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
        val cv = Canvas(b); cv.drawBitmap(outline, null, full, null)
        cv.drawBitmap(p, null, full, Paint().apply { blendMode = BlendMode.SRC_IN })
    }

    companion object {
        /** Finds what most of [icons] have in common, or null when they are too different for others to match. */
        fun of(icons: List<Bitmap>): IconStyle? {
            if (icons.size < 5) return null
            val size = icons[0].width
            val seen = icons.mapNotNull { Look.of(it) }
            if (seen.size < 5) return null
            fun <T> most(l: List<T>, same: (T, T) -> Boolean) = l.map { a -> l.filter { same(a, it) } }.maxBy { it.size }
            val one = most(seen) { a, b -> near(a.edge, b.edge) < 26 && a.differs(b) < .05f }
            if (one.size >= seen.size * .6f) {
                val inks = one.filter { it.ink != null }
                val ink = if (inks.isEmpty()) null else most(inks) { a, b -> near(a.ink!!, b.ink!!) < 40 }.takeIf { it.size >= inks.size * .7f && it.size >= one.size * .5f }
                val fills = (ink ?: inks).map { it.fill }.sorted()
                return IconStyle(size, one[0].icon, one[0].edge, ink?.get(0)?.ink, if (ink == null) .74f else fills[fills.size / 2].coerceIn(.35f, .7f))
            }
            // Bare symbols, all in one colour.
            val bare = most(seen.filter { it.flat }) { a, b -> near(a.edge, b.edge) < 40 }
            return if (bare.size >= seen.size * .7f) IconStyle(size, null, 0, bare[0].edge, .86f) else null
        }

        fun near(a: Int, b: Int) = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))

        /** The commonest of the first [n] colours in [l], with those close to it averaged in. */
        fun usual(l: IntArray, n: Int): Int? {
            if (n == 0) return null
            val count = IntArray(4096)
            for (i in 0 until n) { val c = l[i]; count[(c shr 12 and 0xF00) or (c shr 8 and 0xF0) or (c shr 4 and 0xF)]++ }
            var top = 0
            for (i in count.indices) if (count[i] > count[top]) top = i
            val at = Color.rgb((top shr 8) * 16 + 8, (top shr 4 and 15) * 16 + 8, (top and 15) * 16 + 8)
            var r = 0; var g = 0; var b = 0; var k = 0
            for (i in 0 until n) { val c = l[i]; if (near(c, at) < 20) { r += Color.red(c); g += Color.green(c); b += Color.blue(c); k++ } }
            return Color.rgb(r / k, g / k, b / k)
        }

        /** The colour just inside the outline of a picture [n] across. */
        fun rim(px: IntArray, n: Int): Int? {
            val r = max(2, n / 14)
            val out = IntArray(px.size); var k = 0
            fun solid(x: Int, y: Int) = x in 0 until n && y in 0 until n && px[y * n + x] ushr 24 > 200
            for (y in 0 until n) for (x in 0 until n)
                if (solid(x, y) && !(solid(x - r, y) && solid(x + r, y) && solid(x, y - r) && solid(x, y + r)) &&
                    solid(x - 1, y) && solid(x + 1, y) && solid(x, y - 1) && solid(x, y + 1)) out[k++] = px[y * n + x]
            return usual(out, k)
        }
    }

    /** One icon of a pack, measured small. */
    private class Look(val icon: Bitmap, val px: IntArray, val edge: Int, val ink: Int?, val fill: Float, val flat: Boolean) {
        /** How different the outlines are, from 0 to 1. */
        fun differs(o: Look) = px.indices.sumOf { abs(Color.alpha(px[it]) - Color.alpha(o.px[it])) } / 255f / px.size

        companion object {
            private const val N = 72
            fun of(b: Bitmap): Look? {
                val px = IntArray(N * N)
                Bitmap.createScaledBitmap(b, N, N, true).getPixels(px, 0, N, 0, 0, N, N)
                val edge = rim(px, N) ?: return null
                val solid = px.indices.filter { Color.alpha(px[it]) > 200 }
                val far = solid.maxOf { near(px[it], edge) }
                val on = if (far < 50) emptyList() else solid.filter { near(px[it], edge) > far * .6f }
                val ink = usual(IntArray(on.size) { px[on[it]] }, on.size)
                val same = ink != null && on.count { near(px[it], ink) < 48 } > on.size * .7f
                val fill = if (on.isEmpty()) .5f else max(on.maxOf { it % N } - on.minOf { it % N }, on.maxOf { it / N } - on.minOf { it / N }) / N.toFloat()
                return Look(b, px, edge, if (same) ink else null, fill, solid.count { near(px[it], edge) < 40 } > solid.size * .85f)
            }
        }
    }

    private class Symbol(val alpha: Bitmap, val box: RectF)

    /** An app's own icon, taken apart into its symbol and what is behind that. */
    private class Art(val picture: Bitmap, private val behind: Bitmap?, private val mono: Bitmap?) {
        private val n = picture.width
        private val px = IntArray(n * n).also { picture.getPixels(it, 0, n, 0, 0, n, n) }
        val empty = px.count { Color.alpha(it) > 60 } < px.size / 200

        fun symbol(): Symbol? {
            mono?.let { m -> val a = IntArray(n * n).also { m.getPixels(it, 0, n, 0, 0, n, n) }; made(FloatArray(a.size) { Color.alpha(a[it]) / 255f })?.let { return it } }
            if (empty) return null
            behind?.let { b ->
                val bg = IntArray(n * n).also { b.getPixels(it, 0, n, 0, 0, n, n) }
                stretch(FloatArray(px.size) { near(px[it], bg[it]).toFloat() })?.let { return it }
            }
            // One flat picture. What it stands on is whatever colour runs along its edge.
            val edge = rim(px, n) ?: return null
            var left = n; var right = 0; var top = n; var bottom = 0; var solid = 0; var far = 90
            for (i in px.indices) if (px[i] ushr 24 > 128) {
                val x = i % n; val y = i / n
                left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y); solid++; far = max(far, near(px[i], edge))
            }
            val w = right - left + 1; val h = bottom - top + 1
            // Plates are about as wide as high, nearly full, and the same on both sides.
            var lone = 0
            for (y in top..bottom) for (x in left..right) if (px[y * n + x] ushr 24 > 128 && px[y * n + left + right - x] ushr 24 <= 128) lone++
            if (solid > .75f * w * h && w < h * 1.18f && h < w * 1.18f && lone < solid * .04f)
                return stretch(FloatArray(px.size) { near(px[it], edge) * (px[it] ushr 24) / 255f })
            // A shape of its own: solid, with its details cut out.
            return made(FloatArray(px.size) { (px[it] ushr 24) / 255f * (1 - .85f * soft(near(px[it], edge) / far.toFloat())) })
        }

        private fun soft(v: Float): Float { val t = ((v - .2f) / .5f).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

        /** Differences from the background, made into a clear symbol. Null when there is next to nothing, or it is all over like a photo. */
        private fun stretch(diff: FloatArray): Symbol? {
            val count = IntArray(256); var on = 0
            for (v in diff) if (v > 22) { count[v.toInt()]++; on++ }
            if (on < diff.size / 200) return null
            var top = 255; var past = 0
            while (top > 23 && past + count[top] <= on / 10) past += count[top--]
            return made(FloatArray(diff.size) { soft(diff[it] / top) })
        }

        private fun made(a: FloatArray): Symbol? {
            var left = n; var right = 0; var top = n; var bottom = 0; var on = 0; var sum = 0f
            for (i in a.indices) {
                sum += a[i]
                if (a[i] > .35f) { val x = i % n; val y = i / n; left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y); on++ }
            }
            if (on < a.size / 250 || sum > a.size * .5f) return null
            val box = RectF(left.toFloat(), top.toFloat(), right + 1f, bottom + 1f)
            return Symbol(Bitmap.createBitmap(IntArray(a.size) { (a[it].coerceIn(0f, 1f) * 255).toInt() shl 24 }, n, n, Bitmap.Config.ARGB_8888), box)
        }

        /** The whole picture in two colours, for photos and drawings that have no symbol to lift out. */
        fun twoTone(back: Int, ink: Int): Bitmap {
            val lum = FloatArray(px.size) { Color.red(px[it]) * .3f + Color.green(px[it]) * .59f + Color.blue(px[it]) * .11f }
            val on = px.indices.filter { Color.alpha(px[it]) > 128 }.map { lum[it] }.sorted()
            if (on.isEmpty()) return picture
            val lo = on[on.size / 20]; val hi = max(on[on.size * 19 / 20], lo + 1)
            val up = Color.luminance(ink) > Color.luminance(back)
            return Bitmap.createBitmap(IntArray(px.size) {
                val v = ((lum[it] - lo) / (hi - lo)).coerceIn(0f, 1f); val t = (if (up) v else 1 - v) * Color.alpha(px[it]) / 255f
                fun mix(a: Int, b: Int) = (a + (b - a) * t).toInt()
                Color.rgb(mix(Color.red(back), Color.red(ink)), mix(Color.green(back), Color.green(ink)), mix(Color.blue(back), Color.blue(ink)))
            }, n, n, Bitmap.Config.ARGB_8888)
        }

        companion object {
            fun of(d: Drawable, n: Int): Art {
                fun paint(vararg l: Drawable?, over: Float) = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { b ->
                    val cv = Canvas(b); val i = (n * (1 - over) / 2).toInt()
                    l.forEach { it?.apply { setBounds(i, i, n - i, n - i); draw(cv) } }
                }
                if (d !is AdaptiveIconDrawable) return Art(paint(d, over = 1f), null, null)
                val s = 1 + 2 * AdaptiveIconDrawable.getExtraInsetFraction()
                val behind = d.background?.let { paint(it, over = s) }
                return Art(paint(d.background, d.foreground, over = s), behind, d.monochrome?.mutate()?.apply { setTint(Color.BLACK) }?.let { paint(it, over = s) })
            }
        }
    }
}
