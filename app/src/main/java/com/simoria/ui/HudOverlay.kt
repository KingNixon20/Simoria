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

private val Cyan = Color(0xFF4CE8E0)
private val Amber = Color(0xFFF5B971)
private val SoftWhite = Color(0xFFF0F4F8)
private val Obsidian = Color(0x99_0B_0D_10)

/**
 * Ultra-minimal, nearly text-free HUD.
 * Two corner controls: reset placement + cycle configuration,
 * plus a whisper-quiet harmony meter.
 */
@Composable
fun HudOverlay(
    isPlaced: Boolean,
    configName: String,
    harmonyProgress: Float,
    statusHint: String,
    onReset: () -> Unit,
    onCycle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {

        // --- Top status whisper ------------------------------------------
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            HarmonyMeter(
                progress = harmonyProgress,
                modifier = Modifier
                    .width(72.dp)
                    .height(3.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (isPlaced) configName.uppercase() else "SURFACE",
                color = SoftWhite.copy(alpha = 0.55f),
                fontSize = 9.sp,
                letterSpacing = 3.2.sp,
                fontWeight = FontWeight.Light
            )
        }

        // --- Hint (pre-placement only) ----------------------------------
        if (!isPlaced) {
            Text(
                text = statusHint,
                color = SoftWhite.copy(alpha = 0.42f),
                fontSize = 11.sp,
                letterSpacing = 1.2.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 120.dp)
                    .fillMaxWidth(0.8f)
            )
        }

        // --- Corner controls --------------------------------------------
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cycle configuration
            MinimalButton(
                glyph = "◈",
                label = "FORM",
                onClick = onCycle
            )
            // Reset placement
            MinimalButton(
                glyph = "⟲",
                label = "RESET",
                onClick = onReset
            )
        }
    }
}

@Composable
private fun HarmonyMeter(progress: Float, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 280),
        label = "harmony"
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
                        colors = listOf(Cyan.copy(alpha = 0.75f), Amber.copy(alpha = 0.9f))
                    )
                )
        )
    }
}

@Composable
private fun MinimalButton(
    glyph: String,
    label: String,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Obsidian)
                .border(0.5.dp, Cyan.copy(alpha = 0.35f), CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = glyph,
                color = Cyan.copy(alpha = 0.85f),
                fontSize = 16.sp
            )
        }
        Text(
            text = label,
            color = SoftWhite.copy(alpha = 0.35f),
            fontSize = 7.sp,
            letterSpacing = 1.6.sp
        )
    }
}
