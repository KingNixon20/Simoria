package com.simoria.rendering

import com.simoria.math.Vec3
import com.simoria.simulation.EcosystemSimulation
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.ParticleSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.world.VoxelMeshBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Builds miniature voxel entities — villagers (blocky pawns built from small
 * cubes), animals (voxel silhouettes), campfire flames and particles — plus
 * the separate soft cloud-puff mesh.
 *
 * Entity geometry is rebuilt from interpolated sim snapshots into one reused
 * [VoxelMeshBuilder.BoxBatch] (no per-box / per-palette allocations). Supports
 * a coarse LOD mode and a camera-distance cull for distant entities.
 */
class VoxelEntityRenderer {

    // Cloth / fur palettes (warm, sunlit earthen tones) + precomputed shading.
    private val villagerCloths = arrayOf(
        floatArrayOf(0.78f, 0.46f, 0.32f),
        floatArrayOf(0.34f, 0.52f, 0.68f),
        floatArrayOf(0.72f, 0.64f, 0.38f),
        floatArrayOf(0.58f, 0.40f, 0.56f),
        floatArrayOf(0.40f, 0.62f, 0.44f)
    )
    private val villagerClothsDark = Array(villagerCloths.size) { i ->
        val c = villagerCloths[i]
        floatArrayOf(c[0] * 0.82f, c[1] * 0.82f, c[2] * 0.82f)
    }

    private val skinColor = floatArrayOf(0.92f, 0.76f, 0.60f)
    private val hairColor = floatArrayOf(0.30f, 0.22f, 0.16f)
    private val legColor = floatArrayOf(0.32f, 0.26f, 0.22f)
    private val emberColor = floatArrayOf(1f, 0.58f, 0.22f)
    private val flameCore = floatArrayOf(1f, 0.86f, 0.48f)

    // Precomputed animal palettes + proportions per AnimalKind ordinal:
    // DEER, SHEEP, WOLF, FOX, RABBIT, CAMEL, CHICKEN, COW, PIG.
    private val animalBody = arrayOf(
        floatArrayOf(0.78f, 0.58f, 0.38f), // DEER
        floatArrayOf(0.94f, 0.92f, 0.86f), // SHEEP
        floatArrayOf(0.44f, 0.46f, 0.52f), // WOLF
        floatArrayOf(0.80f, 0.42f, 0.28f), // FOX
        floatArrayOf(0.84f, 0.76f, 0.64f), // RABBIT
        floatArrayOf(0.84f, 0.70f, 0.46f), // CAMEL
        floatArrayOf(0.95f, 0.92f, 0.84f), // CHICKEN
        floatArrayOf(0.93f, 0.91f, 0.87f), // COW
        floatArrayOf(0.93f, 0.66f, 0.67f)  // PIG
    )
    private val animalLeg = arrayOf(
        floatArrayOf(0.50f, 0.38f, 0.28f),
        floatArrayOf(0.45f, 0.40f, 0.36f),
        floatArrayOf(0.28f, 0.30f, 0.34f),
        floatArrayOf(0.36f, 0.24f, 0.20f),
        floatArrayOf(0.52f, 0.44f, 0.36f),
        floatArrayOf(0.64f, 0.52f, 0.36f),
        floatArrayOf(0.86f, 0.56f, 0.22f), // CHICKEN legs/beak
        floatArrayOf(0.24f, 0.23f, 0.23f), // COW hooves
        floatArrayOf(0.78f, 0.52f, 0.54f)  // PIG trotters
    )
    private val animalHead = arrayOf(
        floatArrayOf(0.75f, 0.58f, 0.38f),
        floatArrayOf(0.55f, 0.50f, 0.46f),
        floatArrayOf(0.40f, 0.42f, 0.46f),
        floatArrayOf(0.84f, 0.46f, 0.30f),
        floatArrayOf(0.88f, 0.80f, 0.68f),
        floatArrayOf(0.80f, 0.66f, 0.44f),
        floatArrayOf(0.90f, 0.34f, 0.26f), // CHICKEN comb
        floatArrayOf(0.34f, 0.31f, 0.30f), // COW head
        floatArrayOf(0.96f, 0.72f, 0.72f)  // PIG snout
    )
    private val animalLengthCols = intArrayOf(3, 3, 3, 2, 2, 4, 2, 4, 3)
    private val animalBodyRows = intArrayOf(2, 2, 2, 1, 1, 2, 1, 2, 2)
    private val animalLegRows = intArrayOf(2, 1, 1, 1, 1, 3, 1, 2, 1)
    private val animalScale = floatArrayOf(1f, 1f, 1f, 1f, 1f, 1f, 0.62f, 1.12f, 0.9f)

    // Reused box batches — avoid a ~250 KB FloatArray allocation per rebuild.
    private val entityBatch = VoxelMeshBuilder.BoxBatch(256)
    private val cloudBatch = VoxelMeshBuilder.BoxBatch(64)

    /**
     * Assemble the opaque entity batch: villagers + animals + campfire
     * flames + particles. Entities beyond [maxDist] (from the island-local
     * camera position) are culled; [coarse] uses simplified silhouettes.
     */
    fun buildEntityMesh(
        villagers: List<VillagerSnapshot>,
        animals: List<AnimalSnapshot>,
        particles: List<ParticleSnapshot>,
        campfires: List<Vec3>,
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDist: Float,
        coarse: Boolean
    ): VoxelMeshBuilder.MeshData {
        val batch = entityBatch
        batch.reset()
        val maxDist2 = maxDist * maxDist

        for (i in 0 until villagers.size) {
            val v = villagers[i]
            val dx = v.x - camX
            val dy = v.y - camY
            val dz = v.z - camZ
            if (dx * dx + dy * dy + dz * dz > maxDist2) continue
            addVillager(batch, v, coarse)
        }
        for (i in 0 until animals.size) {
            val a = animals[i]
            val dx = a.x - camX
            val dy = a.y - camY
            val dz = a.z - camZ
            if (dx * dx + dy * dy + dz * dz > maxDist2) continue
            addAnimal(batch, a, coarse)
        }
        for (i in 0 until campfires.size) {
            val c = campfires[i]
            val dx = c.x - camX
            val dz = c.z - camZ
            if (dx * dx + dz * dz > maxDist2) continue
            addCampfireGlow(batch, c.x, c.y, c.z)
        }
        val particleScale = if (coarse) 1.15f else 1f
        for (i in 0 until particles.size) {
            val p = particles[i]
            if (p.a <= 0.02f) continue
            val dx = p.x - camX
            val dy = p.y - camY
            val dz = p.z - camZ
            if (dx * dx + dy * dy + dz * dz > maxDist2) continue
            addParticle(batch, p, particleScale)
        }
        return batch.toMesh()
    }

    /** Soft low-poly cloud puffs, read directly from the simulation. */
    fun buildCloudMesh(sim: EcosystemSimulation): VoxelMeshBuilder.MeshData {
        val batch = cloudBatch
        batch.reset()
        val n = sim.cloudCount
        for (i in 0 until n) {
            val c = sim.cloudAt(i)
            addCloud(batch, c.x, c.y, c.z, c.scale, c.seed)
        }
        return batch.toMesh()
    }

    /** Voxel-built pawn: 2 cubes wide × 5 cubes tall (coarse drops arms/hair). */
    private fun addVillager(batch: VoxelMeshBuilder.BoxBatch, v: VillagerSnapshot, coarse: Boolean) {
        val clothIdx = v.id % villagerCloths.size
        val cloth = villagerCloths[clothIdx]
        val clothDark = villagerClothsDark[clothIdx]
        val bob = if (v.moving) sin(v.bobPhase) * 0.42f else 0f
        val swing = if (v.moving) sin(v.bobPhase) * 0.84f else 0f
        val baseY = v.y + bob

        val leftX = v.x - VOX_HALF
        val rightX = v.x + VOX_HALF
        val row0 = baseY + 0.5f * VOX
        val row1 = baseY + 1.5f * VOX
        val row2 = baseY + 2.5f * VOX
        val row3 = baseY + 3.5f * VOX
        val row4 = baseY + 4.5f * VOX

        // Legs (row 0)
        batch.addBox(leftX, row0, v.z + swing, 2.4f, VOX, 2.4f, legColor)
        batch.addBox(rightX, row0, v.z - swing, 2.4f, VOX, 2.4f, legColor)

        // Tunic body (rows 1–2)
        batch.addBox(leftX, row1, v.z, VOX, VOX, 2.64f, cloth)
        batch.addBox(rightX, row1, v.z, VOX, VOX, 2.64f, cloth)
        batch.addBox(leftX, row2, v.z, VOX, VOX, 2.64f, cloth)
        batch.addBox(rightX, row2, v.z, VOX, VOX, 2.64f, cloth)

        if (!coarse) {
            // Arms outside the body
            val armX = VOX * 1.5f
            batch.addBox(v.x - armX, row2 + swing * 0.4f, v.z, 2.28f, VOX, 2.28f, clothDark)
            batch.addBox(v.x + armX, row2 - swing * 0.4f, v.z, 2.28f, VOX, 2.28f, clothDark)
        }

        // Head (row 3)
        batch.addBox(leftX, row3, v.z, VOX, VOX, 2.76f, skinColor)
        batch.addBox(rightX, row3, v.z, VOX, VOX, 2.76f, skinColor)

        if (!coarse) {
            // Hair cap (row 4)
            batch.addBox(leftX, row4, v.z, 3.12f, VOX, 3.0f, hairColor)
            batch.addBox(rightX, row4, v.z, 3.12f, VOX, 3.0f, hairColor)
        }
    }

    /** Voxel quadruped built from 0.5-unit cubes along the yaw direction. */
    private fun addAnimal(batch: VoxelMeshBuilder.BoxBatch, a: AnimalSnapshot, coarse: Boolean) {
        val hop = if (a.moving) abs(sin(a.hopPhase)) * 0.6f else 0f
        val baseY = a.y + hop

        val k = a.kind.ordinal
        val body = animalBody[k]
        val leg = animalLeg[k]
        val head = animalHead[k]
        val lengthCols = animalLengthCols[k]
        val bodyRows = animalBodyRows[k]
        val legRows = animalLegRows[k]

        val yawRad = a.yaw * PI.toFloat() / 180f
        val fx = sin(yawRad)
        val fz = cos(yawRad)
        val rx = fz
        val rz = -fx

        // Juveniles scale down uniformly around their feet as they grow.
        val g = if (a.kind.isFarm) a.growth.coerceIn(0.45f, 1f) else 1f
        val sc = animalScale[k] * g

        val widthCols = 2
        val halfW = (widthCols - 1) * 0.5f * VOX
        val bodyBaseY = legRows * VOX
        fun put(ox: Float, oy: Float, oz: Float, sx: Float, sy: Float, sz: Float, color: FloatArray) {
            val lox = ox * sc
            val loz = oz * sc
            batch.addBox(
                a.x + rx * lox + fx * loz,
                baseY + oy * sc,
                a.z + rz * lox + fz * loz,
                sx * sc, sy * sc, sz * sc, color
            )
        }

        // Legs (four corners, one cube column per leg row)
        if (!coarse) {
            val legZ = (lengthCols - 1) * 0.5f * VOX
            for (sxi in 0..1) {
                val sx = if (sxi == 0) -1f else 1f
                for (szi in 0..1) {
                    val sz = if (szi == 0) -1f else 1f
                    val ox = sx * halfW
                    val oz = sz * legZ
                    for (j in 0 until legRows) {
                        val oy = (j + 0.5f) * VOX
                        put(ox, oy, oz, 2.4f, VOX, 2.4f, leg)
                    }
                }
            }
        }

        // Body block
        for (kk in 0 until lengthCols) {
            val oz = (kk - (lengthCols - 1) * 0.5f) * VOX
            for (i in 0 until widthCols) {
                val ox = (i - (widthCols - 1) * 0.5f) * VOX
                for (j in 0 until bodyRows) {
                    val oy = bodyBaseY + (j + 0.5f) * VOX
                    put(ox, oy, oz, VOX, VOX, VOX, body)
                }
            }
        }

        // Head
        val ozHead = (lengthCols * 0.25f + 0.25f) * 6f
        val headY = bodyBaseY + bodyRows * VOX - 1.5f
        put(0f, headY, ozHead, VOX, VOX, VOX, head)

        if (!coarse) {
            // Tail nub
            put(0f, headY - 0.6f, -ozHead, 2.1f, 2.1f, 2.4f, leg)
        }
    }

    /** Small flame body sitting on top of a campfire block. */
    private fun addCampfireGlow(batch: VoxelMeshBuilder.BoxBatch, x: Float, y: Float, z: Float) {
        val cx = x + 0.5f
        val cz = z + 0.5f
        val base = y + 1.0f
        batch.addBox(cx, base + 1.68f, cz, 3.3f, 3.3f, 3.3f, emberColor, ao = 1.1f)
        batch.addBox(cx, base + 3.96f, cz, 1.68f, 1.92f, 1.68f, flameCore, ao = 1.15f)
    }

    /**
     * White 3D micro-voxel cloud: a lattice of small voxel cubes arranged in
     * overlapping puffs (flat-ish base, domed top, side lobes).
     */
    private fun addCloud(
        batch: VoxelMeshBuilder.BoxBatch,
        cx: Float, cy: Float, cz: Float,
        scale: Float, seed: Float
    ) {
        val vox = scale * 0.20f
        val nx = 11
        val ny = 5
        val nz = 5
        val offTopX = 0.16f * sin(seed * 1.7f)
        val offTopZ = 0.14f * cos(seed * 2.3f)
        val offSide = 0.14f * sin(seed * 0.9f)

        for (iy in 0 until ny) {
            val y = iy / (ny - 1f) * 2f - 1f
            val t = iy / (ny - 1f)
            val cr = 0.88f + 0.11f * t
            val cg = 0.91f + 0.08f * t
            val cb = 0.97f + 0.03f * t
            val wy = cy + (iy - (ny - 1f) * 0.5f) * vox
            for (ix in 0 until nx) {
                val x = ix / (nx - 1f) * 2f - 1f
                val wx = cx + (ix - (nx - 1f) * 0.5f) * vox
                for (iz in 0 until nz) {
                    val z = iz / (nz - 1f) * 2f - 1f
                    val inBase = ellipsoid(x, y, z, 0f, -0.35f, 0f, 0.95f, 0.80f, 0.95f)
                    val inTop = ellipsoid(
                        x, y, z,
                        offTopX - 0.15f, 0.40f, offTopZ,
                        0.55f, 0.75f, 0.55f
                    )
                    val inTop2 = ellipsoid(
                        x, y, z,
                        offTopX + 0.28f, 0.25f, -0.10f,
                        0.45f, 0.62f, 0.50f
                    )
                    val inRight = ellipsoid(
                        x, y, z,
                        0.68f + offSide, -0.12f, 0.12f,
                        0.42f, 0.55f, 0.48f
                    )
                    val inLeft = ellipsoid(
                        x, y, z,
                        -0.68f - offSide, -0.16f, -0.08f,
                        0.45f, 0.52f, 0.50f
                    )
                    if (!inBase && !inTop && !inTop2 && !inRight && !inLeft) continue
                    val wz = cz + (iz - (nz - 1f) * 0.5f) * vox
                    batch.addBox(wx, wy, wz, vox, vox, vox, cr, cg, cb, 1f, 1f)
                }
            }
        }
    }

    private fun ellipsoid(
        x: Float, y: Float, z: Float,
        cx: Float, cy: Float, cz: Float,
        rx: Float, ry: Float, rz: Float
    ): Boolean {
        val dx = (x - cx) / rx
        val dy = (y - cy) / ry
        val dz = (z - cz) / rz
        return dx * dx + dy * dy + dz * dz <= 1f
    }

    private fun addParticle(
        batch: VoxelMeshBuilder.BoxBatch,
        p: ParticleSnapshot,
        scale: Float
    ) {
        val s = p.size * scale
        batch.addBox(p.x, p.y, p.z, s, s, s, p.r, p.g, p.b, p.a)
    }

    companion object {
        /** Entity voxel size in world units (half of a terrain block). */
        private const val VOX = 3.0f
        private const val VOX_HALF = VOX * 0.5f
    }
}
