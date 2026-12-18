package com.simoria.simulation

import com.simoria.simulation.SimTypes.ResourceKind
import com.simoria.simulation.SimTypes.ResourceNode
import com.simoria.simulation.SimTypes.VillagerState
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Autonomous survivor: a 2–3 block tall voxel figure that wanders the island,
 * gathers food, chops wood, builds a small camp, rests near the fire, and
 * flees from predators.
 *
 * Pure Kotlin — positions are in voxel world units.
 */
class VillagerAI(
    val id: Int,
    var x: Float,
    var z: Float,
    var y: Float,
    private val rng: RngLite
) {
    var state: VillagerState = VillagerState.WANDER

    var hunger: Float = 0.35f
    var energy: Float = 0.85f
    var health: Float = 1f

    var yaw: Float = rng.nextFloat() * 360f
    var moving: Boolean = false
    var bobPhase: Float = rng.nextFloat() * 6.28f

    var targetX: Float = x
    var targetZ: Float = z

    private var stateTimer: Float = rng.nextFloat() * 2f
    private var gatherTimer: Float = 0f
    private var homeX: Float = x
    private var homeZ: Float = z
    private var preferredWood = 0f

    val isAlive: Boolean get() = health > 0f

    fun update(
        dt: Float,
        worldBounds: Float,
        centerX: Float,
        centerZ: Float,
        resources: List<ResourceNode>,
        villagers: List<VillagerAI>,
        predatorsNearby: Boolean,
        campfireX: Float?,
        campfireZ: Float?,
        onHarvest: (ResourceNode, ResourceKind) -> Unit,
        onPlaceBlock: (x: Int, z: Int) -> Unit
    ) {
        if (!isAlive) return

        hunger = (hunger + dt * 0.018f).coerceAtMost(1f)
        energy = (energy - dt * 0.012f).coerceAtLeast(0f)

        if (hunger > 0.92f) {
            health = (health - dt * 0.04f).coerceAtLeast(0f)
        }
        if (energy < 0.08f && state != VillagerState.REST) {
            state = VillagerState.REST
            stateTimer = 3f + rng.nextFloat() * 3f
        }

        stateTimer -= dt
        gatherTimer -= dt

        // --- State transitions ------------------------------------------
        when (state) {
            VillagerState.FLEE -> {
                if (!predatorsNearby && stateTimer <= 0f) {
                    state = VillagerState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                }
            }
            VillagerState.REST -> {
                if (stateTimer <= 0f && energy > 0.55f) {
                    state = if (hunger > 0.55f) VillagerState.GATHER_FOOD
                    else VillagerState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 4f
                }
            }
            VillagerState.GATHER_FOOD -> {
                if (hunger < 0.25f || stateTimer <= 0f) {
                    state = VillagerState.WANDER
                    stateTimer = 2f + rng.nextFloat() * 3f
                }
            }
            VillagerState.CHOP_WOOD -> {
                if (preferredWood >= 4f || stateTimer <= 0f) {
                    state = VillagerState.BUILD_SHELTER
                    stateTimer = 4f + rng.nextFloat() * 3f
                }
            }
            VillagerState.BUILD_SHELTER -> {
                if (stateTimer <= 0f) {
                    state = VillagerState.REST
                    stateTimer = 2.5f + rng.nextFloat() * 2f
                    if (campfireX != null && campfireZ != null) {
                        homeX = campfireX
                        homeZ = campfireZ
                    }
                }
            }
            VillagerState.WANDER -> {
                if (predatorsNearby) {
                    state = VillagerState.FLEE
                    stateTimer = 2.5f + rng.nextFloat() * 2f
                } else if (hunger > 0.55f) {
                    state = VillagerState.GATHER_FOOD
                    stateTimer = 5f + rng.nextFloat() * 3f
                } else if (stateTimer <= 0f) {
                    val r = rng.nextFloat()
                    state = when {
                        r < 0.28f -> VillagerState.CHOP_WOOD
                        r < 0.42f -> VillagerState.BUILD_SHELTER
                        r < 0.62f -> VillagerState.REST
                        else -> VillagerState.WANDER
                    }
                    stateTimer = 2.5f + rng.nextFloat() * 4f
                    if (state == VillagerState.CHOP_WOOD) preferredWood = 0f
                }
            }
        }

        // --- Goal selection ---------------------------------------------
        when (state) {
            VillagerState.WANDER -> {
                if (!moving || reached(targetX, targetZ)) {
                    pickWanderTarget(centerX, centerZ, worldBounds)
                }
            }
            VillagerState.GATHER_FOOD -> {
                val food = nearestResource(resources, listOf(ResourceKind.BERRY, ResourceKind.CROP))
                if (food != null && food.alive) {
                    targetX = food.x
                    targetZ = food.z
                    if (reached(food.x, food.z, 13.2f)) {
                        if (gatherTimer <= 0f) {
                            onHarvest(food, food.kind)
                            hunger = (hunger - 0.22f).coerceAtLeast(0f)
                            energy = (energy + 0.05f).coerceAtMost(1f)
                            gatherTimer = 0.8f
                        }
                    }
                } else {
                    pickWanderTarget(centerX, centerZ, worldBounds)
                }
            }
            VillagerState.CHOP_WOOD -> {
                val tree = nearestResource(resources, listOf(ResourceKind.TREE))
                if (tree != null && tree.alive) {
                    targetX = tree.x
                    targetZ = tree.z
                    if (reached(tree.x, tree.z, 14.4f)) {
                        if (gatherTimer <= 0f) {
                            onHarvest(tree, ResourceKind.TREE)
                            preferredWood += 1f
                            gatherTimer = 1.1f
                        }
                    }
                } else {
                    pickWanderTarget(centerX, centerZ, worldBounds)
                }
            }
            VillagerState.BUILD_SHELTER -> {
                // Pace around home / campfire and drop a hut block now and then
                val hx = campfireX ?: homeX
                val hz = campfireZ ?: homeZ
                targetX = hx + (rng.nextFloat() - 0.5f) * 36f
                targetZ = hz + (rng.nextFloat() - 0.5f) * 36f
                if (gatherTimer <= 0f && reached(targetX, targetZ, 19.2f)) {
                    val bx = (targetX).toInt()
                    val bz = (targetZ).toInt()
                    onPlaceBlock(bx, bz)
                    gatherTimer = 1.4f
                }
            }
            VillagerState.REST -> {
                if (campfireX != null && campfireZ != null) {
                    targetX = campfireX + (rng.nextFloat() - 0.5f) * 14.4f
                    targetZ = campfireZ + (rng.nextFloat() - 0.5f) * 14.4f
                } else {
                    targetX = homeX
                    targetZ = homeZ
                }
                energy = (energy + dt * 0.07f).coerceAtMost(1f)
                hunger = (hunger + dt * 0.008f).coerceAtMost(1f)
            }
            VillagerState.FLEE -> {
                val dirX = x - centerX
                val dirZ = z - centerZ
                val len = sqrt(dirX * dirX + dirZ * dirZ).coerceAtLeast(0.1f)
                targetX = centerX + (dirX / len) * worldBounds * 0.95f
                targetZ = centerZ + (dirZ / len) * worldBounds * 0.95f
            }
        }

        // --- Movement ----------------------------------------------------
        val speed = when (state) {
            VillagerState.FLEE -> 40.8f
            VillagerState.GATHER_FOOD, VillagerState.CHOP_WOOD -> 25.2f
            VillagerState.REST -> 6.6f
            else -> 18.6f
        }

        val dx = targetX - x
        val dz = targetZ - z
        val dist = sqrt(dx * dx + dz * dz)
        moving = dist > 2.16f

        if (moving) {
            val step = (speed * dt).coerceAtMost(dist)
            x += (dx / dist) * step
            z += (dz / dist) * step
            yaw = (atan2(dz.toDouble(), dx.toDouble()) * 180.0 / Math.PI).toFloat()
            bobPhase += dt * (7.5f + speed * 0.9f)
        } else {
            bobPhase += dt * 1.2f
        }

        // Soft clamp to island
        val ox = x - centerX
        val oz = z - centerZ
        val r = sqrt(ox * ox + oz * oz)
        if (r > worldBounds) {
            x = centerX + ox / r * worldBounds
            z = centerZ + oz / r * worldBounds
        }
    }

    private fun pickWanderTarget(cx: Float, cz: Float, bounds: Float) {
        val ang = rng.nextFloat() * 6.2831855f
        val rad = (0.25f + rng.nextFloat() * 0.7f) * bounds
        targetX = cx + kotlin.math.cos(ang) * rad
        targetZ = cz + kotlin.math.sin(ang) * rad
    }

    private fun nearestResource(
        resources: List<ResourceNode>,
        kinds: List<ResourceKind>
    ): ResourceNode? {
        var best: ResourceNode? = null
        var bestD = Float.MAX_VALUE
        for (r in resources) {
            if (!r.alive || r.kind !in kinds) continue
            val dx = r.x - x
            val dz = r.z - z
            val d = dx * dx + dz * dz
            if (d < bestD) {
                bestD = d
                best = r
            }
        }
        return best
    }

    private fun reached(tx: Float, tz: Float, eps: Float = 0.7f): Boolean {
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
        out.writeFloat(x); out.writeFloat(y); out.writeFloat(z)
        out.writeFloat(yaw)
        out.writeInt(state.ordinal)
        out.writeFloat(hunger); out.writeFloat(energy); out.writeFloat(health)
        out.writeBoolean(moving)
        out.writeFloat(bobPhase)
        out.writeFloat(targetX); out.writeFloat(targetZ)
        out.writeFloat(stateTimer); out.writeFloat(gatherTimer)
        out.writeFloat(homeX); out.writeFloat(homeZ)
        out.writeFloat(preferredWood)
        out.writeLong(rng.exportState())
    }

    companion object {
        fun readState(inp: java.io.DataInputStream, seed: Long): VillagerAI {
            val id = inp.readInt()
            val x = inp.readFloat(); val y = inp.readFloat(); val z = inp.readFloat()
            val yaw = inp.readFloat()
            val stateOrd = inp.readInt()
            val hunger = inp.readFloat(); val energy = inp.readFloat(); val health = inp.readFloat()
            val moving = inp.readBoolean()
            val bobPhase = inp.readFloat()
            val targetX = inp.readFloat(); val targetZ = inp.readFloat()
            val stateTimer = inp.readFloat(); val gatherTimer = inp.readFloat()
            val homeX = inp.readFloat(); val homeZ = inp.readFloat()
            val preferredWood = inp.readFloat()
            val rngState = inp.readLong()
            val rng = RngLite(seed + 5000L + id * 97L)
            rng.importState(rngState)
            val v = VillagerAI(id, x, z, y, rng)
            v.state = VillagerState.entries.getOrElse(stateOrd) { VillagerState.WANDER }
            v.hunger = hunger; v.energy = energy; v.health = health
            v.moving = moving; v.bobPhase = bobPhase
            v.yaw = yaw
            v.targetX = targetX; v.targetZ = targetZ
            v.stateTimer = stateTimer; v.gatherTimer = gatherTimer
            v.homeX = homeX; v.homeZ = homeZ
            v.preferredWood = preferredWood
            return v
        }
    }
}

/** Tiny local RNG so AI does not depend on world package. */
class RngLite(seed: Long) {
    private var state = if (seed == 0L) 0x9E3779B97F4A7C15UL.toLong() else seed

    fun exportState(): Long = state

    fun importState(v: Long) {
        state = if (v == 0L) 0x9E3779B97F4A7C15UL.toLong() else v
    }

    fun nextFloat(): Float {
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        return ((x ushr 40).toInt() and 0xFFFFFF) / 16777216f
    }

    fun nextInt(bound: Int): Int {
        if (bound <= 0) return 0
        return (nextFloat() * bound).toInt().coerceIn(0, bound - 1)
    }
}
