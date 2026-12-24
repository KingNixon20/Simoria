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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.simoria.rendering.PerfCounters
import com.simoria.simulation.CreateElement
import com.simoria.simulation.PerfPreset
import com.simoria.simulation.SimSpeed
import com.simoria.simulation.WaterQuality
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.TerrainTool
import kotlinx.coroutines.delay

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
private val RainPalette = mapOf('A' to Color(0xFF8FB8E8), 'B' to Color(0xFF4A6FA5))
private val GrassPalette = mapOf('A' to Color(0xFF66B24A), 'B' to Color(0xFF3F8A3C))
private val AshPalette = mapOf('A' to Color(0xFF9A9088), 'B' to Color(0xFF5B5550))
private val SnowPalette = mapOf('A' to Color(0xFFDCEFF8), 'B' to Color(0xFF9EC9E0))
private val MudPalette = mapOf('A' to Color(0xFF6B523C), 'B' to Color(0xFF473628))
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
private val SPR_GRASS = listOf(
    "...AA...",
    "..AAAA..",
    ".ABBBAA.",
    ".AABAAA.",
    "..AAAA..",
    ".BABABA.",
    ".BBBBBB.",
    "........"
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
private val SPR_RAIN = listOf(
    "........",
    "..AAAA..",
    ".AAAAAA.",
    "AAAAAAAA",
    ".AABBAA.",
    ".AA..AA.",
    ".AA..AA.",
    ".AA..AA."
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

private enum class HudIcon { CREATE, TERRAIN, PLAY, PAUSE, FAST, NEW, RESET, WATER, RAIN }

/**
 * Retro 16-bit HUD:
 *  - top bar: TIME · XP · LEVEL · TICK speed with a pixel XP meter
 *  - bottom dock: square pixel-art control tiles (CREATE, TERRAIN, WATER,
 *    NEW, VIEW/RESET) in a chunky beveled panel
 *  - create mode: a pixel panel above the dock with a horizontally
 *    scrollable element tray and a segmented brush bar
 */
@Composable
fun HudOverlay(
    isPlaced: Boolean,
    freeMode: Boolean,
    simSpeed: SimSpeed,
    tickSpeedLabel: String,
    waterQualityLabel: String,
    perfPresetLabel: String,
    hudState: HudState,
    statusHint: String,
    /** Transient toast currently locked in (RAINCLOUD SUMMONED, SAVED…);
     *  shown in the hint bar during play, null when no toast is live. */
    statusToast: String?,
    onSaveWorld: () -> Unit,
    onCyclePerfPreset: () -> Unit,
    onSetSimSpeed: (SimSpeed) -> Unit,
    onSkipToDay: () -> Unit,
    onSkipToNight: () -> Unit,
    createMode: Boolean,
    terrainMode: Boolean,
    selectedElement: CreateElement,
    selectedAnimalKind: AnimalKind,
    selectedTerrainTool: TerrainTool,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onResetAnchor: () -> Unit,
    onRegenerate: () -> Unit,
    onCycleWaterQuality: () -> Unit,
    onCreateToggle: () -> Unit,
    onTerrainToggle: () -> Unit,
    onSummonStorm: () -> Unit,
    rainActive: Boolean,
    stormIntensity: Int,
    pauseMenuOpen: Boolean,
    onOpenPauseMenu: () -> Unit,
    onResumeFromPause: () -> Unit,
    onReturnToMainMenu: () -> Unit,
    settingsOpen: Boolean,
    terrainLoading: Boolean,
    terrainLoadProgress: Float,
    perfPreset: PerfPreset,
    waterQuality: WaterQuality,
    simTickHz: Float,
    shadowsEnabled: Boolean,
    audioMuted: Boolean,
    debugChunkBounds: Boolean,
    roomBlur: com.simoria.rendering.RoomBlur,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onSelectPerfPreset: (PerfPreset) -> Unit,
    onSelectWaterQuality: (WaterQuality) -> Unit,
    onSelectTickHz: (Float) -> Unit,
    onToggleShadows: () -> Unit,
    onToggleAudio: () -> Unit,
    onToggleDebugBounds: () -> Unit,
    onSelectRoomBlur: (com.simoria.rendering.RoomBlur) -> Unit,
    onSelectElement: (CreateElement) -> Unit,
    onSelectAnimalKind: (AnimalKind) -> Unit,
    onSelectTerrainTool: (TerrainTool) -> Unit,
    onGenerateTerrain: () -> Unit,
    modifier: Modifier = Modifier
) {
    SideEffect { PerfCounters.onHudRecompose() }
    ScaledUi {
    Box(modifier = modifier.fillMaxSize()) {

        // --- Top stats bar ------------------------------------------------
        TopStatsBar(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            isPlaced = isPlaced,
            freeMode = freeMode,
            simSpeed = simSpeed,
            tickSpeedLabel = tickSpeedLabel,
            hudState = hudState,
            perfPresetLabel = perfPresetLabel,
            onCyclePerfPreset = onCyclePerfPreset,
            onSaveWorld = onSaveWorld,
            onSetSimSpeed = onSetSimSpeed,
            onSkipToDay = onSkipToDay,
            onSkipToNight = onSkipToNight,
            onOpenPauseMenu = onOpenPauseMenu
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
                        } else if (selectedElement == CreateElement.ANIMAL) {
                            "PICK A SPECIES · TAP TERRAIN TO PLACE ${selectedAnimalKind.label}"
                        } else {
                            "TAP THE TERRAIN TO PLACE ${selectedElement.label}"
                        }
                        terrainMode -> selectedTerrainTool.hint
                        freeMode -> statusToast?.uppercase()
                            ?: "DRAG: ORBIT  ·  2-FINGER: PAN  ·  PINCH: ZOOM"
                        !isPlaced -> statusHint.uppercase()
                        else -> statusToast?.uppercase()
                            ?: "PINCH: SCALE  ·  TWIST: ROTATE  ·  TAP: NUDGE"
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
                    selectedAnimalKind = selectedAnimalKind,
                    brushSize = brushSize,
                    onBrushSizeChange = onBrushSizeChange,
                    onSelectElement = onSelectElement,
                    onSelectAnimalKind = onSelectAnimalKind,
                    onGenerateTerrain = onGenerateTerrain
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
                onCreateToggle = onCreateToggle,
                onTerrainToggle = onTerrainToggle,
                onSummonStorm = onSummonStorm,
                rainActive = rainActive,
                stormIntensity = stormIntensity,
                waterQualityLabel = waterQualityLabel,
                onCycleWaterQuality = onCycleWaterQuality,
                onRegenerate = onRegenerate,
                onResetAnchor = onResetAnchor
            )
        }

        // --- Pause menu overlay -------------------------------------------
        if (pauseMenuOpen) {
            PauseMenuOverlay(
                onResume = onResumeFromPause,
                onOpenSettings = onOpenSettings,
                onReturnToMainMenu = onReturnToMainMenu
            )
        }

        // --- Settings page (opened from the pause menu) -------------------
        if (settingsOpen) {
            SettingsOverlay(
                perfPreset = perfPreset,
                waterQuality = waterQuality,
                simTickHz = simTickHz,
                shadowsEnabled = shadowsEnabled,
                audioMuted = audioMuted,
                simSpeed = simSpeed,
                debugChunkBounds = debugChunkBounds,
                roomBlur = roomBlur,
                onSelectPerfPreset = onSelectPerfPreset,
                onSelectWaterQuality = onSelectWaterQuality,
                onSelectTickHz = onSelectTickHz,
                onToggleShadows = onToggleShadows,
                onToggleAudio = onToggleAudio,
                onToggleDebugBounds = onToggleDebugBounds,
                onSelectRoomBlur = onSelectRoomBlur,
                onSetSimSpeed = onSetSimSpeed,
                onClose = onCloseSettings
            )
        }

        // --- Human death notification toast --------------------------------
        DeathNotificationHost(
            serial = hudState.deathSerial,
            cause = hudState.deathCause
        )

        // --- Terrain load curtain (covers HUD + settings) ------------------
        if (terrainLoading) {
            TerrainLoadingOverlay(progress = terrainLoadProgress)
        }
    }
    }
}

@Composable
private fun DeathNotificationHost(serial: Int, cause: Int) {
    var notice by remember { mutableStateOf("") }
    var lastSerial by remember { mutableStateOf(0) }
    LaunchedEffect(serial) {
        if (serial > 0 && serial != lastSerial) {
            lastSerial = serial
            notice = when (cause) {
                1 -> "A VILLAGER STARVED"
                2 -> "A VILLAGER DIED OF THIRST"
                3 -> "A VILLAGER WAS KILLED BY A PREDATOR"
                else -> "A VILLAGER HAS DIED"
            }
            delay(3200)
            notice = ""
        }
    }
    if (notice.isNotEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 92.dp)
                    .pixelPanel(
                        bg = Color(0xF21A1E2A),
                        hi = Color(0xFFE58F78),
                        shadow = RetroShadow,
                        borderWidth = 2.dp
                    )
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                PixelText(
                    text = notice,
                    color = Color(0xFFFFD7C4),
                    fontSize = 8.5.sp,
                    letterSpacing = 1.2.sp
                )
            }
        }
    }
}

@Composable
private fun TopStatsBar(
    modifier: Modifier,
    isPlaced: Boolean,
    freeMode: Boolean,
    simSpeed: SimSpeed,
    tickSpeedLabel: String,
    hudState: HudState,
    perfPresetLabel: String,
    onCyclePerfPreset: () -> Unit,
    onSaveWorld: () -> Unit,
    onSetSimSpeed: (SimSpeed) -> Unit,
    onSkipToDay: () -> Unit,
    onSkipToNight: () -> Unit,
    onOpenPauseMenu: () -> Unit
) {
    SideEffect { PerfCounters.onHudRecompose() }
    var timeMenuOpen by remember { mutableStateOf(false) }
    val speedSprite = when (simSpeed) {
        SimSpeed.PAUSE -> SPR_PAUSE
        SimSpeed.X2, SimSpeed.X5 -> SPR_FAST
        else -> SPR_PLAY
    }
    // derivedStateOf: visible strings only invalidate when their output changes.
    val clock by remember {
        derivedStateOf {
            val safePhase = ((hudState.dayPhase % 1f) + 1f) % 1f
            val totalMinutes = (safePhase * 1440f).toInt()
            val hh = (totalMinutes / 60) % 24
            val mm = totalMinutes % 60
            "${hh.toString().padStart(2, '0')}:${mm.toString().padStart(2, '0')}"
        }
    }
    val isDay by remember {
        derivedStateOf {
            val safePhase = ((hudState.dayPhase % 1f) + 1f) % 1f
            safePhase in 0.22f..0.78f
        }
    }
    val xpText by remember { derivedStateOf { hudState.xp.toString() } }
    val levelText by remember { derivedStateOf { hudState.level.toString() } }
    val xpProgress by remember {
        derivedStateOf {
            val xp = hudState.xp
            val level = hudState.level
            val prevThreshold = 100 * level * (level - 1) / 2
            val nextThreshold = 100 * level * (level + 1) / 2
            ((xp - prevThreshold).toFloat() /
                (nextThreshold - prevThreshold).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }
    val telemetryText by remember {
        derivedStateOf {
            val fps = hudState.fps
            val fpsLabel = if (fps > 0f) "  ${fps.toInt()}FPS" else ""
            "V${hudState.villagerCount} A${hudState.animalCount} T${hudState.treesAlive} " +
                "W${hudState.storedWood} F${hudState.storedFood} " +
                "B${hudState.barnCount} N${hudState.births} " +
                "AGE${HudState.romanAge(hudState.age)}$fpsLabel"
        }
    }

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
                Box(modifier = Modifier.weight(1f)) {
                    StatCell(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { timeMenuOpen = true }
                            ),
                        sprite = if (isDay) SPR_SUN else SPR_MOON,
                        palette = if (isDay) SunPalette else MoonPalette,
                        label = "TIME ▾",
                        value = clock,
                        accent = if (isDay) Gold else Color(0xFFBFD8FF)
                    )
                    DropdownMenu(
                        expanded = timeMenuOpen,
                        onDismissRequest = { timeMenuOpen = false }
                    ) {
                        SimSpeed.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = {
                                    PixelText(
                                        text = if (mode == simSpeed) "▶ ${mode.label}" else "   ${mode.label}",
                                        color = if (mode == simSpeed) Gold else Cream,
                                        fontSize = 9.sp,
                                        letterSpacing = 1.sp
                                    )
                                },
                                onClick = {
                                    timeMenuOpen = false
                                    onSetSimSpeed(mode)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                PixelText(
                                    text = "SKIP TO DAY",
                                    color = Sage,
                                    fontSize = 9.sp,
                                    letterSpacing = 1.sp
                                )
                            },
                            onClick = {
                                timeMenuOpen = false
                                onSkipToDay()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                PixelText(
                                    text = "SKIP TO NIGHT",
                                    color = Color(0xFFBFD8FF),
                                    fontSize = 9.sp,
                                    letterSpacing = 1.sp
                                )
                            },
                            onClick = {
                                timeMenuOpen = false
                                onSkipToNight()
                            }
                        )
                    }
                }
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = SPR_STAR,
                    palette = StarPalette,
                    label = "XP",
                    value = xpText,
                    accent = Cyan
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = SPR_CROWN,
                    palette = CrownPalette,
                    label = "LEVEL",
                    value = levelText,
                    accent = Gold
                )
                CellDivider()
                StatCell(
                    modifier = Modifier.weight(1f),
                    sprite = speedSprite,
                    palette = SpeedPalette,
                    label = "SPEED",
                    value = simSpeed.label,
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
                CellDivider()
                PauseIconButton(onClick = onOpenPauseMenu)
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
                    text = if (isPlaced || freeMode) telemetryText else "SURFACE",
                    color = Cream.copy(alpha = 0.82f),
                    fontSize = 7.5.sp,
                    letterSpacing = 1.2.sp
                )
            }
            if (isPlaced || freeMode) {
                PillButton(
                    text = "P:$perfPresetLabel",
                    color = if (perfPresetLabel == "LOW") Amber else Sage,
                    onClick = onCyclePerfPreset
                )
                SavePillButton(onClick = onSaveWorld)
            }
        }
    }
}

@Composable
private fun PauseIconButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(28.dp)
            .pixelPanel(
                bg = Color(0xFF1A2333),
                hi = Amber,
                shadow = RetroShadow,
                borderWidth = 2.dp
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawSprite(SPR_PAUSE, SpeedPalette)
        }
    }
}

@Composable
private fun PauseMenuOverlay(
    onResume: () -> Unit,
    onOpenSettings: () -> Unit,
    onReturnToMainMenu: () -> Unit
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB0050812))
            .clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = {}
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(220.dp)
                .pixelPanel(
                    bg = RetroPanel,
                    hi = RetroHi,
                    shadow = RetroShadow,
                    borderWidth = 3.dp
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PixelText(
                text = "PAUSED",
                color = Gold,
                fontSize = 16.sp,
                letterSpacing = 2.sp
            )
            PauseMenuButton(
                label = "RESUME",
                accent = Sage,
                onClick = onResume
            )
            PauseMenuButton(
                label = "SETTINGS",
                accent = Amber,
                onClick = onOpenSettings
            )
            PauseMenuButton(
                label = "MAIN MENU",
                accent = Cyan,
                onClick = onReturnToMainMenu
            )
        }
    }
}

@Composable
private fun PauseMenuButton(
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pixelPanel(
                bg = Color(0xFF1A2333),
                hi = accent,
                shadow = RetroShadow,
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
        PixelText(
            text = label,
            color = accent,
            fontSize = 10.sp,
            letterSpacing = 1.8.sp
        )
    }
}

@Composable
private fun SavePillButton(onClick: () -> Unit) {
    PillButton(text = "SAVE", color = Gold, onClick = onClick)
}

@Composable
private fun PillButton(text: String, color: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .pixelPanel(
                bg = Color(0xFF1A2333),
                hi = color,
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
            text = text,
            color = color,
            fontSize = 7.5.sp,
            letterSpacing = 1.2.sp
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
    waterQualityLabel: String,
    onCreateToggle: () -> Unit,
    onTerrainToggle: () -> Unit,
    onSummonStorm: () -> Unit,
    rainActive: Boolean,
    stormIntensity: Int,
    onCycleWaterQuality: () -> Unit,
    onRegenerate: () -> Unit,
    onResetAnchor: () -> Unit
) {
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
                icon = HudIcon.WATER,
                label = "W:$waterQualityLabel",
                tint = Color(0xFF6BC4F5),
                active = waterQualityLabel != "MED",
                onClick = onCycleWaterQuality
            )
            SquareTileButton(
                icon = HudIcon.RAIN,
                // The tile shouts STORM once a cell is really brewing.
                label = if (stormIntensity >= 40) "STORM" else "RAIN",
                tint = Color(0xFF8FB8E8),
                active = rainActive || stormIntensity > 0,
                onClick = onSummonStorm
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
    selectedAnimalKind: AnimalKind,
    brushSize: Int,
    onBrushSizeChange: (Int) -> Unit,
    onSelectElement: (CreateElement) -> Unit,
    onSelectAnimalKind: (AnimalKind) -> Unit,
    onGenerateTerrain: () -> Unit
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
            GenerateTerrainRowButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                onClick = onGenerateTerrain
            )
            // Secondary stack: species picker shown when ANIMALS is active.
            if (selectedElement == CreateElement.ANIMAL) {
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .height(1.dp)
                        .background(RetroShadow)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PixelText(
                        text = "FAUNA",
                        color = Sage,
                        fontSize = 7.sp,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    LazyRow(
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(AnimalKind.placeableAnimals) { kind ->
                            FarmAnimalButton(
                                kind = kind,
                                selected = kind == selectedAnimalKind,
                                onClick = { onSelectAnimalKind(kind) }
                            )
                        }
                    }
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
private fun GenerateTerrainRowButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val tint = Color(0xFF9BD46A)
    Box(
        modifier = modifier
            .pixelPanel(
                bg = Color(0xFF1C3324),
                hi = tint,
                shadow = RetroShadow,
                borderWidth = 2.dp
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        PixelText(
            text = "AUTO-GENERATE ENTIRE TERRAIN",
            color = tint,
            fontSize = 7.sp,
            letterSpacing = 1.0.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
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
private fun FarmAnimalButton(
    kind: AnimalKind,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val palette = farmAnimalPalette(kind)
    val tint = palette['A'] ?: SandTint
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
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
            Canvas(modifier = Modifier.size(24.dp)) {
                drawSprite(SPR_ANIMAL, palette)
            }
        }
        PixelText(
            text = kind.label,
            color = if (selected) Gold else Cream.copy(alpha = 0.78f),
            fontSize = 5.5.sp,
            letterSpacing = 0.5.sp
        )
    }
}

private fun farmAnimalPalette(kind: AnimalKind): Map<Char, Color> = when (kind) {
    AnimalKind.SHEEP -> mapOf(
        'A' to Color(0xFFF2EEE2), 'B' to Color(0xFFCFC7B6), 'T' to Color(0xFF8A7F72)
    )
    AnimalKind.COW -> mapOf(
        'A' to Color(0xFFF0EDE6), 'B' to Color(0xFF4A4644), 'T' to Color(0xFF3A3634)
    )
    AnimalKind.PIG -> mapOf(
        'A' to Color(0xFFF0AFAE), 'B' to Color(0xFFD98B8C), 'T' to Color(0xFFB06C6E)
    )
    AnimalKind.CHICKEN -> mapOf(
        'A' to Color(0xFFF6EFD8), 'B' to Color(0xFFE0D2A8), 'T' to Color(0xFFE08A32)
    )
    AnimalKind.DUCK -> mapOf(
        'A' to Color(0xFF8FA394), 'B' to Color(0xFF2E6B4A), 'T' to Color(0xFFF0B028)
    )
    AnimalKind.GOAT -> mapOf(
        'A' to Color(0xFFDED4BD), 'B' to Color(0xFFB8AC90), 'T' to Color(0xFF6B5B45)
    )
    AnimalKind.EMBER_LIZARD -> mapOf(
        'A' to Color(0xFFD85A28), 'B' to Color(0xFF8C3A1C), 'T' to Color(0xFF3A2420)
    )
    AnimalKind.SNOW_HARE -> mapOf(
        'A' to Color(0xFFF2F6FC), 'B' to Color(0xFFC6D6E6), 'T' to Color(0xFF8FA2B8)
    )
    AnimalKind.MARSH_FROG -> mapOf(
        'A' to Color(0xFF5FA84E), 'B' to Color(0xFF3E7A38), 'T' to Color(0xFF2C4E28)
    )
    AnimalKind.DRAGON -> mapOf(
        'A' to Color(0xFF1A1A22), 'B' to Color(0xFF2A2A36), 'T' to Color(0xFFFF9440)
    )
    AnimalKind.DRAGON_VOXEL -> mapOf(
        'A' to Color(0xFF1E1E28), 'B' to Color(0xFF2E2E3A), 'T' to Color(0xFFFFA050)
    )
    else -> AnimalPalette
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
    CreateElement.GRASS -> Color(0xFF66B24A)
    CreateElement.ASH -> Color(0xFF9A9088)
    CreateElement.SNOW -> Color(0xFFDCEFF8)
    CreateElement.MUD -> Color(0xFF6B523C)
    CreateElement.RAINCLOUD -> Color(0xFF8FB8E8)
}

private fun drawElementSprite(element: CreateElement, scope: DrawScope) = with(scope) {
    when (element) {
        CreateElement.SAND -> drawSprite(SPR_SAND, SandPalette)
        CreateElement.DIRT -> drawSprite(SPR_DIRT, DirtPalette)
        CreateElement.WATER -> drawSprite(SPR_WATER, WaterPalette)
        CreateElement.SAPLING -> drawSprite(SPR_SAPLING, SaplingPalette)
        CreateElement.ANIMAL -> drawSprite(SPR_ANIMAL, AnimalPalette)
        CreateElement.HUMAN -> drawSprite(SPR_HUMAN, HumanPalette)
        CreateElement.GRASS -> drawSprite(SPR_GRASS, GrassPalette)
        CreateElement.ASH -> drawSprite(SPR_SAND, AshPalette)
        CreateElement.SNOW -> drawSprite(SPR_SAND, SnowPalette)
        CreateElement.MUD -> drawSprite(SPR_DIRT, MudPalette)
        CreateElement.RAINCLOUD -> drawSprite(SPR_RAIN, RainPalette)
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
        HudIcon.RAIN -> drawSprite(SPR_RAIN, palette)
    }
}
