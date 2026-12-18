package com.simoria.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.simulation.CreateElement

private val Cyan = Color(0xFF4FA8B8)
private val Sage = Color(0xFF8FB369)
private val Amber = Color(0xFFE0A060)
private val SandTint = Color(0xFFE8C98A)
private val DirtTint = Color(0xFFB07A4A)
private val WaterTint = Color(0xFF5CA8E8)
private val SoftWhite = Color(0xFFF0F4F8)
private val Obsidian = Color(0x88_0B0D10)

/**
 * Minimal HUD:
 *  - top: day meter + population counts
 *  - bottom-start: sand-icon CREATE toggle
 *  - bottom-center (create mode): element tray (sand, dirt, water, sapling,
 *    animals, humans)
 *  - bottom-end: speed / new world / reset
 *
 * All controls stay small and corner/edge anchored so they never cover the
 * diorama or drifting clouds.
 */
@Composable
fun HudOverlay(
    isPlaced: Boolean,
    freeMode: Boolean,
    simSpeedLabel: String,
    dayPhase: Float,
    villagerCount: Int,
    animalCount: Int,
    treesAlive: Int,
    statusHint: String,
    createMode: Boolean,
    selectedElement: CreateElement,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onResetAnchor: () -> Unit,
    onRegenerate: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCreateToggle: () -> Unit,
    onSelectElement: (CreateElement) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {

        // --- Top: quiet day meter + counts --------------------------------
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            DayMeter(
                phase = dayPhase,
                modifier = Modifier
                    .width(64.dp)
                    .height(2.dp)
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = if (isPlaced || freeMode) "V$villagerCount  ·  A$animalCount  ·  T$treesAlive" else "SURFACE",
                color = SoftWhite.copy(alpha = 0.50f),
                fontSize = 8.sp,
                letterSpacing = 2.0.sp,
                fontWeight = FontWeight.Light
            )
        }

        // --- Hint (create / pre-placement / free mode) ---------------------
        if (createMode) {
            Text(
                text = if (selectedElement.isParticle) {
                    "Tap or drag to pour ${selectedElement.label.lowercase()} from above"
                } else {
                    "Tap the terrain to place ${selectedElement.label.lowercase()}"
                },
                color = SoftWhite.copy(alpha = 0.42f),
                fontSize = 8.sp,
                letterSpacing = 1.0.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 156.dp)
                    .fillMaxWidth(0.80f)
            )
        } else if (freeMode) {
            Text(
                text = "Swipe to orbit · Pinch to zoom · Tap the island",
                color = SoftWhite.copy(alpha = 0.28f),
                fontSize = 8.sp,
                letterSpacing = 1.0.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .fillMaxWidth(0.78f)
            )
        } else if (!isPlaced) {
            Text(
                text = statusHint,
                color = SoftWhite.copy(alpha = 0.42f),
                fontSize = 10.sp,
                letterSpacing = 1.1.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 104.dp)
                    .fillMaxWidth(0.78f)
            )
        } else {
            Text(
                text = "Pinch to scale · Twist to rotate · Tap to nudge",
                color = SoftWhite.copy(alpha = 0.26f),
                fontSize = 8.sp,
                letterSpacing = 1.0.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
                    .fillMaxWidth(0.78f)
            )
        }

        // --- Create mode toggle: sand icon button at bottom-start ----------
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val interaction = remember { MutableInteractionSource() }
            val activeTint = if (createMode) SandTint else SoftWhite
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (createMode) Color(0xB0_1A1510) else Obsidian)
                    .border(
                        if (createMode) 1.dp else 0.5.dp,
                        activeTint.copy(alpha = if (createMode) 0.85f else 0.30f),
                        CircleShape
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = onCreateToggle
                    ),
                contentAlignment = Alignment.Center
            ) {
                SandDuneIcon(Modifier.size(24.dp))
            }
            Text(
                text = if (createMode) "DONE" else "CREATE",
                color = activeTint.copy(alpha = if (createMode) 0.80f else 0.36f),
                fontSize = 6.5.sp,
                letterSpacing = 1.2.sp
            )
        }

        // --- Element tray (create mode) ------------------------------------
        if (createMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 76.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                CreateElement.entries.forEach { element ->
                    ElementButton(
                        element = element,
                        selected = element == selectedElement,
                        onClick = { onSelectElement(element) }
                    )
                }
            }
        }

        // --- Brush size slider (right edge, create mode only) --------------
        if (createMode) {
            VerticalBrushSlider(
                value = brushSize,
                min = CreateElement.MIN_BRUSH,
                max = CreateElement.MAX_BRUSH,
                onValueChange = onBrushSizeChange,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp)
            )
        }

        // --- Bottom-end controls -------------------------------------------
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MinimalButton(
                glyph = "×2",
                label = simSpeedLabel,
                tint = Amber,
                onClick = onCycleSpeed
            )
            MinimalButton(
                glyph = "◈",
                label = "NEW",
                tint = Sage,
                onClick = onRegenerate
            )
            MinimalButton(
                glyph = "⟲",
                label = if (freeMode) "VIEW" else "RESET",
                tint = Cyan,
                onClick = onResetAnchor
            )
        }
    }
}

@Composable
private fun VerticalBrushSlider(
    value: Int,
    min: Int,
    max: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val range = (max - min).coerceAtLeast(1)
    val fraction = ((value - min).toFloat() / range).coerceIn(0f, 1f)
    Column(
        modifier = modifier
            .width(38.dp)
            .height(196.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "BRUSH",
            color = SoftWhite.copy(alpha = 0.34f),
            fontSize = 5.5.sp,
            letterSpacing = 1.0.sp
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .pointerInput(min, max) {
                    val trackHeight = size.height.toFloat().coerceAtLeast(1f)
                    fun update(y: Float) {
                        val f = (1f - y / trackHeight).coerceIn(0f, 1f)
                        val v = min + kotlin.math.round(f * (max - min)).toInt()
                        onValueChange(v.coerceIn(min, max))
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        update(down.position.y)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes
                                .firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            update(change.position.y)
                            change.consume()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val inset = 10.dp.toPx()
                val top = inset
                val bottom = size.height - inset
                val trackW = 2.dp.toPx()
                val thumbY = bottom - fraction * (bottom - top)
                drawRoundRect(
                    color = SoftWhite.copy(alpha = 0.16f),
                    topLeft = Offset(cx - trackW / 2f, top),
                    size = Size(trackW, (bottom - top).coerceAtLeast(1f)),
                    cornerRadius = CornerRadius(trackW / 2f)
                )
                drawRoundRect(
                    color = SandTint.copy(alpha = 0.85f),
                    topLeft = Offset(cx - trackW / 2f, thumbY),
                    size = Size(trackW, (bottom - thumbY).coerceAtLeast(1f)),
                    cornerRadius = CornerRadius(trackW / 2f)
                )
                val thumbR = 3.2.dp.toPx() + fraction * 3.6.dp.toPx()
                drawCircle(
                    color = SandTint,
                    radius = thumbR,
                    center = Offset(cx, thumbY)
                )
                drawCircle(
                    color = Color(0x880B0D10),
                    radius = thumbR * 0.42f,
                    center = Offset(cx, thumbY)
                )
            }
        }
        Text(
            text = value.toString(),
            color = SandTint.copy(alpha = 0.80f),
            fontSize = 7.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ElementButton(
    element: CreateElement,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val tint = elementTint(element)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (selected) tint.copy(alpha = 0.26f) else Obsidian)
                .border(
                    if (selected) 1.2.dp else 0.5.dp,
                    if (selected) tint.copy(alpha = 0.95f) else SoftWhite.copy(alpha = 0.18f),
                    CircleShape
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            ElementIcon(element, Modifier.size(22.dp))
        }
        Text(
            text = element.label,
            color = if (selected) tint.copy(alpha = 0.95f) else SoftWhite.copy(alpha = 0.38f),
            fontSize = 5.5.sp,
            letterSpacing = 0.7.sp
        )
    }
}

private fun elementTint(element: CreateElement): Color = when (element) {
    CreateElement.SAND -> SandTint
    CreateElement.DIRT -> DirtTint
    CreateElement.WATER -> WaterTint
    CreateElement.SAPLING -> Color(0xFF7FC262)
    CreateElement.ANIMAL -> Color(0xFFE8D9B8)
    CreateElement.HUMAN -> Color(0xFFE8A96A)
}

@Composable
private fun SandDuneIcon(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) { drawSand(this) }
}

@Composable
private fun ElementIcon(element: CreateElement, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        when (element) {
            CreateElement.SAND -> drawSand(this)
            CreateElement.DIRT -> drawDirt(this)
            CreateElement.WATER -> drawWater(this)
            CreateElement.SAPLING -> drawSapling(this)
            CreateElement.ANIMAL -> drawAnimal(this)
            CreateElement.HUMAN -> drawHuman(this)
        }
    }
}

private fun drawSand(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    drawCircle(SandTint, radius = m * 0.22f, center = Offset(w * 0.5f, h * 0.66f))
    drawCircle(SandTint.copy(alpha = 0.86f), radius = m * 0.15f, center = Offset(w * 0.27f, h * 0.78f))
    drawCircle(SandTint.copy(alpha = 0.86f), radius = m * 0.15f, center = Offset(w * 0.73f, h * 0.78f))
    drawCircle(SandTint.copy(alpha = 0.92f), radius = m * 0.12f, center = Offset(w * 0.5f, h * 0.32f))
}

private fun drawDirt(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    drawCircle(DirtTint, radius = m * 0.24f, center = Offset(w * 0.5f, h * 0.64f))
    drawCircle(DirtTint.copy(alpha = 0.85f), radius = m * 0.16f, center = Offset(w * 0.28f, h * 0.77f))
    drawCircle(DirtTint.copy(alpha = 0.85f), radius = m * 0.16f, center = Offset(w * 0.72f, h * 0.77f))
    drawCircle(Color(0xFF6E4A2E), radius = m * 0.06f, center = Offset(w * 0.44f, h * 0.60f))
    drawCircle(Color(0xFF6E4A2E), radius = m * 0.045f, center = Offset(w * 0.60f, h * 0.70f))
}

private fun drawWater(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    val drop = Path().apply {
        moveTo(w * 0.5f, h * 0.08f)
        lineTo(w * 0.82f, h * 0.58f)
        lineTo(w * 0.18f, h * 0.58f)
        close()
    }
    drawPath(drop, WaterTint)
    drawCircle(WaterTint, radius = m * 0.31f, center = Offset(w * 0.5f, h * 0.62f))
    drawCircle(WaterTint.copy(alpha = 0.55f), radius = m * 0.09f, center = Offset(w * 0.42f, h * 0.58f))
}

private fun drawSapling(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    drawLine(
        Color(0xFF8B5A3C),
        start = Offset(w * 0.5f, h * 0.88f),
        end = Offset(w * 0.5f, h * 0.44f),
        strokeWidth = w * 0.09f,
        cap = StrokeCap.Round
    )
    drawCircle(Color(0xFF7FC262), radius = m * 0.24f, center = Offset(w * 0.5f, h * 0.34f))
    drawCircle(Color(0xFF6AAE52), radius = m * 0.16f, center = Offset(w * 0.27f, h * 0.52f))
    drawCircle(Color(0xFF6AAE52), radius = m * 0.16f, center = Offset(w * 0.73f, h * 0.52f))
}

private fun drawAnimal(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    drawCircle(Color(0xFFE8D9B8), radius = m * 0.24f, center = Offset(w * 0.44f, h * 0.52f))
    drawCircle(Color(0xFFB8A47E), radius = m * 0.13f, center = Offset(w * 0.76f, h * 0.38f))
    drawLine(
        Color(0xFF7A6A50),
        start = Offset(w * 0.32f, h * 0.70f),
        end = Offset(w * 0.32f, h * 0.88f),
        strokeWidth = w * 0.07f,
        cap = StrokeCap.Round
    )
    drawLine(
        Color(0xFF7A6A50),
        start = Offset(w * 0.58f, h * 0.70f),
        end = Offset(w * 0.58f, h * 0.88f),
        strokeWidth = w * 0.07f,
        cap = StrokeCap.Round
    )
}

private fun drawHuman(scope: DrawScope) = with(scope) {
    val w = size.width
    val h = size.height
    val m = size.minDimension
    drawCircle(Color(0xFFF0C69A), radius = m * 0.14f, center = Offset(w * 0.5f, h * 0.24f))
    val torso = Path().apply {
        moveTo(w * 0.30f, h * 0.44f)
        lineTo(w * 0.70f, h * 0.44f)
        lineTo(w * 0.63f, h * 0.74f)
        lineTo(w * 0.37f, h * 0.74f)
        close()
    }
    drawPath(torso, Color(0xFFE8A96A))
    drawLine(
        Color(0xFFC98A52),
        start = Offset(w * 0.42f, h * 0.74f),
        end = Offset(w * 0.42f, h * 0.90f),
        strokeWidth = w * 0.08f,
        cap = StrokeCap.Round
    )
    drawLine(
        Color(0xFFC98A52),
        start = Offset(w * 0.58f, h * 0.74f),
        end = Offset(w * 0.58f, h * 0.90f),
        strokeWidth = w * 0.08f,
        cap = StrokeCap.Round
    )
}

@Composable
private fun DayMeter(phase: Float, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(
        targetValue = phase.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 320),
        label = "day"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(2.dp))
            .background(SoftWhite.copy(alpha = 0.12f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(animated.coerceIn(0.02f, 1f))
                .clip(RoundedCornerShape(2.dp))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF5C636B),
                            Color(0xFFF0D8A0),
                            Color(0xFF4FA8B8),
                            Color(0xFF2A3040)
                        )
                    )
                )
        )
    }
}

@Composable
private fun MinimalButton(
    glyph: String,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Obsidian)
                .border(0.5.dp, tint.copy(alpha = 0.4f), CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = glyph,
                color = tint.copy(alpha = 0.92f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Text(
            text = label,
            color = SoftWhite.copy(alpha = 0.34f),
            fontSize = 6.5.sp,
            letterSpacing = 1.2.sp
        )
    }
}
