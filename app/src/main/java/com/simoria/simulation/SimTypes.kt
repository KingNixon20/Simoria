package com.simoria.simulation

import com.simoria.math.Vec3

/**
 * Pure-Kotlin simulation types shared by villagers, animals, and the
 * ecosystem tick loop. No Android / GL dependencies.
 */
object SimTypes {

    enum class VillagerState {
        WANDER,
        GATHER_FOOD,
        CHOP_WOOD,
        BUILD_SHELTER,
        REST,
        FLEE
    }

    enum class AnimalKind {
        DEER,
        SHEEP,
        WOLF,
        FOX,
        RABBIT,
        CAMEL
    }

    enum class AnimalState {
        GRAZE,
        WANDER,
        FLEE,
        HUNT,
        REST
    }

    enum class ResourceKind {
        BERRY,
        CROP,
        TREE,
        WOOD,
        ROCK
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

    data class VillagerSnapshot(
        val id: Int,
        val x: Float,
        val y: Float,
        val z: Float,
        val yaw: Float,
        val state: VillagerState,
        val hunger: Float,
        val energy: Float,
        val health: Float,
        val moving: Boolean,
        val bobPhase: Float
    )

    data class AnimalSnapshot(
        val id: Int,
        val kind: AnimalKind,
        val x: Float,
        val y: Float,
        val z: Float,
        val yaw: Float,
        val state: AnimalState,
        val health: Float,
        val hunger: Float,
        val moving: Boolean,
        val hopPhase: Float
    )

    data class ParticleSnapshot(
        val x: Float,
        val y: Float,
        val z: Float,
        val r: Float,
        val g: Float,
        val b: Float,
        val a: Float,
        val size: Float
    )

    data class DayTint(
        val lightDirX: Float,
        val lightDirY: Float,
        val lightDirZ: Float,
        val lightColorR: Float,
        val lightColorG: Float,
        val lightColorB: Float,
        val ambient: Float,
        /** 0 = midnight, 0.25 = dawn, 0.5 = noon, 0.75 = dusk */
        val dayPhase: Float,
        val skyTintR: Float,
        val skyTintG: Float,
        val skyTintB: Float
    )

    data class SimSnapshot(
        val tick: Long,
        val timeOfDay: Float,
        val dayTint: DayTint,
        val villagers: List<VillagerSnapshot>,
        val animals: List<AnimalSnapshot>,
        val particles: List<ParticleSnapshot>,
        val campfires: List<Vec3>,
        val treesAlive: Int,
        val foodAvailable: Float,
        val simSpeed: Float
    )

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
