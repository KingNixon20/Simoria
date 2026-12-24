package com.simoria

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import com.simoria.ar.ARWorldController
import com.simoria.audio.HarmonicSynth
import com.simoria.audio.MenuMusicPlayer
import com.simoria.rendering.FreeCameraController
import com.simoria.rendering.RoomBlur
import com.simoria.rendering.SceneRenderer
import com.simoria.save.WorldStore
import com.simoria.simulation.CreateElement
import com.simoria.simulation.EcosystemSimulation
import com.simoria.simulation.PerfPreset
import com.simoria.simulation.SimSpeed
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.TerrainTool
import com.simoria.simulation.WaterQuality
import com.simoria.ui.HudOverlay
import com.simoria.ui.HudState
import com.simoria.ui.menu.MainMenuScreen
import com.simoria.ui.ScaledUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host activity with a startup mode choice: AR or NON-AR.
 *
 * Phase 1 — full-screen [MainMenuScreen] (opaque).
 * Phase 2 — after a choice:
 *
 *   FrameLayout (content view)
 *     ├── GLSurfaceView   ← AR camera + diorama, or skybox + orbit camera
 *     └── ComposeView     ← transparent HUD only (top)
 *
 * GLSurfaceView must be a direct child of the window content, not wrapped in
 * Compose's AndroidView. SurfaceView punches a hole in the window; inside a
 * Compose layer many devices show a washed-out scrim instead of the camera.
 */
class MainActivity : ComponentActivity() {

    private var arController: ARWorldController? = null
    private var freeCamera: FreeCameraController? = null
    private lateinit var simulation: EcosystemSimulation
    private lateinit var synth: HarmonicSynth
    private lateinit var renderer: SceneRenderer
    private lateinit var worldStore: WorldStore
    private var saves by mutableStateOf<List<WorldStore.SaveInfo>>(emptyList())
    private var loadedWorldName by mutableStateOf<String?>(null)

    private var glView: GLSurfaceView? = null
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** True once the user picked a free-orbit mode (World Table or World). */
    private var freeMode = false

    /** Open "WORLD" mode: outdoor sky, no table, giant terrain. */
    private var openWorld = false

    // Structural HUD state (low-frequency changes only; high-frequency
    // telemetry lives in HudState so the root HUD never recomposes for it).
    private var isPlaced by mutableStateOf(false)
    private var statusHint by mutableStateOf("Tap a surface to place the island")
    private var statusHintLockedUntil = 0L
    private var speedMode by mutableStateOf(SimSpeed.X1)
    private var pauseMenuOpen by mutableStateOf(false)
    private var speedBeforePauseMenu by mutableStateOf(SimSpeed.X1)
    private var createMode by mutableStateOf(false)
    private var selectedElement by mutableStateOf(CreateElement.SAND)
    private var selectedAnimalKind by mutableStateOf(AnimalKind.CHICKEN)
    private var terrainMode by mutableStateOf(false)
    private var selectedTerrainTool by mutableStateOf(TerrainTool.SMOOTH)
    private var brushSize by mutableIntStateOf(CreateElement.DEFAULT_BRUSH)
    private var waterQuality by mutableStateOf(WaterQuality.MEDIUM)
    private var perfPreset by mutableStateOf(PerfPreset.BALANCED)
    private var settingsOpen by mutableStateOf(false)
    private var shadowsEnabled by mutableStateOf(true)
    private var debugChunkBounds by mutableStateOf(false)
    private var roomBlur by mutableStateOf(RoomBlur.LOW)
    private var audioMuted by mutableStateOf(false)
    private var simTickHz by mutableStateOf(8f)
    private var terrainLoading by mutableStateOf(false)
    private var terrainLoadProgress by mutableFloatStateOf(0f)
    private var terrainLoadSeenActive = false
    private var terrainLoadDoneAt = 0L
    private var terrainLoadStartedAt = 0L
    private var menuVisible = true
    private val menuMusic = MenuMusicPlayer()
    private val hudState = HudState()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Log.i(TAG, "Camera permission granted=$granted")
        val ar = arController ?: return@registerForActivityResult
        if (granted) {
            if (ar.trySetup()) {
                ar.resume()
            } else {
                ar.requestInstall(this)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = AndroidColor.TRANSPARENT
        window.navigationBarColor = AndroidColor.TRANSPARENT

        loadSettings()
        simulation = EcosystemSimulation(startWorker = true)
        synth = HarmonicSynth()
        synth.muted = audioMuted
        menuMusic.setMuted(audioMuted)
        worldStore = WorldStore(applicationContext)

        showModePicker()
        Log.i(TAG, "onCreate: mode picker shown")
    }

    // ------------------------------------------------------------------
    // Phase 1 — mode picker
    // ------------------------------------------------------------------

    private fun showModePicker() {
        pauseMenuOpen = false
        settingsOpen = false
        terrainLoading = false
        menuVisible = true
        menuMusic.play(this)
        val picker = ComposeView(this).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
            )
            setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ScaledUi {
                        MainMenuScreen(
                            onStartAr = { enterMode(arMode = true) },
                            onStartNonAr = { enterMode(arMode = false, openWorld = false) },
                            onStartWorld = { enterMode(arMode = false, openWorld = true) },
                            onLoadWorld = { info -> loadSaveFromMenu(info) },
                            saves = saves,
                            loadedName = loadedWorldName,
                            onRefreshSaves = { saves = worldStore.listSaves() },
                            audioMuted = audioMuted,
                            onToggleAudio = { applyAudioMuted(!audioMuted) }
                        )
                    }
                }
            }
        }
        setContentView(picker)
    }

    /** Load the picked save off the UI thread, then return to mode choice. */
    private fun loadSaveFromMenu(info: WorldStore.SaveInfo) {
        uiScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { worldStore.load(info, simulation) }.isSuccess
            }
            if (ok) {
                loadedWorldName = info.name
                speedMode = when {
                    simulation.isPaused -> SimSpeed.PAUSE
                    simulation.simSpeed >= 4.5f -> SimSpeed.X5
                    simulation.simSpeed >= 1.5f -> SimSpeed.X2
                    else -> SimSpeed.X1
                }
                Log.i(TAG, "Loaded save '${info.name}' seed=${simulation.seed} ticks=${simulation.currentTick}")
            } else {
                Log.w(TAG, "Failed to load save '${info.name}'")
            }
            showModePicker()
        }
    }

    // ------------------------------------------------------------------
    // Phase 2 — GL scene + HUD for the chosen mode
    // ------------------------------------------------------------------

    private fun enterMode(arMode: Boolean, openWorld: Boolean = false) {
        menuVisible = false
        menuMusic.stop()
        freeMode = !arMode
        this.openWorld = openWorld && !arMode
        val w = simulation.world
        val isOpenSized = w.sizeX >= EcosystemSimulation.OPEN_WORLD_X
        if (this.openWorld && !isOpenSized) {
            // Grow the island well past the tabletop footprint (4× area).
            simulation.regenerate(
                System.nanoTime(),
                EcosystemSimulation.OPEN_WORLD_X,
                EcosystemSimulation.OPEN_WORLD_Z
            )
        } else if (!this.openWorld && isOpenSized) {
            // Back to a compact World Table / AR island after open World.
            simulation.regenerate(System.nanoTime())
        }
        simulation.setActivityActive(true)
        Log.i(TAG, "enterMode: freeMode=$freeMode openWorld=${this.openWorld}")

        if (arMode) {
            val ar = ARWorldController(applicationContext)
            arController = ar
            renderer = SceneRenderer(ar, simulation, synth, freeCam = null, openWorld = false)
        } else {
            val span = if (this.openWorld) {
                SceneRenderer.OPEN_WORLD_ISLAND_SIZE
            } else {
                SceneRenderer.FREE_ISLAND_SIZE
            }
            val cam = FreeCameraController(islandSpan = span)
            freeCamera = cam
            // ARWorldController stays unused in NON-AR modes (no session, no camera).
            val ar = ARWorldController(applicationContext)
            arController = ar
            renderer = SceneRenderer(ar, simulation, synth, freeCam = cam, openWorld = this.openWorld)
        }

        renderer.setCreateMode(createMode, selectedElement)
        renderer.setCreateAnimalKind(selectedAnimalKind)
        renderer.setTerrainMode(terrainMode, selectedTerrainTool)
        renderer.setBrushSize(brushSize)
        renderer.setWaterQuality(waterQuality)
        renderer.setPerfPreset(perfPreset)
        renderer.setShadowsEnabled(shadowsEnabled)
        renderer.setDebugChunkBounds(debugChunkBounds)
        renderer.setRoomBlur(roomBlur)
        simulation.waterQuality = waterQuality
        simulation.tickHz = simTickHz
        synth.muted = audioMuted

        val root = FrameLayout(this)

        // 1) Camera + 3D (opaque GL surface — must be a direct window child)
        val gl = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 24, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            // All gestures are handled in the Compose HUD layer (see pointerInput
            // below) so the full-screen overlay — which claims empty-area touches —
            // cannot swallow them before they reach the GL view.
        }
        glView = gl
        root.addView(
            gl,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 2) Transparent Compose HUD on top (no fill, no scrim).
        //    ComposeView claims empty-area touches on many devices, so every
        //    gesture — AR place / scale / rotate, and free-mode orbit / pinch /
        //    tap — is handled in the pointerInput modifiers below.
        val hud = ComposeView(this).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            isClickable = false
            isFocusable = false
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
            )
            setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(freeMode, isPlaced, createMode, terrainMode, selectedElement, pauseMenuOpen, terrainLoading) {
                                if (pauseMenuOpen || terrainLoading) return@pointerInput
                                if ((createMode || terrainMode) && (isPlaced || freeMode)) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = true)
                                        val startX = down.position.x
                                        val startY = down.position.y
                                        val pouring = createMode && selectedElement.isParticle
                                        if (pouring) renderer.beginCreateDrag(startX, startY)
                                        var terrainDragStarted = false
                                        var moved = 0f
                                        var endX = startX
                                        var endY = startY
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes
                                                .firstOrNull { it.id == down.id } ?: break
                                            endX = change.position.x
                                            endY = change.position.y
                                            if (!change.pressed) break
                                            val ddx = change.position.x - change.previousPosition.x
                                            val ddy = change.position.y - change.previousPosition.y
                                            moved += kotlin.math.sqrt(ddx * ddx + ddy * ddy)
                                            if (pouring) {
                                                change.consume()
                                                renderer.moveCreateDrag(endX, endY)
                                            } else if (terrainMode) {
                                                if (!terrainDragStarted &&
                                                    moved > viewConfiguration.touchSlop
                                                ) {
                                                    terrainDragStarted = true
                                                    renderer.beginTerrainDrag(startX, startY)
                                                }
                                                if (terrainDragStarted) {
                                                    change.consume()
                                                    renderer.moveTerrainDrag(endX, endY)
                                                }
                                            }
                                        }
                                        if (pouring) renderer.endCreateDrag()
                                        if (terrainDragStarted) renderer.endTerrainDrag()
                                        if (moved < viewConfiguration.touchSlop * 2f) {
                                            if (createMode) {
                                                renderer.enqueueCreateTap(endX, endY)
                                            } else if (terrainMode) {
                                                renderer.enqueueTerrainTap(endX, endY)
                                            }
                                        }
                                    }
                                } else {
                                    detectTapGestures { offset ->
                                        when {
                                            freeMode -> freeCamera?.onTap?.invoke(offset.x, offset.y)
                                            !isPlaced -> {
                                                Log.i(TAG, "hud tap: (${offset.x}, ${offset.y})")
                                                arController?.placeAtTouch(offset.x, offset.y)
                                            }
                                            else -> arController?.onTap?.invoke(offset.x, offset.y)
                                        }
                                    }
                                }
                            }
                            .pointerInput(freeMode, isPlaced, createMode, terrainMode, pauseMenuOpen, terrainLoading) {
                                if (pauseMenuOpen || terrainLoading) return@pointerInput
                                if ((createMode || terrainMode) && (isPlaced || freeMode)) {
                                    // Paint-mode gestures are handled by the combined
                                    // tap/drag pointerInput above.
                                } else if (freeMode) {
                                    val cam = freeCamera
                                    if (cam != null) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            var lastX = down.position.x
                                            var lastY = down.position.y
                                            var lastCX = lastX
                                            var lastCY = lastY
                                            var lastSpan = 0f
                                            var singleTravel = 0f
                                            // 1 = one-finger orbit, 2 = two-finger pan + pinch
                                            var mode = 1
                                            val slop = viewConfiguration.touchSlop
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val pressed = event.changes.filter { it.pressed }
                                                if (pressed.isEmpty()) break
                                                if (pressed.size >= 2) {
                                                    val p0 = pressed[0].position
                                                    val p1 = pressed[1].position
                                                    val cx = (p0.x + p1.x) * 0.5f
                                                    val cy = (p0.y + p1.y) * 0.5f
                                                    val sdx = p1.x - p0.x
                                                    val sdy = p1.y - p0.y
                                                    val span = kotlin.math.sqrt(sdx * sdx + sdy * sdy)
                                                    if (pressed.any { it.isConsumed }) {
                                                        // A child control (tray / slider) owns this stream
                                                        mode = 2
                                                        lastCX = cx; lastCY = cy
                                                        lastSpan = span
                                                        continue
                                                    }
                                                    if (mode != 2) {
                                                        mode = 2
                                                        lastCX = cx; lastCY = cy
                                                        lastSpan = span
                                                    } else {
                                                        val panX = cx - lastCX
                                                        val panY = cy - lastCY
                                                        if (panX != 0f || panY != 0f) {
                                                            cam.panBy(panX, panY)
                                                        }
                                                        if (lastSpan > 1f && span > 1f) {
                                                            val factor = span / lastSpan
                                                            if (factor != 1f) cam.zoomBy(factor)
                                                        }
                                                        lastCX = cx; lastCY = cy
                                                        lastSpan = span
                                                    }
                                                    for (ch in pressed) ch.consume()
                                                } else {
                                                    val ch = pressed[0]
                                                    val px = ch.position.x
                                                    val py = ch.position.y
                                                    if (ch.isConsumed) {
                                                        // Child control (scrollable tray / brush slider / button)
                                                        lastX = px; lastY = py
                                                        singleTravel = 0f
                                                        continue
                                                    }
                                                    if (mode != 1) {
                                                        mode = 1
                                                        lastX = px; lastY = py
                                                        singleTravel = 0f
                                                    } else {
                                                        val dx = px - lastX
                                                        val dy = py - lastY
                                                        singleTravel += kotlin.math.sqrt(dx * dx + dy * dy)
                                                        if (singleTravel > slop) {
                                                            cam.orbitBy(dx, dy)
                                                            ch.consume()
                                                        }
                                                        lastX = px; lastY = py
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else if (isPlaced) {
                                    detectTransformGestures { _, _, zoom, rotation ->
                                        arController?.applyScaleFactor(zoom)
                                        arController?.applyRotationDelta(rotation)
                                    }
                                }
                            }
                    ) {
                        HudOverlay(
                            isPlaced = isPlaced,
                            freeMode = freeMode,
                            simSpeed = speedMode,
                            tickSpeedLabel = when {
                                speedMode.paused -> "0/S"
                                speedMode.multiplier > 1f ->
                                    "${speedMode.multiplier.toInt()}X RATE"
                                else -> "${simTickHz.toInt()}/S"
                            },
                            waterQualityLabel = waterQuality.label,
                            perfPresetLabel = perfPreset.label,
                            hudState = hudState,
                            statusHint = statusHint,
                            statusToast = if (
                                SystemClock.elapsedRealtime() < statusHintLockedUntil
                            ) statusHint else null,
                            onSetSimSpeed = { mode ->
                                applySpeedMode(mode)
                                synth.playTone(
                                    360f + mode.ordinal * 24f,
                                    durationMs = 120,
                                    gain = 0.06f,
                                    partials = 2
                                )
                            },
                            onSkipToDay = {
                                glView?.queueEvent { simulation.skipToDay() }
                                statusHint = "SKIPPED TO DAY"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_500L
                                synth.playTone(523.25f, durationMs = 180, gain = 0.07f, partials = 2)
                            },
                            onSkipToNight = {
                                glView?.queueEvent { simulation.skipToNight() }
                                statusHint = "SKIPPED TO NIGHT"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_500L
                                synth.playTone(196f, durationMs = 220, gain = 0.07f, partials = 2)
                            },
                            onCyclePerfPreset = {
                                applyPerfPreset(perfPreset.next())
                            },
                            onSaveWorld = {
                                val saveName = WorldStore.defaultName(System.currentTimeMillis())
                                glView?.queueEvent {
                                    // Pause simulation ticking while capturing the
                                    // full state so the file is a consistent snapshot.
                                    val prevPaused = simulation.isPaused
                                    simulation.isPaused = true
                                    val info = runCatching {
                                        worldStore.save(simulation, saveName, prevPaused)
                                    }.getOrNull()
                                    simulation.isPaused = prevPaused
                                    uiScope.launch(Dispatchers.Main) {
                                        if (info != null) {
                                            saves = worldStore.listSaves()
                                            statusHint = "SAVED · ${info.name}"
                                            statusHintLockedUntil =
                                                SystemClock.elapsedRealtime() + 2_500L
                                            Log.i(TAG, "Saved '${info.name}' (${info.fileSizeBytes} bytes)")
                                        } else {
                                            statusHint = "SAVE FAILED"
                                            statusHintLockedUntil =
                                                SystemClock.elapsedRealtime() + 2_500L
                                        }
                                    }
                                }
                                synth.playTone(523.25f, durationMs = 180, gain = 0.08f, partials = 2)
                            },
                            createMode = createMode,
                            terrainMode = terrainMode,
                            selectedElement = selectedElement,
                            selectedAnimalKind = selectedAnimalKind,
                            selectedTerrainTool = selectedTerrainTool,
                            brushSize = brushSize,
                            onBrushSizeChange = { level ->
                                if (level != brushSize) {
                                    brushSize = level
                                    renderer.setBrushSize(level)
                                }
                            },
                            pauseMenuOpen = pauseMenuOpen,
                            onOpenPauseMenu = { openPauseMenu() },
                            onResumeFromPause = { closePauseMenu() },
                            onReturnToMainMenu = { returnToMainMenu() },
                            settingsOpen = settingsOpen,
                            terrainLoading = terrainLoading,
                            terrainLoadProgress = terrainLoadProgress,
                            perfPreset = perfPreset,
                            waterQuality = waterQuality,
                            simTickHz = simTickHz,
                            shadowsEnabled = shadowsEnabled,
                            audioMuted = audioMuted,
                            debugChunkBounds = debugChunkBounds,
                            roomBlur = roomBlur,
                            onOpenSettings = {
                                settingsOpen = true
                                synth.playTone(392f, durationMs = 140, gain = 0.06f, partials = 2)
                            },
                            onCloseSettings = {
                                settingsOpen = false
                                synth.playTone(294f, durationMs = 140, gain = 0.06f, partials = 2)
                            },
                            onSelectPerfPreset = { preset ->
                                applyPerfPreset(preset)
                            },
                            onSelectWaterQuality = { quality ->
                                applyWaterQuality(quality)
                            },
                            onSelectTickHz = { hz ->
                                simTickHz = hz
                                simulation.tickHz = hz
                                persistSettings()
                                statusHint = "TICK ${hz.toInt()}HZ"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_600L
                                synth.playTone(330f + hz * 8f, durationMs = 130, gain = 0.07f, partials = 2)
                            },
                            onToggleShadows = {
                                shadowsEnabled = !shadowsEnabled
                                renderer.setShadowsEnabled(shadowsEnabled)
                                persistSettings()
                                statusHint = if (shadowsEnabled) "SHADOWS ON" else "SHADOWS OFF"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_600L
                                synth.playTone(
                                    if (shadowsEnabled) 440f else 294f,
                                    durationMs = 140, gain = 0.07f, partials = 2
                                )
                            },
                            onToggleDebugBounds = {
                                debugChunkBounds = !debugChunkBounds
                                renderer.setDebugChunkBounds(debugChunkBounds)
                                persistSettings()
                                statusHint = if (debugChunkBounds) "CHUNK DEBUG ON" else "CHUNK DEBUG OFF"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_600L
                                synth.playTone(
                                    if (debugChunkBounds) 523.25f else 392f,
                                    durationMs = 140, gain = 0.07f, partials = 2
                                )
                            },
                            onSelectRoomBlur = { level ->
                                if (level != roomBlur) {
                                    roomBlur = level
                                    renderer.setRoomBlur(roomBlur)
                                    persistSettings()
                                    statusHint = "ROOM BLUR ${level.label}"
                                    statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_600L
                                    synth.playTone(
                                        when (level) {
                                            RoomBlur.OFF -> 392f
                                            RoomBlur.LOW -> 440f
                                            RoomBlur.HIGH -> 523.25f
                                        },
                                        durationMs = 140, gain = 0.07f, partials = 2
                                    )
                                }
                            },
                            onToggleAudio = {
                                applyAudioMuted(!audioMuted)
                                if (!audioMuted) {
                                    synth.playTone(523.25f, durationMs = 160, gain = 0.08f, partials = 2)
                                }
                            },
                            onCreateToggle = {
                                createMode = !createMode
                                if (createMode) terrainMode = false
                                renderer.setCreateMode(createMode, selectedElement)
                                renderer.setTerrainMode(terrainMode, selectedTerrainTool)
                                renderer.setBrushSize(brushSize)
                                synth.playTone(
                                    if (createMode) 440f else 294f,
                                    durationMs = 180,
                                    gain = 0.08f,
                                    partials = 2
                                )
                            },
                            onTerrainToggle = {
                                terrainMode = !terrainMode
                                if (terrainMode) createMode = false
                                renderer.setTerrainMode(terrainMode, selectedTerrainTool)
                                renderer.setCreateMode(createMode, selectedElement)
                                renderer.setBrushSize(brushSize)
                                synth.playTone(
                                    if (terrainMode) 392f else 294f,
                                    durationMs = 180,
                                    gain = 0.08f,
                                    partials = 2
                                )
                            },
                            onSummonStorm = {
                                // Place rainclouds like creatures: arm the
                                // create tool and drop a bank wherever the
                                // player taps the map (not at screen centre).
                                selectedElement = CreateElement.RAINCLOUD
                                createMode = true
                                terrainMode = false
                                renderer.setCreateMode(true, CreateElement.RAINCLOUD)
                                renderer.setBrushSize(brushSize)
                                statusHint = "TAP TO PLACE RAINCLOUD"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 2_500L
                                synth.playTone(
                                    174.6f, durationMs = 340, gain = 0.09f, partials = 3
                                )
                            },
                            rainActive = hudState.rainActive > 0,
                            stormIntensity = hudState.storm,
                            onSelectElement = { element ->
                                selectedElement = element
                                renderer.setCreateElement(element)
                                if (element == CreateElement.ANIMAL) {
                                    renderer.setCreateAnimalKind(selectedAnimalKind)
                                }
                                synth.playTone(330f, durationMs = 120, gain = 0.05f, partials = 2)
                            },
                            onSelectAnimalKind = { kind ->
                                selectedAnimalKind = kind
                                selectedElement = CreateElement.ANIMAL
                                renderer.setCreateElement(CreateElement.ANIMAL)
                                renderer.setCreateAnimalKind(kind)
                                statusHint = "PLACING ${kind.label}"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_500L
                                synth.playTone(
                                    360f + kind.ordinal * 22f,
                                    durationMs = 120,
                                    gain = 0.05f,
                                    partials = 2
                                )
                            },
                            onSelectTerrainTool = { tool ->
                                selectedTerrainTool = tool
                                renderer.setTerrainTool(tool)
                                synth.playTone(330f, durationMs = 120, gain = 0.05f, partials = 2)
                            },
                            onGenerateTerrain = {
                                terrainLoading = true
                                terrainLoadProgress = 0.02f
                                terrainLoadSeenActive = false
                                terrainLoadDoneAt = 0L
                                terrainLoadStartedAt = SystemClock.elapsedRealtime()
                                glView?.queueEvent { simulation.generateTerrain() }
                                statusHint = "GENERATING TERRAIN"
                                statusHintLockedUntil = SystemClock.elapsedRealtime() + 3_000L
                                synth.playTone(440f, durationMs = 260, gain = 0.09f, partials = 3)
                            },
                            onResetAnchor = {
                                if (freeMode) {
                                    freeCamera?.reset()
                                    statusHint = "View reset"
                                } else {
                                    arController?.reset()
                                }
                                synth.playTone(220f, durationMs = 320, gain = 0.10f, partials = 2)
                            },
                            onRegenerate = {
                                // Simulation state is owned by the GL thread
                                glView?.queueEvent { simulation.regenerate() }
                                synth.playTone(293.66f, durationMs = 420, gain = 0.12f, partials = 3)
                            },
                            onCycleWaterQuality = {
                                applyWaterQuality(waterQuality.next())
                            }
                        )
                    }
                }
            }
        }
        root.addView(
            hud,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
        wireCallbacks()
        startHudPolling()

        if (arMode) {
            ensureCameraPermission()
        } else {
            // NON-AR: island is always visible, no placement step.
            isPlaced = true
            statusHint = "Swipe to orbit · Two-finger drag to pan · Pinch to zoom"
        }

        Log.i(TAG, "enterMode: GLSurfaceView + HUD installed (freeMode=$freeMode)")
    }

    private fun openPauseMenu() {
        if (pauseMenuOpen) return
        speedBeforePauseMenu = speedMode
        pauseMenuOpen = true
        settingsOpen = false
        if (!simulation.isPaused) simulation.isPaused = true
    }

    private fun closePauseMenu() {
        if (!pauseMenuOpen) return
        pauseMenuOpen = false
        settingsOpen = false
        applySpeedMode(speedBeforePauseMenu)
    }

    private fun returnToMainMenu() {
        pauseMenuOpen = false
        settingsOpen = false
        simulation.setActivityActive(false)
        glView?.onPause()
        if (!freeMode) arController?.pause()
        glView = null
        arController?.destroy()
        arController = null
        freeCamera = null
        isPlaced = false
        createMode = false
        terrainMode = false
        statusHint = "Tap a surface to place the island"
        // Restore the speed the player had before pausing so re-entering the
        // world starts running again.
        applySpeedMode(speedBeforePauseMenu)
        showModePicker()
    }

    private fun applySpeedMode(mode: SimSpeed) {
        speedMode = mode
        simulation.isPaused = mode.paused
        if (!mode.paused) simulation.simSpeed = mode.multiplier
        if (mode.paused) {
            statusHint = "PAUSED"
        } else if (mode.multiplier > 1f) {
            statusHint = "SPEED ${mode.label}"
        } else {
            statusHint = "SPEED 1×"
        }
        statusHintLockedUntil = SystemClock.elapsedRealtime() + 1_200L
    }

    private fun wireCallbacks() {
        val ar = arController
        if (ar != null && !freeMode) {
            ar.onPlaced = {
                isPlaced = true
                statusHint = "Pinch to scale · twist to rotate"
                synth.playPlace()
            }
            ar.onReset = {
                isPlaced = false
                statusHint = "Tap a surface to place the island"
            }
            ar.onPlaceMissed = {
                statusHint = "No surface there — move the phone slowly, then tap the ring"
                statusHintLockedUntil = SystemClock.elapsedRealtime() + 2_500L
                synth.playTone(180f, durationMs = 160, gain = 0.05f, partials = 1)
            }
            ar.onTap = { x, y ->
                glView?.queueEvent { renderer.enqueueTap(x, y) }
            }
        }

        freeCamera?.onTap = { x, y ->
            glView?.queueEvent { renderer.enqueueTap(x, y) }
        }
    }

    private fun startHudPolling() {
        uiScope.launch {
            var lastBirths = 0
            var lastMateChecks = 0
            var lastEcoSig = ""
            var lastAge = 0
            while (true) {
                // Read published scalar stats only — never touch the live
                // simulation lists from the UI thread. Throttled to ~4 Hz and
                // written into HudState (leaf-scoped recomposition only).
                hudState.dayPhase = simulation.hudTimeOfDay
                hudState.villagerCount = simulation.hudVillagers
                hudState.animalCount = simulation.hudAnimals
                hudState.treesAlive = simulation.hudTrees
                hudState.storedWood = simulation.hudStoredWood
                hudState.storedFood = simulation.hudStoredFood
                hudState.barnCount = simulation.hudBarns
                hudState.births = simulation.hudBirths
                hudState.chickens = simulation.hudChickens
                hudState.chicks = simulation.hudChicks
                hudState.eggs = simulation.hudEggs
                hudState.cows = simulation.hudCows
                hudState.calves = simulation.hudCalves
                hudState.grassToDirt = simulation.hudGrassToDirt
                hudState.predatorFlees = simulation.hudPredatorFlees
                hudState.deathSerial = simulation.lastDeathSerial
                hudState.deathCause = simulation.lastDeathCause
                hudState.rainActive = simulation.hudRainActive
                hudState.storm = simulation.hudStorm
                val ecoSig = "chickens=${simulation.hudChickens} chicks=${simulation.hudChicks} " +
                    "eggs=${simulation.hudEggs} laid=${simulation.hudEggsLaid} " +
                    "hatched=${simulation.hudEggsHatched} spoiled=${simulation.hudEggsSpoiled} " +
                    "collected=${simulation.hudEggsCollected} stolen=${simulation.hudEggsStolen} " +
                    "cows=${simulation.hudCows} calves=${simulation.hudCalves} " +
                    "births=${simulation.hudCowBirths} mates=${simulation.hudCowMateAttempts}/" +
                    "${simulation.hudCowMateSuccess} g2d=${simulation.hudGrassToDirt} " +
                    "regrown=${simulation.hudGrassRegrown} flees=${simulation.hudPredatorFlees} " +
                    "community=${simulation.hudCommunityDone}/${simulation.hudCommunity} " +
                    "rain=${simulation.hudRainActive} storm=${simulation.hudStorm}"
                if (ecoSig != lastEcoSig) {
                    Log.i("ECOLOGY", ecoSig)
                    lastEcoSig = ecoSig
                }
                val births = simulation.hudBirths
                val mateChecks = simulation.hudMateChecks
                if (births != lastBirths || mateChecks != lastMateChecks) {
                    Log.i(
                        TAG,
                        "HUMAN events births=$births mateChecks=$mateChecks " +
                            "humans=${simulation.hudVillagers} " +
                            "storedWood=${simulation.hudStoredWood} " +
                            "storedFood=${simulation.hudStoredFood} " +
                            "barns=${simulation.hudBarns} " +
                            "stockpiles=${simulation.hudStockpiles}"
                    )
                    lastBirths = births
                    lastMateChecks = mateChecks
                }
                hudState.xp = simulation.hudXp
                hudState.level = simulation.hudLevel
                hudState.age = simulation.hudAge
                val ageNow = simulation.hudAge
                if (lastAge in 1..5 && ageNow > lastAge) {
                    Log.i(TAG, "AGE ${HudState.romanAge(ageNow)} discovered: ${HudState.ageDiscovery(ageNow)}")
                    statusHint = "AGE ${HudState.romanAge(ageNow)} · ${HudState.ageDiscovery(ageNow)}"
                    statusHintLockedUntil = SystemClock.elapsedRealtime() + 2_400L
                }
                lastAge = ageNow
                hudState.fps = renderer.currentFps
                if (!freeMode) {
                    val ar = arController
                    isPlaced = ar?.isPlaced == true
                    if (!isPlaced && ar != null &&
                        SystemClock.elapsedRealtime() > statusHintLockedUntil
                    ) {
                        statusHint = if (ar.reticle.hasPose) {
                            "Tap to place the island"
                        } else {
                            "Looking for a surface — move the phone slowly"
                        }
                    } else if (isPlaced && statusHintLockedUntil > 0L &&
                        SystemClock.elapsedRealtime() > statusHintLockedUntil
                    ) {
                        // AR play: transient toast expired — rewrite the hint
                        // (a state write) so the bar falls back to its line.
                        statusHintLockedUntil = 0L
                        statusHint = "PINCH: SCALE · TWIST: ROTATE · TAP: NUDGE"
                    }
                } else if (statusHintLockedUntil > 0L &&
                    SystemClock.elapsedRealtime() > statusHintLockedUntil
                ) {
                    // Free play: same expiry so toasts like RAINCLOUD SUMMONED
                    // clear themselves instead of sticking to the hint bar.
                    statusHintLockedUntil = 0L
                    statusHint = "Swipe to orbit · Two-finger drag to pan · Pinch to zoom"
                }
                updateTerrainLoading()
                delay(if (terrainLoading) 60 else 250)
            }
        }
    }

    /** Drive the in-game loading curtain from sim progress + mesh streaming. */
    private fun updateTerrainLoading() {
        if (!terrainLoading) return
        val now = SystemClock.elapsedRealtime()
        val simLoading = simulation.isTerrainLoading
        if (simLoading) terrainLoadSeenActive = true
        if (!terrainLoadSeenActive) {
            terrainLoadProgress = maxOf(terrainLoadProgress, 0.02f)
            if (now - terrainLoadStartedAt > 5_000L) {
                terrainLoading = false
            }
            return
        }
        if (simLoading) {
            terrainLoadProgress = maxOf(
                terrainLoadProgress,
                simulation.terrainLoadProgress.coerceIn(0f, 0.94f)
            )
            return
        }
        // Generation + mirror resync finished; wait for the first LOD batches
        // to stream in (bounded, so a slow device can never hang on loading).
        val streaming = renderer.isInitialTerrainStreaming()
        if (streaming && now - terrainLoadStartedAt < 12_000L) {
            terrainLoadProgress = minOf(
                0.995f,
                maxOf(terrainLoadProgress, 0.94f) + 0.0022f
            )
            return
        }
        terrainLoadProgress = 1f
        if (terrainLoadDoneAt == 0L) {
            terrainLoadDoneAt = now
        } else if (now - terrainLoadDoneAt > 280L) {
            terrainLoading = false
            terrainLoadDoneAt = 0L
        }
    }

    private fun applyAudioMuted(muted: Boolean) {
        audioMuted = muted
        synth.muted = muted
        menuMusic.setMuted(muted)
        persistSettings()
    }

    private fun ensureCameraPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        Log.i(TAG, "ensureCameraPermission granted=$granted")

        val ar = arController ?: return
        if (granted) {
            if (ar.trySetup()) {
                ar.resume()
            } else {
                ar.requestInstall(this)
            }
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        if (menuVisible) menuMusic.play(this)
        if (glView != null) simulation.setActivityActive(true)
        if (!freeMode) {
            val ar = arController
            if (ar != null) {
                if (!ar.hasSession) {
                    if (ar.trySetup()) {
                        Log.i(TAG, "Session created in onResume")
                    }
                }
                ar.resume()
            }
        }
        glView?.onResume()
    }

    override fun onPause() {
        menuMusic.pause()
        simulation.setActivityActive(false)
        glView?.onPause()
        if (!freeMode) {
            arController?.pause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        simulation.clearTerrainListeners()
        simulation.destroy()
        menuMusic.release()
        synth.release()
        arController?.destroy()
        uiScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Settings (persisted in SharedPreferences)
    // ------------------------------------------------------------------

    private fun applyPerfPreset(preset: PerfPreset) {
        perfPreset = preset
        renderer.setPerfPreset(preset)
        persistSettings()
        val msg = "PERF ${preset.label} · shadow ${preset.shadowMapSize} · " +
            "LOD ${preset.lodStep} · scale ${(preset.renderScale * 100).toInt()}%"
        statusHint = msg
        statusHintLockedUntil = SystemClock.elapsedRealtime() + 2_000L
        Log.i(TAG, "perf preset -> $msg")
        synth.playTone(
            340f + preset.ordinal * 70f,
            durationMs = 160,
            gain = 0.08f,
            partials = 2
        )
    }

    private fun applyWaterQuality(quality: WaterQuality) {
        waterQuality = quality
        simulation.waterQuality = quality
        renderer.setWaterQuality(quality)
        persistSettings()
        val msg = "Water ${quality.label} · ${quality.tickHz.toInt()}Hz tick · " +
            "${quality.meshRebuildIntervalFrames}f mesh cadence"
        statusHint = msg
        statusHintLockedUntil = SystemClock.elapsedRealtime() + 2_000L
        Log.i(TAG, "water quality -> $msg")
        synth.playTone(
            330.0f + quality.ordinal * 55f,
            durationMs = 160,
            gain = 0.08f,
            partials = 2
        )
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        perfPreset = runCatching {
            PerfPreset.valueOf(prefs.getString(KEY_PERF_PRESET, PerfPreset.BALANCED.name)!!)
        }.getOrDefault(PerfPreset.BALANCED)
        waterQuality = runCatching {
            WaterQuality.valueOf(prefs.getString(KEY_WATER_QUALITY, WaterQuality.MEDIUM.name)!!)
        }.getOrDefault(WaterQuality.MEDIUM)
        simTickHz = prefs.getFloat(KEY_SIM_TICK_HZ, 8f).coerceIn(5f, 15f)
        shadowsEnabled = prefs.getBoolean(KEY_SHADOWS, true)
        debugChunkBounds = prefs.getBoolean(KEY_DEBUG_BOUNDS, false)
        roomBlur = runCatching {
            RoomBlur.valueOf(prefs.getString(KEY_ROOM_BLUR, RoomBlur.LOW.name)!!)
        }.getOrDefault(RoomBlur.LOW)
        audioMuted = prefs.getBoolean(KEY_AUDIO_MUTED, false)
    }

    private fun persistSettings() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(KEY_PERF_PRESET, perfPreset.name)
            .putString(KEY_WATER_QUALITY, waterQuality.name)
            .putFloat(KEY_SIM_TICK_HZ, simTickHz)
            .putBoolean(KEY_SHADOWS, shadowsEnabled)
            .putBoolean(KEY_DEBUG_BOUNDS, debugChunkBounds)
            .putString(KEY_ROOM_BLUR, roomBlur.name)
            .putBoolean(KEY_AUDIO_MUTED, audioMuted)
            .apply()
    }

    companion object {
        private const val TAG = "SimoriaAR"
        private const val PREFS_NAME = "simoria_settings"
        private const val KEY_PERF_PRESET = "perf_preset"
        private const val KEY_WATER_QUALITY = "water_quality"
        private const val KEY_SIM_TICK_HZ = "sim_tick_hz"
        private const val KEY_SHADOWS = "shadows"
        private const val KEY_DEBUG_BOUNDS = "debug_chunk_bounds"
        private const val KEY_ROOM_BLUR = "room_blur"
        private const val KEY_AUDIO_MUTED = "audio_muted"
    }
}
