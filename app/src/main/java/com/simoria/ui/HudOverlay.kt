package com.simoria.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.simulation.CreateElement
import com.simoria.simulation.TerrainTool

// --- Retro 16-bit palette ------------------------------------------------
private val RetroBlack = Color(0xFF05060A)
private val RetroPanel = Color(0xFF1D2438)
private val RetroPanelDark = Color(0xFF121728)
private val RetroHi = Color(0xFF7E8EC4)
private val RetroShadow = Color(0xFF0B0E1A)
private val Cream = Color(0xFFF7E8C8)
private val Gold = Color(0xFFF6BE44)
private val Cyan = Color(0xFF55C8E0)
private val Sage = Color(0xFF8CD867)
private val Amber = Color(0xFFFFB24C)
private val SandTint = Color(0xFFF2D48A)

private val SandPalette = mapOf('A' to Color(0xFFF2D48A), 'B' to Color(0xFFC99A4E))
private val DirtPalette = mapOf('A' to Color(0xFFB97A45), 'B' to Color(0xFF7A4A29))
private val WaterPalette = mapOf('A' to Color(0xFF6BC4F5), 'B' to Color(0xFF2F7FBF))
private val SaplingPalette = mapOf(
    'A' to Color(0xFF7ED957), 'B' to Color(0xFF3F8F3A), 'T' to Color(0xFF8C5A32)
)
private val AnimalPalette = mapOf(
    'A' to Color(0xFFEDE3C8), 'B' to Color(0xFFB8A47E), 'T' to Color(0xFF7A6A50)
)
private val HumanPalette = mapOf(
    'A' to Color(0xFFF2C79A), 'B' to Color(0xFFE8A052), 'C' to Color(0xFFC97F3E)
)
private val SunPalette = mapOf('A' to Gold)
private val MoonPalette = mapOf('A' to Color(0xFFBFD8FF))
private val StarPalette = mapOf('A' to Gold, 'B' to Cream)
private val CrownPalette = mapOf('A' to Gold, 'B' to Color(0xFFC98A22))
private val BoltPalette = mapOf('A' to Sage, 'B' to Cream)
private val SpeedPalette = mapOf('A' to Amber, 'B' to Cream)
private val TerrainPalette = mapOf('A' to Color(0xFFD9A56B), 'B' to Color(0xFF8C5F36))

// --- 8×8 pixel-art sprites ----------------------------------------------
private val SPR_SAND = listOf(
    "........",
    "...AA...",
    "..AAAA..",
    ".AABAAA.",
    ".AAAAAA.",
    "AAAAAAAA",
    ".BBBBBB.",
    "........"
)
private val SPR_DIRT = listOf(
    "........",
    ".AAAAAA.",
    ".ABAABA.",
    ".AAAAAA.",
    ".ABAAAB.",
    ".AAAAAA.",
    ".BBBBBB.",
    "........"
)
private val SPR_WATER = listOf(
    "...AA...",
    "...AA...",
    "..ABAA..",
    ".AABAAA.",
    ".AAAAAA.",
    ".ABAAAA.",
    "..AAAA..",
    "...BB..."
)
private val SPR_SAPLING = listOf(
    "...AA...",
    "..AAAA..",
    ".AAAAAA.",
    "..BAAB..",
    "...TT...",
    "...TT...",
    "..TTTT..",
    "........"
)
private val SPR_ANIMAL = listOf(
    "........",
    ".AAAAAA.",
    "AAAAAAAA",
    "AAAABBBB",
    ".AAAAAA.",
    "..T..T..",
    "..T..T..",
    "........"
)
private val SPR_HUMAN = listOf(
    "...AA...",
    "...AA...",
    "..BBBB..",
    ".BBBBBB.",
    "..BBBB..",
    "..BBBB..",
    "..CC.CC.",
    "..CC.CC."
)
private val SPR_PLAY = listOf(
    "........",
    "..AA....",
    "..AAA...",
    "..AAAA..",
    "..AAAAA.",
    "..AAAA..",
    "..AAA...",
    "..AA...."
)
private val SPR_PAUSE = listOf(
    "........",
    ".AA..AA.",
    ".AA..AA.",
    ".AA..AA.",
    ".AA..AA.",
    ".AA..AA.",
    ".AA..AA.",
    "........"
)
private val SPR_FAST = listOf(
    "........",
    ".A...A..",
    ".AA..AA.",
    ".AAA.AAA",
    ".AAA.AAA",
    ".AA..AA.",
    ".A...A..",
    "........"
)
private val SPR_STAR = listOf(
    "...AA...",
    "...AA...",
    "..ABBA..",
    "AABBBBAA",
    "AABBBBAA",
    "..ABBA..",
    "...AA...",
    "...AA..."
)
private val SPR_CROSSHAIR = listOf(
    "...AA...",
    "...AA...",
    ".AAAAAA.",
    ".A....A.",
    ".A....A.",
    ".AAAAAA.",
    "...AA...",
    "...AA..."
)
private val SPR_SUN = listOf(
    "...AA...",
    ".A.AA.A.",
    "..AAAA..",
    "AAAAAAAA",
    "AAAAAAAA",
    "..AAAA..",
    ".A.AA.A.",
    "...AA..."
)
private val SPR_MOON = listOf(
    "..AAAA..",
    ".AAA....",
    "AAA.....",
    "AAA.....",
    "AAA.....",
    "AAA.....",
    ".AAA....",
    "..AAAA.."
)
private val SPR_CROWN = listOf(
    "........",
    "A..AA..A",
    "AA.AA.AA",
    "AAAAAAAA",
    "ABBBBBBA",
    "ABBBBBBA",
    ".BBBBBB.",
    "........"
)
private val SPR_BOLT = listOf(
    "....AA..",
    "...AA...",
    "..AA....",
    ".AAAAA..",
    "...AA...",
    "..AA....",
    ".AA.....",
    "........"
)
private val SPR_TERRAIN = listOf(
    "........",
    "...AA...",
    "..AAAA..",
    ".AAABAA.",
    "AAABBBAA",
    "AABBBBBA",
    "BBBBBBBB",
    "........"
)
private val SPR_SMOOTH = listOf(
    "........",
    "........",
    ".AA..AA.",
    "A..AA..A",
    "........",
    ".AA..AA.",
    "A..AA..A",
    "........"
)
private val SPR_RAISE = listOf(
    "...AA...",
    "..AAAA..",
    ".AAAAAA.",
    "...AA...",
    "...AA...",
    "...AA...",
    ".BBBBBB.",
    "........"
)
private val SPR_LOWER = listOf(
    "...AA...",
    "...AA...",
    "...AA...",
    ".AAAAAA.",
    "..AAAA..",
    "...AA...",
    ".BBBBBB.",
    "........"
)
private val SPR_REMOVE = listOf(
    "........",
    ".AA..AA.",
    "..AAAA..",
    "...AA...",
    "...AA...",
    "..AAAA..",
    ".AA..AA.",
    "........"
)

private enum class HudIcon { CREATE, TERRAIN, PLAY, PAUSE, FAST, NEW, RESET, WATER }

/**
 * Retro 16-bit HUD:
 *  - top bar: TIME · XP · LEVEL · TICK speed with a pixel XP meter
 *  - bottom dock: square pixel-art control tiles (CREATE, speed, NEW,
 *    VIEW/RESET) in a chunky beveled panel
 *  - create mode: a pixel panel above the dock with a horizontally
 *    scrollable element tray and a segmented brush bar
 */
@Composable
fun HudOverlay(
    isPlaced: Boolean,
    freeMode: Boolean,
    simSpeedLabel: String,
    dayPhase: Float,
    xp: Int,
    level: Int,
    tickSpeedLabel: String,
    villagerCount: Int,
    animalCount: Int,
    treesAlive: Int,
    waterQualityLabel: String,
    fps: Float,
    statusHint: String,
    onSaveWorld: () -> Unit,
    createMode: Boolean,
    terrainMode: Boolean,
    selectedElement: CreateElement,
    selectedTerrainTool: TerrainTool,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onResetAnchor: () -> Unit,
    onRegenerate: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleWaterQuality: () -> Unit,
    onCreateToggle: () -> Unit,
    onTerrainToggle: () -> Unit,
    onSelectElement: (CreateElement) -> Unit,
    onSelectTerrainTool: (TerrainTool) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {

        // --- Top stats bar ------------------------------------------------
        TopStatsBar(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            isPlaced = isPlaced,
            freeMode = freeMode,
            simSpeedLabel = simSpeedLabel,
            dayPhase = dayPhase,
            xp = xp,
            level = level,
            tickSpeedLabel = tickSpeedLabel,
            villagerCount = villagerCount,
            animalCount = animalCount,
            treesAlive = treesAlive,
            fps = fps,
            onSaveWorld = onSaveWorld
        )

        // --- Bottom stack: hint → create tray → control dock --------------
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .pixelPanel(
                        bg = Color(0xF00E1220),
                        hi = RetroHi,
                        shadow = RetroShadow,
                        borderWidth = 2.dp
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                PixelText(
                    text = when {
                        createMode -> if (selectedElement.isParticle) {
                            "TAP OR DRAG TO POUR ${selectedElement.label} FROM ABOVE"
                        } else {
                            "TAP THE TERRAIN TO PLACE ${selectedElement.label}"
                        }
                        terrainMode -> selectedTerrainTool.hint
                        freeMode -> "DRAG: ORBIT  ·  2-FINGER: PAN  ·  PINCH: ZOOM"
                        !isPlaced -> statusHint.uppercase()
                        else -> "PINCH: SCALE  ·  TWIST: ROTATE  ·  TAP: NUDGE"
                    },
                    color = Cream.copy(alpha = 0.86f),
                    fontSize = 7.5.sp,
                    letterSpacing = 0.6.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (createMode) {
                CreateTrayPanel(
                    selectedElement = selectedElement,
                    brushSize = brushSize,
                    onBrushSizeChange = onBrushSizeChange,
                    onSelectElement = onSelectElement
                )
            } else if (terrainMode) {
                TerrainTrayPanel(
                    selectedTool = selectedTerrainTool,
                    brushSize = brushSize,
                    onBrushSizeChange = onBrushSizeChange,
                    onSelectTool = onSelectTerrainTool
                )
            }

            BottomControlBar(
                freeMode = freeMode,
                createMode = createMode,
                terrainMode = terrainMode,
                simSpeedLabel = simSpeedLabel,
                onCreateToggle = onCreateToggle,
                onTerrainToggle = onTerrainToggle,
                onCycleSpeed = onCycleSpeed,
                waterQualityLabel = waterQualityLabel,
                onCycleWaterQuality = onCycleWaterQuality,
                onRegenerate = onRegenerate,
                onResetAnchor = onResetAnchor
            )
        }
    }
}

@Composable
private fun TopStatsBar(
    modifier: Modifier,
    isPlaced: Boolean,
    freeMode: Boolean,
    simSpeedLabel: String,
    dayPhase: Float,
    xp: Int,
    level: Int,
    tickSpeedLabel: String,
    villagerCount: Int,
    animalCount: Int,
    treesAlive: Int,
    fps: Float,
    onSaveWorld: () -> Unit
) {
    val speedSprite = when (simSpeedLabel) {
        "PAUSE" -> SPR_PAUSE
        "2×" -> SPR_FAST
        else -> SPR_PLAY
    }
    val safePhase = ((dayPhase % 1f) + 1f) % 1f
    val totalMinutes = (safePhase * 1440f).toInt()
    val hh = (totalMinutes / 60) % 24
    val mm = totalMinutes % 60
    val clock = "${hh.toString().padStart(2, '0')}:${mm.toString().padStart(2, '0')}"
    val isDay = safePhase in 0.22f..0.78f

    val prevThreshold = 100 * level * (level - 1) / 2
    val nextThreshold = 100 * level * (level + 1) / 2
    val xpProgress = ((xp - prevThreshold).toFloat() /
        (nextThreshold - prevThreshold).coerceAtLeast(1)).coerceIn(0f, 1f)

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .pixelPanel(bg = RetroPanel, hi = RetroHi, shadow = RetroShadow, borderWidth = 3.dp)
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = if (isDay) SPR_SUN else SPR_MOON,
                    palette = if (isDay) SunPalette else MoonPalette,
                    label = "TIME",
                    value = clock,
                    accent = if (isDay) Gold else Color(0xFFBFD8FF)
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = SPR_STAR,
                    palette = StarPalette,
                    label = "XP",
                    value = xp.toString(),
                    accent = Cyan
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = SPR_CROWN,
                    palette = CrownPalette,
                    label = "LEVEL",
                    value = level.toString(),
                    accent = Gold
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = speedSprite,
                    palette = SpeedPalette,
                    label = "SPEED",
                    value = simSpeedLabel,
                    accent = Amber
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = SPR_BOLT,
                    palette = BoltPalette,
                    label = "TICK",
                    value = tickSpeedLabel,
                    accent = Sage
                )
            }
            Spacer(Modifier.height(5.dp))
            PixelProgressBar(
                fraction = xpProgress,
                color = Cyan,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .pixelPanel(
                        bg = RetroPanelDark,
                        hi = RetroHi.copy(alpha = 0.7f),
                        shadow = RetroShadow,
                        borderWidth = 2.dp
                    )
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            ) {
                PixelText(
                    text = if (isPlaced || freeMode) {
                        val fpsLabel = if (fps > 0f) "  ${fps.toInt()}FPS" else ""
                        "V$villagerCount  A$animalCount  T$treesAlive$fpsLabel"
                    } else {
                        "SURFACE"
                    },
                    color = Cream.copy(alpha = 0.82f),
                    fontSize = 7.5.sp,
                    letterSpacing = 1.2.sp
                )
            }
            if (isPlaced || freeMode) {
                SavePillButton(onClick = onSaveWorld)
            }
        }
    }
}

@Composable
private fun SavePillButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .pixelPanel(
                bg = Color(0xFF1A2333),
                hi = Gold,
                shadow = RetroShadow,
                borderWidth = 2.dp
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        PixelText(
            text = "SAVE",
            color = Gold,
            fontSize = 7.5.sp,
            letterSpacing = 1.4.sp
        )
    }
}

@Composable
private fun StatCell(
    modifier: Modifier,
    sprite: List<String>,
    palette: Map<Char, Color>,
    label: String,
    value: String,
    accent: Color
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Canvas(modifier = Modifier.size(13.dp)) { drawSprite(sprite, palette) }
            PixelText(
                text = label,
                color = accent,
                fontSize = 6.5.sp,
                letterSpacing = 0.8.sp
            )
        }
        Spacer(Modifier.height(2.dp))
        PixelText(
            text = value,
            color = Cream,
            fontSize = 11.sp,
            letterSpacing = 0.8.sp
        )
    }
}

@Composable
private fun CellDivider() {
    Box(
        modifier = Modifier
            .width(2.dp)
            .height(26.dp)
            .background(RetroBlack)
    )
}

@Composable
private fun PixelProgressBar(
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier
) {
    val f = fraction.coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        val segments = 24
        val px = 1.dp.toPx()
        val gap = 1.5.dp.toPx()
        val cellW = ((size.width - gap * (segments - 1)) / segments).coerceAtLeast(1f)
        val filled = kotlin.math.round(f * segments).toInt()
        val innerH = (size.height - px * 2f).coerceAtLeast(1f)
        drawRect(RetroBlack, size = size)
        for (i in 0 until segments) {
            val x = i * (cellW + gap)
            val c = if (i < filled) color else Color(0xFF2A3250)
            drawRect(
                color = c,
                topLeft = Offset(x + px, px),
                size = Size((cellW - px * 2f).coerceAtLeast(1f), innerH)
            )
        }
    }
}

@Composable
private fun BottomControlBar(
    freeMode: Boolean,
    createMode: Boolean,
    terrainMode: Boolean,
    simSpeedLabel: String,
    waterQualityLabel: String,
    onCreateToggle: () -> Unit,
    onTerrainToggle: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleWaterQuality: () -> Unit,
    onRegenerate: () -> Unit,
    onResetAnchor: () -> Unit
) {
    val speedIcon = when (simSpeedLabel) {
        "PAUSE" -> HudIcon.PAUSE
        "2×" -> HudIcon.FAST
        else -> HudIcon.PLAY
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pixelPanel(bg = RetroPanel, hi = RetroHi, shadow = RetroShadow, borderWidth = 3.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SquareTileButton(
                icon = HudIcon.CREATE,
                label = if (createMode) "DONE" else "CREATE",
                tint = SandTint,
                active = createMode,
                onClick = onCreateToggle
            )
            SquareTileButton(
                icon = HudIcon.TERRAIN,
                label = if (terrainMode) "DONE" else "TERRAIN",
                tint = Color(0xFFD9A56B),
                active = terrainMode,
                onClick = onTerrainToggle
            )
            SquareTileButton(
                icon = speedIcon,
                label = simSpeedLabel,
                tint = Amber,
                active = simSpeedLabel != "1×",
                onClick = onCycleSpeed
            )
            SquareTileButton(
                icon = HudIcon.WATER,
                label = "W:$waterQualityLabel",
                tint = Color(0xFF6BC4F5),
                active = waterQualityLabel != "MED",
                onClick = onCycleWaterQuality
            )
            SquareTileButton(
                icon = HudIcon.NEW,
                label = "NEW",
                tint = Sage,
                active = false,
                onClick = onRegenerate
            )
            SquareTileButton(
                icon = HudIcon.RESET,
                label = if (freeMode) "VIEW" else "RESET",
                tint = Cyan,
                active = false,
                onClick = onResetAnchor
            )
        }
    }
}

@Composable
private fun CreateTrayPanel(
    selectedElement: CreateElement,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onSelectElement: (CreateElement) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pixelPanel(bg = RetroPanelDark, hi = RetroHi, shadow = RetroShadow, borderWidth = 3.dp)
            .padding(vertical = 8.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(66.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(CreateElement.entries) { element ->
                    ElementSquareButton(
                        element = element,
                        selected = element == selectedElement,
                        onClick = { onSelectElement(element) }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PixelText(
                    text = "BRUSH",
                    color = Cream.copy(alpha = 0.75f),
                    fontSize = 7.sp,
                    letterSpacing = 1.2.sp
                )
                Spacer(Modifier.width(8.dp))
                PixelBrushSlider(
                    value = brushSize,
                    min = CreateElement.MIN_BRUSH,
                    max = CreateElement.MAX_BRUSH,
                    onValueChange = onBrushSizeChange,
                    modifier = Modifier
                        .weight(1f)
                        .height(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = brushSize.toString(),
                    color = Gold,
                    fontSize = 10.sp,
                    letterSpacing = 0.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(20.dp)
                )
            }
        }
    }
}

@Composable
private fun TerrainTrayPanel(
    selectedTool: TerrainTool,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onSelectTool: (TerrainTool) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pixelPanel(bg = RetroPanelDark, hi = RetroHi, shadow = RetroShadow, borderWidth = 3.dp)
            .padding(vertical = 8.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(66.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TerrainTool.entries.forEach { tool ->
                    TerrainSquareButton(
                        tool = tool,
                        selected = tool == selectedTool,
                        onClick = { onSelectTool(tool) }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PixelText(
                    text = "BRUSH",
                    color = Cream.copy(alpha = 0.75f),
                    fontSize = 7.sp,
                    letterSpacing = 1.2.sp
                )
                Spacer(Modifier.width(8.dp))
                PixelBrushSlider(
                    value = brushSize,
                    min = CreateElement.MIN_BRUSH,
                    max = CreateElement.MAX_BRUSH,
                    onValueChange = onBrushSizeChange,
                    modifier = Modifier
                        .weight(1f)
                        .height(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                PixelText(
                    text = brushSize.toString(),
                    color = Gold,
                    fontSize = 10.sp,
                    letterSpacing = 0.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(20.dp)
                )
            }
        }
    }
}

@Composable
private fun TerrainSquareButton(
    tool: TerrainTool,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val tint = terrainToolTint(tool)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .pixelPanel(
                    bg = if (selected) tint.scale(0.30f) else RetroPanel,
                    hi = if (selected) Gold else RetroHi,
                    shadow = RetroShadow,
                    borderWidth = 2.dp
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(26.dp)) {
                drawSprite(terrainToolSprite(tool), mapOf('A' to tint, 'B' to tint.scale(0.62f)))
            }
        }
        PixelText(
            text = tool.label,
            color = if (selected) Gold else Cream.copy(alpha = 0.78f),
            fontSize = 5.5.sp,
            letterSpacing = 0.5.sp
        )
    }
}

@Composable
private fun SquareTileButton(
    icon: HudIcon,
    label: String,
    tint: Color,
    active: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .pixelPanel(
                    bg = if (active) tint.scale(0.30f) else RetroPanel,
                    hi = if (active) Gold else RetroHi,
                    shadow = RetroShadow,
                    borderWidth = 2.dp
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(28.dp)) {
                drawHudIcon(icon, tint)
            }
        }
        PixelText(
            text = label,
            color = if (active) Gold else Cream.copy(alpha = 0.82f),
            fontSize = 7.sp,
            letterSpacing = 0.9.sp
        )
    }
}

@Composable
private fun ElementSquareButton(
    element: CreateElement,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val tint = elementTint(element)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .pixelPanel(
                    bg = if (selected) tint.scale(0.30f) else RetroPanel,
                    hi = if (selected) Gold else RetroHi,
                    shadow = RetroShadow,
                    borderWidth = 2.dp
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(26.dp)) {
                drawElementSprite(element, this)
            }
        }
        PixelText(
            text = element.label,
            color = if (selected) Gold else Cream.copy(alpha = 0.78f),
            fontSize = 5.5.sp,
            letterSpacing = 0.5.sp
        )
    }
}

@Composable
private fun PixelBrushSlider(
    value: Int,
    min: Int,
    max: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.pointerInput(min, max) {
            val trackWidth = size.width.toFloat().coerceAtLeast(1f)
            fun update(x: Float) {
                val f = (x / trackWidth).coerceIn(0f, 1f)
                val v = min + kotlin.math.round(f * (max - min)).toInt()
                onValueChange(v.coerceIn(min, max))
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                update(down.position.x)
                down.consume()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    update(change.position.x)
                    change.consume()
                }
            }
        },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cells = max - min + 1
            val gap = 2.dp.toPx()
            val cellW = ((size.width - gap * (cells - 1)) / cells).coerceAtLeast(1f)
            val padY = 4.dp.toPx()
            val cellH = (size.height - padY * 2f).coerceAtLeast(1f)
            val lit = value - min + 1
            for (i in 0 until cells) {
                val x = i * (cellW + gap)
                drawRect(
                    color = RetroBlack,
                    topLeft = Offset(x, padY),
                    size = Size(cellW, cellH)
                )
                val fill = if (i < lit) SandTint else RetroPanel
                drawRect(
                    color = fill,
                    topLeft = Offset(x + 1.5.dp.toPx(), padY + 1.5.dp.toPx()),
                    size = Size(
                        (cellW - 3.dp.toPx()).coerceAtLeast(1f),
                        (cellH - 3.dp.toPx()).coerceAtLeast(1f)
                    )
                )
                if (i < lit) {
                    drawRect(
                        color = Cream.copy(alpha = 0.55f),
                        topLeft = Offset(x + 1.5.dp.toPx(), padY + 1.5.dp.toPx()),
                        size = Size((cellW - 3.dp.toPx()).coerceAtLeast(1f), 1.5.dp.toPx())
                    )
                }
            }
        }
    }
}

// --- Pixel text + panel helpers -----------------------------------------

@Composable
private fun PixelText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 8.sp,
    letterSpacing: TextUnit = 1.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    textAlign: TextAlign = TextAlign.Start
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        letterSpacing = letterSpacing,
        fontWeight = fontWeight,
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

/** Hard-edged beveled panel — square corners, black border, pixel highlight. */
private fun Modifier.pixelPanel(
    bg: Color = RetroPanel,
    hi: Color = RetroHi,
    shadow: Color = RetroShadow,
    border: Color = RetroBlack,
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

private fun Color.scale(f: Float): Color =
    Color(red * f, green * f, blue * f, alpha)

private fun DrawScope.drawSprite(rows: List<String>, palette: Map<Char, Color>) {
    if (rows.isEmpty()) return
    val cols = rows.maxOf { it.length }
    val cell = kotlin.math.min(
        size.width / cols.coerceAtLeast(1),
        size.height / rows.size.coerceAtLeast(1)
    )
    val ox = (size.width - cols * cell) * 0.5f
    val oy = (size.height - rows.size * cell) * 0.5f
    val grow = 0.35f
    rows.forEachIndexed { r, row ->
        row.forEachIndexed { c, ch ->
            val col = palette[ch] ?: return@forEachIndexed
            drawRect(
                color = col,
                topLeft = Offset(ox + c * cell, oy + r * cell),
                size = Size(cell + grow, cell + grow)
            )
        }
    }
}

private fun elementTint(element: CreateElement): Color = when (element) {
    CreateElement.SAND -> Color(0xFFF2D48A)
    CreateElement.DIRT -> Color(0xFFB97A45)
    CreateElement.WATER -> Color(0xFF6BC4F5)
    CreateElement.SAPLING -> Color(0xFF7ED957)
    CreateElement.ANIMAL -> Color(0xFFEDE3C8)
    CreateElement.HUMAN -> Color(0xFFE8A052)
}

private fun drawElementSprite(element: CreateElement, scope: DrawScope) = with(scope) {
    when (element) {
        CreateElement.SAND -> drawSprite(SPR_SAND, SandPalette)
        CreateElement.DIRT -> drawSprite(SPR_DIRT, DirtPalette)
        CreateElement.WATER -> drawSprite(SPR_WATER, WaterPalette)
        CreateElement.SAPLING -> drawSprite(SPR_SAPLING, SaplingPalette)
        CreateElement.ANIMAL -> drawSprite(SPR_ANIMAL, AnimalPalette)
        CreateElement.HUMAN -> drawSprite(SPR_HUMAN, HumanPalette)
    }
}

private fun terrainToolSprite(tool: TerrainTool): List<String> = when (tool) {
    TerrainTool.SMOOTH -> SPR_SMOOTH
    TerrainTool.RAISE -> SPR_RAISE
    TerrainTool.LOWER -> SPR_LOWER
    TerrainTool.REMOVE -> SPR_REMOVE
}

private fun terrainToolTint(tool: TerrainTool): Color = when (tool) {
    TerrainTool.SMOOTH -> Cyan
    TerrainTool.RAISE -> Sage
    TerrainTool.LOWER -> Amber
    TerrainTool.REMOVE -> Color(0xFFE06C6C)
}

private fun DrawScope.drawHudIcon(icon: HudIcon, tint: Color) {
    val palette = mapOf('A' to tint, 'B' to tint.scale(0.62f))
    when (icon) {
        HudIcon.CREATE -> drawSprite(SPR_SAND, SandPalette)
        HudIcon.TERRAIN -> drawSprite(SPR_TERRAIN, TerrainPalette)
        HudIcon.PLAY -> drawSprite(SPR_PLAY, palette)
        HudIcon.PAUSE -> drawSprite(SPR_PAUSE, palette)
        HudIcon.FAST -> drawSprite(SPR_FAST, palette)
        HudIcon.NEW -> drawSprite(SPR_STAR, StarPalette)
        HudIcon.RESET -> drawSprite(SPR_CROSSHAIR, palette)
        HudIcon.WATER -> drawSprite(SPR_WATER, WaterPalette)
    }
}
