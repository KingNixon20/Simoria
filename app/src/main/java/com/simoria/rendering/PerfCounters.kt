package com.simoria.rendering

/**
 * Tiny cross-thread counters for HUD/Compose recomposition telemetry.
 * The HUD increments on recomposition; the renderer's frame profiler reads
 * the rolling delta once per log window.
 */
object PerfCounters {
    @Volatile
    var hudRecompositions: Int = 0

    private var lastRecomposeNs: Long = 0L

    @Volatile
    var hudMaxRecomposeGapNs: Long = 0L

    fun onHudRecompose() {
        val now = System.nanoTime()
        val prev = lastRecomposeNs
        if (prev != 0L) {
            val gap = now - prev
            if (gap > hudMaxRecomposeGapNs) hudMaxRecomposeGapNs = gap
        }
        lastRecomposeNs = now
        hudRecompositions++
    }
}
