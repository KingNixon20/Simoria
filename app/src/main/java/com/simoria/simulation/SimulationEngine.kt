package com.simoria.simulation

import com.simoria.math.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin emergent simulation: graph topology, node phases, travelling
 * pulses along edges, harmony detection, and procedural configuration presets.
 *
 * No Android / ARCore / GL dependencies — unit-testable and deterministic.
 */
class SimulationEngine {

    enum class HarmonyPhase {
        CHAOTIC,
        CONVERGING,
        RESONANT,
        BLOOM
    }

    data class SimNode(
        val id: Int,
        val restPosition: Vec3,
        var phase: Float = 0f,
        var energy: Float = 0.15f,
        var glow: Float = 0f,
        var pulseIn: Float = 0f
    )

    data class SimEdge(
        val a: Int,
        val b: Int,
        var pulseT: Float = -1f,
        var pulseFromA: Boolean = true,
        var charge: Float = 0f
    )

    data class Snapshot(
        val configIndex: Int,
        val configName: String,
        val nodes: List<Vec3>,
        val phases: FloatArray,
        val energies: FloatArray,
        val glows: FloatArray,
        val edges: List<Triple<Int, Int, Float>>,
        val ringRadii: FloatArray,
        val ringSpins: FloatArray,
        val harmony: HarmonyPhase,
        val harmonyProgress: Float,
        val rootBob: Float,
        val rootSpin: Float
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = configIndex
    }

    // --- Configurations -------------------------------------------------

    data class Config(
        val name: String,
        val positions: List<Vec3>,
        val edges: List<Pair<Int, Int>>,
        val ringRadii: FloatArray = floatArrayOf()
    )

    private val configurations: List<Config> = listOf(
        buildTetrahedron(),
        buildOctahedron(),
        buildCube(),
        buildIcosahedron(),
        buildTwinRings(),
        buildFlower()
    )

    var configIndex: Int = 0
        private set

    private var nodes: MutableList<SimNode> = mutableListOf()
    private var edges: MutableList<SimEdge> = mutableListOf()
    private var ringRadii: FloatArray = floatArrayOf()
    private var ringSpins: FloatArray = floatArrayOf()
    private var time: Float = 0f
    private var rootBob: Float = 0f
    private var rootSpin: Float = 0f
    private var harmonyPhase: HarmonyPhase = HarmonyPhase.CHAOTIC
    private var harmonyTimer: Float = 0f
    private var bloomPulse: Float = 0f
    private var onHarmony: (() -> Unit)? = null
    private var onPulse: ((Int) -> Unit)? = null

    val currentNodeCount: Int get() = nodes.size
    val currentConfigName: String get() = configurations[configIndex].name

    init {
        loadConfig(0)
    }

    fun setListeners(
        onHarmony: (() -> Unit)? = null,
        onPulse: ((Int) -> Unit)? = null
    ) {
        this.onHarmony = onHarmony
        this.onPulse = onPulse
    }

    fun loadConfig(index: Int) {
        configIndex = ((index % configurations.size) + configurations.size) % configurations.size
        val cfg = configurations[configIndex]
        nodes = cfg.positions.mapIndexed { i, p ->
            SimNode(
                id = i,
                restPosition = p,
                phase = (i.toFloat() / cfg.positions.size.coerceAtLeast(1)),
                energy = 0.2f + 0.1f * (i % 3),
                glow = 0f
            )
        }.toMutableList()
        edges = cfg.edges.map { (a, b) -> SimEdge(a, b) }.toMutableList()
        ringRadii = cfg.ringRadii.copyOf()
        ringSpins = FloatArray(ringRadii.size) { i -> if (i % 2 == 0) 0.12f else -0.09f }
        harmonyPhase = HarmonyPhase.CHAOTIC
        harmonyTimer = 0f
        bloomPulse = 0f
    }

    fun nextConfig() {
        loadConfig(configIndex + 1)
    }

    fun resetPlacementState() {
        loadConfig(configIndex)
    }

    /**
     * Activate a node (tap). Emits a pulse along every connected edge and
     * shifts the tapped node's phase toward a bright state.
     */
    fun activateNode(nodeId: Int) {
        if (nodeId < 0 || nodeId >= nodes.size) return
        val node = nodes[nodeId]
        node.energy = (node.energy + 0.55f).coerceAtMost(1.4f)
        node.glow = 1f
        node.phase = (node.phase + 0.17f) % 1f

        edges.forEach { e ->
            if (e.a == nodeId || e.b == nodeId) {
                if (e.pulseT < 0f) {
                    e.pulseT = 0f
                    e.pulseFromA = e.a == nodeId
                    e.charge = 1f
                }
            }
        }
        onPulse?.invoke(nodeId)
    }

    /**
     * Advance the simulation by [dt] seconds (frame-rate independent).
     */
    fun update(dt: Float) {
        val step = dt.coerceIn(0f, 0.05f)
        time += step

        // Root bobbing + slow spin (visual only)
        rootBob = sin(time * 0.55f) * 0.018f
        rootSpin += step * 12f // degrees

        // Phase drift — gentle attractor toward a shared standing wave
        nodes.forEachIndexed { i, n ->
            val coupling = 0.35f
            var pull = 0f
            edges.forEach { e ->
                val other = when (n.id) {
                    e.a -> nodes.getOrNull(e.b)
                    e.b -> nodes.getOrNull(e.a)
                    else -> null
                }
                if (other != null) {
                    pull += phaseDelta(n.phase, other.phase)
                    if (e.pulseT in 0f..1f) {
                        val front = if (e.pulseFromA) e.pulseT else 1f - e.pulseT
                        val distToNode = if (n.id == e.a) front else 1f - front
                        if (distToNode < 0.18f) {
                            n.pulseIn = maxOf(n.pulseIn, 1f - distToNode / 0.18f)
                        }
                    }
                }
            }
            val degree = edges.count { it.a == n.id || it.b == n.id }.coerceAtLeast(1)
            n.phase = wrap01(n.phase + step * 0.22f * coupling * (pull / degree) + n.pulseIn * step * 0.8f)
            n.pulseIn *= exp(-step * 3.2f)
            n.energy = (n.energy + step * 0.12f * (0.55f - n.energy)).coerceIn(0.05f, 1.4f)
            n.glow = (n.glow - step * 0.85f).coerceAtLeast(0f)
            // Slow orbital micro-motion around rest pose
            val wob = sin(time * 0.7f + i * 1.1f) * 0.008f
            n.energy = (n.energy + wob * 0.02f).coerceIn(0.05f, 1.4f)
        }

        // Pulse travel along edges
        edges.forEach { e ->
            if (e.pulseT >= 0f) {
                e.pulseT += step * 1.35f
                e.charge = (e.charge - step * 0.9f).coerceAtLeast(0f)
                if (e.pulseT >= 1f) {
                    val targetId = if (e.pulseFromA) e.b else e.a
                    nodes.getOrNull(targetId)?.let { target ->
                        target.glow = maxOf(target.glow, 0.85f)
                        target.energy = (target.energy + 0.22f).coerceAtMost(1.4f)
                        target.phase = wrap01(target.phase + 0.08f)
                    }
                    e.pulseT = -1f
                }
            } else {
                e.charge = (e.charge - step * 0.25f).coerceAtLeast(0f)
            }
        }

        // Ring spin
        ringSpins = FloatArray(ringSpins.size) { i ->
            ringSpins[i] + step * (if (i % 2 == 0) 18f else -13f)
        }

        evaluateHarmony(step)
    }

    private fun evaluateHarmony(dt: Float) {
        if (nodes.isEmpty()) return
        val mean = nodes.map { it.phase }.average().toFloat()
        val variance = nodes.map { val d = phaseDelta(it.phase, mean); d * d }.average().toFloat()
        val spread = sqrt(variance)
        val avgEnergy = nodes.map { it.energy }.average().toFloat()

        harmonyPhase = when {
            spread < 0.035f && avgEnergy > 0.55f -> HarmonyPhase.BLOOM
            spread < 0.08f -> HarmonyPhase.RESONANT
            spread < 0.18f -> HarmonyPhase.CONVERGING
            else -> HarmonyPhase.CHAOTIC
        }

        when (harmonyPhase) {
            HarmonyPhase.BLOOM -> {
                harmonyTimer += dt
                bloomPulse = (bloomPulse + dt * 2.2f).coerceAtMost(1f)
                nodes.forEach { it.glow = maxOf(it.glow, 0.65f + 0.35f * sin(time * 6f)) }
                if (harmonyTimer > 1.15f) {
                    harmonyTimer = 0f
                    bloomPulse = 0f
                    onHarmony?.invoke()
                    // Soft re-seed so the next configuration begins mid-motion
                    nodes.forEachIndexed { i, n ->
                        n.phase = wrap01(i * 0.07f + 0.12f)
                        n.energy = 0.55f
                        n.glow = 1f
                    }
                }
            }
            else -> {
                harmonyTimer = (harmonyTimer - dt * 0.6f).coerceAtLeast(0f)
                bloomPulse = (bloomPulse - dt * 1.4f).coerceAtLeast(0f)
            }
        }
    }

    /** Progress 0..1 toward full harmony (BLOOM). */
    val harmonyProgress: Float
        get() {
            if (nodes.isEmpty()) return 0f
            val mean = nodes.map { it.phase }.average().toFloat()
            val variance = nodes.map { val d = phaseDelta(it.phase, mean); d * d }.average().toFloat()
            val closeness = (1f - (sqrt(variance) / 0.35f)).coerceIn(0f, 1f)
            val energy = (nodes.map { it.energy }.average().toFloat() / 0.9f).coerceIn(0f, 1f)
            return closeness * 0.65f + energy * 0.35f
        }

    fun snapshot(): Snapshot {
        val edgeTriples = edges.map {
            val t = if (it.pulseT >= 0f) it.pulseT else it.charge
            Triple(it.a, it.b, t.coerceIn(0f, 1f))
        }
        return Snapshot(
            configIndex = configIndex,
            configName = currentConfigName,
            nodes = nodes.map { nodePosition(it) },
            phases = FloatArray(nodes.size) { nodes[it].phase },
            energies = FloatArray(nodes.size) { nodes[it].energy },
            glows = FloatArray(nodes.size) { nodes[it].glow },
            edges = edgeTriples,
            ringRadii = ringRadii.copyOf(),
            ringSpins = ringSpins.copyOf(),
            harmony = harmonyPhase,
            harmonyProgress = harmonyProgress,
            rootBob = rootBob,
            rootSpin = rootSpin
        )
    }

    /**
     * World-space rest position with subtle breathing scale so the sculpture
     * feels alive even when idle.
     */
    private fun nodePosition(n: SimNode): Vec3 {
        val breathe = 1f + 0.012f * sin(time * 0.9f + n.id * 0.4f)
        val lift = 0.01f * sin(time * 0.65f + n.id * 0.9f) + bloomPulse * 0.03f
        return n.restPosition * breathe + Vec3(0f, lift, 0f)
    }

    /** Nearest node to a local-space ray point (used for tap hit-testing). */
    fun hitTest(localPoint: Vec3, radius: Float = 0.06f): Int {
        var best = -1
        var bestDist = radius
        nodes.forEachIndexed { i, n ->
            val d = (nodePosition(n) - localPoint).length()
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        return best
    }

    fun nodeWorldPositions(): List<Vec3> = nodes.map { nodePosition(it) }

    companion object {
        private fun wrap01(v: Float): Float {
            var x = v % 1f
            if (x < 0f) x += 1f
            return x
        }

        /** Shortest signed delta on the unit circle. */
        private fun phaseDelta(a: Float, b: Float): Float {
            var d = b - a
            while (d > 0.5f) d -= 1f
            while (d < -0.5f) d += 1f
            return d
        }

        // --- Procedural presets ------------------------------------------

        private fun buildTetrahedron(): Config {
            val s = 0.14f
            val positions = listOf(
                Vec3(0f, s * 1.15f, 0f),
                Vec3(s, 0f, s * 0.7f),
                Vec3(-s, 0f, s * 0.7f),
                Vec3(0f, 0f, -s * 1.25f)
            )
            val edges = listOf(
                0 to 1, 0 to 2, 0 to 3,
                1 to 2, 2 to 3, 3 to 1
            )
            return Config("Tetrahedron", positions, edges, floatArrayOf(0.22f))
        }

        private fun buildOctahedron(): Config {
            val s = 0.15f
            val positions = listOf(
                Vec3(0f, s, 0f),
                Vec3(0f, -s, 0f),
                Vec3(s, 0f, 0f),
                Vec3(-s, 0f, 0f),
                Vec3(0f, 0f, s),
                Vec3(0f, 0f, -s)
            )
            val edges = listOf(
                0 to 2, 0 to 3, 0 to 4, 0 to 5,
                1 to 2, 1 to 3, 1 to 4, 1 to 5,
                2 to 4, 4 to 3, 3 to 5, 5 to 2
            )
            return Config("Octahedron", positions, edges, floatArrayOf(0.20f, 0.26f))
        }

        private fun buildCube(): Config {
            val s = 0.11f
            val positions = listOf(
                Vec3(-s, -s, -s), Vec3(s, -s, -s), Vec3(s, s, -s), Vec3(-s, s, -s),
                Vec3(-s, -s, s), Vec3(s, -s, s), Vec3(s, s, s), Vec3(-s, s, s)
            )
            val edges = listOf(
                0 to 1, 1 to 2, 2 to 3, 3 to 0,
                4 to 5, 5 to 6, 6 to 7, 7 to 4,
                0 to 4, 1 to 5, 2 to 6, 3 to 7
            )
            return Config("Cube", positions, edges, floatArrayOf(0.24f))
        }

        private fun buildIcosahedron(): Config {
            val t = (1f + sqrt(5f)) / 2f
            val scale = 0.085f
            val raw = listOf(
                Vec3(-1f, t, 0f), Vec3(1f, t, 0f), Vec3(-1f, -t, 0f), Vec3(1f, -t, 0f),
                Vec3(0f, -1f, t), Vec3(0f, 1f, t), Vec3(0f, -1f, -t), Vec3(0f, 1f, -t),
                Vec3(t, 0f, -1f), Vec3(t, 0f, 1f), Vec3(-t, 0f, -1f), Vec3(-t, 0f, 1f)
            )
            val positions = raw.map { it * scale }
            val faces = listOf(
                intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7),
                intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
                intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2),
                intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
                intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6),
                intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
                intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10),
                intArrayOf(8, 6, 7), intArrayOf(9, 8, 1)
            )
            val edgeSet = LinkedHashSet<Pair<Int, Int>>()
            faces.forEach { f ->
                listOf(f[0] to f[1], f[1] to f[2], f[2] to f[0]).forEach { (a, b) ->
                    val e = if (a < b) a to b else b to a
                    edgeSet.add(e)
                }
            }
            return Config("Icosahedron", positions, edgeSet.toList(), floatArrayOf(0.18f, 0.24f, 0.30f))
        }

        private fun buildTwinRings(): Config {
            val positions = mutableListOf<Vec3>()
            val edges = mutableListOf<Pair<Int, Int>>()
            val n = 8
            for (i in 0 until n) {
                val a = i * 2f * PI.toFloat() / n
                positions += Vec3(cos(a) * 0.16f, 0.02f, sin(a) * 0.16f)
            }
            for (i in 0 until n) {
                val a = i * 2f * PI.toFloat() / n
                positions += Vec3(cos(a) * 0.11f, -0.08f, sin(a) * 0.11f)
            }
            for (i in 0 until n) {
                edges += i to ((i + 1) % n)
                edges += (n + i) to (n + (i + 1) % n)
                if (i % 2 == 0) edges += i to (n + i)
            }
            return Config("Twin Rings", positions, edges, floatArrayOf(0.16f, 0.11f))
        }

        private fun buildFlower(): Config {
            val positions = mutableListOf<Vec3>()
            val edges = mutableListOf<Pair<Int, Int>>()
            positions += Vec3(0f, 0.02f, 0f) // center
            val petals = 6
            for (i in 0 until petals) {
                val a = i * 2f * PI.toFloat() / petals
                positions += Vec3(cos(a) * 0.13f, 0.01f * sin(a * 2f), sin(a) * 0.13f)
            }
            for (i in 0 until petals) {
                edges += 0 to (i + 1)
                edges += (i + 1) to (1 + (i + 1) % petals)
            }
            // outer satellite
            for (i in 0 until petals) {
                val a = (i + 0.5f) * 2f * PI.toFloat() / petals
                positions += Vec3(cos(a) * 0.20f, -0.01f, sin(a) * 0.20f)
                edges += (i + 1) to (1 + petals + i)
            }
            return Config("Flower", positions, edges, floatArrayOf(0.13f, 0.20f))
        }
    }
}
