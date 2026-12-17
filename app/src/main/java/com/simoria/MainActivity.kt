package com.simoria

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import com.simoria.ar.ARWorldController
import com.simoria.audio.HarmonicSynth
import com.simoria.rendering.SceneRenderer
import com.simoria.simulation.EcosystemSimulation
import com.simoria.ui.HudOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * AR host activity.
 *
 * View hierarchy (critical for camera visibility):
 *
 *   FrameLayout (content view)
 *     ├── GLSurfaceView   ← live ARCore camera + diorama (opaque, bottom)
 *     └── ComposeView     ← transparent HUD only (top)
 *
 * GLSurfaceView must be a direct child of the window content, not wrapped in
 * Compose's AndroidView. SurfaceView punches a hole in the window; inside a
 * Compose layer many devices show a washed-out scrim instead of the camera.
 */
class MainActivity : ComponentActivity() {

    private lateinit var arController: ARWorldController
    private lateinit var simulation: EcosystemSimulation
    private lateinit var synth: HarmonicSynth
    private lateinit var renderer: SceneRenderer

    private var glView: GLSurfaceView? = null
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // HUD state (Compose snapshot state drives recomposition)
    private var isPlaced by mutableStateOf(false)
    private var statusHint by mutableStateOf("Tap a surface to place the island")
    private var dayPhase by mutableFloatStateOf(0.28f)
    private var villagerCount by mutableIntStateOf(0)
    private var animalCount by mutableIntStateOf(0)
    private var treesAlive by mutableIntStateOf(0)
    private var speedIndex by mutableIntStateOf(SPEED_1X)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Log.i(TAG, "Camera permission granted=$granted")
        if (granted) {
            if (arController.trySetup()) {
                arController.resume()
            } else {
                arController.requestInstall(this)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = AndroidColor.TRANSPARENT
        window.navigationBarColor = AndroidColor.TRANSPARENT

        arController = ARWorldController(applicationContext)
        simulation = EcosystemSimulation()
        synth = HarmonicSynth()
        renderer = SceneRenderer(arController, simulation, synth)

        val root = FrameLayout(this)

        // 1) Camera + 3D (opaque GL surface — must be a direct window child)
        val gl = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 24, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            arController.attachGestures(this)
        }
        glView = gl
        root.addView(
            gl,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 2) Transparent Compose HUD on top (no fill, no scrim)
        val hud = ComposeView(this).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
            )
            setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.fillMaxSize()) {
                        HudOverlay(
                            isPlaced = isPlaced,
                            simSpeedLabel = when (speedIndex) {
                                SPEED_PAUSE -> "PAUSE"
                                SPEED_2X -> "2×"
                                else -> "1×"
                            },
                            dayPhase = dayPhase,
                            villagerCount = villagerCount,
                            animalCount = animalCount,
                            treesAlive = treesAlive,
                            statusHint = statusHint,
                            onResetAnchor = {
                                arController.reset()
                                synth.playTone(220f, durationMs = 320, gain = 0.10f, partials = 2)
                            },
                            onRegenerate = {
                                simulation.regenerate()
                                synth.playTone(293.66f, durationMs = 420, gain = 0.12f, partials = 3)
                            },
                            onCycleSpeed = {
                                speedIndex = (speedIndex + 1) % 3
                                synth.playTone(392.0f, durationMs = 180, gain = 0.08f, partials = 2)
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
        ensureCameraPermission()
        startHudPolling()
        Log.i(TAG, "onCreate: GLSurfaceView + transparent ComposeView HUD installed")
    }

    private fun wireCallbacks() {
        arController.onPlaced = {
            isPlaced = true
            statusHint = "Pinch to scale · twist to rotate"
            synth.playPlace()
        }
        arController.onReset = {
            isPlaced = false
            statusHint = "Tap a surface to place the island"
        }
        arController.onTap = { x, y ->
            glView?.queueEvent { renderer.enqueueTap(x, y) }
        }
    }

    private fun startHudPolling() {
        uiScope.launch {
            while (true) {
                val snap = simulation.snapshot()
                dayPhase = snap.timeOfDay
                villagerCount = snap.villagers.size
                animalCount = snap.animals.size
                treesAlive = snap.treesAlive
                isPlaced = arController.isPlaced
                delay(160)
            }
        }
    }

    private fun ensureCameraPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        Log.i(TAG, "ensureCameraPermission granted=$granted")

        if (granted) {
            if (arController.trySetup()) {
                arController.resume()
            } else {
                arController.requestInstall(this)
            }
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!arController.hasSession) {
            if (arController.trySetup()) {
                Log.i(TAG, "Session created in onResume")
            }
        }
        arController.resume()
        glView?.onResume()
    }

    override fun onPause() {
        glView?.onPause()
        arController.pause()
        super.onPause()
    }

    override fun onDestroy() {
        simulation.clearTerrainListeners()
        synth.release()
        arController.destroy()
        uiScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SimoriaAR"
        private const val SPEED_PAUSE = 0
        private const val SPEED_1X = 1
        private const val SPEED_2X = 2
    }
}
