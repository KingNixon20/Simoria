package com.simoria.simulation

import com.simoria.math.Vec3

/**
 * Pure-Kotlin simulation types shared by villagers, animals, and the
 * ecosystem tick loop. No Android / GL dependencies.
 *
 * Snapshot classes are mutable and pooled by [EcosystemSimulation] so the
 * per-frame render snapshot allocates nothing in steady state.
 */
object SimTypes {

    /** Ordinals mirror HumanState in sim_types.h. */
    enum class VillagerState {
        DRINK,
        EAT,
        DEPOSIT_RESOURCES,
        BUILD_BARN,
        GATHER_WOOD,
        MATE,
        ROAM,
        FLEE,
        GATHER_ROCK,
        GATHER_ORE,
        BUILD_HOUSE,
        /** Age II unlock: tending a worn-pasture regrow plot. */
        TEND_FIELD,
        /** Age II unlock: fetching food for an under-filled house pantry. */
        STOCK_PANTRY,
        /** Age V unlock: mining stone to ring the settlement with fences. */
        FENCE
    }

    /**
     * Animal species. Ordinals are persisted in saves — append new kinds at
     * the end and never reorder.
     *
     * Farm kinds ([isFarm]) run the full lifecycle: baby → adult growth,
     * mating/gestation, birth, and old-age death. Wild kinds use the original
     * wandering/predation AI without breeding.
     */
    enum class AnimalKind(
        val label: String,
        val isFarm: Boolean,
        val isHerbivore: Boolean,
        /** Seconds from birth to adult size (farm kinds only). */
        val maturitySeconds: Float,
        /** Seconds until old-age death (farm kinds only). */
        val lifespanSeconds: Float,
        /** Seconds between successful mating and birth. */
        val gestationSeconds: Float,
        /** Seconds before an adult can breed again. */
        val breedCooldownSeconds: Float,
        /** Home-range radius around the placed farmstead (blocks). */
        val farmRange: Float
    ) {
        DEER("DEER", false, true, 0f, 0f, 0f, 0f, 0f),
        SHEEP("SHEEP", true, true, 25f, 130f, 10f, 20f, 120f),
        WOLF("WOLF", false, false, 0f, 0f, 0f, 0f, 0f),
        FOX("FOX", false, false, 0f, 0f, 0f, 0f, 0f),
        RABBIT("RABBIT", false, true, 0f, 0f, 0f, 0f, 0f),
        CAMEL("CAMEL", false, true, 0f, 0f, 0f, 0f, 0f),
        // Chickens mature in 8 in-game days (8 * 120 s); egg laying is on a
        // wall-clock 5 minute timer in the native AI.
        CHICKEN("CHICKEN", true, true, 960f, 3600f, 0f, 0f, 70f),
        // Cows mature in 3 in-game days; mating cooldown is wall-clock 30 min.
        COW("COW", true, true, 360f, 5400f, 22f, 1800f, 150f),
        PIG("PIG", true, true, 22f, 110f, 9f, 18f, 100f),
        // Biome fauna (wild): Ember Wastes, Frozen Reach, Mire.
        EMBER_LIZARD("LIZARD", false, true, 0f, 0f, 0f, 0f, 0f),
        SNOW_HARE("HARE", false, true, 0f, 0f, 0f, 0f, 0f),
        MARSH_FROG("FROG", false, true, 0f, 0f, 0f, 0f, 0f),
        // Snapshot-only visual kind for persistent egg entities.
        EGG("EGG", false, true, 0f, 0f, 0f, 0f, 0f),
        // Black dragons: apex predators, no breeding (same bucket as wolves).
        DRAGON("DRAGON", false, false, 0f, 0f, 0f, 0f, 0f),
        DRAGON_VOXEL("DRGN-VX", false, false, 0f, 0f, 0f, 0f, 0f),
        // Pond farm bird: swims, dabbles, ducklings via the farm clock.
        DUCK("DUCK", true, true, 150f, 3000f, 14f, 420f, 95f),
        // Sure-footed hill browser: climbs to high ground, kids via farm clock.
        GOAT("GOAT", true, true, 200f, 3600f, 16f, 480f, 110f);

        companion object {
            /** Farm species offered in the create-mode animal sub-palette. */
            val farmAnimals: List<AnimalKind> = listOf(SHEEP, COW, PIG, CHICKEN, DUCK, GOAT)
            /** Wild biome fauna offered alongside the farm species. */
            val biomeAnimals: List<AnimalKind> = listOf(EMBER_LIZARD, SNOW_HARE, MARSH_FROG)
            /** Black dragon variants (low-poly + micro-voxel). */
            val dragonAnimals: List<AnimalKind> = listOf(DRAGON, DRAGON_VOXEL)
            val placeableAnimals: List<AnimalKind> = farmAnimals + biomeAnimals + dragonAnimals
        }
    }

    /** Ordinals mirror AnimalState in sim_types.h (append-only). */
    enum class AnimalState {
        GRAZE,
        WANDER,
        FLEE,
        HUNT,
        REST,
        DRINK,
        ALERTED,
        PANIC,
        DOZE,
        MATE
    }

    enum class ResourceKind {
        BERRY,
        CROP,
        TREE,
        WOOD,
        ROCK,
        ORE
    }

    data class ResourceNode(
        val id: Int,
        val kind: ResourceKind,
        var x: Float,
        var z: Float,
        var y: Float,
        var amount: Float = 1f,
        var alive: Boolean = true
    )

    class VillagerSnapshot(
        var id: Int = 0,
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var yaw: Float = 0f,
        var state: VillagerState = VillagerState.ROAM,
        var hunger: Float = 0f,
        var thirst: Float = 0f,
        var energy: Float = 0f,
        var health: Float = 1f,
        var moving: Boolean = false,
        var bobPhase: Float = 0f,
        var carryWood: Int = 0,
        var carryFood: Int = 0,
        var carryRock: Int = 0,
        var carryOre: Int = 0
    )

    class AnimalSnapshot(
        var id: Int = 0,
        var kind: AnimalKind = AnimalKind.DEER,
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var yaw: Float = 0f,
        var state: AnimalState = AnimalState.WANDER,
        var health: Float = 1f,
        var hunger: Float = 0f,
        var moving: Boolean = false,
        var hopPhase: Float = 0f,
        /** Render scale (0.45 baby … 1.0 adult; always 1 for wild kinds). */
        var growth: Float = 1f
    )

    /** A felled tree caught mid-fall for the tilt animation. */
    class FallingTreeSnapshot(
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        /** Fall direction in radians (unit vector cos/sin). */
        var yaw: Float = 0f,
        /** 0 = upright, 1 = landed. */
        var progress: Float = 0f,
        var trunkH: Float = 0f,
        var style: Int = 3,
        var canopyR: Float = 0f
    )

    class ParticleSnapshot(
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var r: Float = 1f,
        var g: Float = 1f,
        var b: Float = 1f,
        var a: Float = 1f,
        var size: Float = 1f,
        /** 0 = ordinary cube, 1 = raindrop streak, 2 = lightning streak. */
        var flavor: Int = 0
    )

    class DayTint(
        var lightDirX: Float = 0f,
        var lightDirY: Float = 1f,
        var lightDirZ: Float = 0f,
        var lightColorR: Float = 1f,
        var lightColorG: Float = 1f,
        var lightColorB: Float = 1f,
        var ambient: Float = 0.65f,
        /** 0 = midnight, 0.25 = dawn, 0.5 = noon, 0.75 = dusk */
        var dayPhase: Float = 0.28f,
        var skyTintR: Float = 0.5f,
        var skyTintG: Float = 0.7f,
        var skyTintB: Float = 0.9f
    )

    class SimSnapshot(
        var tick: Long = 0L,
        var timeOfDay: Float = 0f,
        var dayTint: DayTint = DayTint(),
        var villagers: List<VillagerSnapshot> = emptyList(),
        var animals: List<AnimalSnapshot> = emptyList(),
        var fallingTrees: List<FallingTreeSnapshot> = emptyList(),
        var particles: List<ParticleSnapshot> = emptyList(),
        var campfires: List<Vec3> = emptyList(),
        var treesAlive: Int = 0,
        var foodAvailable: Float = 0f,
        var simSpeed: Float = 0f
    )

    /**
     * Append-only reusable list of pooled mutable objects: clearing only resets
     * the count, so refilling every tick/frame reuses the same instances.
     */
    class PooledList<T : Any>(private val factory: () -> T) : AbstractList<T>() {
        private var data = arrayOfNulls<Any>(32)
        var count: Int = 0
            private set

        override val size: Int get() = count

        @Suppress("UNCHECKED_CAST")
        override fun get(index: Int): T = data[index] as T

        fun clearCount() {
            count = 0
        }

        @Suppress("UNCHECKED_CAST")
        fun next(): T {
            if (count == data.size) {
                data = data.copyOf(data.size * 2)
            }
            val i = count++
            var obj = data[i] as T?
            if (obj == null) {
                obj = factory()
                data[i] = obj
            }
            return obj
        }
    }

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    fun lerpAngle(a: Float, b: Float, t: Float): Float {
        var d = b - a
        while (d > 180f) d -= 360f
        while (d < -180f) d += 360f
        return a + d * t.coerceIn(0f, 1f)
    }

    fun smoothstep(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }
}
