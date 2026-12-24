package com.simoria.simulation

/**
 * Elements selectable in create mode.
 *
 * Particle elements (sand / dirt / water) are spawned above the terrain at the
 * pointer and fall with physics; when they land they edit the terrain.
 * Object elements (sapling / animal / human) are placed directly on the
 * tapped surface.
 */
enum class CreateElement(val isParticle: Boolean, val label: String) {
    SAND(true, "SAND"),
    DIRT(true, "DIRT"),
    WATER(true, "WATER"),
    SAPLING(false, "SAPLING"),
    ANIMAL(false, "ANIMALS"),
    HUMAN(false, "HUMANS"),
    GRASS(true, "GRASS"),
    ASH(true, "ASH"),
    SNOW(true, "SNOW"),
    MUD(true, "MUD"),
    /** Places a raincloud bank at the tap point (same gesture as animals). */
    RAINCLOUD(false, "RAINCLOUD");

    companion object {
        const val MIN_BRUSH = 1
        const val MAX_BRUSH = 10
        const val DEFAULT_BRUSH = 4
    }
}
