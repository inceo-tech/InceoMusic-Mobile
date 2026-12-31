package io.github.grapedjuice.ytmrs.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The full-screen cover: how it dissolves into the background, the shade under the top bar, and the
 * swipe to the next one. The next cover pours in behind a thick curved edge that bulges where the
 * finger is, and the background changes color along with it.
 */

/** How much of the art area, from its bottom, the cover dissolves over. */
internal const val DISSOLVE_PART = 0.42f

/** How far down the top shade reaches. */
internal val TOP_SHADE_HEIGHT = 150.dp

/* The front, in dp on a screen [LIQUID_WIDTH] wide. */
private const val LIQUID_WIDTH = 390f
private const val HALF = 13f
private const val BULGE = 110f
private const val SPREAD = 150f
private const val LENS = 22f
private const val PUSH = 10f
private const val BLUR = 9f
private const val DRIFT = 20f
private const val BACK_HALF = 170f
private const val LEAD = 0.35f
private const val SHINE = 0.11f
private const val SHADE = 0.24f
private const val FINGER_TOP = 60f
private const val FINGER_BOTTOM = 420f

/** The height of the art area the blur widths are measured on. */
private const val BLUR_ON = 468f

private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

private fun smoother(t: Float): Float = t * t * t * (t * (t * 6f - 15f) + 10f)

/** What the dissolve takes away, over the last [DISSOLVE_PART] of [height]. */
private fun dissolveBrush(height: Float): Brush {
    val stops = Array(17) { i -> i / 16f to Color.Black.copy(alpha = smoother(i / 16f)) }
    return Brush.verticalGradient(*stops, startY = height * (1f - DISSOLVE_PART), endY = height)
}

/** The top shade's gradient: [shade] at y = 0, gone at [height] px. */
private fun topShadeBrush(shade: Color, height: Float): Brush {
    val stops = Array(19) { i -> i / 18f to shade.copy(alpha = shade.alpha * (1f - smooth(i / 18f))) }
    return Brush.verticalGradient(*stops, startY = 0f, endY = height)
}

/**
 * What a resting full-screen cover has on it, in an art area [height] px tall from the top: the [shade] under the top
 * bar, reaching [reach] down, and the dissolve at its foot, which takes away from the layer it is drawn in.
 * [amount] 1 is all of both, 0 leaves the cover as it is and costs nothing.
 */
internal fun DrawScope.drawCoverEnds(height: Float, shade: Color, reach: Float, amount: Float) {
    if (amount <= 0f || height <= 0f) return
    if (shade.alpha > 0f) {
        drawRect(topShadeBrush(shade.copy(alpha = shade.alpha * amount), reach), size = Size(size.width, min(reach, height)))
    }
    // A little past the end, or the edge's own half-covered row is left behind.
    drawRect(dissolveBrush(height), size = Size(size.width, height + 2f), alpha = amount, blendMode = BlendMode.DstOut)
}

/** [progress], 0 to 1, moving faster at its two ends than in the middle: the picture answers the first pixels. */
internal fun liquidLead(progress: Float): Float {
    val f = progress.coerceIn(0f, 1f)
    return f + LEAD * f * (1f - f) * (1f - 2f * f)
}

/** How hard the front is bent at [led], a progress from [liquidLead]: not at all at both ends. */
private fun bend(led: Float, power: Float): Float =
    if (led <= 0f || led >= 1f) 0f else sin(PI.toFloat() * led).coerceAtLeast(0f).pow(power)

/** Where a front [half] wide is, at [led], before it bulges: just off one side, then just off the other. */
private fun straight(led: Float, width: Float, half: Float): Float = (1f - led) * (width + half) + led * -half

/** 1 when the next cover is at the finger's height and less the farther [y] is from it. */
private fun near(y: Float, fingerY: Float, width: Float): Float {
    val yy = (y - fingerY) / (SPREAD * width / LIQUID_WIDTH)
    return exp(-yy * yy)
}

/**
 * The x of the front between the two covers in row [y], on a screen [width] px wide with the finger
 * at [fingerY]. [direction] -1: the next cover comes from the right and is right of it, 1: the
 * previous one comes from the left and is left of it.
 */
internal fun liquidFront(progress: Float, direction: Int, width: Float, y: Float, fingerY: Float): Float {
    val k = width / LIQUID_WIDTH
    val led = liquidLead(progress)
    val x = straight(led, width, (HALF + 4f) * k) - BULGE * k * bend(led, 0.7f) * near(y, fingerY, width)
    return if (direction > 0) width - x else x
}

/** The middle of the background's change of color in row [y], as [liquidFront] is for the covers. */
private fun backFront(progress: Float, direction: Int, width: Float, y: Float, fingerY: Float): Float {
    val k = width / LIQUID_WIDTH
    val led = liquidLead(progress)
    val x = straight(led, width, BACK_HALF * k) - BULGE * k * bend(led, 0.7f) * near(y, fingerY, width)
    return if (direction > 0) width - x else x
}

private fun clampFinger(y: Float, width: Float): Float {
    val k = width / LIQUID_WIDTH
    return y.coerceIn(FINGER_TOP * k, FINGER_BOTTOM * k)
}

/** Places a picture [w] by [h] over the art area, evenly scaled and cropped to the middle. */
private fun cropTo(art: Size, w: Int, h: Int): Matrix {
    val s = max(art.width / w, art.height / h)
    return Matrix().apply {
        setScale(s, s)
        postTranslate((art.width - w * s) / 2f, (art.height - h * s) / 2f)
    }
}

/** A cover's two out of focus copies, the lighter one first. */
internal class SoftCovers(val some: Bitmap, val more: Bitmap)

/** The copies made so far, for as long as their cover is around. */
private val softCovers = WeakHashMap<Bitmap, SoftCovers>()

private fun softOf(cover: Bitmap): SoftCovers? = synchronized(softCovers) { softCovers[cover] }

/**
 * Makes the out of focus copies of [cover] ahead of a swipe, off the main thread. Without them the
 * front's edge is drawn with the sharp cover. Nothing to do before Android 13.
 */
internal suspend fun prepareLiquid(cover: Bitmap): SoftCovers? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    softOf(cover)?.let { return it }
    return withContext(Dispatchers.Default) {
        // A cover that can't be read, or is gone by now, is drawn sharp.
        runCatching { SoftCovers(soften(cover, 234, 3f), soften(cover, 117, 9f)) }.getOrNull()
            ?.also { synchronized(softCovers) { softCovers[cover] = it } }
    }
}

/** [cover] with [side] points along its shorter side at most, blurred by [sigma] dp of the art area. */
private fun soften(cover: Bitmap, side: Int, sigma: Float): Bitmap {
    val short = min(side, min(cover.width, cover.height))
    var from = cover
    // Halved while it is more than twice too big, so no detail flickers through.
    while (min(from.width, from.height) >= short * 2) {
        from = Bitmap.createScaledBitmap(from, max(1, from.width / 2), max(1, from.height / 2), true)
    }
    val s = short.toFloat() / min(cover.width, cover.height)
    val w = max(1, (cover.width * s).roundToInt())
    val h = max(1, (cover.height * s).roundToInt())
    val small = Bitmap.createScaledBitmap(from, w, h, true)
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    return Bitmap.createBitmap(blurred(px, w, h, sigma / BLUR_ON * short), w, h, Bitmap.Config.ARGB_8888)
}

/** A gaussian blur of opaque [pixels], averaged in light and not in the stored values. */
private fun blurred(pixels: IntArray, w: Int, h: Int, sigma: Float): IntArray {
    val r = ceil(sigma * 3f).toInt()
    if (r < 1) return pixels
    val weights = FloatArray(r * 2 + 1) { exp(-((it - r) * (it - r)) / (2f * sigma * sigma)) }
    val total = weights.sum()
    for (i in weights.indices) weights[i] /= total
    val light = FloatArray(w * h * 3)
    for (i in 0 until w * h) {
        for (c in 0 until 3) {
            val v = (pixels[i] shr (16 - c * 8) and 0xFF) / 255f
            light[i * 3 + c] = v * v
        }
    }
    val across = FloatArray(light.size)
    for (y in 0 until h) for (x in 0 until w) for (i in -r..r) {
        val from = (y * w + (x + i).coerceIn(0, w - 1)) * 3
        for (c in 0 until 3) across[(y * w + x) * 3 + c] += light[from + c] * weights[i + r]
    }
    val down = FloatArray(light.size)
    for (y in 0 until h) for (i in -r..r) {
        val row = (y + i).coerceIn(0, h - 1) * w
        for (x in 0 until w * 3) down[y * w * 3 + x] += across[row * 3 + x] * weights[i + r]
    }
    return IntArray(w * h) { i ->
        var argb = 0xFF shl 24
        for (c in 0 until 3) argb = argb or ((sqrt(down[i * 3 + c]) * 255f).roundToInt().coerceIn(0, 255) shl (16 - c * 8))
        argb
    }
}

/**
 * The swipe from [from] to [to] on a full-screen cover: background, both covers with their dissolve
 * and the top shade. At [progress] 0 it is [from] at rest, at 1 it is [to]; in between the front is
 * where [liquidFront] says, a bit ahead of the plain progress at both ends.
 *
 * [art] is the area of the cover, from the top left corner. [fromMelt] and [toMelt] are the small
 * background pictures, stretched over everything; without them only the covers are drawn.
 * [direction] -1: the next cover comes in from the right, 1: the previous one from the left.
 * [fingerY] is the finger's height in px, where the front bulges.
 *
 * The bitmaps must be ones the app can read (not hardware ones). Nothing is composed again while
 * it moves. Before Android 13 the front is a plain soft edge.
 */
@Composable
fun LiquidCover(
    from: Bitmap,
    to: Bitmap,
    fromMelt: Bitmap?,
    toMelt: Bitmap?,
    fromShade: Color,
    toShade: Color,
    art: Size,
    progress: () -> Float,
    direction: () -> Int,
    fingerY: () -> Float,
    modifier: Modifier = Modifier,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ShaderLiquidCover(from, to, fromMelt, toMelt, fromShade, toShade, art, progress, direction, fingerY, modifier)
    } else {
        PlainLiquidCover(from, to, fromMelt, toMelt, fromShade, toShade, art, progress, direction, fingerY, modifier)
    }
}

/** [LiquidCover] drawn with ordinary masks: the same front and the same ends, without the refraction. */
@Composable
internal fun PlainLiquidCover(
    from: Bitmap,
    to: Bitmap,
    fromMelt: Bitmap?,
    toMelt: Bitmap?,
    fromShade: Color,
    toShade: Color,
    art: Size,
    progress: () -> Float,
    direction: () -> Int,
    fingerY: () -> Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.fillMaxSize().drawWithCache {
            val painter = PlainPainter(from, to, fromMelt, toMelt, fromShade, toShade, art, TOP_SHADE_HEIGHT.toPx())
            onDrawBehind {
                with(painter) { frame(progress().coerceIn(0f, 1f), direction(), clampFinger(fingerY(), size.width)) }
            }
        },
    )
}

/** Draws a frame of the swipe without a shader. All it needs is made once. */
private class PlainPainter(
    private val from: Bitmap,
    private val to: Bitmap,
    private val fromMelt: Bitmap?,
    private val toMelt: Bitmap?,
    fromShade: Color,
    toShade: Color,
    private val art: Size,
    private val shadeHeight: Float,
) {
    private val fromShadeBrush = topShadeBrush(fromShade, shadeHeight)
    private val toShadeBrush = topShadeBrush(toShade, shadeHeight)
    private val dissolve = dissolveBrush(art.height.coerceAtLeast(1f))
    private val fromPlace = cropTo(art, from.width, from.height)
    private val toPlace = cropTo(art, to.width, to.height)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val whole = RectF()
    private val matrix = Matrix()
    private val values = FloatArray(9).also { it[4] = 1f; it[8] = 1f }

    // The masks: 0 to 1 across the front, and 1 to 0.
    private val coverIn = ramp(rising = true, ::smooth)
    private val coverOut = ramp(rising = false, ::smooth)
    private val backIn = ramp(rising = true, ::smoother)
    private val backOut = ramp(rising = false, ::smoother)
    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    private fun ramp(rising: Boolean, curve: (Float) -> Float): LinearGradient {
        val at = FloatArray(9) { it / 8f }
        val colors = IntArray(9) { Color.Black.copy(alpha = curve(if (rising) at[it] else 1f - at[it])).toArgb() }
        return LinearGradient(0f, 0f, 1f, 0f, colors, at, Shader.TileMode.CLAMP)
    }

    fun DrawScope.frame(progress: Float, direction: Int, fingerY: Float) {
        val k = size.width / LIQUID_WIDTH
        drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            val moving = progress > 0f && progress < 1f
            whole.set(0f, 0f, size.width, size.height)

            // The background: the old color, and the new one behind its own wide front.
            val a = fromMelt?.takeUnless { it.isRecycled }
            val b = toMelt?.takeUnless { it.isRecycled }
            val frontBack = { y: Float -> backFront(progress, direction, size.width, y, fingerY) }
            if (a != null && progress < 1f) {
                // With nothing to take its place, the old color has to leave by itself.
                if (moving && b == null) {
                    c.saveLayer(whole, null)
                    c.drawBitmap(a, null, whole, picture)
                    cut(c, size.height, BACK_HALF * k, if (direction > 0) backIn else backOut, frontBack)
                    c.restore()
                } else {
                    c.drawBitmap(a, null, whole, picture)
                }
            }
            if (b != null && progress > 0f) {
                if (moving) {
                    c.saveLayer(whole, null)
                    c.drawBitmap(b, null, whole, picture)
                    cut(c, size.height, BACK_HALF * k, if (direction > 0) backOut else backIn, frontBack)
                    c.restore()
                } else {
                    c.drawBitmap(b, null, whole, picture)
                }
            }

            if (art.width <= 0f || art.height <= 0f) return@drawIntoCanvas
            val layer = c.saveLayer(0f, 0f, art.width, art.height, null)
            if (progress < 1f) cover(c, from, fromPlace, fromShadeBrush)
            if (progress > 0f) {
                if (moving) c.saveLayer(0f, 0f, art.width, art.height, null)
                cover(c, to, toPlace, toShadeBrush)
                if (moving) {
                    cut(c, art.height, HALF * k, if (direction > 0) coverOut else coverIn) { y ->
                        liquidFront(progress, direction, size.width, y, fingerY)
                    }
                    c.restore()
                }
            }
            // A little past the end, as at rest: the edge's own half-covered row is left behind otherwise.
            drawRect(dissolve, size = Size(art.width, art.height + 2f), blendMode = BlendMode.DstOut)
            c.restoreToCount(layer)
        }
    }

    private fun DrawScope.cover(c: android.graphics.Canvas, bitmap: Bitmap, place: Matrix, shade: Brush) {
        if (bitmap.isRecycled) return
        c.drawBitmap(bitmap, place, picture)
        drawRect(shade, size = Size(art.width, min(shadeHeight, art.height)))
    }

    /**
     * Cuts the layer on top along [front], [half] to each side of it, down to [height]. It is done in
     * strips, each slanted as the front is there, so the edge is one unbroken curve.
     */
    private fun cut(c: android.graphics.Canvas, height: Float, half: Float, ramp: LinearGradient, front: (Float) -> Float) {
        var top = 0f
        var x = front(0f)
        for (i in 1..STRIPS) {
            val bottom = if (i == STRIPS) height else floor(height * i / STRIPS)
            if (bottom <= top) continue
            val next = front(bottom)
            val slope = (next - x) / (bottom - top)
            values[0] = half * 2f
            values[1] = slope
            values[2] = x - slope * top - half
            matrix.setValues(values)
            ramp.setLocalMatrix(matrix)
            mask.shader = ramp
            c.drawRect(0f, top, whole.right, bottom, mask)
            top = bottom
            x = next
        }
    }

    private companion object {
        const val STRIPS = 32
    }
}

/** One cover's three pictures for the shader: sharp and its two soft copies, or sharp three times until they are made. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun RuntimeShader.cover(names: Array<String>, bitmap: Bitmap, soft: SoftCovers?, art: Size) {
    val pictures = arrayOf(bitmap, soft?.some ?: bitmap, soft?.more ?: bitmap)
    for (i in pictures.indices) {
        val p = pictures[i]
        val place = cropTo(art, bitmap.width, bitmap.height)
        place.preScale(bitmap.width.toFloat() / p.width, bitmap.height.toFloat() / p.height)
        setInputShader(names[i], linearShader(p, place))
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun linearShader(bitmap: Bitmap, place: Matrix): BitmapShader =
    BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        filterMode = BitmapShader.FILTER_MODE_LINEAR
        setLocalMatrix(place)
    }

/** The soft copies of [cover], once they are made. */
@Composable
private fun softState(cover: Bitmap): State<SoftCovers?> = key(cover) {
    produceState(softOf(cover), cover) { value = prepareLiquid(cover) }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun ShaderLiquidCover(
    from: Bitmap,
    to: Bitmap,
    fromMelt: Bitmap?,
    toMelt: Bitmap?,
    fromShade: Color,
    toShade: Color,
    art: Size,
    progress: () -> Float,
    direction: () -> Int,
    fingerY: () -> Float,
    modifier: Modifier,
) {
    val fromSoft = softState(from)
    val toSoft = softState(to)
    Box(
        modifier.fillMaxSize().drawWithCache {
            val plain = PlainPainter(from, to, fromMelt, toMelt, fromShade, toShade, art, TOP_SHADE_HEIGHT.toPx())
            val width = size.width
            val k = width / LIQUID_WIDTH
            val usable = !from.isRecycled && !to.isRecycled && width > 0f && size.height > 0f && art.width > 0f && art.height > 0f
            val shader = if (usable) RuntimeShader(LIQUID) else null
            if (shader != null) {
                shader.cover(arrayOf("a0", "a1", "a2"), from, fromSoft.value, art)
                shader.cover(arrayOf("b0", "b1", "b2"), to, toSoft.value, art)
                fun back(name: String, has: String, melt: Bitmap?) {
                    val there = melt?.takeUnless { it.isRecycled }
                    // Every input needs a picture: without one, the cover stands in and is not looked at.
                    val picture = there ?: from
                    val place = Matrix().apply { setScale(width / picture.width, size.height / picture.height) }
                    shader.setInputShader(name, linearShader(picture, place))
                    shader.setFloatUniform(has, if (there != null) 1f else 0f)
                }
                back("backA", "hasA", fromMelt)
                back("backB", "hasB", toMelt)
                shader.setFloatUniform("size", width, size.height)
                shader.setFloatUniform("art", art.width, art.height)
                shader.setFloatUniform("k", k)
                shader.setFloatUniform("shadeEnd", TOP_SHADE_HEIGHT.toPx())
                shader.setFloatUniform("shadeA", fromShade.red, fromShade.green, fromShade.blue, fromShade.alpha)
                shader.setFloatUniform("shadeB", toShade.red, toShade.green, toShade.blue, toShade.alpha)
            }
            val brush = shader?.let { ShaderBrush(it) }
            onDrawBehind {
                val p = progress().coerceIn(0f, 1f)
                val toward = direction()
                val finger = clampFinger(fingerY(), width)
                if (shader == null || brush == null || from.isRecycled || to.isRecycled) {
                    with(plain) { frame(p, toward, finger) }
                    return@onDrawBehind
                }
                val led = liquidLead(p)
                shader.setFloatUniform("led", led)
                shader.setFloatUniform("side", if (toward > 0) -1f else 1f)
                shader.setFloatUniform("finger", finger)
                shader.setFloatUniform("bulge", BULGE * k * bend(led, 0.7f))
                shader.setFloatUniform("amp", bend(led, 0.8f))
                shader.setFloatUniform("frontAt", straight(led, width, (HALF + 4f) * k))
                shader.setFloatUniform("backAt", straight(led, width, BACK_HALF * k))
                drawRect(brush, topLeft = Offset.Zero, size = size)
            }
        },
    )
}

/**
 * The liquid front. Everything is worked out as if the new cover came from the right (u runs that
 * way); side is -1 when it comes from the left. d is the distance from the front, positive inside
 * the new cover. Beside the front the new cover is seen through a lens and the old one is pushed
 * aside, both a little out of focus, with a line of shine inside the edge and a shadow ahead of it.
 * Colors are mixed in OKLab with the saturation held, so half way is a color and not gray.
 */
internal const val LIQUID = """
uniform shader a0;
uniform shader a1;
uniform shader a2;
uniform shader b0;
uniform shader b1;
uniform shader b2;
uniform shader backA;
uniform shader backB;
uniform float hasA;
uniform float hasB;
uniform float2 size;
uniform float2 art;
uniform float k;
uniform float shadeEnd;
uniform float4 shadeA;
uniform float4 shadeB;
uniform float led;
uniform float side;
uniform float finger;
uniform float bulge;
uniform float amp;
uniform float frontAt;
uniform float backAt;

const float HALF_WIDE = $HALF;
const float SPREAD_Y = $SPREAD;
const float LENS_BY = $LENS;
const float PUSH_BY = $PUSH;
const float BLUR_MOST = $BLUR;
const float DRIFT_BY = $DRIFT;
const float BACK_WIDE = $BACK_HALF;
const float SHINE_BY = $SHINE;
const float SHADE_BY = $SHADE;
const float DISSOLVE = $DISSOLVE_PART;

float smoother(float from, float to, float x) {
    float t = clamp((x - from) / (to - from), 0.0, 1.0);
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
}

float bell(float x) { return exp(-x * x); }

float3 toLin(float3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, float3(2.4)), step(float3(0.04045), c));
}

float3 toSrgb(float3 c) {
    float3 v = clamp(c, 0.0, 1.0);
    return mix(v * 12.92, 1.055 * pow(v, float3(1.0 / 2.4)) - 0.055, step(float3(0.0031308), v));
}

float3 toLab(float3 c) {
    float3x3 cone = float3x3(
        0.4122214708, 0.2119034982, 0.0883024619,
        0.5363325363, 0.6806995451, 0.2817188376,
        0.0514459929, 0.1073969566, 0.6299787005);
    float3x3 opp = float3x3(
        0.2104542553, 1.9779984951, 0.0259040371,
        0.7936177850, -2.4285922050, 0.7827717662,
        -0.0040720468, 0.4505937099, -0.8086757660);
    float3 l = pow(max(cone * toLin(c), float3(0.0)), float3(1.0 / 3.0));
    return opp * l;
}

float3 fromLab(float3 x) {
    float3x3 opp = float3x3(
        1.0, 1.0, 1.0,
        0.3963377774, -0.1055613458, -0.0894841775,
        0.2158037573, -0.0638541728, -1.2914855480);
    float3x3 cone = float3x3(
        4.0767416621, -1.2684380046, -0.0041960863,
        -3.3077115913, 2.6097574011, -0.7034186147,
        0.2309699292, -0.3413193965, 1.7076147010);
    float3 l = opp * x;
    return toSrgb(cone * (l * l * l));
}

float3 mixLab(float3 a, float3 b, float w) {
    if (w <= 0.0) { return a; }
    if (w >= 1.0) { return b; }
    float3 x = toLab(a);
    float3 y = toLab(b);
    float3 m = mix(x, y, w);
    float want = mix(length(x.yz), length(y.yz), w);
    float have = length(m.yz);
    float keep = mix(1.0, min(want / max(have, 0.0001), 1.5), 0.75);
    return fromLab(float3(m.x, m.y * keep, m.z * keep));
}

float3 shaded(float3 col, float4 s, float y) {
    return mix(col, s.rgb, s.a * (1.0 - smoothstep(0.0, shadeEnd, y)));
}

float3 fromArt(float2 q, float blur) {
    float3 col;
    if (blur <= 0.02) {
        col = float3(a0.eval(q).rgb);
    } else if (blur < 3.0) {
        col = mix(float3(a0.eval(q).rgb), float3(a1.eval(q).rgb), blur / 3.0);
    } else {
        col = mix(float3(a1.eval(q).rgb), float3(a2.eval(q).rgb), min((blur - 3.0) / 6.0, 1.0));
    }
    return shaded(col, shadeA, q.y);
}

float3 toArt(float2 q, float blur) {
    float3 col;
    if (blur <= 0.02) {
        col = float3(b0.eval(q).rgb);
    } else if (blur < 3.0) {
        col = mix(float3(b0.eval(q).rgb), float3(b1.eval(q).rgb), blur / 3.0);
    } else {
        col = mix(float3(b1.eval(q).rgb), float3(b2.eval(q).rgb), min((blur - 3.0) / 6.0, 1.0));
    }
    return shaded(col, shadeB, q.y);
}

half4 main(float2 c) {
    float u = side > 0.0 ? c.x : size.x - c.x;
    float spread = SPREAD_Y * k;
    float yy = (c.y - finger) / spread;
    float g = exp(-yy * yy);

    // The background changes along a wide front of the same shape.
    float cb = backAt - bulge * g;
    float wb = smoother(cb - BACK_WIDE * k, cb + BACK_WIDE * k, u);
    float3 back = float3(0.0);
    if (hasA > 0.5 && hasB > 0.5) {
        back = mixLab(float3(backA.eval(c).rgb), float3(backB.eval(c).rgb), wb);
    } else if (hasA > 0.5) {
        back = float3(backA.eval(c).rgb);
    } else if (hasB > 0.5) {
        back = float3(backB.eval(c).rgb);
    }
    float backAlpha = mix(hasA, hasB, wb);

    float alpha = 0.0;
    if (c.y < art.y && c.x < art.x) {
        alpha = 1.0 - smoother(art.y * (1.0 - DISSOLVE), art.y, c.y);
    }

    float3 col = float3(0.0);
    if (alpha > 0.0) {
        float front = frontAt - bulge * g;
        float slope = bulge * g * 2.0 * yy / spread;
        float len = sqrt(1.0 + slope * slope);
        float d = (u - front) / len;
        float2 inward = float2(side, -slope) / len;
        float halfWide = HALF_WIDE * k;
        float w = smoothstep(-halfWide, halfWide, d);

        float lensBy = d > -halfWide ? bell(max(d, 0.0) / (34.0 * k)) : 0.0;
        float pushBy = d < halfWide ? bell(min(d, 0.0) / (30.0 * k)) : 0.0;
        float2 qa = c + float2(side * DRIFT_BY * k * led, 0.0) - inward * (PUSH_BY * k * amp * pushBy);
        float2 qb = c - float2(side * DRIFT_BY * k * (1.0 - led), 0.0) + inward * (LENS_BY * k * amp * lensBy);

        float3 ca = float3(0.0);
        float3 cc = float3(0.0);
        if (w < 1.0) { ca = fromArt(qa, BLUR_MOST * smoothstep(0.0, 0.5, w)); }
        if (w > 0.0) { cc = toArt(qb, BLUR_MOST * smoothstep(0.0, 0.5, 1.0 - w)); }
        col = mixLab(ca, cc, w);

        float shine = bell((d - 10.0 * k) / (10.0 * k));
        float shadow = bell((d + 20.0 * k) / (26.0 * k)) * (1.0 - smoothstep(-8.0 * k, 12.0 * k, d));
        col *= 1.0 - SHADE_BY * amp * shadow;
        col += (1.0 - col) * SHINE_BY * amp * shine;
    }

    float under = backAlpha * (1.0 - alpha);
    float total = alpha + under;
    float grain = (fract(52.9829189 * fract(dot(c, float2(0.06711056, 0.00583715)))) - 0.5) / 255.0;
    float3 rgb = col * alpha + back * under + float3(grain * under);
    rgb = clamp(rgb, float3(0.0), float3(total));
    return half4(half3(rgb), half(total));
}
"""
