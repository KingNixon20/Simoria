package com.simoria.rendering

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
 * Entity geometry is rebuilt every frame from interpolated sim snapshots.
 * All boxes are appended to one [VoxelMeshBuilder.BoxBatch] so per-frame
 * rebuilds stay cheap. Clouds live in their own mesh so they never enter
 * the shadow pass and can be drawn last with soft alpha.
 */
class VoxelEntityRenderer {

    // Cloth / fur palettes (warm, sunlit earthen tones)
    private val villagerCloths = arrayOf(
        floatArrayOf(0.78f, 0.46f, 0.32f),
        floatArrayOf(0.34f, 0.52f, 0.68f),
        floatArrayOf(0.72f, 0.64f, 0.38f),
        floatArrayOf(0.58f, 0.40f, 0.56f),
        floatArrayOf(0.40f, 0.62f, 0.44f)
    )

    private val skinColor = floatArrayOf(0.92f, 0.76f, 0.60f)
    private val hairColor = floatArrayOf(0.30f, 0.22f, 0.16f)
    private val legColor = floatArrayOf(0.32f, 0.26f, 0.22f)
    private val emberColor = floatArrayOf(1f, 0.58f, 0.22f)
    private val flameCore = floatArrayOf(1f, 0.86f, 0.48f)

    /**
     * Assemble the opaque entity batch: villagers + animals + campfire
     * flames + particles. Returns one merged mesh in island-local space.
     */
    fun buildEntityMesh(
        villagers: List<VillagerSnapshot>,
        animals: List<AnimalSnapshot>,
        particles: List<ParticleSnapshot>,
        campfires: List<com.simoria.math.Vec3>
    ): VoxelMeshBuilder.MeshData {
        val batch = entityBatch
        batch.reset()

        villagers.forEach { addVillager(batch, it) }
        animals.forEach { addAnimal(batch, it) }
        campfires.forEach { addCampfireGlow(batch, it.x, it.y, it.z) }
        particles.forEach { p ->
            if (p.a > 0.02f) addParticle(batch, p)
        }
        return batch.toMesh()
    }

    /** Soft low-poly cloud puffs, drawn after the world with alpha blending. */
    fun buildCloudMesh(clouds: List<CloudPuff>): VoxelMeshBuilder.MeshData {
        val batch = cloudBatch
        batch.reset()
        clouds.forEach { addCloud(batch, it) }
        return batch.toMesh()
    }

    // Reused box batches — avoid a ~250 KB FloatArray allocation per rebuild.
    private val entityBatch = VoxelMeshBuilder.BoxBatch(256)
    private val cloudBatch = VoxelMeshBuilder.BoxBatch(64)

    /** Voxel-built pawn: 2 cubes wide × 5 cubes tall. */
    private fun addVillager(batch: VoxelMeshBuilder.BoxBatch, v: VillagerSnapshot) {
        val cloth = villagerCloths[v.id % villagerCloths.size]
        val clothDark = floatArrayOf(cloth[0] * 0.82f, cloth[1] * 0.82f, cloth[2] * 0.82f)
        val bob = if (v.moving) sin(v.bobPhase) * 0.42f else 0f
        val swing = if (v.moving) sin(v.bobPhase) * 0.84f else 0f
        val baseY = v.y + bob

        val leftX = v.x - VOX_HALF
        val rightX = v.x + VOX_HALF
        fun row(j: Int) = baseY + (j + 0.5f) * VOX

        // Legs (row 0)
        batch.addBox(leftX, row(0), v.z + swing, 2.4f, VOX, 2.4f, legColor)
        batch.addBox(rightX, row(0), v.z - swing, 2.4f, VOX, 2.4f, legColor)

        // Tunic body (rows 1–2)
        for (j in 1..2) {
            batch.addBox(leftX, row(j), v.z, VOX, VOX, 2.64f, cloth)
            batch.addBox(rightX, row(j), v.z, VOX, VOX, 2.64f, cloth)
        }

        // Arms outside the body
        val armX = VOX * 1.5f
        batch.addBox(v.x - armX, row(2) + swing * 0.4f, v.z, 2.28f, VOX, 2.28f, clothDark)
        batch.addBox(v.x + armX, row(2) - swing * 0.4f, v.z, 2.28f, VOX, 2.28f, clothDark)

        // Head (row 3)
        batch.addBox(leftX, row(3), v.z, VOX, VOX, 2.76f, skinColor)
        batch.addBox(rightX, row(3), v.z, VOX, VOX, 2.76f, skinColor)

        // Hair cap (row 4)
        batch.addBox(leftX, row(4), v.z, 3.12f, VOX, 3.0f, hairColor)
        batch.addBox(rightX, row(4), v.z, 3.12f, VOX, 3.0f, hairColor)
    }

    /** Voxel quadruped built from 0.5-unit cubes along the yaw direction. */
    private fun addAnimal(batch: VoxelMeshBuilder.BoxBatch, a: AnimalSnapshot) {
        val hop = if (a.moving) abs(sin(a.hopPhase)) * 0.6f else 0f
        val baseY = a.y + hop

        val body: FloatArray
        val leg: FloatArray
        val head: FloatArray
        val lengthCols: Int
        val bodyRows: Int
        val legRows: Int

        when (a.kind) {
            AnimalKind.SHEEP -> {
                body = floatArrayOf(0.94f, 0.92f, 0.86f)
                leg = floatArrayOf(0.45f, 0.40f, 0.36f)
                head = floatArrayOf(0.55f, 0.50f, 0.46f)
                lengthCols = 3; bodyRows = 2; legRows = 1
            }
            AnimalKind.DEER -> {
                body = floatArrayOf(0.78f, 0.58f, 0.38f)
                leg = floatArrayOf(0.50f, 0.38f, 0.28f)
                head = floatArrayOf(0.75f, 0.58f, 0.38f)
                lengthCols = 3; bodyRows = 2; legRows = 2
            }
            AnimalKind.WOLF -> {
                body = floatArrayOf(0.44f, 0.46f, 0.52f)
                leg = floatArrayOf(0.28f, 0.30f, 0.34f)
                head = floatArrayOf(0.40f, 0.42f, 0.46f)
                lengthCols = 3; bodyRows = 2; legRows = 1
            }
            AnimalKind.FOX -> {
                body = floatArrayOf(0.80f, 0.42f, 0.28f)
                leg = floatArrayOf(0.36f, 0.24f, 0.20f)
                head = floatArrayOf(0.84f, 0.46f, 0.30f)
                lengthCols = 2; bodyRows = 1; legRows = 1
            }
            AnimalKind.RABBIT -> {
                body = floatArrayOf(0.84f, 0.76f, 0.64f)
                leg = floatArrayOf(0.52f, 0.44f, 0.36f)
                head = floatArrayOf(0.88f, 0.80f, 0.68f)
                lengthCols = 2; bodyRows = 1; legRows = 1
            }
            AnimalKind.CAMEL -> {
                body = floatArrayOf(0.84f, 0.70f, 0.46f)
                leg = floatArrayOf(0.64f, 0.52f, 0.36f)
                head = floatArrayOf(0.80f, 0.66f, 0.44f)
                lengthCols = 4; bodyRows = 2; legRows = 3
            }
        }

        val yawRad = a.yaw * PI.toFloat() / 180f
        val fx = sin(yawRad)
        val fz = cos(yawRad)
        // Right vector perpendicular to forward in the XZ plane
        val rx = fz
        val rz = -fx

        val widthCols = 2
        val halfW = (widthCols - 1) * 0.5f * VOX
        val bodyBaseY = legRows * VOX

        fun put(ox: Float, oy: Float, oz: Float, sx: Float, sy: Float, sz: Float, color: FloatArray) {
            batch.addBox(
                a.x + rx * ox + fx * oz,
                baseY + oy,
                a.z + rz * ox + fz * oz,
                sx, sy, sz,
                color
            )
        }

        // Legs (four corners, one cube column per leg row)
        val legZ = (lengthCols - 1) * 0.5f * VOX
        for (sx in intArrayOf(-1, 1)) {
            for (sz in intArrayOf(-1, 1)) {
                for (j in 0 until legRows) {
                    put(
                        sx * halfW, (j + 0.5f) * VOX, sz * legZ,
                        2.4f, VOX, 2.4f, leg
                    )
                }
            }
        }

        // Body block
        for (k in 0 until lengthCols) {
            val oz = (k - (lengthCols - 1) * 0.5f) * VOX
            for (i in 0 until widthCols) {
                val ox = (i - (widthCols - 1) * 0.5f) * VOX
                for (j in 0 until bodyRows) {
                    put(
                        ox, bodyBaseY + (j + 0.5f) * VOX, oz,
                        VOX, VOX, VOX, body
                    )
                }
            }
        }

        // Head
        val ozHead = (lengthCols * 0.25f + 0.25f) * 6f
        val headY = bodyBaseY + bodyRows * VOX - 1.5f
        put(0f, headY, ozHead, VOX, VOX, VOX, head)

        // Tail nub
        put(0f, headY - 0.6f, -ozHead, 2.1f, 2.1f, 2.4f, leg)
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
     * overlapping puffs (flat-ish base, domed top, side lobes). Each voxel is
     * shaded from cool white on the underside to bright white on top.
     */
    private fun addCloud(batch: VoxelMeshBuilder.BoxBatch, c: CloudPuff) {
        val vox = c.scale * 0.20f
        val nx = 11
        val ny = 5
        val nz = 5
        val offTopX = 0.16f * sin(c.seed * 1.7f)
        val offTopZ = 0.14f * cos(c.seed * 2.3f)
        val offSide = 0.14f * sin(c.seed * 0.9f)

        for (iy in 0 until ny) {
            val y = iy / (ny - 1f) * 2f - 1f
            val t = iy / (ny - 1f)
            // Cooler underside, bright white top
            val cr = 0.88f + 0.11f * t
            val cg = 0.91f + 0.08f * t
            val cb = 0.97f + 0.03f * t
            val wy = c.y + (iy - (ny - 1f) * 0.5f) * vox
            for (ix in 0 until nx) {
                val x = ix / (nx - 1f) * 2f - 1f
                val wx = c.x + (ix - (nx - 1f) * 0.5f) * vox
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
                    val wz = c.z + (iz - (nz - 1f) * 0.5f) * vox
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

    private fun addParticle(batch: VoxelMeshBuilder.BoxBatch, p: ParticleSnapshot) {
        batch.addBox(
            p.x, p.y, p.z,
            p.size, p.size, p.size,
            floatArrayOf(p.r, p.g, p.b, p.a)
        )
    }

    data class CloudPuff(
        val x: Float,
        val y: Float,
        val z: Float,
        val scale: Float,
        val seed: Float
    )

    companion object {
        /** Entity voxel size in world units (half of a terrain block). */
        private const val VOX = 3.0f
        private const val VOX_HALF = VOX * 0.5f
    }
}
