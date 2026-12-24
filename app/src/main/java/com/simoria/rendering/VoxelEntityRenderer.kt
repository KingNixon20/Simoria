package com.simoria.rendering

import com.simoria.math.Vec3
import com.simoria.simulation.EcosystemSimulation
import com.simoria.simulation.SimTypes.AnimalKind
import com.simoria.simulation.SimTypes.AnimalSnapshot
import com.simoria.simulation.SimTypes.FallingTreeSnapshot
import com.simoria.simulation.SimTypes.ParticleSnapshot
import com.simoria.simulation.SimTypes.VillagerSnapshot
import com.simoria.world.VoxelMeshBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Builds miniature voxel entities — villagers (detailed multi-part figures),
 * animals (species-specific voxel silhouettes), campfire flames and particles
 * — plus the separate soft cloud-puff mesh.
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
        scaleColor(villagerCloths[i], 0.82f)
    }
    private val villagerBelts = Array(villagerCloths.size) { i ->
        scaleColor(villagerCloths[i], 0.48f)
    }

    private val skinColor = floatArrayOf(0.92f, 0.76f, 0.60f)
    private val hairColor = floatArrayOf(0.30f, 0.22f, 0.16f)
    private val legColor = floatArrayOf(0.32f, 0.26f, 0.22f)
    private val shoeColor = floatArrayOf(0.19f, 0.15f, 0.13f)
    private val eyeColor = floatArrayOf(0.07f, 0.06f, 0.06f)
    private val emberColor = floatArrayOf(1f, 0.58f, 0.22f)
    private val flameCore = floatArrayOf(1f, 0.86f, 0.48f)
    private val whiteColor = floatArrayOf(0.95f, 0.94f, 0.90f)
    private val darkColor = floatArrayOf(0.17f, 0.16f, 0.15f)
    private val pinkColor = floatArrayOf(0.94f, 0.68f, 0.68f)
    private val hornColor = floatArrayOf(0.84f, 0.78f, 0.64f)
    private val beakColor = floatArrayOf(0.95f, 0.66f, 0.22f)
    private val combColor = floatArrayOf(0.82f, 0.22f, 0.18f)
    private val greyColor = floatArrayOf(0.55f, 0.55f, 0.57f)
    // Carried physical item palettes (wood logs, food basket, rock, ore).
    private val logColor = floatArrayOf(0.58f, 0.38f, 0.21f)
    private val logEndColor = floatArrayOf(0.74f, 0.56f, 0.34f)
    private val strapColor = floatArrayOf(0.30f, 0.20f, 0.13f)
    private val basketColor = floatArrayOf(0.62f, 0.46f, 0.26f)
    private val appleColor = floatArrayOf(0.82f, 0.24f, 0.20f)
    private val stoneItemColor = floatArrayOf(0.55f, 0.58f, 0.62f)
    private val stoneItemLight = floatArrayOf(0.72f, 0.75f, 0.78f)
    private val oreItemColor = floatArrayOf(0.36f, 0.47f, 0.58f)
    private val oreItemSpark = floatArrayOf(0.80f, 0.66f, 0.34f)
    // Falling-tree palette.
    private val fallTrunkColor = floatArrayOf(0.60f, 0.42f, 0.26f)
    private val fallTrunkDark = floatArrayOf(0.43f, 0.29f, 0.18f)
    private val fallPine = floatArrayOf(0.18f, 0.48f, 0.27f)
    private val fallPineLight = floatArrayOf(0.26f, 0.58f, 0.32f)
    private val fallOlive = floatArrayOf(0.42f, 0.63f, 0.27f)
    private val fallOliveLight = floatArrayOf(0.52f, 0.73f, 0.39f)
    private val fallAmber = floatArrayOf(0.82f, 0.56f, 0.20f)
    private val fallAmberLight = floatArrayOf(0.91f, 0.69f, 0.29f)
    private val fallOak = floatArrayOf(0.25f, 0.54f, 0.24f)
    private val fallOakLight = floatArrayOf(0.40f, 0.67f, 0.30f)
    // Bird palettes — shared, because addBird runs per bird per rebuild and
    // used to allocate these four arrays fresh every time (GC churn).
    private val birdBody = floatArrayOf(0.48f, 0.50f, 0.55f)
    private val birdBodyCoarse = floatArrayOf(0.55f, 0.58f, 0.62f)
    private val birdBodyDark = scaleColor(birdBody, 0.78f)
    private val birdBodyDarkCoarse = scaleColor(birdBodyCoarse, 0.78f)
    private val birdWing = floatArrayOf(0.92f, 0.93f, 0.96f)
    private val birdBeak = floatArrayOf(0.95f, 0.72f, 0.28f)

    // Precomputed animal palettes + proportions per AnimalKind ordinal:
    // DEER, SHEEP, WOLF, FOX, RABBIT, CAMEL, CHICKEN, COW, PIG,
    // EMBER_LIZARD, SNOW_HARE, MARSH_FROG, EGG, DRAGON, DRAGON_VOXEL,
    // DUCK, GOAT.
    private val animalBody = arrayOf(
        floatArrayOf(0.78f, 0.58f, 0.38f), // DEER
        floatArrayOf(0.94f, 0.92f, 0.86f), // SHEEP
        floatArrayOf(0.44f, 0.46f, 0.52f), // WOLF
        floatArrayOf(0.80f, 0.42f, 0.28f), // FOX
        floatArrayOf(0.84f, 0.76f, 0.64f), // RABBIT
        floatArrayOf(0.84f, 0.70f, 0.46f), // CAMEL
        floatArrayOf(0.95f, 0.92f, 0.84f), // CHICKEN
        floatArrayOf(0.93f, 0.91f, 0.87f), // COW
        floatArrayOf(0.93f, 0.66f, 0.67f), // PIG
        floatArrayOf(0.80f, 0.34f, 0.16f), // EMBER_LIZARD (charred orange)
        floatArrayOf(0.93f, 0.95f, 0.98f), // SNOW_HARE
        floatArrayOf(0.36f, 0.62f, 0.32f), // MARSH_FROG
        floatArrayOf(0.96f, 0.93f, 0.84f), // EGG
        floatArrayOf(0.10f, 0.10f, 0.13f), // DRAGON (low-poly black)
        floatArrayOf(0.12f, 0.11f, 0.15f), // DRAGON_VOXEL (micro-voxel black)
        floatArrayOf(0.56f, 0.58f, 0.60f), // DUCK (mallard drake body)
        floatArrayOf(0.87f, 0.83f, 0.74f)  // GOAT (cream coat)
    )
    private val animalBodyDark = Array(animalBody.size) { i -> scaleColor(animalBody[i], 0.74f) }
    private val animalLeg = arrayOf(
        floatArrayOf(0.50f, 0.38f, 0.28f),
        floatArrayOf(0.45f, 0.40f, 0.36f),
        floatArrayOf(0.28f, 0.30f, 0.34f),
        floatArrayOf(0.36f, 0.24f, 0.20f),
        floatArrayOf(0.52f, 0.44f, 0.36f),
        floatArrayOf(0.64f, 0.52f, 0.36f),
        floatArrayOf(0.86f, 0.56f, 0.22f), // CHICKEN legs/beak
        floatArrayOf(0.24f, 0.23f, 0.23f), // COW hooves
        floatArrayOf(0.78f, 0.52f, 0.54f), // PIG trotters
        floatArrayOf(0.34f, 0.20f, 0.16f), // EMBER_LIZARD legs
        floatArrayOf(0.76f, 0.80f, 0.88f), // SNOW_HARE feet
        floatArrayOf(0.26f, 0.46f, 0.26f), // MARSH_FROG legs
        floatArrayOf(0.80f, 0.72f, 0.58f), // EGG shade
        floatArrayOf(0.16f, 0.15f, 0.18f), // DRAGON claws
        floatArrayOf(0.17f, 0.16f, 0.19f), // DRAGON_VOXEL claws
        floatArrayOf(0.94f, 0.62f, 0.16f), // DUCK webbed feet
        floatArrayOf(0.42f, 0.36f, 0.28f)  // GOAT hooves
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
        floatArrayOf(0.96f, 0.72f, 0.72f), // PIG snout
        floatArrayOf(0.96f, 0.54f, 0.20f), // EMBER_LIZARD head
        floatArrayOf(0.98f, 0.99f, 1.00f), // SNOW_HARE head
        floatArrayOf(0.48f, 0.74f, 0.38f), // MARSH_FROG head
        floatArrayOf(0.98f, 0.95f, 0.88f), // EGG shell
        floatArrayOf(0.14f, 0.13f, 0.17f), // DRAGON head
        floatArrayOf(0.15f, 0.14f, 0.18f), // DRAGON_VOXEL head
        floatArrayOf(0.13f, 0.42f, 0.28f), // DUCK glossy green drake head
        floatArrayOf(0.84f, 0.79f, 0.69f)  // GOAT head
    )

    // Fine-unit proportions (multiplied by FINE_UNIT * species scale * growth).
    private val anBodyLen = floatArrayOf(3.6f, 3.4f, 3.8f, 2.8f, 2.0f, 4.8f, 1.8f, 4.8f, 3.5f, 4.4f, 2.2f, 2.0f, 1.0f, 5.6f, 5.6f, 2.6f, 3.3f)
    private val anBodyH = floatArrayOf(1.7f, 2.0f, 1.6f, 1.3f, 1.2f, 1.8f, 1.4f, 2.1f, 1.8f, 1.0f, 1.3f, 1.1f, 1.3f, 2.0f, 2.0f, 1.4f, 1.75f)
    private val anBodyW = floatArrayOf(1.3f, 1.6f, 1.4f, 1.2f, 1.2f, 1.5f, 1.4f, 1.7f, 1.6f, 1.35f, 1.2f, 1.65f, 1.0f, 1.8f, 1.8f, 1.5f, 1.45f)
    private val anLegH = floatArrayOf(2.2f, 1.2f, 1.8f, 1.2f, 0.8f, 3.0f, 1.0f, 1.8f, 1.0f, 0.55f, 0.9f, 0.55f, 0f, 1.9f, 1.9f, 0.7f, 1.7f)
    private val anNeck = floatArrayOf(1.2f, 0.45f, 0.65f, 0.45f, 0.25f, 1.8f, 0.55f, 0.65f, 0.45f, 0.45f, 0.25f, 0.18f, 0f, 1.4f, 1.4f, 0.35f, 0.5f)
    private val animalScale = floatArrayOf(1.15f, 1.05f, 1.05f, 0.95f, 0.85f, 1.10f, 1.15f, 1.20f, 1.00f, 0.95f, 0.85f, 0.82f, 0.72f, 1.45f, 1.45f, 0.92f, 1.05f)

    // Duckling / kid growth palettes: mallard ducklings are fluff-yellow with
    // a juvenile blend on the way to drake grey-green; goat kids keep the
    // cream coat but gain brown spots while small.
    private val ducklingBody = floatArrayOf(0.97f, 0.85f, 0.40f)
    private val ducklingBodyDark = scaleColor(ducklingBody, 0.76f)
    private val ducklingHeadC = floatArrayOf(0.99f, 0.89f, 0.48f)
    private val duckJuvenileBody = floatArrayOf(0.72f, 0.70f, 0.50f)
    private val duckJuvenileBodyDark = scaleColor(duckJuvenileBody, 0.74f)
    private val duckJuvenileHeadC = floatArrayOf(0.55f, 0.65f, 0.44f)
    private val kidSpotC = floatArrayOf(0.55f, 0.44f, 0.32f)
    private val goatFleeceC = floatArrayOf(0.93f, 0.91f, 0.86f)
    private val duckBillC = floatArrayOf(0.96f, 0.72f, 0.20f)
    private val duckSpeculumC = floatArrayOf(0.22f, 0.34f, 0.64f)
    private val duckBreastC = floatArrayOf(0.48f, 0.26f, 0.18f)

    // Reused box batches — avoid a ~250 KB FloatArray allocation per rebuild.
    private val entityBatch = VoxelMeshBuilder.BoxBatch(256)
    private val cloudBatch = VoxelMeshBuilder.BoxBatch(64)
    // Slow/static bucket (campfires + other idle props): re-emitted only
    // when [staticDirty] says so or the visible set/positions change.
    // Otherwise its cached boxes are memcpy'd into [entityBatch], so slow
    // content is not re-derived on every dynamic rebuild — the result is
    // still one MeshData → one GLMesh → one glBufferSubData upload.
    private val staticBatch = VoxelMeshBuilder.BoxBatch(32)
    private var staticKey = Long.MIN_VALUE
    // Reused animal part emitter (single GL thread) — no per-animal lambdas.
    private val partCtx = AnimalPartCtx()

    private class AnimalPartCtx {
        lateinit var batch: VoxelMeshBuilder.BoxBatch
        var ax = 0f; var ay = 0f; var az = 0f
        var fx = 0f; var fz = 0f; var rx = 0f; var rz = 0f
        var u = 1f

        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) {
            val lx = ox * u
            val lz = oz * u
            batch.addBox(
                ax + rx * lx + fx * lz,
                ay + oy * u,
                az + rz * lx + fz * lz,
                sx * u, sy * u, sz * u, color
            )
        }
    }

    /**
     * Assemble the opaque entity batch: villagers + animals + campfire
     * flames + particles. Entities beyond [maxDist] (from the island-local
     * camera position) are culled; [coarse] uses simplified silhouettes.
     *
     * Emission is split into two buckets that share the one returned mesh:
     *  - **static** (campfires / idle props) — re-derived only when
     *    [staticDirty] is set or its visible set/positions change, then
     *    memcpy'd from [staticBatch] on later rebuilds;
     *  - **dynamic** (villagers, animals, trees, birds, particles) —
     *    re-emitted every call because they animate.
     */
    fun buildEntityMesh(
        villagers: List<VillagerSnapshot>,
        animals: List<AnimalSnapshot>,
        fallingTrees: List<FallingTreeSnapshot>,
        particles: List<ParticleSnapshot>,
        campfires: List<Vec3>,
        birds: List<EcosystemSimulation.Bird>,
        camX: Float,
        camY: Float,
        camZ: Float,
        maxDist: Float,
        coarse: Boolean,
        staticDirty: Boolean = false
    ): VoxelMeshBuilder.MeshData {
        val batch = entityBatch
        batch.reset()
        val maxDist2 = maxDist * maxDist

        // --- Static bucket: campfires / idle props ----------------------
        // Key covers the visible set (index + position), so camera motion
        // that changes culling re-derives it while an unchanged set is
        // copied straight through without touching the emitter.
        var key = -0x340d635a7d5f5c6bL
        for (i in campfires.indices) {
            val c = campfires[i]
            val dx = c.x - camX
            val dz = c.z - camZ
            if (dx * dx + dz * dz > maxDist2) continue
            key = (key xor (i.toLong() + 1)) * 0x100000001b3L
            key = (key xor c.x.toRawBits().toLong()) * 0x100000001b3L
            key = (key xor c.y.toRawBits().toLong()) * 0x100000001b3L
            key = (key xor c.z.toRawBits().toLong()) * 0x100000001b3L
        }
        if (staticDirty || key != staticKey) {
            staticBatch.reset()
            for (i in campfires.indices) {
                val c = campfires[i]
                val dx = c.x - camX
                val dz = c.z - camZ
                if (dx * dx + dz * dz > maxDist2) continue
                addCampfireGlow(staticBatch, c.x, c.y, c.z)
            }
            staticKey = key
        }
        batch.appendFrom(staticBatch)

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
        for (i in 0 until fallingTrees.size) {
            val t = fallingTrees[i]
            val dx = t.x - camX
            val dz = t.z - camZ
            if (dx * dx + dz * dz > maxDist2) continue
            addFallingTree(batch, t, coarse)
        }
        for (i in 0 until birds.size) {
            val b = birds[i]
            val dx = b.x - camX
            val dy = b.y - camY
            val dz = b.z - camZ
            if (dx * dx + dy * dy + dz * dz > maxDist2) continue
            addBird(batch, b, coarse)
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
            addCloud(batch, c.x, c.y, c.z, c.scale, c.seed, c.dark)
        }
        return batch.toMesh()
    }

    /**
     * Detailed villager: multi-part mini-voxel figure oriented by yaw, with
     * articulated legs/arms, layered tunic/belt, face and hair. Coarse LOD
     * keeps a simple pawn silhouette without face/hands/hair detail.
     */
    private fun addVillager(batch: VoxelMeshBuilder.BoxBatch, v: VillagerSnapshot, coarse: Boolean) {
        val clothIdx = v.id % villagerCloths.size
        val cloth = villagerCloths[clothIdx]
        val clothDark = villagerClothsDark[clothIdx]
        val belt = villagerBelts[clothIdx]
        val bob = if (v.moving) sin(v.bobPhase) * 0.22f else 0f
        val swing = if (v.moving) sin(v.bobPhase) * 0.34f else 0f
        val baseY = v.y + bob

        val yawRad = v.yaw * PI.toFloat() / 180f
        // Yaw 0 moves along +X; local +Z is the model's face direction, so
        // the forward basis is rotated 90° clockwise from the raw vector.
        val fx = cos(yawRad)
        val fz = sin(yawRad)
        val rx = fz
        val rz = -fx

        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) {
            batch.addBox(
                v.x + rx * ox + fx * oz,
                baseY + oy,
                v.z + rz * ox + fz * oz,
                sx, sy, sz, color
            )
        }

        fun drawCarriedItems() {
            // Wood logs strapped to the back, food basket on the back/belt.
            val logs = minOf(3, v.carryWood)
            if (logs > 0) {
                for (i in 0 until logs) {
                    val ox = -0.30f + i * 0.30f
                    put(ox, 4.15f, -0.86f, 0.52f, 1.15f, 0.50f, logColor)
                    put(ox, 4.78f, -0.86f, 0.42f, 0.22f, 0.42f, logEndColor)
                }
                put(0f, 4.10f, -0.74f, 1.42f, 0.26f, 0.66f, strapColor)
            }
            if (v.carryFood > 0) {
                put(0f, 3.58f, -0.88f, 0.80f, 0.52f, 0.50f, basketColor)
                put(0f, 3.86f, -0.90f, 0.58f, 0.22f, 0.40f, appleColor)
                if (v.carryFood > 1) put(0.30f, 3.78f, -0.86f, 0.28f, 0.26f, 0.34f, appleColor)
            }
            // Rock hauls are cradled in front of the body.
            if (v.carryRock > 0) {
                put(0f, 3.42f, 0.84f, 1.24f, 0.86f, 0.76f, stoneItemColor)
                put(-0.16f, 3.82f, 0.84f, 0.72f, 0.28f, 0.68f, stoneItemLight)
                if (v.carryRock > 2) put(0.76f, 3.16f, 0.70f, 0.52f, 0.48f, 0.52f, stoneItemColor)
            }
            // Ore hauls: blue-grey nuggets with metallic flecks.
            if (v.carryOre > 0) {
                val oz = if (v.carryRock > 0) 0.56f else 0.84f
                val oy = if (v.carryRock > 0) 3.98f else 3.42f
                put(0f, oy, oz, 1.08f, 0.76f, 0.68f, oreItemColor)
                put(-0.14f, oy + 0.24f, oz, 0.44f, 0.22f, 0.42f, oreItemSpark)
                put(0.24f, oy - 0.08f, oz + 0.04f, 0.28f, 0.22f, 0.30f, oreItemSpark)
            }
        }

        if (coarse) {
            // Simplified pawn: legs, tunic, arms, head, hair.
            put(-0.42f, 0.95f, swing, 0.66f, 1.9f, 0.72f, legColor)
            put(0.42f, 0.95f, -swing, 0.66f, 1.9f, 0.72f, legColor)
            put(0f, 3.25f, 0f, 1.75f, 2.5f, 1.05f, cloth)
            put(-1.06f, 3.45f, -swing * 0.6f, 0.55f, 1.7f, 0.62f, clothDark)
            put(1.06f, 3.45f, swing * 0.6f, 0.55f, 1.7f, 0.62f, clothDark)
            put(0f, 5.35f, 0.02f, 1.35f, 1.35f, 1.35f, skinColor)
            put(0f, 6.25f, -0.02f, 1.45f, 0.55f, 1.5f, hairColor)
            drawCarriedItems()
            return
        }

        // --- Legs: hip/thigh, shin, shoe (alternating forward swing) -----
        val legZ = swing
        val legZOpp = -swing
        for (side in 0..1) {
            val sxSign = if (side == 0) -1f else 1f
            val zSwing = if (side == 0) legZ else legZOpp
            val lx = sxSign * 0.44f
            // thigh
            put(lx, 1.55f, zSwing * 0.5f, 0.68f, 1.05f, 0.76f, legColor)
            // shin
            put(lx, 0.66f, zSwing, 0.58f, 0.82f, 0.66f, legColor)
            // shoe (toe forward)
            put(lx, 0.18f, zSwing + 0.12f, 0.66f, 0.36f, 0.96f, shoeColor)
        }

        // --- Torso: tunic hem, belt, chest, shoulders/collar -------------
        put(0f, 2.35f, 0f, 1.82f, 0.62f, 1.04f, clothDark)       // hem
        put(0f, 2.86f, 0f, 1.72f, 0.34f, 0.98f, belt)            // belt
        put(0f, 3.62f, 0f, 1.80f, 1.18f, 1.02f, cloth)           // chest
        put(0f, 4.34f, 0f, 1.98f, 0.38f, 1.10f, clothDark)       // shoulders
        put(0f, 4.70f, 0f, 0.72f, 0.42f, 0.72f, skinColor)       // neck

        // --- Arms: shoulder, upper arm, forearm, hand --------------------
        for (side in 0..1) {
            val sxSign = if (side == 0) -1f else 1f
            val armSwing = if (side == 0) -swing * 0.75f else swing * 0.75f
            val ax = sxSign * 1.13f
            put(ax, 4.18f, armSwing * 0.35f, 0.58f, 0.72f, 0.66f, cloth)
            put(ax, 3.56f, armSwing * 0.75f, 0.52f, 0.78f, 0.58f, clothDark)
            put(ax, 2.98f, armSwing, 0.46f, 0.48f, 0.48f, skinColor)
        }

        // --- Head: skull, face, nose, eyes, ears, hair -------------------
        put(0f, 5.42f, 0f, 1.34f, 1.32f, 1.32f, skinColor)        // skull
        put(-0.70f, 5.34f, 0f, 0.16f, 0.42f, 0.34f, skinColor)    // ear L
        put(0.70f, 5.34f, 0f, 0.16f, 0.42f, 0.34f, skinColor)     // ear R
        put(0f, 5.44f, 0.72f, 0.28f, 0.30f, 0.24f, skinColor)     // nose
        put(-0.30f, 5.72f, 0.67f, 0.20f, 0.20f, 0.10f, eyeColor)  // eye L
        put(0.30f, 5.72f, 0.67f, 0.20f, 0.20f, 0.10f, eyeColor)   // eye R
        put(0f, 5.24f, 0.67f, 0.52f, 0.12f, 0.10f, hairColor)     // brow/mouth shade
        put(0f, 6.26f, -0.02f, 1.46f, 0.56f, 1.50f, hairColor)    // hair cap
        put(0f, 5.98f, 0.68f, 1.30f, 0.34f, 0.16f, hairColor)     // fringe
        put(-0.72f, 5.82f, -0.05f, 0.16f, 0.62f, 1.18f, hairColor) // side hair L
        put(0.72f, 5.82f, -0.05f, 0.16f, 0.62f, 1.18f, hairColor)  // side hair R
        put(0f, 5.62f, -0.68f, 1.30f, 1.05f, 0.16f, hairColor)    // back hair

        drawCarriedItems()
    }

    /**
     * Species-specific voxel animal built from layered fine boxes with yaw
     * orientation, leg animation and growth scaling. Coarse LOD draws a
     * simplified body/head/leg silhouette in the species palette.
     */
    private fun addAnimal(batch: VoxelMeshBuilder.BoxBatch, a: AnimalSnapshot, coarse: Boolean) {
        val hop = if (a.moving) abs(sin(a.hopPhase)) * 0.34f else 0f
        val baseY = a.y + hop

        val k = a.kind.ordinal
        val body = animalBody[k]
        val bodyDark = animalBodyDark[k]
        val leg = animalLeg[k]
        val head = animalHead[k]

        val yawRad = a.yaw * PI.toFloat() / 180f
        val fx = sin(yawRad)
        val fz = cos(yawRad)
        val rx = fz
        val rz = -fx

        val g = if (a.kind.isFarm || a.kind == AnimalKind.EGG) {
            a.growth.coerceIn(0.45f, 1f)
        } else 1f
        val u = FINE_UNIT * animalScale[k] * g
        val ctx = partCtx
        ctx.batch = batch
        ctx.ax = a.x; ctx.ay = baseY; ctx.az = a.z
        ctx.fx = fx; ctx.fz = fz; ctx.rx = rx; ctx.rz = rz
        ctx.u = u
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        if (a.kind == AnimalKind.EGG) {
            addEgg(ctx, body, bodyDark)
            return
        }

        if (coarse) {
            addAnimalCoarse(ctx, k, body, leg, head)
            return
        }

        if (a.kind == AnimalKind.CHICKEN) {
            addChicken(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.COW) {
            addCow(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.PIG) {
            addPig(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.DUCK) {
            addDuck(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.GOAT) {
            addGoat(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.DRAGON) {
            addDragon(ctx, body, bodyDark, leg, head, a)
            return
        }
        if (a.kind == AnimalKind.DRAGON_VOXEL) {
            addDragonVoxel(ctx, body, bodyDark, leg, head, a)
            return
        }

        val len = anBodyLen[k]
        val bh = anBodyH[k]
        val bw = anBodyW[k]
        val legH = anLegH[k]
        val neckLen = anNeck[k]
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f
        val legX = (bw * 0.5f) - 0.32f
        val legZ = frontZ - 0.62f
        val stride = if (a.moving) sin(a.hopPhase) * 0.42f else 0f

        // --- Legs: upper, lower, hoof/foot (diagonal stride) ------------
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            val phase = ((li and 1) xor (li ushr 1)) * 2 - 1 // -1 / +1
            val zOff = stride * phase * 0.5f
            val lx = sxi * legX
            val lz = szi * legZ
            val upperH = legH * 0.56f
            val lowerH = legH * 0.48f
            put(lx, upperH * 0.5f + lowerH, lz + zOff * 0.5f, 0.62f, upperH, 0.70f, leg)
            put(lx, lowerH * 0.5f, lz + zOff, 0.50f, lowerH, 0.56f, leg)
            // hoof/foot accent
            put(lx, 0.18f, lz + zOff + 0.08f, 0.56f, 0.34f, 0.70f, bodyDark)
        }

        // --- Body: main barrel + chest/rump shaping ----------------------
        put(0f, bodyMidY, 0f, bw, bh, len, body)
        put(0f, bodyBase - 0.07f, 0f, bw * 0.88f, 0.34f, len * 0.92f, bodyDark)
        if (k == AnimalKind.SHEEP.ordinal) {
            // Fluffy wool layers.
            put(0f, bodyBase + bh * 0.82f, 0f, bw * 1.12f, bh * 0.42f, len * 1.04f, whiteColor)
            put(0f, bodyBase + bh * 0.35f, 0.02f, bw * 1.06f, bh * 0.30f, len * 0.96f, body)
        }
        if (k == AnimalKind.WOLF.ordinal) {
            put(0f, bodyTopY - 0.05f, -0.2f, bw * 0.62f, 0.26f, len * 0.78f, greyColor)
        }
        if (k == AnimalKind.CAMEL.ordinal) {
            put(0f, bodyTopY + 0.55f, 0.15f, bw * 0.82f, 1.25f, len * 0.42f, body) // hump
            put(0f, bodyTopY + 0.15f, -len * 0.32f, bw * 0.72f, 0.5f, len * 0.28f, bodyDark)
        }
        if (k == AnimalKind.FOX.ordinal) {
            put(0f, bodyBase + 0.02f, 0.1f, bw * 0.86f, 0.30f, len * 0.80f, whiteColor)
        }
        if (k == AnimalKind.RABBIT.ordinal) {
            put(0f, bodyBase + bh * 0.18f, -len * 0.36f, bw * 1.06f, bh * 0.58f, len * 0.46f, bodyDark) // haunch
        }

        // --- Neck + head ------------------------------------------------
        val neckZ = frontZ - 0.25f
        var headY = bodyTopY + neckLen * 0.62f
        var headZ = frontZ + neckLen * 0.42f
        if (neckLen > 0.9f) {
            // Long-necked species (deer/camel): sloped neck stack.
            val steps = 3
            for (i in 0 until steps) {
                val t = i / (steps - 1f).coerceAtLeast(1f)
                put(
                    0f,
                    bodyTopY - 0.1f + neckLen * 0.52f * t,
                    neckZ - 0.1f + (0.35f + neckLen * 0.35f) * t,
                    bw * 0.52f, neckLen * 0.42f, 0.72f, body
                )
            }
            headY = bodyTopY + neckLen * 0.78f
            headZ = neckZ + neckLen * 0.58f
        } else if (neckLen > 0.15f) {
            put(0f, bodyTopY + neckLen * 0.42f, neckZ, bw * 0.56f, neckLen * 0.95f, 0.78f, body)
        }
        val headW = 1.18f
        val headH = 1.12f
        val headL = 1.32f
        put(0f, headY, headZ, headW, headH, headL, head)
        // Snout/muzzle forward
        val muzzleW = when (k) {
            AnimalKind.RABBIT.ordinal -> 0.62f
            else -> 0.78f
        }
        val muzzleColor = when (k) {
            AnimalKind.FOX.ordinal -> whiteColor
            AnimalKind.WOLF.ordinal -> greyColor
            else -> bodyDark
        }
        put(0f, headY - headH * 0.14f, headZ + headL * 0.55f, muzzleW, headH * 0.52f, 0.62f, muzzleColor)
        // Eyes
        val eyeY = headY + headH * 0.20f
        val eyeZ = headZ + headL * 0.42f
        put(-headW * 0.42f, eyeY, eyeZ, 0.18f, 0.18f, 0.14f, eyeColor)
        put(headW * 0.42f, eyeY, eyeZ, 0.18f, 0.18f, 0.14f, eyeColor)

        // --- Species head gear + tail -----------------------------------
        when (a.kind) {
            AnimalKind.SHEEP -> {
                put(-headW * 0.62f, headY + 0.22f, headZ - 0.1f, 0.52f, 0.26f, 0.42f, head)
                put(headW * 0.62f, headY + 0.22f, headZ - 0.1f, 0.52f, 0.26f, 0.42f, head)
                put(0f, bodyTopY + 0.08f, backZ - 0.25f, 0.72f, 0.72f, 0.72f, whiteColor)
            }
            AnimalKind.DEER -> {
                // Antlers branching upward.
                put(-headW * 0.34f, headY + headH * 0.68f, headZ - 0.05f, 0.20f, 0.82f, 0.20f, hornColor)
                put(headW * 0.34f, headY + headH * 0.68f, headZ - 0.05f, 0.20f, 0.82f, 0.20f, hornColor)
                put(-headW * 0.34f - 0.30f, headY + headH * 0.98f, headZ - 0.05f, 0.44f, 0.18f, 0.18f, hornColor)
                put(headW * 0.34f + 0.30f, headY + headH * 0.98f, headZ - 0.05f, 0.44f, 0.18f, 0.18f, hornColor)
                put(-headW * 0.7f, headY + 0.22f, headZ - 0.15f, 0.46f, 0.24f, 0.4f, head)
                put(headW * 0.7f, headY + 0.22f, headZ - 0.15f, 0.46f, 0.24f, 0.4f, head)
                put(0f, bodyMidY + 0.35f, backZ - 0.2f, 0.36f, 0.44f, 0.52f, whiteColor)
            }
            AnimalKind.WOLF -> {
                put(-headW * 0.36f, headY + headH * 0.62f, headZ - 0.08f, 0.34f, 0.52f, 0.22f, bodyDark)
                put(headW * 0.36f, headY + headH * 0.62f, headZ - 0.08f, 0.34f, 0.52f, 0.22f, bodyDark)
                put(0f, bodyMidY + 0.15f, backZ - 0.45f, 0.42f, 0.44f, 0.95f, bodyDark)
                put(0f, bodyMidY - 0.15f, backZ - 0.95f, 0.34f, 0.34f, 0.55f, greyColor)
            }
            AnimalKind.FOX -> {
                put(-headW * 0.36f, headY + headH * 0.62f, headZ - 0.08f, 0.30f, 0.50f, 0.20f, bodyDark)
                put(headW * 0.36f, headY + headH * 0.62f, headZ - 0.08f, 0.30f, 0.50f, 0.20f, bodyDark)
                put(0f, bodyMidY + 0.22f, backZ - 0.45f, 0.46f, 0.48f, 0.95f, bodyDark)
                put(0f, bodyMidY + 0.28f, backZ - 1.05f, 0.34f, 0.34f, 0.42f, whiteColor)
            }
            AnimalKind.RABBIT -> {
                // Tall ears + cotton tail.
                put(-0.26f, headY + headH * 0.85f, headZ - 0.05f, 0.24f, 0.95f, 0.22f, body)
                put(0.26f, headY + headH * 0.85f, headZ - 0.05f, 0.24f, 0.95f, 0.22f, body)
                put(-0.26f, headY + headH * 0.95f, headZ + 0.02f, 0.12f, 0.60f, 0.14f, pinkColor)
                put(0.26f, headY + headH * 0.95f, headZ + 0.02f, 0.12f, 0.60f, 0.14f, pinkColor)
                put(0f, bodyMidY + 0.18f, backZ - 0.30f, 0.52f, 0.52f, 0.52f, whiteColor)
            }
            AnimalKind.CAMEL -> {
                put(-headW * 0.68f, headY + 0.22f, headZ - 0.12f, 0.42f, 0.22f, 0.40f, head)
                put(headW * 0.68f, headY + 0.22f, headZ - 0.12f, 0.42f, 0.22f, 0.40f, head)
                put(0f, bodyMidY + 0.15f, backZ - 0.4f, 0.26f, 0.28f, 0.95f, leg)
                put(0f, bodyMidY - 0.15f, backZ - 0.95f, 0.40f, 0.46f, 0.40f, bodyDark)
            }
            AnimalKind.EMBER_LIZARD -> {
                // Dorsal crest, low head frill and a long tapering tail.
                put(0f, bodyTopY + 0.20f, -len * 0.08f, 0.18f, 0.34f, len * 0.52f, head)
                put(0f, bodyMidY + 0.05f, backZ - 0.42f, 0.60f, 0.42f, 0.85f, bodyDark)
                put(0f, bodyMidY + 0.02f, backZ - 1.12f, 0.42f, 0.32f, 0.68f, body)
                put(0f, bodyMidY - 0.02f, backZ - 1.66f, 0.26f, 0.22f, 0.46f, bodyDark)
                put(-headW * 0.58f, headY + 0.12f, headZ - 0.10f, 0.34f, 0.22f, 0.42f, bodyDark)
                put(headW * 0.58f, headY + 0.12f, headZ - 0.10f, 0.34f, 0.22f, 0.42f, bodyDark)
            }
            AnimalKind.SNOW_HARE -> {
                // Tall frost-tipped ears and a puff tail.
                put(-0.26f, headY + headH * 0.85f, headZ - 0.05f, 0.24f, 1.02f, 0.22f, body)
                put(0.26f, headY + headH * 0.85f, headZ - 0.05f, 0.24f, 1.02f, 0.22f, body)
                put(-0.26f, headY + headH * 0.95f, headZ + 0.02f, 0.12f, 0.66f, 0.14f, greyColor)
                put(0.26f, headY + headH * 0.95f, headZ + 0.02f, 0.12f, 0.66f, 0.14f, greyColor)
                put(0f, bodyMidY + 0.18f, backZ - 0.30f, 0.56f, 0.56f, 0.56f, whiteColor)
                put(-headW * 0.66f, headY + 0.22f, headZ - 0.12f, 0.42f, 0.22f, 0.38f, bodyDark)
                put(headW * 0.66f, headY + 0.22f, headZ - 0.12f, 0.42f, 0.22f, 0.38f, bodyDark)
            }
            AnimalKind.MARSH_FROG -> {
                // Bulging eyes perched on the head, wide mouth, splayed hind legs.
                put(-headW * 0.36f, headY + headH * 0.62f, headZ + 0.14f, 0.38f, 0.38f, 0.38f, head)
                put(headW * 0.36f, headY + headH * 0.62f, headZ + 0.14f, 0.38f, 0.38f, 0.38f, head)
                put(-headW * 0.36f, headY + headH * 0.66f, headZ + 0.30f, 0.18f, 0.18f, 0.12f, eyeColor)
                put(headW * 0.36f, headY + headH * 0.66f, headZ + 0.30f, 0.18f, 0.18f, 0.12f, eyeColor)
                put(0f, headY - headH * 0.22f, headZ + headL * 0.48f, headW * 0.92f, 0.16f, 0.22f, bodyDark)
                put(-legX * 1.45f, legH * 0.42f, -legZ * 0.85f, 0.72f, legH * 0.85f, 1.35f, leg)
                put(legX * 1.45f, legH * 0.42f, -legZ * 0.85f, 0.72f, legH * 0.85f, 1.35f, leg)
            }
            else -> {}
        }
    }

    /** Persistent egg: small warm shell with a shaded base. */
    private fun addEgg(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)
        put(0f, 0.36f, 0f, 0.78f, 0.30f, 0.78f, bodyDark)
        put(0f, 0.72f, 0f, 0.98f, 0.62f, 0.98f, body)
        put(0f, 1.18f, 0f, 0.80f, 0.46f, 0.80f, body)
        put(0f, 1.48f, 0f, 0.48f, 0.28f, 0.48f, body)
    }

    /**
     * Felled tree tipping over: stacked boxes follow the rotating trunk and
     * crown so the tree reads as falling around its base, then vanishes into
     * dropped log blocks when it lands.
     */
    private fun addFallingTree(
        batch: VoxelMeshBuilder.BoxBatch,
        t: FallingTreeSnapshot,
        coarse: Boolean
    ) {
        val progress = t.progress.coerceIn(0f, 1f)
        // Gravity-like acceleration: slow start, fast tip-over.
        val angle = progress * progress * 1.46f
        val sinA = sin(angle)
        val cosA = cos(angle)
        val dirX = cos(t.yaw)
        val dirZ = sin(t.yaw)
        val perpX = -dirZ
        val perpZ = dirX
        val trunkH = t.trunkH.coerceAtLeast(3f)
        val canopyR = t.canopyR.coerceAtLeast(2.5f)

        fun limb(
            h: Float,
            lateral: Float,
            sx: Float,
            sy: Float,
            sz: Float,
            color: FloatArray,
            ao: Float = 1f
        ) {
            val along = sinA * h
            val cx = t.x + dirX * along + perpX * lateral
            val cy = t.y + cosA * h
            val cz = t.z + dirZ * along + perpZ * lateral
            batch.addBox(cx, cy, cz, sx, sy, sz, color, ao)
        }

        val segs = if (coarse) 5 else (trunkH / 2.2f).toInt().coerceIn(5, 26)
        val step = trunkH / segs
        for (i in 0 until segs) {
            val h = (i + 0.5f) * step
            val f = i / segs.toFloat()
            val r = (2.5f - 1.0f * f)
            limb(
                h, 0f,
                r, (step * 1.25f).coerceAtLeast(r), r,
                if (i < 2) fallTrunkDark else fallTrunkColor
            )
        }

        val style = t.style
        val leaf = when (style) {
            0 -> fallPine
            1 -> fallOlive
            2 -> fallAmber
            else -> fallOak
        }
        val leafLight = when (style) {
            0 -> fallPineLight
            1 -> fallOliveLight
            2 -> fallAmberLight
            else -> fallOakLight
        }
        if (style == 0) {
            // Conifer tiers.
            val tiers = if (coarse) 3 else 5
            for (ti in 0 until tiers) {
                val f = ti / (tiers - 1f).coerceAtLeast(1f)
                val h = trunkH * (0.42f + 0.50f * f)
                val r = (canopyR * 0.72f * (1f - 0.55f * f)).coerceAtLeast(2f)
                limb(h, 0f, r * 2f, r * 1.35f, r * 2f, leaf)
                if (!coarse) {
                    limb(h + r * 0.55f, 0f, r * 1.15f, r * 0.85f, r * 1.15f, leafLight)
                }
            }
        } else {
            // Broadleaf crown: central mass + four offset lobes.
            val crownH = trunkH * 0.82f
            limb(crownH, 0f, canopyR * 1.15f, canopyR * 0.92f, canopyR * 1.15f, leaf)
            if (!coarse) {
                val off = canopyR * 0.55f
                limb(crownH + canopyR * 0.16f, off, canopyR * 0.78f, canopyR * 0.64f, canopyR * 0.78f, leafLight)
                limb(crownH + canopyR * 0.10f, -off, canopyR * 0.74f, canopyR * 0.62f, canopyR * 0.74f, leaf)
                limb(crownH - canopyR * 0.18f, off * 0.5f, canopyR * 0.82f, canopyR * 0.66f, canopyR * 0.82f, leafLight)
                limb(trunkH * 0.68f, -off * 0.7f, canopyR * 0.66f, canopyR * 0.54f, canopyR * 0.66f, leaf)
            }
        }
    }

    /** Simplified distant-LOD silhouette shared by all animal species. */
    private fun addAnimalCoarse(
        ctx: AnimalPartCtx,
        k: Int,
        body: FloatArray,
        leg: FloatArray,
        head: FloatArray
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)
        val len = anBodyLen[k]
        val bh = anBodyH[k]
        val bw = anBodyW[k]
        val legH = anLegH[k]
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val frontZ = len * 0.5f
        val legX = (bw * 0.5f) - 0.30f
        val legZ = frontZ - 0.65f
        // Four simple legs.
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            put(sxi * legX, legH * 0.5f, szi * legZ, 0.72f, legH, 0.76f, leg)
        }
        put(0f, bodyMidY, 0f, bw, bh, len, body)
        val headY = bodyBase + bh + anNeck[k] * 0.55f
        val headZ = frontZ + anNeck[k] * 0.35f + 0.30f
        put(0f, headY, headZ, 1.25f, 1.15f, 1.35f, head)
    }

    /** Chicken: plump body, wings, fan tail, beak, comb, wattle, thin legs. */
    private fun addChicken(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)
        val stride = if (a.moving) sin(a.hopPhase) * 0.34f else 0f
        // Two thin legs with feet.
        for (si in 0..1) {
            val sx = if (si == 0) -0.34f else 0.34f
            val z = if (si == 0) stride else -stride
            put(sx, 0.42f, z, 0.20f, 0.84f, 0.20f, leg)
            put(sx, 0.10f, z + 0.10f, 0.34f, 0.16f, 0.62f, leg)
        }
        // Plump layered body.
        put(0f, 1.15f, -0.05f, 1.35f, 1.25f, 1.65f, body)
        put(0f, 0.95f, 0.10f, 1.10f, 0.85f, 1.25f, bodyDark)
        put(0f, 1.55f, -0.25f, 1.05f, 0.52f, 0.95f, body)
        // Wings on both sides.
        put(-0.78f, 1.18f, -0.05f, 0.20f, 0.82f, 1.15f, bodyDark)
        put(0.78f, 1.18f, -0.05f, 0.20f, 0.82f, 1.15f, bodyDark)
        // Fan tail (three stepped feathers).
        put(0f, 1.55f, -1.15f, 0.72f, 0.28f, 0.86f, bodyDark)
        put(-0.28f, 1.72f, -1.35f, 0.34f, 0.24f, 0.72f, body)
        put(0.28f, 1.72f, -1.35f, 0.34f, 0.24f, 0.72f, body)
        // Neck + head.
        put(0f, 2.05f, 0.55f, 0.62f, 0.62f, 0.62f, body)
        put(0f, 2.45f, 0.62f, 0.88f, 0.82f, 0.88f, head)
        // Beak + wattle + comb.
        put(0f, 2.40f, 1.15f, 0.34f, 0.26f, 0.38f, beakColor)
        put(0f, 2.20f, 1.02f, 0.22f, 0.34f, 0.20f, combColor)
        put(0f, 2.94f, 0.60f, 0.24f, 0.34f, 0.56f, combColor)
        // Eyes.
        put(-0.34f, 2.56f, 0.98f, 0.14f, 0.16f, 0.10f, eyeColor)
        put(0.34f, 2.56f, 0.98f, 0.14f, 0.16f, 0.10f, eyeColor)
    }

    /**
     * Cow: heavy barrel body with Holstein patches, broad muzzle, side horns,
     * dewlap, Switch tail and dark hooves. Legs animate on a diagonal stride.
     */
    private fun addCow(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val len = 5.0f
        val bh = 2.3f
        val bw = 1.9f
        val legH = 1.95f
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f
        val legX = (bw * 0.5f) - 0.34f
        val legZ = frontZ - 0.70f
        val stride = if (a.moving) sin(a.hopPhase) * 0.46f else 0f

        // --- Legs: upper, shin, dark hoof --------------------------------
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            val phase = ((li and 1) xor (li ushr 1)) * 2 - 1
            val zOff = stride * phase * 0.5f
            val lx = sxi * legX
            val lz = szi * legZ + zOff * 0.5f
            put(lx, bodyBase - legH * 0.22f, lz, 0.72f, legH * 0.55f, 0.78f, leg)
            put(lx, bodyBase - legH * 0.72f, lz + zOff * 0.35f, 0.58f, legH * 0.48f, 0.64f, leg)
            put(lx, 0.16f, lz + zOff * 0.55f + 0.06f, 0.62f, 0.32f, 0.74f, darkColor)
        }

        // --- Body: deep barrel + shoulder mass + belly -------------------
        put(0f, bodyMidY, 0.05f, bw, bh, len, body)
        put(0f, bodyBase - 0.10f, 0.10f, bw * 0.90f, 0.40f, len * 0.94f, bodyDark)
        // Slight withers / shoulder hump.
        put(0f, bodyTopY + 0.18f, frontZ - 0.95f, bw * 0.78f, 0.42f, 1.35f, body)

        // --- Holstein patches (asymmetric dark blocks) -------------------
        put(bw * 0.46f, bodyMidY + 0.35f, 0.70f, 0.24f, bh * 0.62f, 1.55f, darkColor)
        put(-bw * 0.46f, bodyMidY - 0.15f, -0.90f, 0.24f, bh * 0.68f, 1.70f, darkColor)
        put(0.42f, bodyTopY - 0.15f, -0.45f, 1.15f, 0.28f, 1.45f, darkColor)
        put(-0.55f, bodyMidY + 0.55f, 1.45f, 0.85f, 0.42f, 0.95f, darkColor)
        put(0.20f, bodyBase + 0.35f, -len * 0.30f, 0.72f, 0.55f, 0.95f, darkColor)
        // Pale muzzle-adjacent face patch.
        put(0f, bodyTopY + 0.85f, frontZ + 0.55f, bw * 0.55f, 0.70f, 0.70f, whiteColor)

        // --- Neck + broad head -------------------------------------------
        val neckZ = frontZ - 0.15f
        put(0f, bodyTopY + 0.42f, neckZ, bw * 0.62f, 1.05f, 0.95f, body)
        val headY = bodyTopY + 1.15f
        val headZ = frontZ + 0.85f
        put(0f, headY, headZ, 1.55f, 1.35f, 1.70f, head)
        // Wide pink muzzle + nostrils.
        put(0f, headY - 0.28f, headZ + 1.05f, 1.25f, 0.72f, 0.70f, pinkColor)
        put(-0.28f, headY - 0.22f, headZ + 1.38f, 0.18f, 0.20f, 0.12f, darkColor)
        put(0.28f, headY - 0.22f, headZ + 1.38f, 0.18f, 0.20f, 0.12f, darkColor)
        // Eyes set wide.
        put(-0.68f, headY + 0.28f, headZ + 0.55f, 0.20f, 0.22f, 0.16f, eyeColor)
        put(0.68f, headY + 0.28f, headZ + 0.55f, 0.20f, 0.22f, 0.16f, eyeColor)
        // Soft ears out to the sides.
        put(-1.05f, headY + 0.15f, headZ - 0.15f, 0.55f, 0.28f, 0.55f, bodyDark)
        put(1.05f, headY + 0.15f, headZ - 0.15f, 0.55f, 0.28f, 0.55f, bodyDark)

        // --- Horns: short curved stubs -----------------------------------
        put(-0.55f, headY + 0.78f, headZ - 0.20f, 0.28f, 0.55f, 0.28f, hornColor)
        put(0.55f, headY + 0.78f, headZ - 0.20f, 0.28f, 0.55f, 0.28f, hornColor)
        put(-0.72f, headY + 1.05f, headZ - 0.05f, 0.32f, 0.22f, 0.36f, hornColor)
        put(0.72f, headY + 1.05f, headZ - 0.05f, 0.32f, 0.22f, 0.36f, hornColor)

        // --- Dewlap under the chin ---------------------------------------
        put(0f, bodyTopY + 0.55f, frontZ + 0.35f, 0.55f, 0.65f, 0.45f, bodyDark)

        // --- Tail with switch tuft ---------------------------------------
        put(0f, bodyMidY + 0.55f, backZ - 0.35f, 0.26f, 0.32f, 1.05f, bodyDark)
        put(0f, bodyMidY - 0.05f, backZ - 1.15f, 0.40f, 0.52f, 0.42f, darkColor)

        // --- Udder (stylized, both sexes) --------------------------------
        put(0f, bodyBase - 0.28f, -len * 0.18f, 0.72f, 0.48f, 0.95f, pinkColor)
    }

    /**
     * Pig: round stocky body, floppy ears, disc snout with nostrils, curly
     * tail and trotters. Shorter legs and a lower center of mass than the cow.
     */
    private fun addPig(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val len = 3.6f
        val bh = 1.95f
        val bw = 1.85f
        val legH = 1.05f
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f
        val legX = (bw * 0.5f) - 0.30f
        val legZ = frontZ - 0.55f
        val stride = if (a.moving) sin(a.hopPhase) * 0.36f else 0f

        // --- Short stocky legs + dark trotters ---------------------------
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            val phase = ((li and 1) xor (li ushr 1)) * 2 - 1
            val zOff = stride * phase * 0.5f
            val lx = sxi * legX
            val lz = szi * legZ + zOff * 0.5f
            put(lx, bodyBase - legH * 0.25f, lz, 0.62f, legH * 0.55f, 0.66f, leg)
            put(lx, bodyBase - legH * 0.75f, lz + zOff * 0.4f, 0.52f, legH * 0.50f, 0.58f, leg)
            put(lx, 0.12f, lz + zOff * 0.55f + 0.05f, 0.54f, 0.24f, 0.62f, darkColor)
        }

        // --- Round barrel body + rump + shoulder -------------------------
        put(0f, bodyMidY, 0f, bw, bh, len, body)
        put(0f, bodyBase - 0.08f, 0.05f, bw * 0.92f, 0.36f, len * 0.94f, bodyDark)
        // Fat rump.
        put(0f, bodyMidY + 0.25f, backZ + 0.35f, bw * 1.04f, bh * 0.72f, 1.25f, body)
        // Shoulder ridge.
        put(0f, bodyTopY + 0.10f, frontZ - 0.75f, bw * 0.82f, 0.36f, 1.10f, body)

        // --- Subtle darker patches ---------------------------------------
        put(bw * 0.44f, bodyMidY + 0.20f, 0.35f, 0.20f, bh * 0.45f, 1.10f, bodyDark)
        put(-bw * 0.44f, bodyMidY - 0.10f, -0.55f, 0.20f, bh * 0.50f, 1.20f, bodyDark)

        // --- Neck + big head ---------------------------------------------
        put(0f, bodyTopY + 0.15f, frontZ + 0.15f, bw * 0.68f, 0.85f, 0.75f, body)
        val headY = bodyTopY + 0.55f
        val headZ = frontZ + 0.85f
        put(0f, headY, headZ, 1.65f, 1.45f, 1.45f, head)

        // --- Disc snout + nostrils ---------------------------------------
        put(0f, headY - 0.25f, headZ + 0.95f, 1.05f, 0.78f, 0.45f, pinkColor)
        put(-0.24f, headY - 0.22f, headZ + 1.22f, 0.18f, 0.24f, 0.14f, darkColor)
        put(0.24f, headY - 0.22f, headZ + 1.22f, 0.18f, 0.24f, 0.14f, darkColor)
        // Snout rim highlight.
        put(0f, headY - 0.55f, headZ + 0.95f, 0.85f, 0.16f, 0.40f, bodyDark)

        // --- Eyes (small, set high) --------------------------------------
        put(-0.52f, headY + 0.32f, headZ + 0.55f, 0.18f, 0.18f, 0.14f, eyeColor)
        put(0.52f, headY + 0.32f, headZ + 0.55f, 0.18f, 0.18f, 0.14f, eyeColor)

        // --- Floppy ears that hang forward -------------------------------
        put(-0.95f, headY + 0.55f, headZ + 0.15f, 0.58f, 0.55f, 0.42f, bodyDark)
        put(-1.05f, headY + 0.20f, headZ + 0.35f, 0.52f, 0.42f, 0.38f, bodyDark)
        put(0.95f, headY + 0.55f, headZ + 0.15f, 0.58f, 0.55f, 0.42f, bodyDark)
        put(1.05f, headY + 0.20f, headZ + 0.35f, 0.52f, 0.42f, 0.38f, bodyDark)

        // --- Curly tail (stepped spiral) ---------------------------------
        put(0f, bodyMidY + 0.55f, backZ - 0.30f, 0.24f, 0.26f, 0.55f, leg)
        put(0.20f, bodyMidY + 0.78f, backZ - 0.55f, 0.28f, 0.24f, 0.34f, leg)
        put(0.05f, bodyMidY + 0.95f, backZ - 0.72f, 0.30f, 0.22f, 0.28f, leg)
        put(-0.15f, bodyMidY + 0.88f, backZ - 0.88f, 0.26f, 0.22f, 0.26f, leg)
    }

    /**
     * Mallard drake: plump low-slung body, folded wings with a blue
     * speculum bar, upturned wedge tail, glossy green head with a white
     * neck ring, and a flat orange bill on webbed feet. Ducklings fluff
     * into big-headed yellow balls on stubby legs — growth morphs the
     * proportions and blends the palette through a juvenile stage.
     */
    private fun addDuck(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val g = a.growth.coerceIn(0.45f, 1f)
        // baby: 1 at hatch → 0 at adulthood (growth runs 0.45 → 1).
        val baby = 1f - ((g - 0.45f) / 0.55f).coerceIn(0f, 1f)
        val stride = if (a.moving) sin(a.hopPhase) * 0.30f else 0f

        // Morphing proportions: ducklings are rounder, shorter-legged and
        // big-headed; the drake's wedge tail only grows in with age.
        val legH = 0.66f - baby * 0.34f
        val len = 2.55f - baby * 0.60f
        val bh = 1.35f - baby * 0.22f
        val bw = 1.55f - baby * 0.20f
        val headS = 0.92f + baby * 0.55f
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f

        // Palette stages: drake → juvenile grey-yellow → duckling fluff.
        val bodyC = when {
            baby >= 0.66f -> ducklingBody
            baby >= 0.33f -> duckJuvenileBody
            else -> body
        }
        val bodyDC = when {
            baby >= 0.66f -> ducklingBodyDark
            baby >= 0.33f -> duckJuvenileBodyDark
            else -> bodyDark
        }
        val headC = when {
            baby >= 0.66f -> ducklingHeadC
            baby >= 0.33f -> duckJuvenileHeadC
            else -> head
        }

        // --- Legs + webbed feet ------------------------------------------
        for (si in 0..1) {
            val sx = if (si == 0) -0.30f else 0.30f
            val z = if (si == 0) stride else -stride
            put(sx, legH * 0.5f, z, 0.16f, legH, 0.16f, leg)
            put(sx, 0.055f, z + 0.14f, 0.36f, 0.10f, 0.54f, leg)
        }

        // --- Body: plump oval with soft belly ----------------------------
        put(0f, bodyMidY, -0.05f, bw, bh, len, bodyC)
        put(0f, bodyBase + bh * 0.16f, 0.10f, bw * 0.90f, bh * 0.45f, len * 0.78f, bodyDC)
        if (baby < 0.33f) {
            // Drake's chestnut breast — fades as the duckling grows.
            put(0f, bodyMidY + 0.10f, frontZ - 0.45f, bw * 0.78f, bh * 0.62f, 0.60f, duckBreastC)
            // White neck ring.
            put(0f, bodyTopY + 0.10f, frontZ - 0.15f, bw * 0.62f, 0.26f, 0.42f, whiteColor)
        }

        // --- Folded wings + speculum bar ---------------------------------
        for (s in intArrayOf(-1, 1)) {
            put(s * bw * 0.52f, bodyMidY + 0.12f, -0.15f, 0.16f, bh * 0.78f, len * 0.60f, bodyDC)
            if (baby < 0.5f) {
                put(
                    s * bw * 0.55f, bodyMidY + 0.02f, -0.45f,
                    0.14f, bh * 0.34f, len * 0.30f, duckSpeculumC
                )
            }
        }

        // --- Upturned wedge tail (adults; ducklings keep a nub) ----------
        val tailLen = 0.75f * (1f - baby * 0.85f)
        if (tailLen > 0.14f) {
            put(0f, bodyTopY - 0.10f, backZ - tailLen * 0.35f, bw * 0.55f, 0.34f, tailLen, bodyC)
            if (baby < 0.33f) {
                put(
                    0f, bodyTopY + 0.14f, backZ - tailLen * 0.85f,
                    bw * 0.34f, 0.26f, tailLen * 0.55f, whiteColor
                )
            }
        } else {
            put(0f, bodyTopY - 0.15f, backZ - 0.18f, 0.42f, 0.30f, 0.40f, bodyC)
        }

        // --- Neck + head --------------------------------------------------
        val neckY = bodyTopY + 0.28f + baby * 0.10f
        put(0f, neckY, frontZ - 0.10f, 0.62f * headS, 0.62f, 0.60f, bodyC)
        val headY = bodyTopY + 0.62f * headS
        val headZ = frontZ + 0.42f * headS
        put(0f, headY, headZ, 1.00f * headS, 0.94f * headS, 1.02f * headS, headC)

        // Flat bill (nubby on ducklings).
        val billW = 0.64f * headS * (1f - baby * 0.25f)
        val billL = 0.56f * headS * (1f - baby * 0.35f)
        put(0f, headY - 0.16f * headS, headZ + 0.58f * headS, billW, 0.22f * headS, billL, duckBillC)

        // Eyes (proportionally bigger on ducklings).
        val eyeS = 0.13f + baby * 0.05f
        put(-0.36f * headS, headY + 0.16f * headS, headZ + 0.34f * headS,
            eyeS, eyeS * 1.1f, eyeS * 0.8f, eyeColor)
        put(0.36f * headS, headY + 0.16f * headS, headZ + 0.34f * headS,
            eyeS, eyeS * 1.1f, eyeS * 0.8f, eyeColor)
    }

    /**
     * Goat: sturdy cream coat under a shaggy fleece topline, short swept-back
     * horns, floppy ears, chin beard and dark hooves. Kids carry brown spots
     * and bud horns while small — growth morphs legs, head and gear in.
     */
    private fun addGoat(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val g = a.growth.coerceIn(0.45f, 1f)
        // baby: 1 at birth → 0 at adulthood (growth runs 0.45 → 1).
        val baby = 1f - ((g - 0.45f) / 0.55f).coerceIn(0f, 1f)
        val stride = if (a.moving) sin(a.hopPhase) * 0.40f else 0f

        // Morphing proportions: kids are leggy-stubborn — short legs, big
        // head, no beard and only horn buds until they grow up.
        val legH = 1.75f - baby * 0.60f
        val len = 3.30f - baby * 0.55f
        val bh = 1.75f - baby * 0.28f
        val bw = 1.45f - baby * 0.12f
        val headS = 0.95f + baby * 0.42f
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f
        val legX = (bw * 0.5f) - 0.26f
        val legZ = frontZ - 0.62f

        // --- Legs: upper, shin, dark hoof (diagonal stride) --------------
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            val phase = ((li and 1) xor (li ushr 1)) * 2 - 1
            val zOff = stride * phase * 0.5f
            val lx = sxi * legX
            val lz = szi * legZ + zOff * 0.5f
            put(lx, bodyBase - legH * 0.25f, lz, 0.56f, legH * 0.52f, 0.62f, body)
            put(lx, bodyBase - legH * 0.74f, lz + zOff * 0.35f, 0.44f, legH * 0.46f, 0.50f, leg)
            put(lx, 0.14f, lz + zOff * 0.55f + 0.05f, 0.50f, 0.28f, 0.58f, darkColor)
        }

        // --- Body: barrel + shaggy fleece topline ------------------------
        put(0f, bodyMidY, 0f, bw, bh, len, body)
        put(0f, bodyBase - 0.08f, 0f, bw * 0.90f, 0.34f, len * 0.92f, bodyDark)
        put(0f, bodyTopY + 0.16f, -0.10f, bw * 1.06f, 0.42f, len * 0.94f, goatFleeceC)
        if (baby > 0.45f) {
            // Kid spots — the giveaway baby markings.
            put(bw * 0.46f, bodyMidY + 0.25f, 0.40f, 0.22f, bh * 0.55f, 0.85f, kidSpotC)
            put(-bw * 0.46f, bodyMidY - 0.10f, -0.55f, 0.22f, bh * 0.50f, 0.95f, kidSpotC)
            put(0.30f, bodyTopY + 0.34f, -0.30f, 0.75f, 0.20f, 0.80f, kidSpotC)
        } else {
            // Adult dorsal stripe down the fleece.
            put(0f, bodyTopY + 0.34f, -0.15f, bw * 0.34f, 0.18f, len * 0.72f, bodyDark)
        }

        // --- Neck + head --------------------------------------------------
        put(0f, bodyTopY + 0.42f, frontZ - 0.05f, bw * 0.62f, 0.95f, 0.80f, body)
        val headY = bodyTopY + 0.60f * headS + 0.34f
        val headZ = frontZ + 0.55f * headS
        put(0f, headY, headZ, 1.15f * headS, 1.05f * headS, 1.30f * headS, head)
        // Muzzle + nostrils.
        put(0f, headY - 0.24f * headS, headZ + 0.78f * headS,
            0.72f * headS, 0.55f * headS, 0.55f * headS, bodyDark)
        put(-0.18f * headS, headY - 0.18f * headS, headZ + 1.02f * headS,
            0.10f, 0.12f, 0.10f, darkColor)
        put(0.18f * headS, headY - 0.18f * headS, headZ + 1.02f * headS,
            0.10f, 0.12f, 0.10f, darkColor)
        // Eyes.
        put(-0.44f * headS, headY + 0.22f * headS, headZ + 0.42f * headS,
            0.17f, 0.19f, 0.13f, eyeColor)
        put(0.44f * headS, headY + 0.22f * headS, headZ + 0.42f * headS,
            0.17f, 0.19f, 0.13f, eyeColor)
        // Floppy ears out to the sides.
        put(-0.78f * headS, headY + 0.16f * headS, headZ - 0.10f,
            0.55f * headS, 0.26f, 0.44f, bodyDark)
        put(0.78f * headS, headY + 0.16f * headS, headZ - 0.10f,
            0.55f * headS, 0.26f, 0.44f, bodyDark)
        // Chin beard — grown-ups only.
        if (baby < 0.5f) {
            put(0f, headY - 0.66f * headS, headZ + 0.52f * headS,
                0.30f, 0.55f, 0.30f, bodyDark)
        }
        // Horns: swept-back pairs for adults, stubby buds for kids, none
        // for newborns.
        if (baby < 0.33f) {
            for (s in intArrayOf(-1, 1)) {
                put(s * 0.38f * headS, headY + 0.62f * headS, headZ - 0.15f,
                    0.24f, 0.62f, 0.24f, hornColor)
                put(s * 0.50f * headS, headY + 1.00f * headS, headZ - 0.48f,
                    0.26f, 0.24f, 0.78f, hornColor)
            }
        } else if (baby < 0.66f) {
            for (s in intArrayOf(-1, 1)) {
                put(s * 0.34f * headS, headY + 0.56f * headS, headZ - 0.10f,
                    0.18f, 0.30f, 0.18f, hornColor)
            }
        }

        // --- Short upturned tail -----------------------------------------
        put(0f, bodyTopY + 0.10f, backZ - 0.30f, 0.30f, 0.42f, 0.55f, body)
        put(0f, bodyTopY + 0.32f, backZ - 0.55f, 0.24f, 0.24f, 0.30f, bodyDark)
    }

    /**
     * Low-poly black dragon: few large boxes, clean fantasy silhouette —
     * long body, arched neck, horned head, membrane wings, clawed legs,
     * tapering tail. Ember eyes and underbelly accents.
     */
    private fun addDragon(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val belly = floatArrayOf(0.18f, 0.17f, 0.22f)
        val wing = floatArrayOf(0.08f, 0.08f, 0.11f)
        val wingRib = floatArrayOf(0.14f, 0.13f, 0.17f)
        val horn = floatArrayOf(0.55f, 0.50f, 0.42f)
        val stride = if (a.moving) sin(a.hopPhase) * 0.55f else 0f

        val len = 5.6f
        val bh = 2.0f
        val bw = 1.7f
        val legH = 1.9f
        val bodyBase = legH
        val bodyMidY = bodyBase + bh * 0.5f
        val bodyTopY = bodyBase + bh
        val frontZ = len * 0.5f
        val backZ = -len * 0.5f
        val legX = bw * 0.42f
        val legZ = frontZ - 0.9f

        // --- Legs: stocky, clawed ----------------------------------------
        for (li in 0..3) {
            val sxi = if (li and 1 == 0) -1f else 1f
            val szi = if (li < 2) -1f else 1f
            val phase = ((li and 1) xor (li ushr 1)) * 2 - 1
            val zOff = stride * phase * 0.45f
            val lx = sxi * legX
            val lz = szi * legZ + zOff * 0.4f
            put(lx, bodyBase - legH * 0.30f, lz, 0.78f, legH * 0.60f, 0.82f, leg)
            put(lx, bodyBase - legH * 0.78f, lz + zOff * 0.35f, 0.62f, legH * 0.48f, 0.68f, leg)
            // Clawed foot.
            put(lx, 0.16f, lz + zOff * 0.55f + 0.12f, 0.70f, 0.32f, 0.95f, darkColor)
            put(lx - 0.18f, 0.12f, lz + zOff * 0.55f + 0.42f, 0.18f, 0.16f, 0.36f, horn)
            put(lx + 0.18f, 0.12f, lz + zOff * 0.55f + 0.42f, 0.18f, 0.16f, 0.36f, horn)
        }

        // --- Body: long barrel + shoulder mass ---------------------------
        put(0f, bodyMidY, 0.15f, bw, bh, len, body)
        put(0f, bodyBase - 0.08f, 0.10f, bw * 0.90f, 0.42f, len * 0.94f, belly)
        put(0f, bodyTopY + 0.18f, frontZ - 1.1f, bw * 0.85f, 0.50f, 1.5f, body)
        // Dorsal ridge spikes.
        for (i in 0 until 5) {
            val sz = frontZ - 0.6f - i * 0.9f
            put(0f, bodyTopY + 0.42f + (if (i == 0) 0.15f else 0f), sz, 0.22f, 0.48f, 0.34f, wingRib)
        }

        // --- Wings: membrane + leading rib, folded slightly back ---------
        for (side in intArrayOf(-1, 1)) {
            val sx = side * (bw * 0.5f + 0.15f)
            // Upper membrane panel.
            put(sx + side * 0.85f, bodyTopY + 0.85f, -0.35f, 1.70f, 0.14f, 2.40f, wing)
            // Lower membrane panel (angled down-back via offset).
            put(sx + side * 1.05f, bodyTopY + 0.35f, -0.85f, 1.55f, 0.14f, 2.10f, wing)
            // Leading-edge rib + finger bones.
            put(sx + side * 0.25f, bodyTopY + 0.95f, 0.55f, 0.28f, 0.28f, 1.70f, wingRib)
            put(sx + side * 1.55f, bodyTopY + 0.95f, -0.20f, 0.22f, 0.22f, 2.20f, wingRib)
            put(sx + side * 1.70f, bodyTopY + 0.55f, -1.10f, 0.20f, 0.20f, 1.40f, wingRib)
            // Wing claw at the wrist.
            put(sx + side * 0.55f, bodyTopY + 1.25f, 1.15f, 0.20f, 0.36f, 0.22f, horn)
        }

        // --- Neck: arched stack to the head ------------------------------
        val neckSteps = 4
        for (i in 0 until neckSteps) {
            val t = i / (neckSteps - 1f)
            put(
                0f,
                bodyTopY + 0.35f + t * 1.15f,
                frontZ + 0.15f + t * 1.05f,
                bw * 0.55f - t * 0.12f,
                0.72f,
                0.85f,
                body
            )
        }
        val headY = bodyTopY + 1.85f
        val headZ = frontZ + 1.85f
        // Skull + brow.
        put(0f, headY, headZ, 1.35f, 1.15f, 1.55f, head)
        put(0f, headY + 0.45f, headZ + 0.25f, 1.15f, 0.40f, 1.10f, body)
        // Snout.
        put(0f, headY - 0.22f, headZ + 1.05f, 0.95f, 0.70f, 1.10f, head)
        put(0f, headY - 0.48f, headZ + 1.55f, 0.70f, 0.35f, 0.45f, bodyDark)
        // Ember eyes.
        put(-0.52f, headY + 0.22f, headZ + 0.70f, 0.22f, 0.20f, 0.18f, emberColor)
        put(0.52f, headY + 0.22f, headZ + 0.70f, 0.22f, 0.20f, 0.18f, emberColor)
        // Horns swept back.
        put(-0.42f, headY + 0.78f, headZ - 0.35f, 0.26f, 0.72f, 0.28f, horn)
        put(0.42f, headY + 0.78f, headZ - 0.35f, 0.26f, 0.72f, 0.28f, horn)
        put(-0.42f, headY + 1.05f, headZ - 0.75f, 0.22f, 0.40f, 0.45f, horn)
        put(0.42f, headY + 1.05f, headZ - 0.75f, 0.22f, 0.40f, 0.45f, horn)
        // Jaw underbite tusks.
        put(-0.30f, headY - 0.55f, headZ + 1.35f, 0.14f, 0.28f, 0.16f, horn)
        put(0.30f, headY - 0.55f, headZ + 1.35f, 0.14f, 0.28f, 0.16f, horn)

        // --- Tail: tapering segments + spade tip -------------------------
        put(0f, bodyMidY + 0.15f, backZ - 0.55f, 0.95f, 0.85f, 1.30f, body)
        put(0f, bodyMidY + 0.10f, backZ - 1.55f, 0.70f, 0.65f, 1.10f, body)
        put(0f, bodyMidY + 0.05f, backZ - 2.40f, 0.48f, 0.48f, 0.90f, bodyDark)
        put(0f, bodyMidY + 0.05f, backZ - 3.10f, 0.60f, 0.35f, 0.70f, wing)
        put(0f, bodyMidY + 0.40f, backZ - 3.15f, 0.35f, 0.55f, 0.45f, horn)
    }

    /**
     * Micro-voxel black dragon: same silhouette carved from a dense unit
     * lattice (ellipsoid union) so it matches the cloud/terrain voxel look.
     * Slightly larger cells than the cloud so the form still reads at range.
     */
    private fun addDragonVoxel(
        ctx: AnimalPartCtx,
        body: FloatArray,
        bodyDark: FloatArray,
        leg: FloatArray,
        head: FloatArray,
        a: AnimalSnapshot
    ) {
        fun put(
            ox: Float, oy: Float, oz: Float,
            sx: Float, sy: Float, sz: Float,
            color: FloatArray
        ) = ctx.put(ox, oy, oz, sx, sy, sz, color)

        val wingCol = floatArrayOf(0.07f, 0.07f, 0.10f)
        val bellyCol = floatArrayOf(0.17f, 0.16f, 0.21f)

        // Local lattice space: body along Z, origin at ground centre.
        // Cell size matches grid spacing so the dragon reads as solid voxels.
        val nx = 13
        val ny = 9
        val nz = 22
        val spanX = 3.6f
        val spanY = 4.6f
        val spanZ = 11.5f
        val voxX = spanX / (nx - 1)
        val voxY = spanY / (ny - 1)
        val voxZ = spanZ / (nz - 1)
        val stride = if (a.moving) sin(a.hopPhase) * 0.55f else 0f
        // Legs animate as solid columns offset in Z.
        val legZOff = stride * 0.45f

        fun ell(
            x: Float, y: Float, z: Float,
            cx: Float, cy: Float, cz: Float,
            rx: Float, ry: Float, rz: Float
        ): Boolean {
            val dx = (x - cx) / rx
            val dy = (y - cy) / ry
            val dz = (z - cz) / rz
            return dx * dx + dy * dy + dz * dz <= 1f
        }

        // Map lattice coords to local body space (y up from ground).
        val bodyY = 1.9f   // barrel centre height
        val bodyZ = 0.2f   // barrel centre along Z

        for (iy in 0 until ny) {
            val ly = (iy / (ny - 1f)) * spanY   // 0 .. spanY local Y
            for (ix in 0 until nx) {
                val lx = (ix / (nx - 1f) - 0.5f) * spanX  // ±spanX/2
                for (iz in 0 until nz) {
                    val lz = (iz / (nz - 1f) - 0.5f) * spanZ  // ±spanZ/2
                    val y = ly - bodyY  // centred on barrel
                    val z = lz - bodyZ

                    // --- Body parts (centred ellipsoid union) ------------
                    val inBody = ell(lx, y, z, 0f, 0f, 0f, 1.0f, 0.95f, 2.6f)
                    val inChest = ell(lx, y, z, 0f, 0.15f, 1.6f, 0.95f, 1.05f, 1.3f)
                    // Arched neck rising forward.
                    val inNeck = ell(lx, y, z, 0f, 0.85f, 3.2f, 0.55f, 1.35f, 0.85f)
                    // Head + snout.
                    val inHead = ell(lx, y, z, 0f, 1.70f, 4.35f, 0.70f, 0.70f, 0.85f)
                    val inSnout = ell(lx, y, z, 0f, 1.45f, 5.15f, 0.48f, 0.42f, 0.70f)
                    // Tail taper (three shrinking lobes).
                    val inTail0 = ell(lx, y, z, 0f, -0.10f, -3.3f, 0.65f, 0.60f, 1.4f)
                    val inTail1 = ell(lx, y, z, 0f, -0.15f, -4.7f, 0.42f, 0.40f, 1.1f)
                    val inTail2 = ell(lx, y, z, 0f, -0.15f, -5.7f, 0.55f, 0.30f, 0.70f) // spade
                    // Wings: flat membrane slabs angled out from shoulders.
                    val wingY = y - 0.85f
                    val wingX = kotlin.math.abs(lx) - 1.9f
                    val inWing = wingX > -0.4f && wingY in -0.15f..0.55f &&
                        lz in -1.8f..1.6f &&
                        wingX < 1.55f - kotlin.math.abs(lz + 0.1f) * 0.28f
                    // Four legs as vertical capsules under the body.
                    val legY = ly  // 0..~1.9 from ground
                    val inLeg = legY < 1.95f &&
                        ((kotlin.math.abs(lx - 0.72f) < 0.38f && kotlin.math.abs(lz - 1.55f - legZOff) < 0.42f) ||
                         (kotlin.math.abs(lx + 0.72f) < 0.38f && kotlin.math.abs(lz - 1.55f + legZOff) < 0.42f) ||
                         (kotlin.math.abs(lx - 0.72f) < 0.36f && kotlin.math.abs(lz + 1.70f + legZOff) < 0.40f) ||
                         (kotlin.math.abs(lx + 0.72f) < 0.36f && kotlin.math.abs(lz + 1.70f - legZOff) < 0.40f))
                    // Dorsal spikes along the spine.
                    val inSpike = kotlin.math.abs(lx) < 0.18f &&
                        y > 0.75f && y < 1.45f &&
                        lz > -2.4f && lz < 1.8f &&
                        ((lz * 3.7f).toInt() and 1) == 0

                    if (!inBody && !inChest && !inNeck && !inHead && !inSnout &&
                        !inTail0 && !inTail1 && !inTail2 && !inWing && !inLeg && !inSpike
                    ) continue

                    // Colour: near-black body, slightly lifted wings, ember eyes.
                    val isEye = inHead && kotlin.math.abs(lx) > 0.30f &&
                        ly > 3.45f && ly < 3.85f && lz > 4.15f && lz < 4.65f
                    val isWing = inWing && !inBody && !inChest
                    val isBelly = inBody && y < -0.35f
                    val c = when {
                        isEye -> emberColor
                        isWing -> wingCol
                        isBelly -> bellyCol
                        inSnout || inHead -> head
                        inLeg -> leg
                        else -> body
                    }
                    // Voxel-scale AO: slightly darker low cells.
                    val shade = 0.82f + 0.18f * (ly / spanY)
                    put(
                        lx * 0.95f, ly, lz * 0.92f,
                        voxX, voxY, voxZ,
                        floatArrayOf(c[0] * shade, c[1] * shade, c[2] * shade)
                    )
                }
            }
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
     * Micro-voxel cumulus: a dense lattice of unit cubes sampled from a
     * union of ellipsoids — flat deck, fat central cauliflower, nose/tail
     * and shoulder bumps — so the silhouette stays blocky-cute but reads
     * as stacked cotton. Palette is white on the crown down to a cool
     * light underside; draw-time emissive lift keeps them from greying
     * out under the lean scene ambient.
     */
    private fun addCloud(
        batch: VoxelMeshBuilder.BoxBatch,
        cx: Float, cy: Float, cz: Float,
        scale: Float, seed: Float, dark: Float
    ) {
        val s = scale * CLOUD_RENDER_BOOST
        val vox = s * 0.16f
        // Lattice extents: long along drift (Z), moderate X, short Y.
        val nx = 11
        val ny = 7
        val nz = 17

        // Per-cloud identity so a flock never looks stamped. puff/flat pull
        // the silhouette between a fat cauliflower and a thin wisp.
        val j = seed * 12.9898f
        val ox = sin(j) * 0.14f
        val oz = cos(j * 1.37f) * 0.18f
        val lean = sin(j * 0.7f) * 0.10f
        val puff = 0.78f + 0.44f * (0.5f + 0.5f * sin(j * 2.17f)) // 0.78..1.22
        val tall = 0.72f + 0.50f * (0.5f + 0.5f * cos(j * 1.63f)) // 0.72..1.22
        val stretch = 0.88f + 0.28f * (0.5f + 0.5f * sin(j * 0.41f))
        val flatY = mix(-0.52f, -0.30f, 0.5f + 0.5f * sin(j * 3.11f))
        val hasCap = sin(j * 5.3f) > -0.25f
        val hasCrown2 = sin(j * 4.1f) > -0.55f
        val hasShoulders = cos(j * 2.7f) > -0.35f
        // Slight warm/cool per cloud so banks don't share one albedo.
        val warm = 0.5f + 0.5f * sin(j * 1.9f)

        // Storm shading: white cumulus eases toward a slate crown over a
        // bruised underside as the cell's intensity climbs (dark 0..1).
        val dk = dark.coerceIn(0f, 1f)

        for (iy in 0 until ny) {
            val y = iy / (ny - 1f) * 2f - 1f
            if (y < flatY) continue
            val t = (y - flatY) / (1f - flatY)
            // White crown → soft blue-white mid → cool underside.
            val cr0 = mix(0.90f + 0.10f * t, 0.44f - 0.14f * (1f - t), dk)
            val cg0 = mix(0.92f + 0.08f * t, 0.46f - 0.14f * (1f - t), dk)
            val cb0 = mix(0.96f + 0.04f * t, 0.56f - 0.12f * (1f - t), dk)
            val cr = (cr0 * (0.97f + 0.06f * warm)).coerceIn(0f, 1f)
            val cg = (cg0 * (1.01f - 0.04f * warm)).coerceIn(0f, 1f)
            val cb = (cb0 * (1.04f - 0.08f * warm)).coerceIn(0f, 1f)
            val wy = cy + (iy - (ny - 1f) * 0.5f) * vox * tall
            for (ix in 0 until nx) {
                val x = ix / (nx - 1f) * 2f - 1f
                val wx = cx + (ix - (nx - 1f) * 0.5f) * vox
                for (iz in 0 until nz) {
                    val z = iz / (nz - 1f) * 2f - 1f
                    // Wide flat keel along the drift axis (thicker when puffier).
                    val inBase = ellipsoid(x, y, z, 0f, -0.22f, 0f,
                        0.78f * puff, 0.42f * (0.85f + 0.30f * puff), 1.05f * stretch)
                    // Fat central cauliflower — the main puff.
                    val inCrown = ellipsoid(
                        x, y, z,
                        ox, 0.30f, oz,
                        0.52f * puff, 0.62f * tall * puff, 0.68f * stretch
                    )
                    // Secondary crown lobe offset for a stacked-cotton top.
                    val inCrown2 = hasCrown2 && ellipsoid(
                        x, y, z,
                        ox + lean * 0.5f, 0.48f * tall, oz - 0.16f,
                        0.40f * puff, 0.48f * tall * puff, 0.52f * stretch
                    )
                    // Nose / tail stretch the silhouette end-to-end.
                    val inNose = ellipsoid(x, y, z, ox * 0.5f, -0.10f, 0.80f,
                        0.40f * puff, 0.36f * tall, 0.50f * stretch)
                    val inTail = ellipsoid(x, y, z, -ox * 0.4f, -0.12f, -0.78f,
                        0.42f * puff, 0.34f * tall, 0.54f * stretch)
                    // Shoulder bumps break the keel into cauliflower lobes.
                    val inShoulderL = hasShoulders && ellipsoid(
                        x, y, z, -0.55f - lean, 0.06f, 0.12f,
                        0.34f * puff, 0.40f * tall, 0.48f * stretch
                    )
                    val inShoulderR = hasShoulders && ellipsoid(
                        x, y, z, 0.55f + lean, 0.08f, -0.08f,
                        0.36f * puff, 0.42f * tall, 0.50f * stretch
                    )
                    // Small cap puffs on the very top (puffy clouds only).
                    val inCap = hasCap && ellipsoid(
                        x, y, z, ox * 0.3f, 0.72f * tall, oz * 0.4f,
                        0.30f * puff, 0.32f * tall, 0.36f * stretch
                    )
                    if (!inBase && !inCrown && !inCrown2 && !inNose &&
                        !inTail && !inShoulderL && !inShoulderR && !inCap
                    ) continue
                    val wz = cz + (iz - (nz - 1f) * 0.5f) * vox
                    batch.addBox(wx, wy, wz, vox, vox, vox, cr, cg, cb, 0.96f, 1f)
                }
            }
        }
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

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
        when (p.flavor) {
            // Raindrop: a thin falling streak — `size` is the velocity-scaled
            // length native chose to bridge simulation ticks.
            1 -> batch.addBox(p.x, p.y, p.z, s * 0.24f, s, s * 0.24f, p.r, p.g, p.b, p.a)
            // Lightning: a brighter, slightly wider bolt torn from the cloud.
            2 -> batch.addBox(p.x, p.y, p.z, s * 0.34f, s, s * 0.34f, p.r, p.g, p.b, p.a)
            else -> batch.addBox(p.x, p.y, p.z, s, s, s, p.r, p.g, p.b, p.a)
        }
    }

    /**
     * Small voxel bird: body + head + flapping wings + tail. Local offsets
     * are yaw-rotated about Y so flocks read as directional without a
     * non-axis-aligned box primitive. Landed birds fold their wings.
     */
    private fun addBird(
        batch: VoxelMeshBuilder.BoxBatch,
        b: EcosystemSimulation.Bird,
        coarse: Boolean
    ) {
        val body = if (coarse) birdBodyCoarse else birdBody
        val bodyDark = if (coarse) birdBodyDarkCoarse else birdBodyDark
        val wing = birdWing
        val beak = birdBeak
        val landed = b.state == 2 // BIRD_SIT
        val yaw = b.yaw
        val cy = cos(yaw)
        val sy = sin(yaw)
        val s = if (coarse) 1.15f else 1f

        fun put(ox: Float, oy: Float, oz: Float, sx: Float, sy_: Float, sz: Float, c: FloatArray) {
            // Local +Z is forward; rotate into world XZ.
            val rx = ox * cy + oz * sy
            val rz = -ox * sy + oz * cy
            batch.addBox(b.x + rx * s, b.y + oy * s, b.z + rz * s,
                sx * s, sy_ * s, sz * s, c[0], c[1], c[2], 1f, 1f)
        }

        // Body (long axis along forward Z).
        put(0f, 0.05f, 0f, 0.28f, 0.22f, 0.55f, body)
        // Head + beak.
        put(0f, 0.14f, 0.32f, 0.20f, 0.18f, 0.18f, bodyDark)
        put(0f, 0.12f, 0.46f, 0.08f, 0.07f, 0.12f, beak)
        // Tail.
        put(0f, 0.08f, -0.34f, 0.18f, 0.08f, 0.20f, bodyDark)

        if (landed) {
            // Folded wings hugging the body.
            put(0.18f, 0.06f, -0.02f, 0.10f, 0.10f, 0.36f, wing)
            put(-0.18f, 0.06f, -0.02f, 0.10f, 0.10f, 0.36f, wing)
        } else {
            // Flap: wings rise/fall with sin(flapping phase).
            val flap = sin(b.flap) * 0.28f
            val up = 0.10f + flap
            put(0.30f, up, -0.02f, 0.36f, 0.08f, 0.28f, wing)
            put(-0.30f, up, -0.02f, 0.36f, 0.08f, 0.28f, wing)
            // Wing tips droop slightly when the stroke is down.
            val tipY = up - 0.06f
            put(0.52f, tipY, -0.02f, 0.16f, 0.07f, 0.20f, wing)
            put(-0.52f, tipY, -0.02f, 0.16f, 0.07f, 0.20f, wing)
        }
    }

    companion object {
        /** Fine entity voxel unit in world units. */
        private const val FINE_UNIT = 0.82f

        /**
         * Mild draw-time size nudge so older saves keep a consistent mass
         * after the stylized elongated reshape (net smaller than the old
         * +12% boost).
         */
        private const val CLOUD_RENDER_BOOST = 0.96f

        private fun scaleColor(c: FloatArray, f: Float): FloatArray =
            floatArrayOf(c[0] * f, c[1] * f, c[2] * f)
    }
}
