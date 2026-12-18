package com.simoria.simulation

/**
 * Debug/quality tiers for the water simulation and render path.
 * The HUD button cycles LOW → MEDIUM → HIGH so device frame pacing can be
 * compared quickly (the active tier is logged with the frame profiler).
 */
enum class WaterQuality(
    val label: String,
    /** Fixed water-flow tick rate (Hz) — decoupled from the render rate. */
    val tickHz: Float,
    /** Max active water cells processed per flow tick. */
    val flowBudget: Int,
    /** Hard cap on total water cells in the world. */
    val maxCells: Int,
    /** Minimum render frames between water-mesh rebuild batches. */
    val meshRebuildIntervalFrames: Int,
    /** Water chunks rebuilt per allowed batch. */
    val meshRebuildBudget: Int,
    /** Shadow map re-render cadence (render frames per shadow pass). */
    val shadowEveryNFrames: Int
) {
    LOW("LOW", 15f, 350, 4000, 6, 1, 4),
    MEDIUM("MED", 20f, 800, 9000, 3, 2, 2),
    HIGH("HIGH", 30f, 1600, 16000, 1, 2, 1);

    fun next(): WaterQuality = entries[(ordinal + 1) % entries.size]
}
