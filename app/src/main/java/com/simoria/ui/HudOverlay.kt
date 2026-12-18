package com.simoria.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Cyan = Color(0xFF4FA8B8)
private val Sage = Color(0xFF8FB369)
private val Amber = Color(0xFFE0A060)
private val SoftWhite = Color(0xFFF0F4F8)
private val Obsidian = Color(0x88_0B0D10)

/**
 * Tiny, semi-transparent corner HUD.
 * Controls: Reset Anchor (AR) / Reset View (NON-AR) · New World · Sim Speed (1x / 2x / Pause)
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
    onResetAnchor: () -> Unit,
    onRegenerate: () -> Unit,
    onCycleSpeed: () -> Unit,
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

        // --- Hint (pre-placement / free mode) -----------------------------
        if (freeMode) {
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

        // --- Bottom-end controls ----------------------------------------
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
