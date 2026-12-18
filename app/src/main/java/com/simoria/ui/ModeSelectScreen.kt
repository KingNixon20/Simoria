package com.simoria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.save.WorldStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Cyan = Color(0xFF4FA8B8)
private val Sage = Color(0xFF8FB369)
private val SoftWhite = Color(0xFFF0F4F8)
private val Deep = Color(0xFF0B0D10)
private val SlotCard = Color(0xFF12161B)
private val Gold = Color(0xFFF2D48A)

/**
 * First-run menu: AR / NON-AR mode choice plus a saved-world picker page.
 * Opaque — covers the GL surface until the user picks a mode or a save.
 *
 * Flow: main page → "LOAD WORLD" opens the save browser → picking a save
 * loads it and returns to the main page (banner shows the loaded world) so
 * the player can still choose AR or NON-AR for that world.
 */
@Composable
fun ModeSelectScreen(
    onPickAr: () -> Unit,
    onPickFree: () -> Unit,
    saves: List<WorldStore.SaveInfo>,
    loadedName: String?,
    onRefreshSaves: () -> Unit,
    onLoadSave: (WorldStore.SaveInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSaves by remember { mutableStateOf(false) }

    if (showSaves) {
        SavePickerPage(
            saves = saves,
            onBack = { showSaves = false },
            onRefresh = onRefreshSaves,
            onLoadSave = { info ->
                showSaves = false
                onLoadSave(info)
            },
            modifier = modifier
        )
        return
    }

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

        if (loadedName != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF16241C))
                    .border(0.75.dp, Sage.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "LOADED · $loadedName",
                    color = Sage,
                    fontSize = 10.sp,
                    letterSpacing = 1.4.sp
                )
            }
            Spacer(Modifier.height(20.dp))
        }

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

        Spacer(Modifier.height(26.dp))
        MenuButton(
            label = "LOAD WORLD",
            accent = Gold,
            onClick = {
                onRefreshSaves()
                showSaves = true
            }
        )

        Spacer(Modifier.height(28.dp))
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
private fun MenuButton(
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF14181E))
            .border(0.75.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 28.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 11.sp,
            letterSpacing = 2.4.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun SavePickerPage(
    saves: List<WorldStore.SaveInfo>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadSave: (WorldStore.SaveInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Deep)
            .padding(horizontal = 20.dp, vertical = 24.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MenuButton(label = "BACK", accent = Cyan, onClick = onBack)
            Spacer(Modifier.weight(1f))
            Text(
                text = "LOAD WORLD",
                color = SoftWhite.copy(alpha = 0.85f),
                fontSize = 13.sp,
                letterSpacing = 3.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.weight(1f))
            MenuButton(label = "REFRESH", accent = SoftWhite.copy(alpha = 0.5f), onClick = onRefresh)
        }
        Spacer(Modifier.height(18.dp))

        if (saves.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 60.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "NO SAVED WORLDS YET",
                        color = SoftWhite.copy(alpha = 0.55f),
                        fontSize = 12.sp,
                        letterSpacing = 2.2.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Enter a world and tap SAVE in the HUD to store it here.",
                        color = SoftWhite.copy(alpha = 0.32f),
                        fontSize = 9.sp,
                        letterSpacing = 0.8.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 28.dp)
            ) {
                items(saves, key = { it.id }) { save ->
                    SaveSlotCard(save = save, onClick = { onLoadSave(save) })
                }
            }
        }
    }
}

@Composable
private fun SaveSlotCard(
    save: WorldStore.SaveInfo,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val dateFmt = remember { SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()) }
    val whenLabel = remember(save.savedAt) { dateFmt.format(Date(save.savedAt)) }
    val kb = save.fileSizeBytes / 1024f
    val sizeLabel = if (kb >= 1024f) {
        String.format(Locale.US, "%.1f MB", kb / 1024f)
    } else {
        String.format(Locale.US, "%.0f KB", kb)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SlotCard)
            .border(0.75.dp, Gold.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = save.name,
                color = SoftWhite.copy(alpha = 0.94f),
                fontSize = 13.sp,
                letterSpacing = 0.6.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "LOAD ›",
                color = Gold,
                fontSize = 9.sp,
                letterSpacing = 1.8.sp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "$whenLabel   ·   $sizeLabel   ·   Tick ${save.ticks}",
            color = SoftWhite.copy(alpha = 0.35f),
            fontSize = 8.5.sp,
            letterSpacing = 0.6.sp
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = "L${save.level}  ·  XP ${save.xp}  ·  V ${save.villagers}  " +
                "A ${save.animals}  T ${save.trees}  ·  Water ${save.waterBlocks}",
            color = Cyan.copy(alpha = 0.8f),
            fontSize = 9.sp,
            letterSpacing = 0.8.sp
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
            .background(SlotCard)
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
