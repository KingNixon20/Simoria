package com.simoria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
private val SoftWhite = Color(0xFFF0F4F8)
private val Deep = Color(0xFF0B0D10)

/**
 * First-run mode choice: AR (camera + surface placement) or NON-AR (skybox + orbit).
 * Opaque — covers the GL surface until the user picks a mode.
 */
@Composable
fun ModeSelectScreen(
    onPickAr: () -> Unit,
    onPickFree: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Deep)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "S I M O R I A",
            color = SoftWhite.copy(alpha = 0.92f),
            fontSize = 22.sp,
            letterSpacing = 6.sp,
            fontWeight = FontWeight.Light
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "a living voxel diorama",
            color = SoftWhite.copy(alpha = 0.38f),
            fontSize = 11.sp,
            letterSpacing = 1.6.sp
        )
        Spacer(Modifier.height(48.dp))

        Text(
            text = "CHOOSE YOUR MODE",
            color = SoftWhite.copy(alpha = 0.32f),
            fontSize = 9.sp,
            letterSpacing = 2.8.sp
        )
        Spacer(Modifier.height(18.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ModeCard(
                title = "AR",
                subtitle = "Camera + real surfaces",
                detail = "Place the island on a table.\nMove your device to look around.",
                accent = Cyan,
                onClick = onPickAr
            )
            ModeCard(
                title = "NON-AR",
                subtitle = "Skybox + free camera",
                detail = "Swipe to orbit the island.\nPinch to zoom in and out.",
                accent = Sage,
                onClick = onPickFree
            )
        }

        Spacer(Modifier.height(36.dp))
        Text(
            text = "Camera permission is requested only in AR mode",
            color = SoftWhite.copy(alpha = 0.22f),
            fontSize = 9.sp,
            letterSpacing = 0.8.sp,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ModeCard(
    title: String,
    subtitle: String,
    detail: String,
    accent: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(148.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF12161B))
            .border(0.75.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(accent.copy(alpha = 0.15f), accent, accent.copy(alpha = 0.15f))
                    )
                )
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            color = accent.copy(alpha = 0.95f),
            fontSize = 18.sp,
            letterSpacing = 3.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = SoftWhite.copy(alpha = 0.55f),
            fontSize = 9.sp,
            letterSpacing = 1.1.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = detail,
            color = SoftWhite.copy(alpha = 0.34f),
            fontSize = 9.sp,
            lineHeight = 14.sp,
            textAlign = TextAlign.Center
        )
    }
}
