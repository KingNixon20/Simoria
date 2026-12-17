package com.simoria

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.simoria.ar.ARWorldController
import com.simoria.audio.HarmonicSynth
import com.simoria.rendering.SceneRenderer
import com.simoria.simulation.EcosystemSimulation
import com.simoria.ui.HudOverlay
import kotlinx.coroutines.delay

/**
 * Hosts the AR GL surface (ARCore + OpenGL ES 3.0) under a minimal
 * Jetpack Compose HUD. Camera permission is requested on launch.
 *
 * The floating Theoria-style voxel island is placed on a detected
 * horizontal surface via tap; pinch scales and two-finger twist rotates.
 */
class MainActivity : ComponentActivity() {

    private lateinit var arController: ARWorldController
    private lateinit var simulation: EcosystemSimulation
    private lateinit var synth: HarmonicSynth

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (!arController.trySetup()) {
                arController.requestInstall(this)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        arController = ARWorldController(applicationContext)
        simulation = EcosystemSimulation()
        synth = HarmonicSynth()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF0B0D10)
                ) {
                    SimoriaApp(
                        arController = arController,
                        simulation = simulation,
                        synth = synth
                    )
                }
            }
        }

        ensureCameraPermission()
    }

    private fun ensureCameraPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            if (!arController.trySetup()) {
                arController.requestInstall(this)
            }
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        arController.resume()
    }

    override fun onPause() {
        arController.pause()
        super.onPause()
    }

    override fun onDestroy() {
        simulation.clearTerrainListeners()
        synth.release()
        arController.destroy()
        super.onDestroy()
    }
}

private const val SPEED_PAUSE = 0
private const val SPEED_1X = 1
private const val SPEED_2X = 2

@Composable
private fun SimoriaApp(
    arController: ARWorldController,
    simulation: EcosystemSimulation,
    synth: HarmonicSynth
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var isPlaced by remember { mutableStateOf(arController.isPlaced) }
    var statusHint by remember { mutableStateOf("Tap a surface to place the island") }
    var dayPhase by remember { mutableFloatStateOf(0.28f) }
    var villagerCount by remember { mutableIntStateOf(0) }
    var animalCount by remember { mutableIntStateOf(0) }
    var treesAlive by remember { mutableIntStateOf(0) }
    var speedIndex by remember { mutableIntStateOf(SPEED_1X) }

    val speedLabel = when (speedIndex) {
        SPEED_PAUSE -> "PAUSE"
        SPEED_2X -> "2×"
        else -> "1×"
    }

    val renderer = remember {
        SceneRenderer(arController, simulation, synth)
    }

    var glView by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    glView?.onResume()
                    arController.resume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glView?.onPause()
                    arController.pause()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    renderer.releaseOnGlThread(glView)
                    glView = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(arController, simulation) {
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
            glView?.queueEvent {
                renderer.enqueueTap(x, y)
            }
        }
        onDispose {
            arController.onPlaced = null
            arController.onReset = null
            arController.onTap = null
        }
    }

    // Apply sim speed
    LaunchedEffect(speedIndex) {
        when (speedIndex) {
            SPEED_PAUSE -> {
                simulation.isPaused = true
                simulation.simSpeed = 1f
            }
            SPEED_2X -> {
                simulation.isPaused = false
                simulation.simSpeed = 2f
            }
            else -> {
                simulation.isPaused = false
                simulation.simSpeed = 1f
            }
        }
    }

    LaunchedEffect(Unit) {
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

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0B0D10)),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 24, 0)
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    arController.attachGestures(this)
                    glView = this
                }
            },
            onRelease = {
                renderer.releaseOnGlThread(glView)
                glView = null
            }
        )

        HudOverlay(
            isPlaced = isPlaced,
            simSpeedLabel = speedLabel,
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
