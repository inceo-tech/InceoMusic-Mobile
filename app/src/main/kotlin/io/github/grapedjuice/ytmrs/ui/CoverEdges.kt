package io.github.grapedjuice.ytmrs.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.util.Half
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What a full-screen cover's background and top shade are drawn from: the colors at the cover's edges, as far as it shows. */
@Immutable
data class CoverEdges(
    /** Six colors along the foot of the cover, left to right. */
    val columns: List<Color>,
    /** The color of the top edge, darkened, for the shade under the top bar. */
    val top: Color,
    /** How light the brightest part under the top bar is, 0 to 1. */
    val topLuma: Float,
    /** The cover's vivid color; a gray when it has none. */
    val vivid: Color,
    /** The foot is nearly black and there is a vivid color to take its place. */
    val darkFoot: Boolean,
    /** The size of the picture itself, black bars cut off. */
    val sourceWidth: Int,
    val sourceHeight: Int,
)

private const val COLUMNS = 6

/** The foot is this much of what shows. */
private const val FOOT = 0.15f

/** The top bar lies over this much of what shows, and the top color is read from [TOP_EDGE] of it. */
private const val UNDER_BAR = 0.2f
private const val TOP_EDGE = 0.085f

/** A foot darker than this is nearly black. */
private const val NEARLY_BLACK = 60f / 255f

/** A color is vivid from this strength (of 255), and is the cover's with at least this share of it. */
private const val VIVID = 40f
private const val VIVID_SHARE = 0.012f
private const val HUES = 24

/**
 * The edge colors of the picture in [pixels] (ARGB ints), [w] by [h], as it shows in an art area [crop] wide to 1 tall:
 * cut to that about its middle. [sourceWidth] and [sourceHeight] are the size of the picture [pixels] is a copy of.
 */
fun coverEdges(pixels: IntArray, w: Int, h: Int, crop: Float, sourceWidth: Int = w, sourceHeight: Int = h): CoverEdges {
    val shape = if (crop > 0f && crop.isFinite()) crop else w.toFloat() / h
    val wide = w > h * shape
    val cw = if (wide) (h * shape).roundToInt().coerceIn(1, w) else w
    val ch = if (wide) h else (w / shape).roundToInt().coerceIn(1, h)
    val x0 = (w - cw) / 2
    val y0 = (h - ch) / 2
    val seen = IntArray(cw * ch) { pixels[(y0 + it / cw) * w + x0 + it % cw] }

    val neutral = Palette.fromPixels(seen)?.neutral == true

    /** The middle color of a part of what shows, channel by channel. */
    fun median(left: Int, right: Int, up: Int, down: Int): Color {
        val n = (right - left) * (down - up)
        val channels = Array(3) { IntArray(n) }
        var i = 0
        for (y in up until down) {
            for (x in left until right) {
                val p = seen[y * cw + x]
                channels[0][i] = p shr 16 and 0xFF
                channels[1][i] = p shr 8 and 0xFF
                channels[2][i] = p and 0xFF
                i++
            }
        }
        channels.forEach { it.sort() }
        val c = Color(channels[0][n / 2], channels[1][n / 2], channels[2][n / 2])
        return if (neutral) grayOf(luma(c)) else c
    }

    val footTop = (ch * (1f - FOOT)).toInt().coerceIn(0, ch - 1)
    val columns = List(COLUMNS) { i ->
        val left = (cw * i / COLUMNS).coerceAtMost(cw - 1)
        median(left, (cw * (i + 1) / COLUMNS).coerceIn(left + 1, cw), footTop, ch)
    }
    val foot = median(0, cw, footTop, ch)

    val edge = median(0, cw, 0, (ch * TOP_EDGE).roundToInt().coerceIn(1, ch))
    val (hue, saturation, _) = Palette.hsl(edge)
    val chroma = maxOf(edge.red, edge.green, edge.blue) - minOf(edge.red, edge.green, edge.blue)
    val top = Palette.hslColor(hue, if (chroma > 0.06f) (saturation * 1.5f).coerceIn(0.6f, 1f) else 0f, 0.15f)

    val under = FloatArray(cw * (ch * UNDER_BAR).roundToInt().coerceIn(1, ch)) { luma(Color(seen[it])) }
    under.sort()
    val topLuma = under[(under.size * 9 / 10).coerceAtMost(under.size - 1)].coerceIn(0f, 1f)

    val vivid = vividOf(seen)
    return CoverEdges(
        columns = columns,
        top = Color(top.toArgb()),
        topLuma = topLuma,
        vivid = vivid ?: grayOf(seen.fold(0f) { sum, p -> sum + luma(Color(p)) } / seen.size),
        darkFoot = vivid != null && luma(foot) < NEARLY_BLACK,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
    )
}

/** The strong color that has a real share of [pixels]; null when none has. */
private fun vividOf(pixels: IntArray): Color? {
    val strength = FloatArray(pixels.size)
    val bucket = IntArray(pixels.size)
    val weight = FloatArray(HUES)
    for (i in pixels.indices) {
        val c = Color(pixels[i])
        val most = maxOf(c.red, c.green, c.blue)
        val key = (most - minOf(c.red, c.green, c.blue)) * 255f * sqrt(most)
        if (key <= VIVID) continue
        strength[i] = key
        bucket[i] = (Palette.hsl(c).first / 360f * HUES).toInt().coerceIn(0, HUES - 1)
        weight[bucket[i]] += key
    }
    // Neighboring buckets are one color, so score each with its neighbors.
    val score = FloatArray(HUES) { weight[it] + 0.5f * (weight[(it + 1) % HUES] + weight[(it + HUES - 1) % HUES]) }
    val best = score.indices.maxByOrNull { score[it] } ?: return null
    val members = pixels.indices.filter {
        val away = abs(bucket[it] - best)
        strength[it] > 0f && min(away, HUES - away) <= 1
    }
    if (members.isEmpty() || members.size < pixels.size * VIVID_SHARE) return null
    // The stronger half of them, so soft edges don't dull it.
    val strong = members.sortedByDescending { strength[it] }.take((members.size + 1) / 2)
    var r = 0f
    var g = 0f
    var b = 0f
    for (i in strong) {
        val c = Color(pixels[i])
        r += c.red
        g += c.green
        b += c.blue
    }
    return Color(Color(r / strong.size, g / strong.size, b / strong.size).toArgb())
}

private fun luma(c: Color): Float = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue

private fun grayOf(l: Float): Color = l.coerceIn(0f, 1f).let { Color(Color(it, it, it).toArgb()) }

/** The top shade's color at the very top of the screen, its strength with it: more of it the lighter the cover is there. */
fun topShade(edges: CoverEdges, dim: Float): Color {
    val strength = along(edges.topLuma, floatArrayOf(0.3f, 0.6f, 0.82f, 0.96f), floatArrayOf(0.30f, 0.45f, 0.48f, 0.56f))
    return edges.top.copy(alpha = 1f - (1f - strength) * (1f - dim.coerceIn(0f, 1f)))
}

/** [ys] at [x], straight between the points at [xs] (rising) and flat past the ends. */
private fun along(x: Float, xs: FloatArray, ys: FloatArray): Float {
    if (x <= xs[0]) return ys[0]
    for (i in 1 until xs.size) {
        if (x <= xs[i]) return ys[i - 1] + (ys[i] - ys[i - 1]) * (x - xs[i - 1]) / (xs[i] - xs[i - 1])
    }
    return ys[ys.size - 1]
}

internal const val MELT_WIDTH = 24
internal const val MELT_HEIGHT = 160

/** The row of colors and the light ceiling are blurred at this fineness. */
private const val ACROSS = 390
private const val DOWN = 866
private const val ACROSS_BLUR = 24f
private const val DOWN_BLUR = 22f

/** The text over the background: the title's white, the times' quieter one, and how far under the title the times are. */
private const val TITLE_ALPHA = 0.78f
private const val TIMES_ALPHA = 0.62f
private const val TIMES_BELOW = 0.12f

/** A little over 4.5 to 1, so rounding to a screen's colors doesn't take it under. */
private const val LEAST_CONTRAST = 4.55

private fun linear(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

private fun light(r: Float, g: Float, b: Float): Double = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)

/** White at [alpha] on that color, to 1. */
private fun contrastOn(r: Float, g: Float, b: Float, alpha: Float): Double {
    fun over(v: Float) = alpha + v * (1f - alpha)
    return (light(over(r), over(g), over(b)) + 0.05) / (light(r, g, b) + 0.05)
}

/** The most of [rgb] (from [at]) that [fits], scaled evenly so its hue and saturation stay. */
private inline fun dimTo(rgb: FloatArray, at: Int, fits: (Float, Float, Float) -> Boolean) {
    if (fits(rgb[at], rgb[at + 1], rgb[at + 2])) return
    var low = 0f
    var high = 1f
    repeat(14) {
        val k = (low + high) / 2
        if (fits(rgb[at] * k, rgb[at + 1] * k, rgb[at + 2] * k)) low = k else high = k
    }
    for (c in 0 until 3) rgb[at + c] *= low
}

private fun blur(values: FloatArray, sigma: Float): FloatArray {
    val reach = (sigma * 3).toInt()
    val weights = FloatArray(reach * 2 + 1) { exp(-0.5f * ((it - reach) / sigma).pow(2)) }
    val total = weights.sum()
    return FloatArray(values.size) { i ->
        var sum = 0f
        for (j in weights.indices) sum += weights[j] * values[(i + j - reach).coerceIn(0, values.size - 1)]
        sum / total
    }
}

private fun smoother(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6 - 15) + 10)
}

/**
 * The background's colors, [MELT_WIDTH] by [MELT_HEIGHT] over the whole screen, as red, green and blue from 0 to 1, row
 * by row. The six colors go straight down and only get deeper. [artEnd] and [titleTop] are where the cover ends and the
 * title begins, as parts of the screen's height; [dim] is how much "Dim bright covers" takes off.
 */
internal fun meltPixels(edges: CoverEdges, artEnd: Float, titleTop: Float, dim: Float): FloatArray {
    val dark = edges.darkFoot
    var source = edges.columns
    if (dark) {
        // A nearly black foot: the cover's vivid color is carried down in its place.
        val (hue, saturation, _) = Palette.hsl(edges.vivid)
        val deep = Palette.hslColor(hue, maxOf(saturation, 0.75f), 0.27f)
        source = source.map { Palette.mix(it, deep, 0.88f) }
    }
    val last = source.size - 1
    // Each color takes a share of its neighbors'.
    val columns = Array(3) { c ->
        val own = FloatArray(source.size) { i -> source[i].let { if (c == 0) it.red else if (c == 1) it.green else it.blue } }
        FloatArray(source.size) { (own[maxOf(it - 1, 0)] + 2 * own[it] + own[minOf(it + 1, last)]) / 4 }
    }
    val row = Array(3) { c ->
        blur(
            FloatArray(ACROSS) { x ->
                val at = ((x + 0.5f) * source.size / ACROSS - 0.5f).coerceIn(0f, last.toFloat())
                val i = at.toInt().coerceAtMost(last - 1).coerceAtLeast(0)
                columns[c][i] + (columns[c][minOf(i + 1, last)] - columns[c][i]) * (at - i)
            },
            ACROSS_BLUR,
        )
    }

    // One steady deepening: a ceiling on the brightest column's light that never rises.
    var base = 0.0
    for (x in 0 until ACROSS) base = maxOf(base, light(row[0][x], row[1][x], row[2][x]))
    val places = floatArrayOf(
        0f, 0.641f * artEnd, 0.897f * artEnd, titleTop - 0.008f, titleTop + 0.061f, titleTop + 0.142f, titleTop + 0.246f, 1f,
    )
    for (i in 1 until places.size) places[i] = maxOf(places[i], places[i - 1] + 0.0001f)
    val flat = base.toFloat()
    val ceiling = if (!dark) {
        floatArrayOf(flat, flat, 0.19f, 0.105f, 0.078f, 0.050f, 0.034f, 0.018f)
    } else {
        // A red glow reads brighter than others at the same light, so it goes deeper.
        val hue = Palette.hsl(edges.vivid).first
        if (min(hue, 360f - hue) < 9f) {
            floatArrayOf(flat, flat, 0.034f, 0.024f, 0.020f, 0.016f, 0.012f, 0.006f)
        } else {
            floatArrayOf(flat, flat, 0.050f, 0.040f, 0.033f, 0.026f, 0.019f, 0.009f)
        }
    }
    for (i in ceiling.indices) ceiling[i] = minOf(ceiling[i], flat, if (i == 0) flat else ceiling[i - 1]).coerceAtLeast(0.00001f)
    val logs = FloatArray(ceiling.size) { ln(ceiling[it]) }
    val cap = blur(FloatArray(DOWN) { exp(along((it + 0.5f) / DOWN, places, logs)) }, DOWN_BLUR)

    // Sky blue deepens to a true blue, not to teal.
    val mean = Color(row[0].average().toFloat(), row[1].average().toFloat(), row[2].average().toFloat())
    val meanHue = Palette.hsl(mean).first
    val sky = !dark && meanHue > 180f && meanHue < 223f && maxOf(mean.red, mean.green, mean.blue) - minOf(mean.red, mean.green, mean.blue) > 0.08f
    val blue = floatArrayOf(0.82f, 0.97f, 1.14f)

    val out = FloatArray(MELT_WIDTH * MELT_HEIGHT * 3)
    val above = DoubleArray(MELT_WIDTH) { Double.MAX_VALUE }
    val dimmed = 1f - dim.coerceIn(0f, 1f)
    // Drawn stretched, a row shows as far as the next one, so what holds for the text starts a row early.
    val early = 1f / MELT_HEIGHT
    val turn = 0.62f * artEnd
    for (j in 0 until MELT_HEIGHT) {
        val y = (j + 0.5f) / MELT_HEIGHT
        val gain = if (base <= 0.00001) 1f else (cap[(y * DOWN).toInt().coerceAtMost(DOWN - 1)] / base.toFloat()).coerceIn(0f, 1f).pow(1f / 2.2f)
        val cooled = if (sky) smoother((y - turn) / (titleTop + 0.073f - turn).coerceAtLeast(0.01f)) else 0f
        // Keep the color as it darkens, so it does not turn to mud.
        val richer = 1.12f + 0.5f * smoother((y - turn) / (titleTop + 0.015f - turn).coerceAtLeast(0.01f))
        for (i in 0 until MELT_WIDTH) {
            val u = (i + 0.5f) / MELT_WIDTH
            val x = (u * ACROSS).toInt().coerceAtMost(ACROSS - 1)
            val at = (j * MELT_WIDTH + i) * 3
            for (c in 0 until 3) out[at + c] = row[c][x] * gain * (1f + cooled * (blue[c] - 1f))
            val gray = 0.299f * out[at] + 0.587f * out[at + 1] + 0.114f * out[at + 2]
            // A soft wide glow: the middle a touch lighter than the sides.
            val glow = if (dark) 0.86f + 0.14f * exp(-((u - 0.55f) / 0.436f).pow(2)) else 1f
            for (c in 0 until 3) out[at + c] = (gray + (out[at + c] - gray) * richer).coerceIn(0f, 1f) * glow * dimmed
            if (y >= titleTop - early) {
                val alpha = if (y >= titleTop + TIMES_BELOW - early) TIMES_ALPHA else TITLE_ALPHA
                dimTo(out, at) { r, g, b -> contrastOn(r, g, b, alpha) >= LEAST_CONTRAST }
            }
            val most = above[i]
            dimTo(out, at) { r, g, b -> light(r, g, b) <= most }
            above[i] = light(out[at], out[at + 1], out[at + 2])
        }
    }
    return out
}

/** The background of the whole screen as a small picture, to be drawn stretched with filtering. See [meltPixels]. */
// The half floats go straight into the buffer, as the bits they are.
@SuppressLint("HalfFloat")
fun meltPicture(edges: CoverEdges, artEnd: Float, titleTop: Float, dim: Float): Bitmap {
    val rgb = meltPixels(edges, artEnd, titleTop, dim)
    // Half floats, so the slow darkening has no steps in it.
    val bitmap = Bitmap.createBitmap(MELT_WIDTH, MELT_HEIGHT, Bitmap.Config.RGBA_F16)
    // Some Android versions keep such a picture in linear light.
    val space = bitmap.colorSpace
    val straight = space == ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB) || space == ColorSpace.get(ColorSpace.Named.LINEAR_SRGB)
    val one = Half.toHalf(1f)
    val halves = ShortArray(MELT_WIDTH * MELT_HEIGHT * 4)
    for (p in 0 until MELT_WIDTH * MELT_HEIGHT) {
        for (c in 0 until 3) {
            val v = rgb[p * 3 + c]
            halves[p * 4 + c] = Half.toHalf(if (straight) linear(v).toFloat() else v)
        }
        halves[p * 4 + 3] = one
    }
    bitmap.copyPixelsFromBuffer(ShortBuffer.wrap(halves))
    return bitmap
}

/** The cover that played last and its edge colors, as kept on the disk for the next start. */
internal data class LastEdges(val cover: String, val crop: Int, val edges: CoverEdges) {
    /** As one line, the cover last, as it may have anything in it. */
    fun encode(): String = with(edges) {
        "1 ${columns.joinToString(" ") { it.toArgb().toString() }} ${top.toArgb()} $topLuma ${vivid.toArgb()} $darkFoot $sourceWidth $sourceHeight $crop $cover"
    }

    companion object {
        /** What [encode] wrote; null for anything else. */
        fun decode(line: String?): LastEdges? {
            val parts = line?.split(' ', limit = 15)?.takeIf { it.size == 15 && it[0] == "1" } ?: return null
            val columns = (1..COLUMNS).map { Color(parts[it].toIntOrNull() ?: return null) }
            val top = parts[7].toIntOrNull() ?: return null
            val topLuma = parts[8].toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
            val vivid = parts[9].toIntOrNull() ?: return null
            val darkFoot = parts[10].toBooleanStrictOrNull() ?: return null
            val width = parts[11].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val height = parts[12].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val crop = parts[13].toIntOrNull()?.takeIf { it > 0 } ?: return null
            if (parts[14].isBlank()) return null
            return LastEdges(parts[14], crop, CoverEdges(columns, Color(top), topLuma, Color(vivid), darkFoot, width, height))
        }
    }
}

/** The edge colors of the covers used last, by cover and crop, with the last played one's kept across starts. */
object CoverEdgeCache {
    private const val MOST = 32
    private const val FILE = "last_cover"
    private const val KEY = "edges"

    /** A picture is read at its own size up to this, so its real size is known, and then copied down to [SMALL]. */
    private const val MOST_SIDE = 2048
    private const val SMALL = 96

    private val kept = object : LinkedHashMap<Pair<String, Int>, CoverEdges>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, CoverEdges>?): Boolean = size > MOST
    }
    private val loading = HashMap<Pair<String, Int>, Deferred<CoverEdges?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // The cover that played last, which other covers can't push out.
    private var pinned: LastEdges? = null

    @Volatile
    private var restored = false

    /** Crops this close are one, so a layout's rounding doesn't load a cover again. */
    private fun key(url: String, crop: Float) = url to (crop * 200).roundToInt()

    /** The colors of [url] cut to [crop], if they are known now. */
    fun peek(url: String, crop: Float): CoverEdges? {
        val key = key(url, crop)
        return synchronized(kept) { kept[key] ?: pinned?.takeIf { it.cover == key.first && it.crop == key.second }?.edges }
    }

    /** Reads the last cover's colors off the disk, once, so [peek] has them in the first frame. Not for the main thread. */
    fun restore(context: Context) {
        if (restored) return
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val saved = LastEdges.decode(try { prefs.getString(KEY, null) } catch (_: ClassCastException) { null })
        synchronized(kept) {
            if (pinned == null) pinned = saved
            restored = true
        }
    }

    /** Keeps [url]'s colors, the playing cover's, for the next start. */
    fun keep(context: Context, url: String, crop: Float, edges: CoverEdges) {
        val last = LastEdges(url, key(url, crop).second, edges)
        synchronized(kept) {
            if (pinned == last) return
            pinned = last
        }
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit { putString(KEY, last.encode()) }
    }

    /** The colors of [url] cut to [crop]; null when the cover can't be had now. */
    suspend fun load(context: Context, url: String, crop: Float): CoverEdges? {
        peek(url, crop)?.let { return it }
        if (!restored) {
            withContext(Dispatchers.IO) { restore(context) }
            peek(url, crop)?.let { return it }
        }
        val app = context.applicationContext
        val key = key(url, crop)
        val job = synchronized(loading) {
            loading[key] ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    read(app, url, crop)?.also { synchronized(kept) { kept[key] = it } }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    synchronized(loading) { loading.remove(key) }
                }
            }.also { loading[key] = it }
        }
        return job.await()
    }

    private suspend fun read(context: Context, url: String, crop: Float): CoverEdges? {
        // Through the app's loader, so a video thumbnail has its other sizes to fall back to and its black bars cut.
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(MOST_SIDE)
            .precision(Precision.INEXACT)
            .allowHardware(false)
            // It is large and only read once.
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return null
        return withContext(Dispatchers.Default) {
            val full = result.image.toBitmap()
            var small = full
            // Halved step by step, so every point of the large one counts.
            while (minOf(small.width, small.height) >= SMALL * 2) {
                small = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
            }
            val scale = SMALL.toFloat() / minOf(small.width, small.height)
            if (scale < 1f) {
                small = Bitmap.createScaledBitmap(
                    small, (small.width * scale).roundToInt().coerceAtLeast(1), (small.height * scale).roundToInt().coerceAtLeast(1), true,
                )
            }
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            coverEdges(pixels, small.width, small.height, crop, full.width, full.height)
        }
    }
}
