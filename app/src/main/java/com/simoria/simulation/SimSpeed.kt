package com.simoria.simulation

/** Simulation speed options selectable from the HUD time menu / speed tile. */
enum class SimSpeed(
    val label: String,
    val multiplier: Float,
    val paused: Boolean
) {
    PAUSE("PAUSE", 0f, true),
    X1("1×", 1f, false),
    X2("2×", 2f, false),
    X5("5×", 5f, false);

    fun next(): SimSpeed = entries[(ordinal + 1) % entries.size]
}
