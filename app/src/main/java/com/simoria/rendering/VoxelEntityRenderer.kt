package com.simoria.rendering

import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.ParticleSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.world.VoxelMeshBuilder
import com.simoria.world.VoxelTerrainGenerator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Builds and draws miniature voxel entities — villagers (blocky pawns built
 * from small cubes), animals (voxel silhouettes), campfire flames, clouds,
 * and particles.
 *
 * Entity geometry is rebuilt every frame from interpolated sim snapshots.
 * All boxes are appended to one [VoxelMeshBuilder.BoxBatch] so per-frame
 * rebuilds stay cheap despite the higher voxel detail.
 */
class VoxelEntityRenderer {

    // Cloth / fur palettes (muted, Theoria-style)
    private val villagerCloths = arrayOf(
        floatArrayOf(0.62f, 0.42f, 0.34f),
        floatArrayOf(0.36f, 0.48f, 0.58f),
        floatArrayOf(0.55f, 0.52f, 0.38f),
        floatArrayOf(0.48f, 0.36f, 0.48f),
        floatArrayOf(0.42f, 0.55f, 0.42f)
    )

    private val skinColor = floatArrayOf(0.86f, 0.72f, 0.58f)
    private val hairColor = floatArrayOf(0.28f, 0.22f, 0.18f)
    private val legColor = floatArrayOf(0.28f, 0.24f, 0.22f)
    private val emberColor = floatArrayOf(1f, 0.55f, 0.22f)
    private val flameCore = floatArrayOf(1f, 0.82f, 0.45f)

    /**
     * Assemble a full entity batch: villagers + animals + particles + clouds.
     * Returns one merged mesh in island-local space.
     */
    fun buildEntityMesh(
        villagers: List<VillagerSnapshot>,
        animals: List<AnimalSnapshot>,
        particles: List<ParticleSnapshot>,
        clouds: List<CloudQuad>,
        campfires: List<FloatArray>
    ): VoxelMeshBuilder.MeshData {
        val batch = VoxelMeshBuilder.BoxBatch(256)

        villagers.forEach { addVillager(batch, it) }
        animals.forEach { addAnimal(batch, it) }
        campfires.forEach { addCampfireGlow(batch, it[0], it[1], it[2]) }
        clouds.forEach { addCloud(batch, it) }
        particles.forEach { p ->
            if (p.a > 0.02f) addParticle(batch, p)
        }
        return batch.toMesh()
    }

    /** Voxel-built pawn: 2 cubes wide × 5 cubes tall. */
    private fun addVillager(batch: VoxelMeshBuilder.BoxBatch, v: VillagerSnapshot) {
        val cloth = villagerCloths[v.id % villagerCloths.size]
        val clothDark = floatArrayOf(cloth[0] * 0.82f, cloth[1] * 0.82f, cloth[2] * 0.82f)
        val bob = if (v.moving) sin(v.bobPhase) * 0.07f else 0f
        val swing = if (v.moving) sin(v.bobPhase) * 0.14f else 0f
        val baseY = v.y + bob

        val leftX = v.x - VOX_HALF
        val rightX = v.x + VOX_HALF
        fun row(j: Int) = baseY + (j + 0.5f) * VOX

        // Legs (row 0)
        batch.addBox(leftX, row(0), v.z + swing, 0.4f, VOX, 0.4f, legColor)
        batch.addBox(rightX, row(0), v.z - swing, 0.4f, VOX, 0.4f, legColor)

        // Tunic body (rows 1–2)
        for (j in 1..2) {
            batch.addBox(leftX, row(j), v.z, VOX, VOX, 0.44f, cloth)
            batch.addBox(rightX, row(j), v.z, VOX, VOX, 0.44f, cloth)
        }

        // Arms outside the body
        val armX = VOX * 1.5f
        batch.addBox(v.x - armX, row(2) + swing * 0.4f, v.z, 0.38f, VOX, 0.38f, clothDark)
        batch.addBox(v.x + armX, row(2) - swing * 0.4f, v.z, 0.38f, VOX, 0.38f, clothDark)

        // Head (row 3)
        batch.addBox(leftX, row(3), v.z, VOX, VOX, 0.46f, skinColor)
        batch.addBox(rightX, row(3), v.z, VOX, VOX, 0.46f, skinColor)

        // Hair cap (row 4)
        batch.addBox(leftX, row(4), v.z, 0.52f, VOX, 0.5f, hairColor)
        batch.addBox(rightX, row(4), v.z, 0.52f, VOX, 0.5f, hairColor)
    }

    /** Voxel quadruped built from 0.5-unit cubes along the yaw direction. */
    private fun addAnimal(batch: VoxelMeshBuilder.BoxBatch, a: AnimalSnapshot) {
        val hop = if (a.moving) abs(sin(a.hopPhase)) * 0.1f else 0f
        val baseY = a.y + hop

        val body: FloatArray
        val leg: FloatArray
        val head: FloatArray
        val lengthCols: Int
        val bodyRows: Int
        val legRows: Int

        when (a.kind) {
            AnimalKind.SHEEP -> {
                body = floatArrayOf(0.92f, 0.90f, 0.84f)
                leg = floatArrayOf(0.45f, 0.40f, 0.36f)
                head = floatArrayOf(0.55f, 0.50f, 0.46f)
                lengthCols = 3; bodyRows = 2; legRows = 1
            }
            AnimalKind.DEER -> {
                body = floatArrayOf(0.72f, 0.55f, 0.38f)
                leg = floatArrayOf(0.48f, 0.38f, 0.28f)
                head = floatArrayOf(0.70f, 0.55f, 0.38f)
                lengthCols = 3; bodyRows = 2; legRows = 2
            }
            AnimalKind.WOLF -> {
                body = floatArrayOf(0.42f, 0.44f, 0.48f)
                leg = floatArrayOf(0.28f, 0.30f, 0.34f)
                head = floatArrayOf(0.38f, 0.40f, 0.44f)
                lengthCols = 3; bodyRows = 2; legRows = 1
            }
            AnimalKind.FOX -> {
                body = floatArrayOf(0.72f, 0.38f, 0.28f)
                leg = floatArrayOf(0.35f, 0.24f, 0.20f)
                head = floatArrayOf(0.78f, 0.42f, 0.30f)
                lengthCols = 2; bodyRows = 1; legRows = 1
            }
            AnimalKind.RABBIT -> {
                body = floatArrayOf(0.80f, 0.72f, 0.62f)
                leg = floatArrayOf(0.52f, 0.44f, 0.36f)
                head = floatArrayOf(0.84f, 0.76f, 0.66f)
                lengthCols = 2; bodyRows = 1; legRows = 1
            }
            AnimalKind.CAMEL -> {
                body = floatArrayOf(0.80f, 0.68f, 0.46f)
                leg = floatArrayOf(0.62f, 0.52f, 0.36f)
                head = floatArrayOf(0.76f, 0.64f, 0.44f)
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
                        0.4f, VOX, 0.4f, leg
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
        val ozHead = lengthCols * 0.25f + 0.25f
        val headY = bodyBaseY + bodyRows * VOX - 0.25f
        put(0f, headY, ozHead, VOX, VOX, VOX, head)

        // Tail nub
        put(0f, headY - 0.1f, -ozHead, 0.35f, 0.35f, 0.4f, leg)
    }

    private fun addCampfireGlow(batch: VoxelMeshBuilder.BoxBatch, x: Float, y: Float, z: Float) {
        val s = VoxelTerrainGenerator.RESOLUTION.toFloat()
        val cx = x + s * 0.5f
        val cz = z + s * 0.5f
        val top = y + s * 2f
        batch.addBox(cx, top + 0.35f, cz, 0.5f, 0.35f, 0.5f, emberColor, ao = 1.15f)
        batch.addBox(cx, top + 0.62f, cz, 0.24f, 0.28f, 0.24f, flameCore, ao = 1.2f)
    }

    private fun addCloud(batch: VoxelMeshBuilder.BoxBatch, c: CloudQuad) {
        batch.addBox(
            c.x, c.y, c.z,
            c.scale * 1.8f, c.scale * 0.45f, c.scale * 1.1f,
            floatArrayOf(0.96f, 0.97f, 0.98f, 0.82f),
            ao = 1f
        )
        batch.addBox(
            c.x + c.scale * 0.6f, c.y + c.scale * 0.18f, c.z - c.scale * 0.2f,
            c.scale * 1.1f, c.scale * 0.38f, c.scale * 0.9f,
            floatArrayOf(0.94f, 0.96f, 0.98f, 0.78f)
        )
        batch.addBox(
            c.x - c.scale * 0.55f, c.y + c.scale * 0.12f, c.z + c.scale * 0.15f,
            c.scale * 0.9f, c.scale * 0.35f, c.scale * 0.8f,
            floatArrayOf(0.92f, 0.95f, 0.97f, 0.75f)
        )
    }

    private fun addParticle(batch: VoxelMeshBuilder.BoxBatch, p: ParticleSnapshot) {
        batch.addBox(
            p.x, p.y, p.z,
            p.size, p.size, p.size,
            floatArrayOf(p.r, p.g, p.b, p.a)
        )
    }

    data class CloudQuad(
        val x: Float,
        val y: Float,
        val z: Float,
        val scale: Float
    )

    companion object {
        /** Entity voxel size in world units (half of a terrain block). */
        private const val VOX = 0.5f
        private const val VOX_HALF = VOX * 0.5f
    }
}
