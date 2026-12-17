package com.simoria.rendering

import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.ParticleSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.world.VoxelMeshBuilder

/**
 * Builds and draws miniaturized voxel entities — villagers (board-game pawns),
 * animals (compact silhouettes), campfire blocks, clouds, and particles.
 *
 * Entity geometry is rebuilt every frame from interpolated sim snapshots.
 * Pure mesh assembly — GL upload is handled by the caller / [GLMesh].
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
        var mesh = VoxelMeshBuilder.MeshData(FloatArray(0), IntArray(0), 0)

        villagers.forEach { v ->
            mesh = VoxelMeshBuilder.merge(mesh, buildVillager(v))
        }
        animals.forEach { a ->
            mesh = VoxelMeshBuilder.merge(mesh, buildAnimal(a))
        }
        campfires.forEach { p ->
            mesh = VoxelMeshBuilder.merge(mesh, buildCampfireGlow(p[0], p[1], p[2]))
        }
        clouds.forEach { c ->
            mesh = VoxelMeshBuilder.merge(mesh, buildCloud(c))
        }
        particles.forEach { p ->
            if (p.a > 0.02f) {
                mesh = VoxelMeshBuilder.merge(mesh, buildParticle(p))
            }
        }
        return mesh
    }

    /** Tiny 2–3 block tall pawn: legs, tunic body, head. */
    fun buildVillager(v: VillagerSnapshot): VoxelMeshBuilder.MeshData {
        val cloth = villagerCloths[v.id % villagerCloths.size]
        val bob = if (v.moving) kotlin.math.sin(v.bobPhase) * 0.035f else 0f
        val swing = if (v.moving) kotlin.math.sin(v.bobPhase) * 0.08f else 0f
        val baseY = v.y + bob

        var mesh = VoxelMeshBuilder.MeshData(FloatArray(0), IntArray(0), 0)

        // Legs (0.28 tall)
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x - 0.11f + swing, baseY + 0.14f, v.z,
                0.18f, 0.28f, 0.18f,
                floatArrayOf(0.28f, 0.24f, 0.22f)
            )
        )
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x + 0.11f - swing, baseY + 0.14f, v.z,
                0.18f, 0.28f, 0.18f,
                floatArrayOf(0.28f, 0.24f, 0.22f)
            )
        )

        // Tunic body (0.42)
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x, baseY + 0.48f, v.z,
                0.42f, 0.42f, 0.30f,
                cloth
            )
        )

        // Arms
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x - 0.28f, baseY + 0.48f + swing * 0.4f, v.z,
                0.12f, 0.34f, 0.14f,
                cloth
            )
        )
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x + 0.28f, baseY + 0.48f - swing * 0.4f, v.z,
                0.12f, 0.34f, 0.14f,
                cloth
            )
        )

        // Head
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x, baseY + 0.86f, v.z,
                0.34f, 0.32f, 0.32f,
                skinColor
            )
        )
        // Hair cap
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                v.x, baseY + 1.02f, v.z,
                0.36f, 0.12f, 0.34f,
                hairColor
            )
        )

        return mesh
    }

    /** 3–5 block voxel silhouette depending on kind. */
    fun buildAnimal(a: AnimalSnapshot): VoxelMeshBuilder.MeshData {
        val hop = if (a.moving) kotlin.math.abs(kotlin.math.sin(a.hopPhase)) * 0.05f else 0f
        val baseY = a.y + hop

        val body: FloatArray
        val leg: FloatArray
        val head: FloatArray
        val bodyW: Float
        val bodyH: Float
        val bodyL: Float
        val legH: Float
        val headS: Float

        when (a.kind) {
            AnimalKind.SHEEP -> {
                body = floatArrayOf(0.92f, 0.90f, 0.84f)
                leg = floatArrayOf(0.45f, 0.40f, 0.36f)
                head = floatArrayOf(0.55f, 0.50f, 0.46f)
                bodyW = 0.55f; bodyH = 0.42f; bodyL = 0.70f; legH = 0.28f; headS = 0.28f
            }
            AnimalKind.DEER -> {
                body = floatArrayOf(0.72f, 0.55f, 0.38f)
                leg = floatArrayOf(0.48f, 0.38f, 0.28f)
                head = floatArrayOf(0.70f, 0.55f, 0.38f)
                bodyW = 0.42f; bodyH = 0.40f; bodyL = 0.78f; legH = 0.42f; headS = 0.26f
            }
            AnimalKind.WOLF -> {
                body = floatArrayOf(0.42f, 0.44f, 0.48f)
                leg = floatArrayOf(0.28f, 0.30f, 0.34f)
                head = floatArrayOf(0.38f, 0.40f, 0.44f)
                bodyW = 0.40f; bodyH = 0.36f; bodyL = 0.72f; legH = 0.32f; headS = 0.30f
            }
            AnimalKind.FOX -> {
                body = floatArrayOf(0.72f, 0.38f, 0.28f)
                leg = floatArrayOf(0.35f, 0.24f, 0.20f)
                head = floatArrayOf(0.78f, 0.42f, 0.30f)
                bodyW = 0.34f; bodyH = 0.30f; bodyL = 0.62f; legH = 0.28f; headS = 0.26f
            }
        }

        var mesh = VoxelMeshBuilder.MeshData(FloatArray(0), IntArray(0), 0)

        // Body
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                a.x, baseY + legH + bodyH * 0.5f, a.z,
                bodyW, bodyH, bodyL,
                body
            )
        )

        // Legs
        val lx = bodyW * 0.35f
        val lz = bodyL * 0.32f
        for (sx in intArrayOf(-1, 1)) {
            for (sz in intArrayOf(-1, 1)) {
                mesh = VoxelMeshBuilder.merge(
                    mesh,
                    VoxelMeshBuilder.buildBox(
                        a.x + sx * lx, baseY + legH * 0.5f, a.z + sz * lz,
                        0.14f, legH, 0.14f,
                        leg
                    )
                )
            }
        }

        // Head (facing +Z local — yaw applied by caller matrix, or we offset in +Z)
        val dirX = kotlin.math.sin(a.yaw * Math.PI.toFloat() / 180f)
        val dirZ = kotlin.math.cos(a.yaw * Math.PI.toFloat() / 180f)
        val hx = a.x + dirX * (bodyL * 0.5f + headS * 0.35f)
        val hz = a.z + dirZ * (bodyL * 0.5f + headS * 0.35f)
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                hx, baseY + legH + bodyH * 0.85f, hz,
                headS, headS, headS * 1.1f,
                head
            )
        )

        // Tail nub
        val tx = a.x - dirX * (bodyL * 0.55f)
        val tz = a.z - dirZ * (bodyL * 0.55f)
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                tx, baseY + legH + bodyH * 0.7f, tz,
                0.12f, 0.12f, 0.22f,
                leg
            )
        )

        return mesh
    }

    fun buildCampfireGlow(x: Float, y: Float, z: Float): VoxelMeshBuilder.MeshData {
        return VoxelMeshBuilder.merge(
            VoxelMeshBuilder.buildBox(
                x + 0.5f, y + 0.12f, z + 0.5f,
                0.55f, 0.18f, 0.55f,
                floatArrayOf(0.35f, 0.22f, 0.14f)
            ),
            VoxelMeshBuilder.buildBox(
                x + 0.5f, y + 0.32f, z + 0.5f,
                0.28f, 0.28f, 0.28f,
                floatArrayOf(1f, 0.55f, 0.22f, 1f),
                ao = 1.15f
            )
        )
    }

    fun buildCloud(c: CloudQuad): VoxelMeshBuilder.MeshData {
        var mesh = VoxelMeshBuilder.buildBox(
            c.x, c.y, c.z,
            c.scale * 1.8f, c.scale * 0.45f, c.scale * 1.1f,
            floatArrayOf(0.96f, 0.97f, 0.98f, 0.82f),
            ao = 1f
        )
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                c.x + c.scale * 0.6f, c.y + c.scale * 0.18f, c.z - c.scale * 0.2f,
                c.scale * 1.1f, c.scale * 0.38f, c.scale * 0.9f,
                floatArrayOf(0.94f, 0.96f, 0.98f, 0.78f)
            )
        )
        mesh = VoxelMeshBuilder.merge(
            mesh,
            VoxelMeshBuilder.buildBox(
                c.x - c.scale * 0.55f, c.y + c.scale * 0.12f, c.z + c.scale * 0.15f,
                c.scale * 0.9f, c.scale * 0.35f, c.scale * 0.8f,
                floatArrayOf(0.92f, 0.95f, 0.97f, 0.75f)
            )
        )
        return mesh
    }

    fun buildParticle(p: ParticleSnapshot): VoxelMeshBuilder.MeshData {
        return VoxelMeshBuilder.buildBox(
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
}
