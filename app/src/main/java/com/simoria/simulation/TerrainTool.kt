package com.simoria.simulation

/** Terrain sculpting tools available in the terrain-edit tab. */
enum class TerrainTool(val label: String, val hint: String) {
    SMOOTH("SMOOTH", "TAP OR DRAG TO SMOOTH TERRAIN"),
    RAISE("RAISE", "TAP OR DRAG TO RAISE TERRAIN"),
    LOWER("LOWER", "TAP OR DRAG TO LOWER TERRAIN"),
    REMOVE("REMOVE", "TAP OR DRAG TO REMOVE BLOCKS")
}
