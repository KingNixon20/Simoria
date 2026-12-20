package com.simoria.world

/**
 * Palette of vibrant, sunlit matte voxel materials used across the diorama.
 * Colours are packed as 0xAARRGGBB and converted to float RGBA at mesh time.
 *
 * [isTerrain] marks natural landscape blocks. Terrain columns drive the
 * smoothed terrain shading, while structures / flora / props stay crisp.
 */
enum class BlockType(
    val id: Int,
    val rgba: Int,
    val isSolid: Boolean = true,
    val isTransparent: Boolean = false,
    val isLiquid: Boolean = false,
    val isFoliage: Boolean = false,
    val isResource: Boolean = false,
    val isTerrain: Boolean = false,
    val isPlant: Boolean = false,
    val emitsLight: Float = 0f
) {
    AIR(0, 0x00000000.toInt(), isSolid = false, isTransparent = true),

    BEDROCK(1, 0xFF474C52.toInt(), isTerrain = true),
    STONE(2, 0xFFA3A9AE.toInt(), isTerrain = true),
    STONE_DARK(3, 0xFF767D85.toInt(), isTerrain = true),
    DIRT(4, 0xFFA97242.toInt(), isTerrain = true),
    DIRT_DARK(5, 0xFF855631.toInt(), isTerrain = true),
    GRASS(6, 0xFF66B24A.toInt(), isTerrain = true),
    GRASS_LIGHT(7, 0xFF86C95C.toInt(), isTerrain = true),
    SAND(8, 0xFFF0D9A0.toInt(), isTerrain = true),
    SNOW(9, 0xFFF4F8FC.toInt(), isTerrain = true),

    WATER(10, 0xFF1B6FD0.toInt(), isSolid = false, isTransparent = true, isLiquid = true),

    WOOD(11, 0xFF9A6A43.toInt()),
    WOOD_DARK(12, 0xFF6F4A2D.toInt()),
    LEAVES_PINE(13, 0xFF2F7A45.toInt(), isFoliage = true),
    LEAVES_OLIVE(14, 0xFF6AA046.toInt(), isFoliage = true),
    LEAVES_AMBER(15, 0xFFD18F32.toInt(), isFoliage = true),

    BERRY(16, 0xFFD84450.toInt(), isFoliage = true, isResource = true),
    CROP(17, 0xFFE9C84F.toInt(), isResource = true),
    ROCK(18, 0xFF90969D.toInt()),

    CAMPFIRE(19, 0xFFF08432.toInt(), emitsLight = 1.2f),
    EMBER(20, 0xFFFFB050.toInt(), emitsLight = 1.6f),
    HUT_WALL(21, 0xFFD2A46E.toInt()),
    HUT_ROOF(22, 0xFFB05A38.toInt()),
    TALL_GRASS(23, 0xFF7FBD57.toInt(), isFoliage = true, isPlant = true),
    FLOWER(24, 0xFFE8798F.toInt(), isFoliage = true, isPlant = true),

    // Biome / flora palette
    GRASS_FOREST(25, 0xFF4C983F.toInt(), isTerrain = true),
    SANDSTONE(26, 0xFFE6C98C.toInt(), isTerrain = true),
    CACTUS(27, 0xFF4E9A62.toInt()),
    FLOWER_YELLOW(28, 0xFFF2D25E.toInt(), isFoliage = true, isPlant = true),
    FLOWER_BLUE(29, 0xFF6F9BE8.toInt(), isFoliage = true, isPlant = true),

    // Settlement materials + compact bushes
    PATH(30, 0xFFDCC18E.toInt(), isTerrain = true),
    PLAZA(31, 0xFFC4B393.toInt(), isTerrain = true),
    KEEP_STONE(32, 0xFF5A616C.toInt()),
    KEEP_ROOF(33, 0xFF3F4C68.toInt()),
    LEAVES_BUSH(34, 0xFF57A046.toInt(), isFoliage = true, isPlant = true),

    // Tree species leaf variants (used for richer two-tone canopies)
    LEAVES_OAK(35, 0xFF3F8A3C.toInt(), isFoliage = true),
    LEAVES_OAK_LIGHT(36, 0xFF66AC4C.toInt(), isFoliage = true),
    LEAVES_OLIVE_LIGHT(37, 0xFF86BB63.toInt(), isFoliage = true),
    LEAVES_AMBER_LIGHT(38, 0xFFE8B04A.toInt(), isFoliage = true),

    // Persistent settlement economy: stockpile pads, barn, stored-item pips
    STOCKPILE(39, 0xFF9C8A6B.toInt(), isTerrain = true),
    BARN_WALL(40, 0xFF8E5B36.toInt()),
    BARN_ROOF(41, 0xFF6B3F28.toInt()),
    STOCK_WOOD(42, 0xFFA8764A.toInt()),
    STOCK_FOOD(43, 0xFFD8B84E.toInt()),
    ORE(44, 0xFF7C8FA6.toInt()),
    GRAVE(45, 0xFF8B9096.toInt()),

    // New biome terrain palette: Ember Wastes, Frozen Reach, Mire.
    BASALT(46, 0xFF3B3A42.toInt(), isTerrain = true),
    ASH(47, 0xFF8A807A.toInt(), isTerrain = true),
    MAGMA(48, 0xFFF2642A.toInt(), isTerrain = true, emitsLight = 1.15f),
    ICE(49, 0xFFA8DCF2.toInt(), isTerrain = true),
    FROST(50, 0xFFD8ECF7.toInt(), isTerrain = true),
    MUD(51, 0xFF5E4A38.toInt(), isTerrain = true),
    MOSS(52, 0xFF3F7A45.toInt(), isTerrain = true),
    REED(53, 0xFF7FA65A.toInt(), isFoliage = true, isPlant = true),
    // Bright yellow outline marking a chosen storage area.
    STOCK_BORDER(54, 0xFFF7D53C.toInt(), isTerrain = true, emitsLight = 0.35f),
    LOG(55, 0xFF9A6A3E.toInt()),
    // Stockyard fence: posts + rails ringing a chosen storage pad.
    FENCE(56, 0xFFB07A45.toInt()),

    // Ground flora with dedicated multi-box 3D models (see VoxelMeshBuilder).
    FERN(57, 0xFF3F9142.toInt(), isFoliage = true, isPlant = true),
    MUSHROOM(58, 0xFFE85D4C.toInt(), isFoliage = true, isPlant = true),
    LAVENDER(59, 0xFF9B6BC9.toInt(), isFoliage = true, isPlant = true),
    CLOVER(60, 0xFF5CB85C.toInt(), isFoliage = true, isPlant = true),
    CATTAIL(61, 0xFF8B6914.toInt(), isFoliage = true, isPlant = true),
    SUNFLOWER(62, 0xFFF4C430.toInt(), isFoliage = true, isPlant = true);

    companion object {
        private val byId: Array<BlockType?> = arrayOfNulls<BlockType>(64).also { arr ->
            entries.forEach { arr[it.id] = it }
        }

        fun fromId(id: Int): BlockType =
            if (id in byId.indices) byId[id] ?: AIR else AIR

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
