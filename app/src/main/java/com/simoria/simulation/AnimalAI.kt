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
        get() = kind.isHerbivore

    var state: AnimalState = if (isHerbivore) AnimalState.GRAZE else AnimalState.WANDER

    var hunger: Float = if (isHerbivore) 0.25f else 0.4f
    var health: Float = 1f
    var yaw: Float = rng.nextFloat() * 360f
    var moving: Boolean = false
    var hopPhase: Float = rng.nextFloat() * 6.28f

    // --- Farm lifecycle state (persisted in save v3) -------------------
    /** Age in simulation seconds. Wild kinds keep 0 (lifecycle disabled). */
    var age: Float = if (kind.isFarm) kind.maturitySeconds else 0f
    /** Remaining gestation/hatching seconds; > 0 means expecting. */
    var gestation: Float = 0f
    /** Seconds until this adult may breed again. */
    var breedCooldown: Float = 0f
    /** Farmstead home anchor (blocks); farm animals roam around it. */
    internal var homeX: Float = x
    internal var homeZ: Float = z
    /** Transient: set when gestation completes; simulation spawns the baby. */
    var birthRequest: Boolean = false

    val isAdult: Boolean
        get() = !kind.isFarm || age >= kind.maturitySeconds
    val isExpecting: Boolean
        get() = gestation > 0f
    /** 0.45 (newborn) → 1.0 (adult) for farm kinds; 1.0 for wild. */
    val growth: Float
        get() = if (!kind.isFarm) 1f else {
            val m = kind.maturitySeconds
            if (m <= 0f) 1f else (0.45f + 0.55f * (age / m).coerceIn(0f, 1f))
        }

    /** Begin gestation on this adult (called by the simulation's matchmaker). */
    fun startGestation() {
        gestation = kind.gestationSeconds
        breedCooldown = kind.breedCooldownSeconds
    }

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
        herdCenterX: Float,
        herdCenterZ: Float,
        herdCount: Int,
        threatGrid: SpatialGrid,
        preyGrid: SpatialGrid,
        animals: List<AnimalAI>
    ) {
        if (!isAlive) return

        hunger = (hunger + dt * (if (isHerbivore) 0.014f else 0.02f)).coerceAtMost(1f)
        stateTimer -= dt

        // --- Farm lifecycle: aging, gestation, old age ------------------
        if (kind.isFarm) {
            age += dt
            if (breedCooldown > 0f) breedCooldown = (breedCooldown - dt).coerceAtLeast(0f)
            if (gestation > 0f) {
                // Expecting mothers eat a little more.
                hunger = (hunger + dt * 0.010f).coerceAtMost(1f)
                gestation -= dt
                if (gestation <= 0f) {
                    gestation = 0f
                    birthRequest = true
                    state = AnimalState.REST
                    stateTimer = 3f + rng.nextFloat() * 2f
                }
            }
            if (age >= kind.lifespanSeconds) {
                health = 0f
                return
            }
        }

        // --- Threat evaluation (grid nearest, allocation-free) ----------
        val threatHandle = threatGrid.nearest(x, z, 150f)
        val hasThreat = threatHandle >= 0
        val threatDist = if (hasThreat) sqrt(threatGrid.bestDist2) else Float.MAX_VALUE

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
                } else if (hasThreat) {
                    val dx = x - threatGrid.bestX
                    val dz = z - threatGrid.bestZ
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
                        if (kind.isFarm) {
                            val hx = (homeX - x).coerceIn(-kFarmStep, kFarmStep)
                            val hz = (homeZ - z).coerceIn(-kFarmStep, kFarmStep)
                            targetX = x + hx * 0.35f + (rng.nextFloat() - 0.5f) * 14.4f
                            targetZ = z + hz * 0.35f + (rng.nextFloat() - 0.5f) * 14.4f
                        } else {
                            targetX = x + (rng.nextFloat() - 0.5f) * 14.4f
                            targetZ = z + (rng.nextFloat() - 0.5f) * 14.4f
                        }
                    }
                }
            }
            AnimalState.WANDER -> {
                if (reached(targetX, targetZ) || stateTimer <= 0f) {
                    if (isHerbivore) {
                        // Loosely follow the precomputed herd centroid; farm
                        // animals stay near their farmstead home instead.
                        if (kind.isFarm) {
                            pickWander(homeX, homeZ, kind.farmRange)
                        } else if (herdCount > 1) {
                            targetX = herdCenterX + (rng.nextFloat() - 0.5f) * 36f
                            targetZ = herdCenterZ + (rng.nextFloat() - 0.5f) * 36f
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

                // Predators hunt when hungry (grid query within 84 units)
                if (!isHerbivore && hunger > 0.45f) {
                    val pi = preyGrid.nearest(x, z, 84f)
                    if (pi >= 0 && pi < animals.size) {
                        val target = animals[pi]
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
                val pi = preyGrid.nearest(x, z, Float.MAX_VALUE)
                val target = if (pi >= 0 && pi < animals.size) animals[pi] else null
                if (target == null || !target.isAlive || stateTimer <= 0f || hunger < 0.15f) {
                    state = AnimalState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                } else {
                    targetX = target.x
                    targetZ = target.z
                    if (dist(x, z, target.x, target.z) < 12.0f) {
                        target.health = (target.health - 0.45f).coerceAtLeast(0f)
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
        val baseSpeed = when (state) {
            AnimalState.FLEE -> when (kind) {
                AnimalKind.RABBIT -> 55.2f
                AnimalKind.CAMEL -> 36.0f
                AnimalKind.CHICKEN -> 30.0f
                else -> if (isHerbivore) 45.6f else 38.4f
            }
            AnimalState.HUNT -> 37.2f
            AnimalState.GRAZE -> 8.4f
            AnimalState.REST -> 2.4f
            AnimalState.WANDER -> when (kind) {
                AnimalKind.RABBIT -> 20.4f
                AnimalKind.CAMEL -> 12.6f
                AnimalKind.CHICKEN -> 12.0f
                AnimalKind.COW -> 13.8f
                else -> if (isHerbivore) 16.2f else 20.4f
            }
        }
        // Juveniles move slower until they grow to adult size.
        val speed = if (kind.isFarm) baseSpeed * (0.55f + 0.45f * growth) else baseSpeed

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
        // Farm animals stay inside a soft home range.
        if (kind.isFarm) {
            val hdx = x - homeX
            val hdz = z - homeZ
            val hr = sqrt(hdx * hdx + hdz * hdz)
            val lim = kind.farmRange * 1.25f
            if (hr > lim) {
                x = homeX + hdx / hr * lim
                z = homeZ + hdz / hr * lim
            }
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
        // v3 lifecycle fields
        out.writeFloat(age)
        out.writeFloat(gestation)
        out.writeFloat(breedCooldown)
        out.writeFloat(homeX)
        out.writeFloat(homeZ)
    }

    companion object {
        private const val kFarmStep = 14.4f

        fun readState(inp: java.io.DataInputStream, seed: Long, version: Int = 3): AnimalAI {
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
            if (version >= 3) {
                a.age = inp.readFloat()
                a.gestation = inp.readFloat()
                a.breedCooldown = inp.readFloat()
                a.homeX = inp.readFloat()
                a.homeZ = inp.readFloat()
            }
            return a
        }

        private fun dist(x0: Float, z0: Float, x1: Float, z1: Float): Float {
            val dx = x1 - x0
            val dz = z1 - z0
            return sqrt(dx * dx + dz * dz)
        }

    }
}
