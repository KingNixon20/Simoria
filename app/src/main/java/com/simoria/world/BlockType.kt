package com.simoria.world

/**
 * Palette of matte, softly pastel voxel materials used across the diorama.
 * Colours are packed as 0xAARRGGBB and converted to float RGBA at mesh time.
 */
enum class BlockType(
    val id: Int,
    val rgba: Int,
    val isSolid: Boolean = true,
    val isTransparent: Boolean = false,
    val isLiquid: Boolean = false,
    val isFoliage: Boolean = false,
    val isResource: Boolean = false,
    val emitsLight: Float = 0f
) {
    AIR(0, 0x00000000.toInt(), isSolid = false, isTransparent = true),

    BEDROCK(1, 0xFF3A3F46.toInt()),
    STONE(2, 0xFF7D848C.toInt()),
    STONE_DARK(3, 0xFF5C636B.toInt()),
    DIRT(4, 0xFF8C6239.toInt()),
    DIRT_DARK(5, 0xFF6B4C35.toInt()),
    GRASS(6, 0xFF7BA05B.toInt()),
    GRASS_LIGHT(7, 0xFF8FB369.toInt()),
    SAND(8, 0xFFC4B48A.toInt()),
    SNOW(9, 0xFFF0F4F8.toInt()),

    WATER(10, 0x804FA8B8.toInt(), isSolid = false, isTransparent = true, isLiquid = true),

    WOOD(11, 0xFF8B5A3C.toInt()),
    WOOD_DARK(12, 0xFF6B4226.toInt()),
    LEAVES_PINE(13, 0xFF5F7A4A.toInt(), isFoliage = true),
    LEAVES_OLIVE(14, 0xFF7A8B4A.toInt(), isFoliage = true),
    LEAVES_AMBER(15, 0xFFB07A3A.toInt(), isFoliage = true),

    BERRY(16, 0xFFC45C5C.toInt(), isFoliage = true, isResource = true),
    CROP(17, 0xFFD4A84A.toInt(), isResource = true),
    ROCK(18, 0xFF6E747C.toInt()),

    CAMPFIRE(19, 0xFFE07A3A.toInt(), emitsLight = 1.2f),
    EMBER(20, 0xFFFF9B4A.toInt(), emitsLight = 1.6f),
    HUT_WALL(21, 0xFFA67C52.toInt()),
    HUT_ROOF(22, 0xFF8B5A3C.toInt()),
    TALL_GRASS(23, 0xFF8FB369.toInt(), isFoliage = true),
    FLOWER(24, 0xFFD47A8C.toInt(), isFoliage = true),

    // Biome / flora palette
    GRASS_FOREST(25, 0xFF5C8447.toInt()),
    SANDSTONE(26, 0xFFCDBB8A.toInt()),
    CACTUS(27, 0xFF4F8A5C.toInt()),
    FLOWER_YELLOW(28, 0xFFE3C64F.toInt(), isFoliage = true),
    FLOWER_BLUE(29, 0xFF6C8FD6.toInt(), isFoliage = true);

    companion object {
        private val byId = entries.associateBy { it.id }

        fun fromId(id: Int): BlockType = byId[id] ?: AIR

        /** Extract float RGBA (0..1) from packed colour. */
        fun unpackRgba(packed: Int, out: FloatArray = FloatArray(4)): FloatArray {
            val a = ((packed ushr 24) and 0xFF) / 255f
            val r = ((packed ushr 16) and 0xFF) / 255f
            val g = ((packed ushr 8) and 0xFF) / 255f
            val b = (packed and 0xFF) / 255f
            out[0] = r
            out[1] = g
            out[2] = b
            out[3] = a
            return out
        }
    }
}
