package com.simoria.ui.menu

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

// ---------------------------------------------------------------------------
// Sunlit tabletop palette
// ---------------------------------------------------------------------------

internal val SkyTop = Color(0xFF6EAFBF)
internal val SkyUpper = Color(0xFF98C9CC)
internal val SkyMid = Color(0xFFC6DFD3)
internal val SkyHorizon = Color(0xFFF1E5C4)
internal val SkyMist = Color(0xFFFBF2DA)

internal val WarmGlow = Color(0xFFFFE9B0)

internal val HillFar = Color(0xFF9DBFA0)
internal val HillMid = Color(0xFF7FAA7C)
internal val HillNear = Color(0xFF5E8A5F)

internal val EarthTop = Color(0xFFA78660)
internal val EarthMid = Color(0xFF7A5C3D)
internal val EarthDeep = Color(0xFF4E3826)
internal val StrataLight = Color(0xFFC4A87C)
internal val StrataDark = Color(0xFF3B2A1B)

internal val MeadowLight = Color(0xFFB4D68C)
internal val MeadowMid = Color(0xFF8FBC72)
internal val MeadowDeep = Color(0xFF6C9A5A)

internal val PondTeal = Color(0xFF58A9AE)
internal val PondShimmer = Color(0xFFBFE7E4)

internal val PineDark = Color(0xFF395F45)
internal val PineMid = Color(0xFF4C7654)

internal val Ivory = Color(0xFFFFF9EA)
internal val Gold = Color(0xFFF2D48A)
internal val GoldDeep = Color(0xFFD9B264)
internal val Sage = Color(0xFF9CC7A4)
internal val Alabaster = Color(0xFFF6F2E4)

// ---------------------------------------------------------------------------
// Procedural paper grain — generated once, tiled as a shader, never redrawn
// ---------------------------------------------------------------------------

private const val GRAIN_SIZE = 192

private fun buildGrainBitmap(): ImageBitmap {
    val random = Random(0x51A07A1A)
    val size = GRAIN_SIZE
    val pixels = IntArray(size * size)
    for (i in pixels.indices) {
        val roll = random.nextInt(100)
        val alpha: Int
        val rgb: Int
        when {
            roll < 6 -> {
                alpha = 12 + random.nextInt(18)
                rgb = 0x00FFF8E2
            }
            roll < 11 -> {
                alpha = 5 + random.nextInt(9)
                rgb = 0x00FFF8E2
            }
            roll < 16 -> {
                alpha = 6 + random.nextInt(10)
                rgb = 0x00261E14
            }
            else -> {
                alpha = 0
                rgb = 0
            }
        }
        pixels[i] = if (alpha == 0) 0 else (alpha shl 24) or rgb
    }
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
    return bitmap.asImageBitmap()
}

/** Low-alpha speckle overlay that gives the backdrop a crafted, papery feel. */
@Composable
fun GrainOverlay(
    modifier: Modifier = Modifier,
    strength: Float = 0.85f
) {
    val bitmap = remember { buildGrainBitmap() }
    val brush = remember(bitmap) {
        ShaderBrush(ImageShader(bitmap, TileMode.Repeated, TileMode.Repeated))
    }
    Canvas(modifier) {
        drawRect(brush = brush, alpha = strength)
    }
}

// ---------------------------------------------------------------------------
// Layered procedural island backdrop
// ---------------------------------------------------------------------------

// Design space: 1000 wide x 560 tall, anchored to the bottom edge of the screen.
private const val DESIGN_W = 1000f
private const val DESIGN_H = 560f
private const val MOTION_SECONDS = 64f
private const val TAU = (2.0 * PI).toFloat()

private class CloudCircle(val dx: Float, val dy: Float, val radius: Float)

private class CloudSpec(
    val x: Float,
    val y: Float,
    val scale: Float,
    val speed: Float,
    val alpha: Float,
    val circles: List<CloudCircle>
)

private class MoteSpec(
    val x: Float,
    val y: Float,
    val speed: Float,
    val phase: Float,
    val radius: Float,
    val warm: Boolean
)

private class PineSpec(val x: Float, val baseY: Float, val height: Float, val halfWidth: Float)

private fun buildCleanLayerPaths(): Array<Path> {
    // 1) Far rolling hills (spans well beyond the design bounds so wide screens stay covered)
    val farHill = Path().apply {
        moveTo(-600f, DESIGN_H)
        lineTo(-600f, 396f)
        cubicTo(-420f, 356f, -260f, 418f, -90f, 396f)
        cubicTo(60f, 376f, 190f, 338f, 330f, 366f)
        cubicTo(470f, 394f, 590f, 356f, 720f, 366f)
        cubicTo(860f, 376f, 1000f, 342f, 1150f, 372f)
        cubicTo(1310f, 404f, 1450f, 360f, 1600f, 386f)
        lineTo(1600f, DESIGN_H)
        close()
    }

    // 2) Mid hill band
    val midHill = Path().apply {
        moveTo(-600f, DESIGN_H)
        lineTo(-600f, 452f)
        cubicTo(-380f, 420f, -180f, 462f, 20f, 448f)
        cubicTo(230f, 434f, 360f, 396f, 520f, 412f)
        cubicTo(690f, 430f, 810f, 400f, 980f, 420f)
        cubicTo(1140f, 438f, 1320f, 412f, 1600f, 442f)
        lineTo(1600f, DESIGN_H)
        close()
    }

    // 3) Floating island cut-away earth / stone body
    val earth = Path().apply {
        moveTo(130f, 322f)
        lineTo(870f, 322f)
        lineTo(852f, 358f)
        lineTo(812f, 374f)
        lineTo(786f, 416f)
        lineTo(726f, 438f)
        lineTo(676f, 480f)
        lineTo(590f, 502f)
        lineTo(520f, 526f)
        lineTo(446f, 502f)
        lineTo(356f, 476f)
        lineTo(300f, 440f)
        lineTo(232f, 416f)
        lineTo(196f, 374f)
        lineTo(158f, 354f)
        close()
    }

    // 4) Earth strata bands
    val strataLight = Path().apply {
        moveTo(170f, 356f)
        cubicTo(320f, 344f, 460f, 368f, 600f, 354f)
        cubicTo(700f, 344f, 772f, 352f, 836f, 346f)
        lineTo(818f, 364f)
        cubicTo(742f, 370f, 670f, 362f, 590f, 370f)
        cubicTo(450f, 384f, 320f, 362f, 186f, 372f)
        close()
    }
    val strataDark = Path().apply {
        moveTo(232f, 432f)
        cubicTo(340f, 448f, 440f, 464f, 540f, 454f)
        cubicTo(620f, 446f, 692f, 454f, 746f, 436f)
        lineTo(722f, 456f)
        cubicTo(680f, 474f, 610f, 470f, 540f, 474f)
        cubicTo(438f, 482f, 342f, 464f, 246f, 450f)
        close()
    }

    // 5) Meadow cap sitting on the island rim
    val meadow = Path().apply {
        moveTo(112f, 332f)
        cubicTo(112f, 304f, 162f, 288f, 242f, 292f)
        cubicTo(342f, 296f, 420f, 276f, 520f, 288f)
        cubicTo(620f, 300f, 720f, 282f, 800f, 294f)
        cubicTo(858f, 302f, 888f, 316f, 888f, 332f)
        cubicTo(800f, 344f, 700f, 336f, 600f, 340f)
        cubicTo(480f, 344f, 380f, 336f, 280f, 340f)
        cubicTo(200f, 344f, 140f, 342f, 112f, 332f)
        close()
    }

    // 6) Soft sunlit rim along the meadow crest
    val meadowRim = Path().apply {
        moveTo(116f, 328f)
        cubicTo(126f, 302f, 168f, 288f, 242f, 292f)
        cubicTo(342f, 296f, 420f, 276f, 520f, 288f)
        cubicTo(620f, 300f, 720f, 282f, 800f, 294f)
        cubicTo(850f, 301f, 878f, 312f, 886f, 326f)
    }

    // 7) Earth rim separator under the meadow
    val islandRim = Path().apply {
        moveTo(132f, 326f)
        cubicTo(300f, 344f, 420f, 330f, 520f, 336f)
        cubicTo(640f, 342f, 760f, 330f, 868f, 326f)
    }

    return arrayOf(farHill, midHill, earth, strataLight, strataDark, meadow, meadowRim, islandRim)
}

private fun buildPinePaths(): Pair<Path, Path> {
    val pines = listOf(
        PineSpec(222f, 314f, 54f, 15f),
        PineSpec(252f, 318f, 38f, 11f),
        PineSpec(282f, 320f, 28f, 9f),
        PineSpec(330f, 314f, 22f, 7f),
        PineSpec(404f, 308f, 26f, 8f),
        PineSpec(680f, 312f, 30f, 9f),
        PineSpec(716f, 316f, 42f, 12f),
        PineSpec(748f, 320f, 54f, 14f),
        PineSpec(782f, 322f, 36f, 10f),
        PineSpec(806f, 320f, 26f, 8f)
    )
    val dark = Path()
    val mid = Path()
    pines.forEachIndexed { index, pine ->
        val target = if (index % 2 == 0) dark else mid
        val cx = pine.x
        val base = pine.baseY
        val h = pine.height
        val w = pine.halfWidth
        // lower tier
        target.moveTo(cx, base - h * 0.62f)
        target.lineTo(cx - w, base)
        target.lineTo(cx + w, base)
        target.close()
        // upper tier
        target.moveTo(cx, base - h)
        target.lineTo(cx - w * 0.72f, base - h * 0.36f)
        target.lineTo(cx + w * 0.72f, base - h * 0.36f)
        target.close()
    }
    return dark to mid
}

private fun buildCloudSpecs(): List<CloudSpec> {
    val shapes = listOf(
        listOf(
            CloudCircle(-46f, 6f, 22f),
            CloudCircle(-16f, -4f, 30f),
            CloudCircle(20f, 0f, 26f),
            CloudCircle(48f, 8f, 18f)
        ),
        listOf(
            CloudCircle(-34f, 4f, 18f),
            CloudCircle(-8f, -4f, 24f),
            CloudCircle(20f, 2f, 20f),
            CloudCircle(42f, 6f, 14f)
        ),
        listOf(
            CloudCircle(-28f, 4f, 16f),
            CloudCircle(0f, -4f, 22f),
            CloudCircle(26f, 4f, 18f)
        )
    )
    return listOf(
        CloudSpec(0.08f, 0.15f, 1.15f, 0.55f, 0.34f, shapes[0]),
        CloudSpec(0.42f, 0.24f, 0.82f, 0.38f, 0.26f, shapes[1]),
        CloudSpec(0.72f, 0.11f, 1.0f, 0.47f, 0.30f, shapes[0]),
        CloudSpec(0.27f, 0.05f, 0.62f, 0.30f, 0.22f, shapes[2]),
        CloudSpec(0.90f, 0.30f, 0.70f, 0.33f, 0.20f, shapes[2])
    )
}

private fun buildMoteSpecs(): List<MoteSpec> {
    val random = Random(0x0D075EED)
    return List(20) {
        MoteSpec(
            x = random.nextFloat(),
            y = random.nextFloat(),
            speed = 0.35f + random.nextFloat() * 0.5f,
            phase = random.nextFloat(),
            radius = 1.6f + random.nextFloat() * 2.4f,
            warm = random.nextFloat() < 0.6f
        )
    }
}

@Composable
fun AnimatedIslandBackdrop(
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "menuBackdrop")

    // Read these State objects only inside the Canvas draw lambda so the
    // animation invalidates the draw phase, never recomposition.
    val breath: State<Float> = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "dayBreath"
    )
    val drift: State<Float> = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "islandDrift"
    )
    val bob: State<Float> = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(7_000, easing = LinearEasing), RepeatMode.Reverse),
        label = "islandBob"
    )
    val clock: State<Float> = transition.animateFloat(
        initialValue = 0f,
        targetValue = MOTION_SECONDS,
        animationSpec = infiniteRepeatable(tween(64_000, easing = LinearEasing), RepeatMode.Restart),
        label = "ambientClock"
    )

    // All brushes, paths and specs are built once — the draw pass below only
    // issues draw calls with stable objects (zero per-frame allocations).
    val skyBrush = remember {
        Brush.verticalGradient(
            0.00f to SkyTop,
            0.30f to SkyUpper,
            0.58f to SkyMid,
            0.82f to SkyHorizon,
            1.00f to SkyMist
        )
    }
    val sunBrush = remember {
        Brush.radialGradient(
            0f to WarmGlow.copy(alpha = 0.62f),
            0.45f to WarmGlow.copy(alpha = 0.24f),
            1f to WarmGlow.copy(alpha = 0f)
        )
    }
    val earthBrush = remember {
        Brush.verticalGradient(
            0f to EarthTop,
            0.42f to EarthMid,
            1f to EarthDeep
        )
    }
    val meadowBrush = remember {
        Brush.verticalGradient(
            0f to MeadowLight,
            0.55f to MeadowMid,
            1f to MeadowDeep
        )
    }
    val mistBrush = remember {
        Brush.verticalGradient(
            0f to SkyMist.copy(alpha = 0f),
            1f to SkyMist.copy(alpha = 0.72f)
        )
    }
    val topVeilBrush = remember {
        Brush.verticalGradient(
            0f to SkyTop.copy(alpha = 0.55f),
            0.55f to SkyMid.copy(alpha = 0f)
        )
    }
    val pondShimmerBrush = remember {
        Brush.radialGradient(
            0f to PondShimmer.copy(alpha = 0.9f),
            1f to PondShimmer.copy(alpha = 0f)
        )
    }
    val islandShadow = remember { Color(0x8C2B2418) }
    val rimHighlight = remember { Color(0xFFE3F0C2) }
    val earthEdgeTint = remember { EarthTop.copy(alpha = 0.18f) }
    val meadowLipTint = remember { MeadowDeep.copy(alpha = 0.55f) }
    val paths = remember { buildCleanLayerPaths() }
    val (pinesDark, pinesMid) = remember { buildPinePaths() }
    val clouds = remember { buildCloudSpecs() }
    val motes = remember { buildMoteSpecs() }
    val rimStroke = remember { Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val pondTopLeft = remember { Offset(512f, 300f) }
    val pondSize = remember { Size(156f, 34f) }
    val shimmerTopLeft = remember { Offset(532f, 307f) }
    val pondStroke = remember { Stroke(width = 3f) }

    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val b = breath.value
        val d = drift.value
        val bobValue = bob.value
        val t = clock.value

        // --- Sky daylight breathing ---
        drawRect(brush = skyBrush)
        drawCircle(
            brush = sunBrush,
            radius = w * 0.86f,
            center = Offset(w * 0.70f, h * 0.88f),
            alpha = 0.42f + b * 0.16f
        )
        // Cool upper-sky veil that breathes in the opposite direction.
        drawRect(
            brush = topVeilBrush,
            alpha = 0.16f - b * 0.10f
        )

        // --- Drifting low-poly cloud puffs (screen space, wrapping) ---
        val cloudUnit = w / DESIGN_W
        for (cloud in clouds) {
            val travel = ((cloud.x + (t / MOTION_SECONDS) * cloud.speed) % 1.4f) - 0.2f
            val cx = travel * (w + 200f) - 100f
            val cy = h * cloud.y + sin((t * 0.06f + cloud.x * 9f).toDouble()).toFloat() * 4f
            for (circle in cloud.circles) {
                drawCircle(
                    color = Ivory,
                    radius = circle.radius * cloud.scale * cloudUnit,
                    center = Offset(cx + circle.dx * cloud.scale * cloudUnit, cy + circle.dy * cloud.scale * cloudUnit),
                    alpha = cloud.alpha
                )
            }
        }

        // --- Island + hills, anchored bottom, with parallax drift + gentle bob ---
        val s = min(w / DESIGN_W, h / DESIGN_H)
        val originX = (w - DESIGN_W * s) * 0.5f + (d - 0.5f) * 14f * s
        val originY = h - DESIGN_H * s + (bobValue - 0.5f) * 5f * s

        withTransform({
            translate(originX, originY)
            scale(s, s, pivot = Offset.Zero)
        }) {
            drawPath(paths[0], color = HillFar, alpha = 0.72f)
            drawPath(paths[1], color = HillMid, alpha = 0.82f)

            // Soft contact shadow under the island
            drawOval(
                color = islandShadow,
                topLeft = Offset(260f, 500f),
                size = Size(480f, 44f)
            )

            drawPath(paths[2], brush = earthBrush)
            drawPath(paths[3], color = StrataLight, alpha = 0.42f)
            drawPath(paths[4], color = StrataDark, alpha = 0.46f)
            drawPath(paths[2], color = earthEdgeTint, style = pondStroke)

            // Grass lip overhanging the earth
            drawPath(paths[5], brush = meadowBrush)
            drawPath(paths[6], color = rimHighlight, alpha = 0.62f, style = rimStroke)
            drawPath(paths[7], color = meadowLipTint, style = pondStroke)

            // Teal pond + breathing shimmer
            drawOval(color = PondTeal, topLeft = pondTopLeft, size = pondSize, alpha = 0.92f)
            drawOval(
                brush = pondShimmerBrush,
                topLeft = shimmerTopLeft,
                size = Size(108f + b * 10f, 12f),
                alpha = 0.55f + b * 0.25f
            )

            // Pine silhouettes
            drawPath(pinesMid, color = PineMid, alpha = 0.92f)
            drawPath(pinesDark, color = PineDark, alpha = 0.96f)
        }

        // --- Ambient drifting motes (pollen / firefly dust) ---
        val unit = density
        for (mote in motes) {
            val life = (mote.phase + t * mote.speed * 0.035f) % 1f
            val my = (mote.y - life * 0.55f + 1.1f) % 1.1f
            val mx = mote.x + sin((life * TAU + mote.phase * 8f).toDouble()).toFloat() * 0.018f
            val fade = sin((life * PI).toDouble()).toFloat()
            val alpha = (0.15f + fade * 0.55f) * 0.85f
            drawCircle(
                color = if (mote.warm) MoteWarm else MoteCool,
                radius = mote.radius * unit,
                center = Offset(mx * w, my * h),
                alpha = alpha
            )
        }

        // --- Bottom mist fade so the island melts into the horizon ---
        drawRect(
            brush = mistBrush,
            topLeft = Offset(0f, h * 0.72f),
            size = Size(w, h * 0.28f),
            alpha = 0.85f
        )
    }
}

private val MoteWarm = Color(0xFFFFF0C2)
private val MoteCool = Color(0xFFE6FBEA)

// ---------------------------------------------------------------------------
// 32-bit arcade attract-mode backdrop
// ---------------------------------------------------------------------------

internal val ArcadeVoid = Color(0xFF070912)
internal val ArcadeDeep = Color(0xFF0C1230)
internal val ArcadeCyan = Color(0xFF27E0FF)
internal val ArcadeMagenta = Color(0xFFFF3CAC)
internal val ArcadeViolet = Color(0xFF7B4DFF)
internal val ArcadeSun = Color(0xFFFFB347)
internal val ArcadeScan = Color(0x14000000)

/**
 * CRT-style arcade title backdrop: starfield, perspective neon grid, a
 * banded synth sun, scanlines and vignette. Motion is driven by one
 * infinite clock so the Canvas never recomposes per frame.
 */
@Composable
fun ArcadeBackdrop(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "arcadeBg")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 48_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "arcadeT"
    )

    // Stable star field (unit coords + twinkle phase + layer speed).
    val stars = remember {
        val rnd = Random(0xA11CE)
        val xs = FloatArray(96)
        val ys = FloatArray(96)
        val phs = FloatArray(96)
        for (i in 0 until 96) {
            xs[i] = rnd.nextFloat()
            ys[i] = rnd.nextFloat() * 0.72f
            phs[i] = rnd.nextFloat()
        }
        arrayOf(xs, ys, phs)
    }

    Canvas(modifier) {
        val w: Float = size.width
        val h: Float = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val clock: Float = t

        // --- Sky void ---
        drawRect(
            brush = Brush.verticalGradient(
                0f to ArcadeDeep,
                0.55f to ArcadeVoid,
                1f to Color(0xFF12081C)
            )
        )

        // --- Drifting stars (two parallax layers) ---
        val xs = stars[0]
        val ys = stars[1]
        val phs = stars[2]
        for (i in xs.indices) {
            val layer: Float = if (i % 3 == 0) 1.35f else 0.7f
            val x: Float = ((xs[i] + clock * 0.04f * layer) % 1f) * w
            val y: Float = ys[i] * h
            val tw: Float = 0.45f + 0.55f * (0.5f + 0.5f * sin((clock * 40f + phs[i] * 12f).toDouble()).toFloat())
            val r: Float = if (i % 7 == 0) 1.8f else 1.1f
            drawCircle(
                color = if (i % 5 == 0) ArcadeCyan else Color.White,
                radius = r,
                center = Offset(x, y),
                alpha = tw * 0.9f
            )
        }

        // --- Synth sun (banded disc) ---
        val sunCx: Float = w * 0.5f
        val sunCy: Float = h * 0.58f
        val sunR: Float = min(w, h) * 0.22f
        drawCircle(
            brush = Brush.verticalGradient(
                0f to ArcadeSun,
                0.45f to ArcadeMagenta,
                1f to ArcadeViolet
            ),
            radius = sunR,
            center = Offset(sunCx, sunCy)
        )
        // Horizontal cut bands through the lower sun
        for (b in 0 until 7) {
            val y0: Float = sunCy - sunR + sunR * (0.42f + b * 0.085f)
            val bandH: Float = sunR * 0.028f * (1f + b * 0.35f)
            drawRect(
                color = ArcadeVoid,
                topLeft = Offset(sunCx - sunR * 1.05f, y0),
                size = Size(sunR * 2.1f, bandH)
            )
        }
        // Soft glow ring
        drawCircle(
            color = ArcadeMagenta.copy(alpha = 0.18f),
            radius = sunR * 1.35f,
            center = Offset(sunCx, sunCy)
        )

        // --- Perspective neon grid (scrolls toward the viewer) ---
        val horizon = h * 0.62f
        val gridBottom = h * 1.02f
        val vanishX = w * 0.5f
        val scroll: Float = (clock * 0.55f) % 1f
        val gridStroke = Stroke(width = 1.2f)
        // Horizontal lines with accelerating spacing
        for (i in 0 until 18) {
            val u: Float = (i + scroll) / 18f
            val yy: Float = horizon + (gridBottom - horizon) * (u * u)
            val a: Float = 0.18f + 0.55f * u
            drawLine(
                color = ArcadeCyan.copy(alpha = a),
                start = Offset(0f, yy),
                end = Offset(w, yy),
                strokeWidth = 1f + u * 1.6f
            )
        }
        // Radial verticals toward vanishing point
        for (i in -10..10) {
            val xEdge: Float = vanishX + i * (w * 0.12f)
            drawLine(
                color = ArcadeMagenta.copy(alpha = 0.28f),
                start = Offset(vanishX, horizon),
                end = Offset(xEdge, gridBottom),
                strokeWidth = 1.2f
            )
        }
        // Horizon glow bar
        drawRect(
            brush = Brush.horizontalGradient(
                0f to ArcadeCyan.copy(alpha = 0f),
                0.5f to ArcadeCyan.copy(alpha = 0.85f),
                1f to ArcadeMagenta.copy(alpha = 0f)
            ),
            topLeft = Offset(0f, horizon - 1.5f),
            size = Size(w, 3f)
        )

        // --- CRT scanlines ---
        val lineGap = 3f
        var y = 0f
        while (y < h) {
            drawRect(
                color = ArcadeScan,
                topLeft = Offset(0f, y),
                size = Size(w, 1f)
            )
            y += lineGap
        }

        // --- Vignette ---
        drawRect(
            brush = Brush.radialGradient(
                0.45f to Color.Transparent,
                1f to Color(0xCC05070E),
                center = Offset(w * 0.5f, h * 0.48f),
                radius = maxOf(w, h) * 0.72f
            )
        )
    }
}

/** Thin cyan/magenta CRT bezel used around the menu chrome. */
@Composable
fun ArcadeScanlineOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        var y = 0f
        while (y < h) {
            drawRect(color = ArcadeScan, topLeft = Offset(0f, y), size = Size(w, 1f))
            y += 3f
        }
    }
}
