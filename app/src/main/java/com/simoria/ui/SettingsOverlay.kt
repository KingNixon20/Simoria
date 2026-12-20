package com.simoria.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.rendering.RoomBlur
import com.simoria.simulation.PerfPreset
import com.simoria.simulation.SimSpeed
import com.simoria.simulation.WaterQuality
import kotlin.math.abs

// Retro HUD palette (kept local so the settings panel matches the HUD chrome).
private val SetPanel = Color(0xFF1D2438)
private val SetPanelDark = Color(0xFF121728)
private val SetHi = Color(0xFF7E8EC4)
private val SetShadow = Color(0xFF0B0E1A)
private val SetBlack = Color(0xFF05070D)
private val SetCream = Color(0xFFF7E8C8)
private val SetGold = Color(0xFFF6BE44)
private val SetCyan = Color(0xFF55C8E0)
private val SetSage = Color(0xFF8CD867)
private val SetAmber = Color(0xFFFFB24C)

private val TICK_OPTIONS = floatArrayOf(5f, 8f, 10f, 12f, 15f)

/**
 * In-game settings page opened from the pause menu.
 *
 * Controls shader quality (render scale / shadow resolution / LOD distance),
 * water quality, sun shadows, simulation tick rate, sim speed and audio.
 */
@Composable
fun SettingsOverlay(
    perfPreset: PerfPreset,
    waterQuality: WaterQuality,
    simTickHz: Float,
    shadowsEnabled: Boolean,
    audioMuted: Boolean,
    simSpeed: SimSpeed,
    debugChunkBounds: Boolean,
    roomBlur: RoomBlur,
    onSelectPerfPreset: (PerfPreset) -> Unit,
    onSelectWaterQuality: (WaterQuality) -> Unit,
    onSelectTickHz: (Float) -> Unit,
    onToggleShadows: () -> Unit,
    onToggleAudio: () -> Unit,
    onToggleDebugBounds: () -> Unit,
    onSelectRoomBlur: (RoomBlur) -> Unit,
    onSetSimSpeed: (SimSpeed) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onClose)
    val scrimInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xE6050812))
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = {}
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .widthIn(max = 340.dp)
                .heightIn(max = 580.dp)
                .pixelPanel(
                    bg = SetPanel,
                    hi = SetHi,
                    shadow = SetShadow,
                    borderWidth = 3.dp
                )
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            PixelLabel("SETTINGS", SetGold, fontSize = 15.sp, letterSpacing = 2.4.sp)
            DividerLine()

            SettingSection(
                title = "SHADER QUALITY",
                hint = "Render ${(perfPreset.renderScale * 100).toInt()}% · " +
                    "Shadow ${perfPreset.shadowMapSize}px PCF ${perfPreset.shadowTaps} · " +
                    "LOD ${perfPreset.lodStep}",
                accent = SetCyan
            ) {
                SegmentedOptions(
                    options = PerfPreset.entries.map { it.label },
                    selectedIndex = perfPreset.ordinal,
                    accent = SetCyan,
                    onSelect = { onSelectPerfPreset(PerfPreset.entries[it]) }
                )
            }

            SettingSection(
                title = "WATER QUALITY",
                hint = "${waterQuality.tickHz.toInt()}Hz flow · " +
                    "${waterQuality.flowBudget} cells/tick · cap ${waterQuality.maxCells}",
                accent = SetCyan
            ) {
                SegmentedOptions(
                    options = WaterQuality.entries.map { it.label },
                    selectedIndex = waterQuality.ordinal,
                    accent = SetCyan,
                    onSelect = { onSelectWaterQuality(WaterQuality.entries[it]) }
                )
            }

            SettingToggleRow(
                title = "SHADOWS",
                hint = if (shadowsEnabled) "Directional sun shadow map on" else "Shadow pass disabled",
                accent = SetAmber,
                on = shadowsEnabled,
                onToggle = onToggleShadows
            )

            SettingToggleRow(
                title = "CHUNK DEBUG",
                hint = if (debugChunkBounds) {
                    "Partition outlines on · green=fine orange=LOD"
                } else {
                    "Show chunk / LOD partition bounds"
                },
                accent = SetSage,
                on = debugChunkBounds,
                onToggle = onToggleDebugBounds
            )

            SettingSection(
                title = "ROOM BLUR",
                hint = when (roomBlur) {
                    RoomBlur.OFF -> "Full-res sharp room (HIGH preset; LOW/BAL use low-res)"
                    RoomBlur.LOW -> "Half-res 2-pass defocus behind the map"
                    RoomBlur.HIGH -> "Quarter-res wide defocus · cheapest room"
                },
                accent = SetAmber
            ) {
                SegmentedOptions(
                    options = RoomBlur.entries.map { it.label },
                    selectedIndex = roomBlur.ordinal,
                    accent = SetAmber,
                    onSelect = { onSelectRoomBlur(RoomBlur.entries[it]) }
                )
            }

            SettingSection(
                title = "TICK SPEED",
                hint = "${simTickHz.toInt()} simulation ticks per second",
                accent = SetSage
            ) {
                SegmentedOptions(
                    options = TICK_OPTIONS.map { it.toInt().toString() },
                    selectedIndex = TICK_OPTIONS
                        .indexOfFirst { abs(it - simTickHz) < 0.01f }
                        .coerceAtLeast(0),
                    accent = SetSage,
                    onSelect = { onSelectTickHz(TICK_OPTIONS[it]) },
                    suffix = "HZ"
                )
            }

            SettingSection(
                title = "SIM SPEED",
                hint = "Global simulation time multiplier",
                accent = SetAmber
            ) {
                SegmentedOptions(
                    options = SimSpeed.entries.map { it.label },
                    selectedIndex = simSpeed.ordinal,
                    accent = SetAmber,
                    onSelect = { onSetSimSpeed(SimSpeed.entries[it]) }
                )
            }

            SettingToggleRow(
                title = "AUDIO",
                hint = if (audioMuted) "Chimes muted" else "Chimes on",
                accent = SetGold,
                on = !audioMuted,
                onToggle = onToggleAudio,
                onLabel = "ON",
                offLabel = "OFF"
            )

            Spacer(Modifier.height(2.dp))
            SettingsBackButton(onClick = onClose)
        }
    }
}

@Composable
private fun SettingSection(
    title: String,
    hint: String,
    accent: Color,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        PixelLabel(title, accent, fontSize = 9.sp, letterSpacing = 1.6.sp)
        PixelLabel(
            text = hint,
            color = SetCream.copy(alpha = 0.62f),
            fontSize = 7.sp,
            letterSpacing = 0.6.sp,
            weight = FontWeight.Normal
        )
        content()
    }
}

@Composable
private fun SegmentedOptions(
    options: List<String>,
    selectedIndex: Int,
    accent: Color,
    onSelect: (Int) -> Unit,
    suffix: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val interaction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .pixelPanel(
                        bg = if (selected) Color(0xFF2A3654) else SetPanelDark,
                        hi = if (selected) accent else SetHi.copy(alpha = 0.55f),
                        shadow = SetShadow,
                        borderWidth = if (selected) 2.5.dp else 1.5.dp
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = { onSelect(index) }
                    )
                    .padding(vertical = 7.dp, horizontal = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                PixelLabel(
                    text = if (suffix != null) "$label$suffix" else label,
                    color = if (selected) accent else SetCream.copy(alpha = 0.72f),
                    fontSize = if (suffix != null) 7.5.sp else 8.5.sp,
                    letterSpacing = 0.8.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    hint: String,
    accent: Color,
    on: Boolean,
    onToggle: () -> Unit,
    onLabel: String = "ON",
    offLabel: String = "OFF"
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            PixelLabel(title, accent, fontSize = 9.sp, letterSpacing = 1.6.sp)
            Spacer(Modifier.height(3.dp))
            PixelLabel(
                text = hint,
                color = SetCream.copy(alpha = 0.62f),
                fontSize = 7.sp,
                letterSpacing = 0.6.sp,
                weight = FontWeight.Normal
            )
        }
        Spacer(Modifier.height(1.dp))
        val interaction = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .widthIn(min = 56.dp)
                .pixelPanel(
                    bg = if (on) Color(0xFF2A3654) else SetPanelDark,
                    hi = if (on) accent else SetHi.copy(alpha = 0.55f),
                    shadow = SetShadow,
                    borderWidth = if (on) 2.5.dp else 1.5.dp
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onToggle
                )
                .padding(horizontal = 10.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            PixelLabel(
                text = if (on) onLabel else offLabel,
                color = if (on) accent else SetCream.copy(alpha = 0.65f),
                fontSize = 8.sp,
                letterSpacing = 1.2.sp
            )
        }
    }
}

@Composable
private fun SettingsBackButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pixelPanel(
                bg = Color(0xFF1A2333),
                hi = SetSage,
                shadow = SetShadow,
                borderWidth = 2.dp
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        PixelLabel("BACK", SetSage, fontSize = 10.sp, letterSpacing = 1.8.sp)
    }
}

@Composable
private fun DividerLine() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(SetHi.copy(alpha = 0.35f))
    )
}

@Composable
private fun PixelLabel(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 8.sp,
    letterSpacing: TextUnit = 1.sp,
    weight: FontWeight = FontWeight.Bold,
    textAlign: TextAlign = TextAlign.Start
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        letterSpacing = letterSpacing,
        fontWeight = weight,
        textAlign = textAlign,
        maxLines = 2,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            shadow = Shadow(
                color = Color(0xFF04050A),
                offset = Offset(1.5f, 1.5f),
                blurRadius = 0f
            )
        )
    )
}

/** Hard-edged beveled panel matching the HUD's pixel chrome. */
private fun Modifier.pixelPanel(
    bg: Color = SetPanel,
    hi: Color = SetHi,
    shadow: Color = SetShadow,
    border: Color = SetBlack,
    borderWidth: Dp = 2.dp
): Modifier = this.drawBehind {
    val b = borderWidth.toPx()
    val e = 1.5.dp.toPx()
    drawRect(color = border, topLeft = Offset.Zero, size = size)
    if (size.width <= b * 2f || size.height <= b * 2f) return@drawBehind
    drawRect(
        color = bg,
        topLeft = Offset(b, b),
        size = Size(size.width - b * 2f, size.height - b * 2f)
    )
    drawRect(hi, topLeft = Offset(b, b), size = Size(size.width - b * 2f, e))
    drawRect(hi, topLeft = Offset(b, b), size = Size(e, size.height - b * 2f))
    drawRect(
        shadow,
        topLeft = Offset(b, size.height - b - e),
        size = Size(size.width - b * 2f, e)
    )
    drawRect(
        shadow,
        topLeft = Offset(size.width - b - e, b),
        size = Size(e, size.height - b * 2f)
    )
}
