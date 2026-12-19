package com.simoria.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.ui.menu.Alabaster
import com.simoria.ui.menu.AnimatedIslandBackdrop
import com.simoria.ui.menu.Gold
import com.simoria.ui.menu.GrainOverlay
import com.simoria.ui.menu.Ivory

private val LoadScrimTop = Color(0x66183028)
private val LoadScrimBottom = Color(0xCC1B2A24)
private val LoadPanelFill = Color(0xCC16221E)
private val LoadTrack = Color(0xCC0E1714)
private val LoadBarStart = Color(0xFFF2D48A)
private val LoadBarMid = Color(0xFFE4B95F)
private val LoadBarEnd = Color(0xFF8FC69A)

private fun loadingStage(progress: Float): String = when {
    progress < 0.06f -> "Preparing the table"
    progress < 0.30f -> "Shaping hills & valleys"
    progress < 0.56f -> "Carving rivers & lakes"
    progress < 0.78f -> "Raising mountain peaks"
    progress < 0.93f -> "Coloring the diorama"
    progress < 0.999f -> "Building the view"
    else -> "Ready"
}

/**
 * Full-screen loading curtain shown while auto terrain generation runs on the
 * native worker and the render mirror streams in. Uses the living tabletop
 * island backdrop as game art plus a determinate progress bar with a soft
 * gold shimmer.
 */
@Composable
fun TerrainLoadingOverlay(
    progress: Float,
    modifier: Modifier = Modifier
) {
    BackHandler { /* block back while the world loads */ }
    val target = progress.coerceIn(0f, 1f)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "terrainLoadProgress"
    )
    val transition = rememberInfiniteTransition(label = "loadShimmer")
    val shimmer by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1500, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "loadShimmerPhase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1800, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "loadPulse"
    )
    val scrimInteraction = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    val borderStroke = remember(density) {
        Stroke(width = with(density) { 1.4.dp.toPx() })
    }
    val pct = (animated * 100f).toInt().coerceIn(0, 100)
    val stage = loadingStage(animated)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF12201B))
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = {}
            )
    ) {
        // Living tabletop art behind the loading card.
        AnimatedIslandBackdrop(Modifier.fillMaxSize())
        GrainOverlay(Modifier.fillMaxSize())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to LoadScrimTop,
                        0.55f to Color(0x9913261F),
                        1f to LoadScrimBottom
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
        ) {
            // --- Game art medallion: sunlit island diorama inside a gold ring
            LoadingMedallion(
                pulse = pulse,
                modifier = Modifier
                    .width(190.dp)
                    .height(150.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "SIMORIA",
                color = Ivory,
                fontFamily = FontFamily.Serif,
                fontSize = 34.sp,
                letterSpacing = 9.sp,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    shadow = Shadow(
                        color = Color(0x881A2B24),
                        offset = Offset(0f, 4f),
                        blurRadius = 12f
                    )
                )
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "GROWING A NEW WORLD",
                color = Alabaster.copy(alpha = 0.78f),
                fontSize = 9.5.sp,
                letterSpacing = 3.4.sp,
                fontWeight = FontWeight.Light
            )
            Spacer(Modifier.height(28.dp))

            // --- Progress card ------------------------------------------
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 330.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                    .background(LoadPanelFill)
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stage.uppercase(),
                        color = Ivory.copy(alpha = 0.92f),
                        fontSize = 9.5.sp,
                        letterSpacing = 1.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "$pct%",
                        color = Gold,
                        fontSize = 10.5.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(9.dp))
                LoadingProgressBar(
                    progress = animated,
                    shimmer = shimmer,
                    borderStroke = borderStroke,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Hills, lakes and forests are being sculpted on the table",
                    color = Alabaster.copy(alpha = 0.52f),
                    fontSize = 8.sp,
                    letterSpacing = 0.7.sp
                )
            }

            Spacer(Modifier.height(22.dp))
            Text(
                text = "DRAG: ORBIT  ·  2-FINGER: PAN  ·  PINCH: ZOOM",
                color = Alabaster.copy(alpha = 0.45f),
                fontSize = 8.sp,
                letterSpacing = 1.1.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun LoadingProgressBar(
    progress: Float,
    shimmer: Float,
    borderStroke: Stroke,
    modifier: Modifier = Modifier
) {
    val fillBrush = remember {
        Brush.horizontalGradient(
            0f to LoadBarStart,
            0.55f to LoadBarMid,
            1f to LoadBarEnd
        )
    }
    val trackRim = remember { Color(0xB3F2D48A) }
    val shimmerColor = remember { Color(0x66FFFFFF) }
    val knobColor = remember { Color(0xFFFFF6DC) }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cr = CornerRadius(h * 0.5f)
        drawRoundRect(color = LoadTrack, cornerRadius = cr)
        drawRoundRect(color = trackRim, cornerRadius = cr, style = borderStroke)

        val p = progress.coerceIn(0f, 1f)
        if (p > 0.002f) {
            val pad = borderStroke.width
            val trackW = w - pad * 2f
            val trackH = h - pad * 2f
            val fillW = (trackW * p).coerceAtLeast(trackH)
            val fillCorner = CornerRadius(trackH * 0.5f)
            drawRoundRect(
                brush = fillBrush,
                topLeft = Offset(pad, pad),
                size = Size(fillW, trackH),
                cornerRadius = fillCorner
            )
            // Soft moving highlight along the filled portion.
            val shimmerX = pad + ((shimmer * 1.5f - 0.25f) * fillW)
            val bandW = trackH * 1.4f
            val left = shimmerX.coerceIn(pad, pad + fillW)
            val right = (shimmerX + bandW).coerceIn(pad, pad + fillW)
            if (right > left) {
                drawRoundRect(
                    color = shimmerColor,
                    topLeft = Offset(left, pad),
                    size = Size(right - left, trackH),
                    cornerRadius = fillCorner
                )
            }
            // Bright leading knob.
            drawCircle(
                color = knobColor,
                radius = trackH * 0.42f,
                center = Offset(pad + fillW - trackH * 0.5f, h * 0.5f),
                alpha = 0.85f
            )
        }
    }
}

/** Small procedural "sunlit floating island" medallion used as loading art. */
@Composable
private fun LoadingMedallion(
    pulse: Float,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val ringStroke = remember(density) {
        Stroke(width = with(density) { 1.6.dp.toPx() }, cap = StrokeCap.Round)
    }
    val ringSoftStroke = remember(density) {
        Stroke(width = with(density) { 1.0.dp.toPx() })
    }
    val diamond = remember {
        Path().apply {
            moveTo(80f, 6f); lineTo(86f, 20f); lineTo(80f, 34f); lineTo(74f, 20f); close()
        }
    }
    val sun = remember { Color(0xFFFFE7A8) }
    val ringGold = remember { Color(0xCCF2D48A) }
    val ringSoft = remember { Color(0x66FFF2D0) }
    val earthGrad = remember {
        Brush.verticalGradient(
            0f to Color(0xFF8B6B48),
            1f to Color(0xFF3E2E20)
        )
    }
    val meadowGrad = remember {
        Brush.verticalGradient(
            0f to Color(0xFFB6D88F),
            1f to Color(0xFF6E9C5B)
        )
    }
    val water = remember { Color(0xFF5FB0B4) }
    val pine = remember { Color(0xFF355C43) }
    val earthPath = remember {
        Path().apply {
            moveTo(52f, 76f); lineTo(108f, 76f)
            lineTo(96f, 96f); lineTo(80f, 108f); lineTo(64f, 96f); close()
        }
    }
    val meadowPath = remember {
        Path().apply {
            moveTo(44f, 78f)
            cubicTo(44f, 64f, 62f, 60f, 80f, 62f)
            cubicTo(98f, 64f, 116f, 62f, 116f, 78f)
            cubicTo(104f, 84f, 94f, 80f, 80f, 82f)
            cubicTo(66f, 84f, 54f, 82f, 44f, 78f)
            close()
        }
    }
    val pinePaths = remember {
        listOf(
            floatArrayOf(62f, 76f, 22f, 7f),
            floatArrayOf(70f, 80f, 15f, 5f),
            floatArrayOf(92f, 78f, 20f, 6f),
            floatArrayOf(100f, 82f, 13f, 4.5f)
        ).map { p ->
            val px = p[0]; val py = p[1]; val h = p[2]; val w = p[3]
            Path().apply {
                moveTo(px, py - h)
                lineTo(px + w, py)
                lineTo(px - w, py)
                close()
            }
        }
    }
    val haloBrush = remember {
        Brush.radialGradient(
            0f to Color(0x66FFE7A8),
            1f to Color(0x00FFE7A8)
        )
    }

    Canvas(modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val unit = size.height / 150f

        // Soft breathing halo behind the medallion.
        drawCircle(
            brush = haloBrush,
            radius = 92f * unit * (1f + 0.08f * pulse),
            center = Offset(cx, cy),
            alpha = 0.75f
        )
        // Gold ring + inner soft ring.
        drawCircle(
            color = ringGold,
            radius = 54f * unit,
            center = Offset(cx, cy),
            style = ringStroke
        )
        drawCircle(
            color = ringSoft,
            radius = 47f * unit,
            center = Offset(cx, cy),
            style = ringSoftStroke
        )
        // Top diamond emblem.
        withTransform({
            translate(cx - 80f * unit, cy - 108f * unit)
            scale(unit, unit, pivot = Offset.Zero)
        }) {
            drawPath(diamond, color = ringGold)
        }
        // Sun glow.
        drawCircle(
            color = sun,
            radius = 9f * unit,
            center = Offset(cx + 18f * unit, cy - 24f * unit),
            alpha = 0.55f + 0.35f * pulse
        )
        // Miniature island diorama inside the ring.
        withTransform({
            translate(cx - 80f * unit, cy - 76f * unit)
            scale(unit, unit, pivot = Offset.Zero)
        }) {
            drawPath(earthPath, brush = earthGrad)
            drawPath(meadowPath, brush = meadowGrad)
            drawOval(
                color = water,
                topLeft = Offset(86f, 70f),
                size = Size(22f, 7f),
                alpha = 0.9f
            )
            for (tree in pinePaths) {
                drawPath(tree, color = pine)
            }
            drawPath(
                meadowPath,
                color = Color(0x99EAF4CC),
                style = Stroke(width = 1.6f)
            )
        }
    }
}
