package com.simoria.simulation

import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalState
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Compact voxel fauna:
 *  - Herbivores (deer / sheep): graze, wander in loose herds, flee threats
 *  - Predators (wolf / fox): patrol edges / forests, hunt when hungry
 */
class AnimalAI(
    val id: Int,
    val kind: AnimalKind,
    var x: Float,
    var z: Float,
    var y: Float,
    private val rng: RngLite
) {
    val isHerbivore: Boolean
        get() = kind == AnimalKind.DEER || kind == AnimalKind.SHEEP ||
            kind == AnimalKind.RABBIT || kind == AnimalKind.CAMEL

    var state: AnimalState = if (isHerbivore) AnimalState.GRAZE else AnimalState.WANDER

    var hunger: Float = if (isHerbivore) 0.25f else 0.4f
    var health: Float = 1f
    var yaw: Float = rng.nextFloat() * 360f
    var moving: Boolean = false
    var hopPhase: Float = rng.nextFloat() * 6.28f

    private var targetX: Float = x
    private var targetZ: Float = z
    private var stateTimer: Float = 1f + rng.nextFloat() * 3f
    private var packX: Float = x
    private var packZ: Float = z

    val isAlive: Boolean get() = health > 0f

    fun update(
        dt: Float,
        centerX: Float,
        centerZ: Float,
        worldBounds: Float,
        herdMates: List<AnimalAI>,
        threatsXZ: List<Pair<Float, Float>>,
        prey: List<AnimalAI>,
        onAttack: (AnimalAI) -> Unit
    ) {
        if (!isAlive) return

        hunger = (hunger + dt * (if (isHerbivore) 0.014f else 0.02f)).coerceAtMost(1f)
        stateTimer -= dt

        // --- Threat evaluation ------------------------------------------
        val nearestThreat = nearest(threatsXZ, x, z)
        val threatDist = nearestThreat?.let { dist(x, z, it.first, it.second) } ?: Float.MAX_VALUE

        if (isHerbivore && threatDist < 66f) {
            if (state != AnimalState.FLEE) {
                state = AnimalState.FLEE
                stateTimer = 2.2f + rng.nextFloat() * 1.5f
            }
        }

        when (state) {
            AnimalState.FLEE -> {
                if (threatDist > 102f && stateTimer <= 0f) {
                    state = if (isHerbivore) AnimalState.GRAZE else AnimalState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                } else if (nearestThreat != null) {
                    val dx = x - nearestThreat.first
                    val dz = z - nearestThreat.second
                    val len = sqrt(dx * dx + dz * dz).coerceAtLeast(0.01f)
                    targetX = x + (dx / len) * 48f
                    targetZ = z + (dz / len) * 48f
                }
            }
            AnimalState.GRAZE -> {
                if (stateTimer <= 0f) {
                    state = AnimalState.WANDER
                    stateTimer = 1.5f + rng.nextFloat() * 3f
                    pickWander(centerX, centerZ, worldBounds * 0.85f)
                } else {
                    // Slow graze in place / tiny steps
                    hunger = (hunger - dt * 0.03f).coerceAtLeast(0f)
                    if (!moving && rng.nextFloat() < 0.02f) {
                        targetX = x + (rng.nextFloat() - 0.5f) * 14.4f
                        targetZ = z + (rng.nextFloat() - 0.5f) * 14.4f
                    }
                }
            }
            AnimalState.WANDER -> {
                if (reached(targetX, targetZ) || stateTimer <= 0f) {
                    if (isHerbivore) {
                        // Loosely follow herd centroid
                        if (herdMates.size > 1) {
                            val hx = herdMates.map { it.x }.average().toFloat()
                            val hz = herdMates.map { it.z }.average().toFloat()
                            targetX = hx + (rng.nextFloat() - 0.5f) * 36f
                            targetZ = hz + (rng.nextFloat() - 0.5f) * 36f
                        } else {
                            pickWander(centerX, centerZ, worldBounds * 0.8f)
                        }
                    } else {
                        // Predators patrol the rim / forests
                        val ang = rng.nextFloat() * 6.2831855f
                        val rad = worldBounds * (0.55f + rng.nextFloat() * 0.4f)
                        targetX = centerX + kotlin.math.cos(ang) * rad
                        targetZ = centerZ + kotlin.math.sin(ang) * rad
                    }
                    stateTimer = 2.5f + rng.nextFloat() * 4f
                }

                // Predators hunt when hungry
                if (!isHerbivore && hunger > 0.45f) {
                    val target = prey.filter { it.isAlive && dist(x, z, it.x, it.z) < 84f }
                        .minByOrNull { dist(x, z, it.x, it.z) }
                    if (target != null) {
                        state = AnimalState.HUNT
                        stateTimer = 4f
                        targetX = target.x
                        targetZ = target.z
                    }
                }

                if (isHerbivore && hunger > 0.5f && stateTimer < 1f) {
                    state = AnimalState.GRAZE
                    stateTimer = 3f + rng.nextFloat() * 3f
                }
            }
            AnimalState.HUNT -> {
                val target = prey.filter { it.isAlive }
                    .minByOrNull { dist(x, z, it.x, it.z) }
                if (target == null || stateTimer <= 0f || hunger < 0.15f) {
                    state = AnimalState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                } else {
                    targetX = target.x
                    targetZ = target.z
                    if (dist(x, z, target.x, target.z) < 12.0f) {
                        onAttack(target)
                        hunger = (hunger - 0.55f).coerceAtLeast(0f)
                        state = AnimalState.REST
                        stateTimer = 2.5f + rng.nextFloat() * 2f
                    }
                }
            }
            AnimalState.REST -> {
                if (stateTimer <= 0f) {
                    state = if (isHerbivore) AnimalState.GRAZE else AnimalState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                }
                hunger = (hunger - dt * 0.01f).coerceAtLeast(0f)
            }
        }

        // --- Movement ----------------------------------------------------
        val speed = when (state) {
            AnimalState.FLEE -> when (kind) {
                AnimalKind.RABBIT -> 55.2f
                AnimalKind.CAMEL -> 36.0f
                else -> if (isHerbivore) 45.6f else 38.4f
            }
            AnimalState.HUNT -> 37.2f
            AnimalState.GRAZE -> 8.4f
            AnimalState.REST -> 2.4f
            AnimalState.WANDER -> when (kind) {
                AnimalKind.RABBIT -> 20.4f
                AnimalKind.CAMEL -> 12.6f
                else -> if (isHerbivore) 16.2f else 20.4f
            }
        }

        val dx = targetX - x
        val dz = targetZ - z
        val d = sqrt(dx * dx + dz * dz)
        moving = d > 1.8f

        if (moving) {
            val step = (speed * dt).coerceAtMost(d)
            x += (dx / d) * step
            z += (dz / d) * step
            yaw = (atan2(dz.toDouble(), dx.toDouble()) * 180.0 / Math.PI).toFloat()
            hopPhase += dt * (if (isHerbivore) 8f else 10f) + if (state == AnimalState.FLEE) dt * 6f else 0f
        } else {
            hopPhase += dt * 1.4f
        }

        // Stay on island
        val ox = x - centerX
        val oz = z - centerZ
        val r = sqrt(ox * ox + oz * oz)
        if (r > worldBounds) {
            x = centerX + ox / r * worldBounds
            z = centerZ + oz / r * worldBounds
        }
    }

    private fun pickWander(cx: Float, cz: Float, bounds: Float) {
        val ang = rng.nextFloat() * 6.2831855f
        val rad = (0.2f + rng.nextFloat() * 0.75f) * bounds
        targetX = cx + kotlin.math.cos(ang) * rad
        targetZ = cz + kotlin.math.sin(ang) * rad
    }

    private fun reached(tx: Float, tz: Float, eps: Float = 0.8f): Boolean {
        val dx = tx - x
        val dz = tz - z
        return dx * dx + dz * dz < eps * eps
    }

    fun nudge(dx: Float, dz: Float) {
        targetX += dx
        targetZ += dz
    }

    // --- Save/load -------------------------------------------------------
    fun writeState(out: java.io.DataOutputStream) {
        out.writeInt(id)
        out.writeInt(kind.ordinal)
        out.writeFloat(x); out.writeFloat(y); out.writeFloat(z)
        out.writeFloat(yaw)
        out.writeInt(state.ordinal)
        out.writeFloat(hunger); out.writeFloat(health)
        out.writeBoolean(moving)
        out.writeFloat(hopPhase)
        out.writeFloat(targetX); out.writeFloat(targetZ)
        out.writeFloat(stateTimer)
        out.writeFloat(packX); out.writeFloat(packZ)
        out.writeLong(rng.exportState())
    }

    companion object {
        fun readState(inp: java.io.DataInputStream, seed: Long): AnimalAI {
            val id = inp.readInt()
            val kindOrd = inp.readInt()
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            val yaw = inp.readFloat()
            val stateOrd = inp.readInt()
            val hunger = inp.readFloat(); val health = inp.readFloat()
            val moving = inp.readBoolean()
            val hopPhase = inp.readFloat()
            val targetX = inp.readFloat(); val targetZ = inp.readFloat()
            val stateTimer = inp.readFloat()
            val packX = inp.readFloat(); val packZ = inp.readFloat()
            val rngState = inp.readLong()
            val kind = AnimalKind.entries.getOrElse(kindOrd) { AnimalKind.DEER }
            val rng = RngLite(seed + 9000L + id * 31L)
            rng.importState(rngState)
            val a = AnimalAI(id, kind, x, z, y, rng)
            a.state = AnimalState.entries.getOrElse(stateOrd) { AnimalState.WANDER }
            a.hunger = hunger; a.health = health
            a.moving = moving; a.hopPhase = hopPhase
            a.yaw = yaw
            a.targetX = targetX; a.targetZ = targetZ
            a.stateTimer = stateTimer
            a.packX = packX; a.packZ = packZ
            return a
        }

        private fun dist(x0: Float, z0: Float, x1: Float, z1: Float): Float {
            val dx = x1 - x0
            val dz = z1 - z0
            return sqrt(dx * dx + dz * dz)
        }

        private fun nearest(
            points: List<Pair<Float, Float>>,
            x: Float,
            z: Float
        ): Pair<Float, Float>? {
            var best: Pair<Float, Float>? = null
            var bestD = Float.MAX_VALUE
            for (p in points) {
                val d = dist(x, z, p.first, p.second)
                if (d < bestD) {
                    bestD = d
                    best = p
                }
            }
            return best
        }
    }
}
