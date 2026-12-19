package com.simoria.rendering

/**
 * Non-AR room background defocus quality. The room is raymarched in one
 * fullscreen pass; LOW/HIGH reroute it through a reused half/quarter-res
 * offscreen target with a 2-pass separable Gaussian before the crisp
 * table + voxel map draw on top. OFF keeps a single direct draw.
 */
enum class RoomBlur(val label: String) {
    OFF("OFF"),
    LOW("LOW"),
    HIGH("HIGH")
}
