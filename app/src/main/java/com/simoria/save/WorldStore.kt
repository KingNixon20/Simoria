package com.simoria.save

import android.content.Context
import com.simoria.simulation.EcosystemSimulation
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * File-backed world saves in app-private storage.
 *
 * File layout:
 *   [plain header: magic, version, slot metadata + preview stats]
 *   [gzip stream: full EcosystemSimulation payload (RLE terrain + sim state)]
 *
 * The plain header lets the main-menu world picker list saves by reading only
 * the first few hundred bytes; the heavy payload is only touched on load.
 */
class WorldStore(context: Context) {

    data class SaveInfo(
        val id: Long,
        val name: String,
        val savedAt: Long,
        val seed: Long,
        val sizeX: Int,
        val sizeY: Int,
        val sizeZ: Int,
        val villagers: Int,
        val animals: Int,
        val trees: Int,
        val waterBlocks: Int,
        val xp: Int,
        val level: Int,
        val ticks: Long,
        val timeOfDay: Float,
        val file: File
    ) {
        val fileSizeBytes: Long get() = file.length()
    }

    private val dir = File(context.filesDir, "saves").apply { mkdirs() }

    /** List all valid saves, newest first. Corrupt/partial files are skipped. */
    fun listSaves(): List<SaveInfo> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) } ?: return emptyList()
        val result = ArrayList<SaveInfo>(files.size)
        for (f in files) {
            try {
                DataInputStream(BufferedInputStream(FileInputStream(f))).use { inp ->
                    result += readHeader(inp, f)
                }
            } catch (_: Exception) {
                // Ignore unreadable/incomplete saves.
            }
        }
        result.sortByDescending { it.savedAt }
        return result
    }

    /**
     * Write a new save slot. The caller is responsible for pausing simulation
     * ticking during the write; [pausedState] is what gets recorded in the file.
     */
    fun save(sim: EcosystemSimulation, name: String, pausedState: Boolean = sim.isPaused): SaveInfo {
        dir.mkdirs()
        val now = System.currentTimeMillis()
        var id = now
        var file = File(dir, "world_$id$EXT")
        while (file.exists()) {
            id++
            file = File(dir, "world_$id$EXT")
        }
        val tmp = File(dir, "world_$id.tmp")
        val w = sim.world
        val safeName = name.trim().ifEmpty { defaultName(now) }.take(60)
        val info = SaveInfo(
            id = id,
            name = safeName,
            savedAt = now,
            seed = sim.seed,
            sizeX = w.sizeX,
            sizeY = w.sizeY,
            sizeZ = w.sizeZ,
            villagers = sim.villagerCount,
            animals = sim.animalCount,
            trees = sim.hudTrees,
            waterBlocks = w.waterBlocks,
            xp = sim.hudXp,
            level = sim.hudLevel,
            ticks = sim.currentTick,
            timeOfDay = sim.hudTimeOfDay,
            file = file
        )
        try {
            val fos = FileOutputStream(tmp)
            val out = DataOutputStream(BufferedOutputStream(fos, 16 * 1024))
            try {
                writeHeader(out, info)
                out.flush()
                val gz = GZIPOutputStream(out, 32 * 1024)
                val payload = DataOutputStream(gz)
                try {
                    sim.writeStateTo(payload, pausedState)
                    payload.flush()
                } finally {
                    payload.close()
                }
            } finally {
                out.close()
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) throw IOException("Could not finalize save file")
            return info.copy(file = file)
        } catch (e: Exception) {
            tmp.delete()
            throw IOException("Save failed: ${e.message}", e)
        }
    }

    /** Load [info] into [sim], replacing all world + ecosystem state. */
    fun load(info: SaveInfo, sim: EcosystemSimulation) {
        DataInputStream(BufferedInputStream(FileInputStream(info.file))).use { inp ->
            val header = readHeader(inp, info.file)
            if (header.sizeX != info.sizeX || header.sizeY != info.sizeY || header.sizeZ != info.sizeZ) {
                throw IOException("Save header mismatch")
            }
            GZIPInputStream(inp).use { gz ->
                DataInputStream(gz).use { payload ->
                    sim.readStateFrom(payload)
                }
            }
        }
    }

    fun delete(info: SaveInfo) {
        info.file.delete()
    }

    private fun writeHeader(out: DataOutputStream, info: SaveInfo) {
        out.writeInt(MAGIC)
        out.writeInt(FORMAT_VERSION)
        out.writeLong(info.id)
        out.writeUTF(info.name)
        out.writeLong(info.savedAt)
        out.writeLong(info.seed)
        out.writeInt(info.sizeX)
        out.writeInt(info.sizeY)
        out.writeInt(info.sizeZ)
        out.writeInt(info.villagers)
        out.writeInt(info.animals)
        out.writeInt(info.trees)
        out.writeInt(info.waterBlocks)
        out.writeInt(info.xp)
        out.writeInt(info.level)
        out.writeLong(info.ticks)
        out.writeFloat(info.timeOfDay)
    }

    private fun readHeader(inp: DataInputStream, file: File): SaveInfo {
        val magic = inp.readInt()
        if (magic != MAGIC) throw IOException("Not a Simoria save")
        val version = inp.readInt()
        if (version != FORMAT_VERSION) throw IOException("Unsupported save format $version")
        val id = inp.readLong()
        val name = inp.readUTF()
        val savedAt = inp.readLong()
        val seed = inp.readLong()
        val sx = inp.readInt()
        val sy = inp.readInt()
        val sz = inp.readInt()
        val v = inp.readInt()
        val a = inp.readInt()
        val t = inp.readInt()
        val water = inp.readInt()
        val xp = inp.readInt()
        val level = inp.readInt()
        val ticks = inp.readLong()
        val time = inp.readFloat()
        return SaveInfo(
            id = id, name = name, savedAt = savedAt, seed = seed,
            sizeX = sx, sizeY = sy, sizeZ = sz,
            villagers = v, animals = a, trees = t, waterBlocks = water,
            xp = xp, level = level, ticks = ticks, timeOfDay = time,
            file = file
        )
    }

    companion object {
        private const val MAGIC = 0x53494D57 // "SIMW"
        private const val FORMAT_VERSION = 1
        private const val EXT = ".svw"

        fun defaultName(savedAt: Long): String {
            val fmt = java.text.SimpleDateFormat("MMM d · HH:mm", java.util.Locale.getDefault())
            return "World ${fmt.format(java.util.Date(savedAt))}"
        }
    }
}
