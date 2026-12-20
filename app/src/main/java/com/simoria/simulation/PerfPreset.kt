package com.simoria.simulation

/**
 * Runtime performance preset (Low / Balanced / High).
 *
 * Drives the simulation tick rate, shadow map resolution, entity update cadence
 * and LOD/coarsening, terrain draw distance, and internal render scale so frame
 * pacing regressions can be compared cleanly on device.
 */
enum class PerfPreset(
    val label: String,
    /** Shadow map resolution (square). Tabletop scale never needs > 1024. */
    val shadowMapSize: Int,
    /**
     * Shadow-map taps in the scene fragment shader: 1 = single lookup,
     * 4 = 2×2 PCF, 9 = 3×3 PCF. Paid on every lit terrain/entity fragment,
     * so the cheap tiers cut the shader's steady-state cost the most.
     */
    val shadowTaps: Int,
    /** Fixed AI / ecosystem tick rate in Hz (kept within 5–15 Hz). */
    val simTickHz: Float,
    /** Render frames between entity-mesh rebuilds. */
    val entityRebuildEveryNFrames: Int,
    /** Internal 3D render scale (1.0 = native, < 1 renders to a smaller FBO). */
    val renderScale: Float,
    /** Coarse-cell stride for distant terrain LOD meshes. */
    val lodStep: Int,
    /** Chunk distance (÷ camera→island distance) where the LOD mesh takes over. */
    val lodDistanceRatio: Float,
    /** Chunks beyond this distance ratio are not drawn. */
    val terrainCullDistanceRatio: Float,
    /** Entities beyond this distance ratio are culled. */
    val entityCullDistanceRatio: Float,
    /** Draw simplified villager/animal geometry. */
    val entityCoarseGeometry: Boolean
) {
    LOW("LOW", 512, 1, 6f, 4, 0.75f, 4, 0.85f, 1.25f, 1.15f, true),
    BALANCED("BAL", 1024, 4, 10f, 2, 1.0f, 4, 0.95f, 2.0f, 1.8f, false),
    HIGH("HIGH", 1024, 9, 12f, 1, 1.0f, 2, 1.25f, 3.0f, 3.0f, false);

    fun next(): PerfPreset = entries[(ordinal + 1) % entries.size]
}
