package com.simoria.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Compose snapshot holder for high-frequency HUD telemetry.
 *
 * Passed as a stable object reference so the root HUD composable never reads
 * these values itself — only the leaf stats bar observes them (and derives
 * its visible strings via derivedStateOf), isolating recomposition.
 */
class HudState {
    var dayPhase by mutableFloatStateOf(0.28f)
    var xp by mutableIntStateOf(0)
    var level by mutableIntStateOf(1)
    var villagerCount by mutableIntStateOf(0)
    var animalCount by mutableIntStateOf(0)
    var treesAlive by mutableIntStateOf(0)
    var storedWood by mutableIntStateOf(0)
    var storedFood by mutableIntStateOf(0)
    var barnCount by mutableIntStateOf(0)
    var births by mutableIntStateOf(0)
    var chickens by mutableIntStateOf(0)
    var chicks by mutableIntStateOf(0)
    var eggs by mutableIntStateOf(0)
    var cows by mutableIntStateOf(0)
    var calves by mutableIntStateOf(0)
    var grassToDirt by mutableIntStateOf(0)
    var predatorFlees by mutableIntStateOf(0)
    var fps by mutableFloatStateOf(0f)
    var deathSerial by mutableIntStateOf(0)
    var deathCause by mutableIntStateOf(0)
    /** Settlement age (1..4) — advanced when humans make a discovery. */
    var age by mutableIntStateOf(1)
    /** 1 while rain falls anywhere (god-rain or a weather cell). */
    var rainActive by mutableIntStateOf(0)
    /** Peak weather-cell storm intensity 0..100. */
    var storm by mutableIntStateOf(0)

    companion object {
        /** Roman age label shared by the HUD telemetry line and the toast. */
        fun romanAge(age: Int): String = when (age) {
            2 -> "II"
            3 -> "III"
            4 -> "IV"
            5 -> "V"
            6 -> "VI"
            else -> "I"
        }

        /** What the newly discovered age brings (toast copy). */
        fun ageDiscovery(age: Int): String = when (age) {
            2 -> "houses upgrade to level 2"
            3 -> "ore fittings unlocked"
            4 -> "twin-chimney halls unlocked"
            5 -> "guild charter — fences and granaries"
            6 -> "a bustling city rises"
            else -> "a new age dawns"
        }
    }
}
