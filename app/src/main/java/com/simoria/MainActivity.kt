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
import com.simoria.ar.ARSceneController
import com.simoria.audio.HarmonicSynth
import com.simoria.render.SceneRenderer
import com.simoria.simulation.SimulationEngine
import com.simoria.ui.HudOverlay
import kotlinx.coroutines.delay

/**
 * Hosts the AR GL surface (ARCore + OpenGL ES 3.0) under a minimal
 * Jetpack Compose HUD. Camera permission is requested on launch.
 */
class MainActivity : ComponentActivity() {

    private lateinit var arController: ARSceneController
    private lateinit var simulation: SimulationEngine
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

        arController = ARSceneController(applicationContext)
        simulation = SimulationEngine()
        synth = HarmonicSynth()

        // Emergent loop: harmony → warm chord → next geometric form
        simulation.setListeners(
            onHarmony = {
                synth.playHarmonyChord()
                simulation.nextConfig()
            },
            onPulse = { nodeId ->
                synth.playNodePulse(nodeId, intensity = 0.55f)
            }
        )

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
        synth.release()
        arController.destroy()
        super.onDestroy()
    }
}

@Composable
private fun SimoriaApp(
    arController: ARSceneController,
    simulation: SimulationEngine,
    synth: HarmonicSynth
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var isPlaced by remember { mutableStateOf(arController.isPlaced) }
    var configName by remember { mutableStateOf(simulation.currentConfigName) }
    var harmonyProgress by remember { mutableFloatStateOf(0f) }
    var statusHint by remember { mutableStateOf("Tap a surface to place the sculpture") }

    val renderer = remember {
        SceneRenderer(arController, simulation, synth)
    }

    var glView by remember { mutableStateOf<GLSurfaceView?>(null) }

    // Lifecycle observer — keep session + GL in sync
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

    // Wire AR callbacks once
    DisposableEffect(arController, simulation) {
        arController.onPlaced = {
            isPlaced = true
            statusHint = "Pinch to scale · twist to rotate"
            synth.playPlace()
        }
        arController.onReset = {
            isPlaced = false
            simulation.resetPlacementState()
            statusHint = "Tap a surface to place the sculpture"
            configName = simulation.currentConfigName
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

    // Poll lightweight state for the HUD (no heavy work)
    LaunchedEffect(Unit) {
        while (true) {
            harmonyProgress = simulation.harmonyProgress
            configName = simulation.currentConfigName
            isPlaced = arController.isPlaced
            delay(120)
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
            configName = configName,
            harmonyProgress = harmonyProgress,
            statusHint = statusHint,
            onReset = {
                arController.reset()
            },
            onCycle = {
                simulation.nextConfig()
                configName = simulation.currentConfigName
                synth.playTone(392.0f, durationMs = 420, gain = 0.12f, partials = 3)
            }
        )
    }
}
