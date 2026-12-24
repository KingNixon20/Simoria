package com.simoria.ui.menu

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class MenuIcon { ArReticle, FloatingIsland, ArchiveLayers, OpenWorld }

enum class MenuButtonStyle { Primary, Secondary, Tertiary }

private class SurfacePalette(
    val fill: Brush,
    val rim: Brush,
    val topHighlight: Brush,
    val glow: Color,
    val title: Color,
    val subtitle: Color,
    val iconPrimary: Color,
    val iconSecondary: Color,
    val badgeText: Color,
    val badgeFill: Color,
    val badgeRim: Color,
    val shadow: Color
)

private val PrimaryPalette = SurfacePalette(
    fill = Brush.verticalGradient(
        0f to Color(0xFF2A1B6E),
        0.45f to Color(0xFF123A8C),
        1f to Color(0xFF0A1E4A)
    ),
    rim = Brush.verticalGradient(
        0f to Color(0xFF27E0FF),
        0.5f to Color(0xFF7B4DFF),
        1f to Color(0xFFFF3CAC)
    ),
    topHighlight = Brush.verticalGradient(
        0f to Color(0x52FFFFFF),
        1f to Color(0x00FFFFFF)
    ),
    glow = Color(0xFF27E0FF),
    title = Color(0xFFF4F7FF),
    subtitle = Color(0xFF9BE7FF),
    iconPrimary = Color(0xFF27E0FF),
    iconSecondary = Color(0xFFFF3CAC),
    badgeText = Color(0xFF071018),
    badgeFill = Color(0x4427E0FF),
    badgeRim = Color(0x8827E0FF),
    shadow = Color(0xFF050A18)
)

private val SecondaryPalette = SurfacePalette(
    fill = Brush.verticalGradient(
        0f to Color(0xE03B1060),
        0.5f to Color(0xD81A0E38),
        1f to Color(0xE00C1230)
    ),
    rim = Brush.verticalGradient(
        0f to Color(0xAAFF3CAC),
        0.5f to Color(0x5527E0FF),
        1f to Color(0x667B4DFF)
    ),
    topHighlight = Brush.verticalGradient(
        0f to Color(0x3DFFFFFF),
        1f to Color(0x00FFFFFF)
    ),
    glow = Color(0xFFFF3CAC),
    title = Color(0xFFF4F7FF),
    subtitle = Color(0xFFC9B6FF),
    iconPrimary = Color(0xFFFF3CAC),
    iconSecondary = Color(0xFF27E0FF),
    badgeText = Color(0xFFF4F7FF),
    badgeFill = Color(0x2EFF3CAC),
    badgeRim = Color(0x55FF3CAC),
    shadow = Color(0xFF070912)
)

private val TertiaryPalette = SurfacePalette(
    fill = Brush.verticalGradient(
        0f to Color(0xCC24304A),
        0.55f to Color(0xBA182034),
        1f to Color(0xCC101628)
    ),
    rim = Brush.verticalGradient(
        0f to Color(0x9927E0FF),
        0.5f to Color(0x447B4DFF),
        1f to Color(0x44FF3CAC)
    ),
    topHighlight = Brush.verticalGradient(
        0f to Color(0x33FFFFFF),
        1f to Color(0x00FFFFFF)
    ),
    glow = Color(0xFF7B4DFF),
    title = Color(0xFFE8EEFF),
    subtitle = Color(0xFF8FA0C8),
    iconPrimary = Color(0xFF27E0FF),
    iconSecondary = Color(0xFF7B4DFF),
    badgeText = Color(0xFFB8C8FF),
    badgeFill = Color(0x297B4DFF),
    badgeRim = Color(0x667B4DFF),
    shadow = Color(0xFF070912)
)

private fun paletteFor(style: MenuButtonStyle): SurfacePalette = when (style) {
    MenuButtonStyle.Primary -> PrimaryPalette
    MenuButtonStyle.Secondary -> SecondaryPalette
    MenuButtonStyle.Tertiary -> TertiaryPalette
}

/**
 * Tactile, elevated pill/card button with hand-shaded surface, bevel rim,
 * inner top highlight, spring press-scale, glow and light haptics.
 */
@Composable
fun MenuButtonCard(
    title: String,
    subtitle: String,
    icon: MenuIcon,
    style: MenuButtonStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    muted: Boolean = false,
    badge: String? = null,
    height: Dp = when (style) {
        MenuButtonStyle.Primary -> 96.dp
        MenuButtonStyle.Secondary -> 82.dp
        MenuButtonStyle.Tertiary -> 68.dp
    }
) {
    val palette = paletteFor(style)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(pressed) {
        if (pressed) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val scaleState: State<Float> = animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f),
        label = "pressScale"
    )
    val glowState: State<Float> = animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 520f),
        label = "pressGlow"
    )

    val density = LocalDensity.current
    // Hard square arcade chrome — no rounded corners.
    val shape = remember { RoundedCornerShape(0.dp) }
    val borderPx = remember(density) { with(density) { 2.dp.toPx() } }
    val glowStrokePx = remember(density) { with(density) { 3.dp.toPx() } }
    val borderStroke = remember(borderPx) { Stroke(width = borderPx) }
    val glowStroke = remember(glowStrokePx) { Stroke(width = glowStrokePx) }
    val highlightColor = remember { Color(0x40FFFFFF) }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scaleState.value
                scaleY = scaleState.value
                alpha = if (muted) 0.78f else 1f
            }
            .shadow(
                elevation = if (enabled) 16.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = palette.shadow,
                spotColor = palette.shadow
            )
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .height(height),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.matchParentSize()) {
            val g = glowState.value
            val w = size.width
            val h = size.height
            val innerInset = borderPx * 1.2f

            // Base surface gradient
            drawRect(brush = palette.fill)

            // Soft inner top highlight (hard lip)
            drawRect(
                brush = palette.topHighlight,
                topLeft = Offset(innerInset, innerInset),
                size = Size(w - innerInset * 2f, h * 0.42f)
            )

            // Thin bevel rim; brightens on press
            drawRect(
                brush = palette.rim,
                style = borderStroke,
                alpha = 0.9f + g * 0.1f
            )

            // Press glow halo just inside the rim
            if (g > 0.01f) {
                drawRect(
                    color = palette.glow,
                    style = glowStroke,
                    alpha = g * 0.55f
                )
            }

            // Hard top edge line for a chiselled arcade lip
            drawRect(
                color = highlightColor,
                topLeft = Offset(borderPx, borderPx * 0.5f),
                size = Size(w - borderPx * 2f, borderPx * 0.8f),
                alpha = 0.55f + g * 0.35f
            )
            // Corner ticks — classic cabinet plate
            val tick = borderPx * 2.4f
            drawRect(color = palette.iconPrimary, topLeft = Offset(0f, 0f), size = Size(tick, tick))
            drawRect(color = palette.iconPrimary, topLeft = Offset(w - tick, 0f), size = Size(tick, tick))
            drawRect(color = palette.iconPrimary, topLeft = Offset(0f, h - tick), size = Size(tick, tick))
            drawRect(color = palette.iconPrimary, topLeft = Offset(w - tick, h - tick), size = Size(tick, tick))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (style == MenuButtonStyle.Primary) 20.dp else 18.dp,
                    vertical = 10.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBubble(
                icon = icon,
                primary = palette.iconPrimary,
                secondary = palette.iconSecondary,
                bubbleFill = if (style == MenuButtonStyle.Primary) {
                    Color(0x33FFF3D2)
                } else {
                    Color(0x24FFFFFF)
                },
                size = if (style == MenuButtonStyle.Primary) 52.dp else 44.dp
            )
            Spacer(Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = title,
                    color = palette.title,
                    fontSize = if (style == MenuButtonStyle.Primary) 16.sp else 14.sp,
                    letterSpacing = 2.8.sp,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = palette.subtitle,
                    fontSize = 9.sp,
                    letterSpacing = 1.2.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
            if (badge != null) {
                Box(
                    modifier = Modifier.padding(start = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    BadgeChip(
                        text = badge,
                        textColor = palette.badgeText,
                        fill = palette.badgeFill,
                        rim = palette.badgeRim
                    )
                }
            } else {
                ChevronGlyph(
                    color = palette.title,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun BadgeChip(
    text: String,
    textColor: Color,
    fill: Color,
    rim: Color
) {
    val density = LocalDensity.current
    val rimStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(0.dp))
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawRect(color = fill)
            drawRect(color = rim, style = rimStroke)
        }
        Text(
            text = text,
            color = textColor,
            fontSize = 8.sp,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ChevronGlyph(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = 2.2.dp.toPx()
        drawLine(
            color = color,
            start = Offset(w * 0.36f, h * 0.22f),
            end = Offset(w * 0.68f, h * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
            alpha = 0.85f
        )
        drawLine(
            color = color,
            start = Offset(w * 0.68f, h * 0.5f),
            end = Offset(w * 0.36f, h * 0.78f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
            alpha = 0.85f
        )
    }
}

@Composable
private fun IconBubble(
    icon: MenuIcon,
    primary: Color,
    secondary: Color,
    bubbleFill: Color,
    size: Dp
) {
    val density = LocalDensity.current
    val rimStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val rimColor = remember { Color(0x66FFF6DE) }
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.matchParentSize()) {
            val s = this.size.minDimension
            drawRect(color = bubbleFill, size = Size(s, s))
            drawRect(color = rimColor, style = rimStroke)
        }
        when (icon) {
            MenuIcon.ArReticle -> ArReticleIcon(primary, secondary, Modifier.size(size * 0.62f))
            MenuIcon.FloatingIsland -> FloatingIslandIcon(primary, secondary, Modifier.size(size * 0.66f))
            MenuIcon.ArchiveLayers -> ArchiveLayersIcon(primary, secondary, Modifier.size(size * 0.63f))
            MenuIcon.OpenWorld -> OpenWorldIcon(primary, secondary, Modifier.size(size * 0.66f))
        }
    }
}

@Composable
private fun ArReticleIcon(
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    val topFace = remember { Path().apply { moveTo(50f, 30f); lineTo(68f, 39f); lineTo(50f, 48f); lineTo(32f, 39f); close() } }
    val leftFace = remember { Path().apply { moveTo(32f, 39f); lineTo(50f, 48f); lineTo(50f, 68f); lineTo(32f, 59f); close() } }
    val rightFace = remember { Path().apply { moveTo(50f, 48f); lineTo(68f, 39f); lineTo(68f, 59f); lineTo(50f, 68f); close() } }
    val topFill = remember(primary) { primary.copy(alpha = 0.92f) }
    val leftFill = remember(secondary) { secondary.copy(alpha = 0.55f) }
    val rightFill = remember(primary) { primary.copy(alpha = 0.34f) }
    val edge = remember(primary) { primary.copy(alpha = 0.95f) }
    val cubeStroke = remember { Stroke(width = 2.6f, join = StrokeJoin.Round) }

    Canvas(modifier) {
        withTransform({ scale(size.width / 100f, size.height / 100f, pivot = Offset.Zero) }) {
            val bracketStroke = 5.5f
            // Four AR reticle corner brackets
            drawLine(edge, Offset(16f, 36f), Offset(16f, 16f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(16f, 16f), Offset(36f, 16f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(64f, 16f), Offset(84f, 16f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(84f, 16f), Offset(84f, 36f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(84f, 64f), Offset(84f, 84f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(84f, 84f), Offset(64f, 84f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(36f, 84f), Offset(16f, 84f), bracketStroke, cap = StrokeCap.Round)
            drawLine(edge, Offset(16f, 84f), Offset(16f, 64f), bracketStroke, cap = StrokeCap.Round)

            drawPath(rightFace, color = rightFill)
            drawPath(leftFace, color = leftFill)
            drawPath(topFace, color = topFill)
            drawPath(topFace, color = edge, style = cubeStroke)
            drawPath(leftFace, color = edge, style = cubeStroke)
            drawPath(rightFace, color = edge, style = cubeStroke)
        }
    }
}

@Composable
private fun FloatingIslandIcon(
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    val topPlate = remember { Path().apply { moveTo(50f, 26f); lineTo(80f, 41f); lineTo(50f, 56f); lineTo(20f, 41f); close() } }
    val leftSide = remember { Path().apply { moveTo(20f, 41f); lineTo(50f, 56f); lineTo(50f, 71f); lineTo(20f, 56f); close() } }
    val rightSide = remember { Path().apply { moveTo(50f, 56f); lineTo(80f, 41f); lineTo(80f, 56f); lineTo(50f, 71f); close() } }
    val pine = remember { Path().apply { moveTo(50f, 6f); lineTo(60f, 30f); lineTo(40f, 30f); close() } }
    val topFill = remember(secondary) { secondary.copy(alpha = 0.95f) }
    val leftFill = remember(primary) { primary.copy(alpha = 0.72f) }
    val rightFill = remember(primary) { primary.copy(alpha = 0.4f) }
    val edge = remember(primary) { primary.copy(alpha = 0.95f) }
    val plateStroke = remember { Stroke(width = 2.4f, join = StrokeJoin.Round) }

    Canvas(modifier) {
        withTransform({ scale(size.width / 100f, size.height / 100f, pivot = Offset.Zero) }) {
            drawPath(rightSide, color = rightFill)
            drawPath(leftSide, color = leftFill)
            drawPath(topPlate, color = topFill)
            drawPath(topPlate, color = edge, style = plateStroke)
            drawPath(leftSide, color = edge, style = plateStroke)
            drawPath(rightSide, color = edge, style = plateStroke)
            drawPath(pine, color = primary, alpha = 0.95f)
            drawCircle(color = primary, radius = 4.5f, center = Offset(62f, 42f), alpha = 0.85f)
        }
    }
}

@Composable
private fun ArchiveLayersIcon(
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    val top = remember { Path().apply { moveTo(50f, 14f); lineTo(78f, 28f); lineTo(50f, 42f); lineTo(22f, 28f); close() } }
    val mid = remember { Path().apply { moveTo(50f, 32f); lineTo(78f, 46f); lineTo(50f, 60f); lineTo(22f, 46f); close() } }
    val bottom = remember { Path().apply { moveTo(50f, 50f); lineTo(78f, 64f); lineTo(50f, 78f); lineTo(22f, 64f); close() } }
    val topFill = remember(primary) { primary.copy(alpha = 0.86f) }
    val midFill = remember(secondary) { secondary.copy(alpha = 0.28f) }
    val edge = remember(primary) { primary.copy(alpha = 0.9f) }
    val edgeSoft = remember(secondary) { secondary.copy(alpha = 0.8f) }
    val layerStroke = remember { Stroke(width = 2.6f, join = StrokeJoin.Round) }

    Canvas(modifier) {
        withTransform({ scale(size.width / 100f, size.height / 100f, pivot = Offset.Zero) }) {
            drawPath(mid, color = midFill)
            drawPath(top, color = topFill)
            drawPath(bottom, color = edgeSoft, style = layerStroke)
            drawPath(mid, color = edge, style = layerStroke, alpha = 0.85f)
            drawPath(top, color = edge, style = layerStroke)
            drawCircle(color = secondary, radius = 4.5f, center = Offset(50f, 28f))
        }
    }
}

/** Open-world mark: sun over a wide horizon band (not a tabletop diorama). */
@Composable
private fun OpenWorldIcon(
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    val horizon = remember {
        Path().apply {
            moveTo(8f, 62f)
            cubicTo(28f, 48f, 72f, 48f, 92f, 62f)
            lineTo(92f, 86f)
            lineTo(8f, 86f)
            close()
        }
    }
    val horizonStroke = remember { Stroke(width = 3.2f, join = StrokeJoin.Round, cap = StrokeCap.Round) }
    Canvas(modifier) {
        withTransform({ scale(size.width / 100f, size.height / 100f, pivot = Offset.Zero) }) {
            drawCircle(color = primary.copy(alpha = 0.92f), radius = 13f, center = Offset(50f, 30f))
            drawCircle(color = secondary.copy(alpha = 0.55f), radius = 18f, center = Offset(50f, 30f))
            drawPath(horizon, color = secondary.copy(alpha = 0.22f))
            drawPath(horizon, color = primary, style = horizonStroke)
            drawLine(
                color = secondary,
                start = Offset(18f, 72f),
                end = Offset(38f, 72f),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = secondary,
                start = Offset(54f, 78f),
                end = Offset(82f, 78f),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
        }
    }
}
