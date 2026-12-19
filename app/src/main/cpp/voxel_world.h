#pragma once

#include "sim_types.h"
#include <memory>
#include <vector>

namespace sim {

enum DirtyBits : uint8_t {
    kDirtyOpaque = 1u,
    kDirtyWater = 2u,
};

// Chunked sparse voxel store with a fixed pre-allocated chunk arena.
// Chunk bytes are the only block storage (no per-voxel objects); height maps
// are flat pre-allocated column arrays.
class VoxelWorld {
public:
    // maxChunks <= 0 means "as many as the world has" (chunks allocated on demand).
    explicit VoxelWorld(int sizeX, int sizeY, int sizeZ, int maxChunks = 0);

    void resetDimensions(int sizeX, int sizeY, int sizeZ);
    void resetFlat(int layers, uint8_t baseId, uint8_t fillId);
    void clearAllChunks();

    int sizeX() const { return sx_; }
    int sizeY() const { return sy_; }
    int sizeZ() const { return sz_; }
    int chunksX() const { return chunksX_; }
    int chunksY() const { return chunksY_; }
    int chunksZ() const { return chunksZ_; }
    int totalChunks() const { return totalChunks_; }
    int maxChunks() const { return maxChunks_; }
    int waterBlocks() const { return waterBlocks_; }
    uint64_t terrainVersion() const { return terrainVersion_; }
    float centerX() const { return (sx_ - 1) * 0.5f; }
    float centerZ() const { return (sz_ - 1) * 0.5f; }

    inline bool inBounds(int x, int y, int z) const {
        return x >= 0 && y >= 0 && z >= 0 && x < sx_ && y < sy_ && z < sz_;
    }

    inline int linearIndex(int x, int y, int z) const {
        return (y * sz_ + z) * sx_ + x;
    }

    inline int chunkIndexAt(int x, int y, int z) const {
        return (((y >> kChunkYShift) * chunksZ_ + (z >> kChunkZShift)) * chunksX_) +
               (x >> kChunkXShift);
    }

    inline int localIndexAt(int x, int y, int z) const {
        return ((y & (kChunkY - 1)) << (kChunkXShift + kChunkZShift)) |
               ((z & (kChunkZ - 1)) << kChunkXShift) |
               (x & (kChunkX - 1));
    }

    inline int chunkOfColumn(int x, int z) const {
        return ((z >> kChunkZShift) * chunksX_) + (x >> kChunkXShift);
    }

    inline uint8_t getBlockId(int x, int y, int z) const {
        if (!inBounds(x, y, z)) return kAir;
        int ci = chunkIndexAt(x, y, z);
        int slot = chunkMap_[ci];
        if (slot < 0) return kAir;
        return blocks_[slot >> kSlotBlockShift].get()[
            static_cast<size_t>(slot & (kSlotBlock - 1)) * kChunkVolume + localIndexAt(x, y, z)];
    }

    inline bool isAir(int x, int y, int z) const { return getBlockId(x, y, z) == kAir; }
    inline bool isWater(int x, int y, int z) const { return getBlockId(x, y, z) == kWater; }

    // Returns true when the cell value changed.
    bool setBlockId(int x, int y, int z, uint8_t newId);
    void setBlock(int x, int y, int z, uint8_t newId) { setBlockId(x, y, z, newId); }

    int surfaceY(int x, int z) const;
    int topAnyY(int x, int z) const;
    float walkSurfaceY(int x, int z) const;
    int terrainTop(int x, int z) const;

    uint8_t* chunkBytesBySlot(int slot) {
        return blocks_[slot >> kSlotBlockShift].get() +
               static_cast<size_t>(slot & (kSlotBlock - 1)) * kChunkVolume;
    }
    const uint8_t* chunkBytesBySlot(int slot) const {
        return blocks_[slot >> kSlotBlockShift].get() +
               static_cast<size_t>(slot & (kSlotBlock - 1)) * kChunkVolume;
    }
    int chunkSlot(int ci) const { return chunkMap_[ci]; }
    const uint8_t* chunkBytes(int ci) const {
        int slot = chunkMap_[ci];
        return slot < 0 ? nullptr : chunkBytesBySlot(slot);
    }

    int allocatedChunks() const { return allocatedChunks_; }

    // --- Dirty chunk tracking ------------------------------------------------
    void markChunkDirty(int ci, uint8_t flags);
    inline void markBlockDirty(int x, int y, int z, uint8_t flags);
    int dirtyChunkCount() const { return dirtyCount_; }
    uint8_t dirtyFlags(int ci) const { return dirtyFlags_[ci]; }
    void clearDirty(int ci);

    // Rebuild height maps + water count from allocated chunks (load/upload).
    void rebuildMapsFromChunks();

    // Replace all chunks from packed records: [int32 chunkIndex][8192 bytes] * count.
    void uploadChunks(const uint8_t* packed, int count);

    // Bulk terrain rebuild from precomputed per-column heights/top ids.
    // Allocates only the chunks actually touched by the heightfield.
    void buildTerrain(const int16_t* heights, const uint8_t* topIds, int waterLevel);
    void clearAllDirty();
    void copyColumnMaps(int startCol, int count, int16_t* heights, int16_t* tops) const;

    // Collect allocated chunks for save: fills caller-provided vectors via callback.
    template <typename Fn>
    void forEachAllocatedChunk(Fn&& fn) const {
        for (int ci = 0; ci < totalChunks_; ++ci) {
            int slot = chunkMap_[ci];
            if (slot >= 0) fn(ci, chunkBytesBySlot(slot));
        }
    }

private:
    static constexpr int kSlotBlockShift = 8; // 256 chunks (2 MiB) per block
    static constexpr int kSlotBlock = 1 << kSlotBlockShift;

    void allocateBuffers();
    int allocChunk();
    void freeChunkSlot(int slot);
    void recomputeColumn(int x, int z);

    int sx_ = 0, sy_ = 0, sz_ = 0;
    int chunksX_ = 0, chunksY_ = 0, chunksZ_ = 0, totalChunks_ = 0;
    int maxChunks_ = 0;
    int allocatedChunks_ = 0;
    int nextFreshSlot_ = 0;
    int waterBlocks_ = 0;
    uint64_t terrainVersion_ = 0;

    // Chunks are stored in growable 2 MiB blocks so the arena only backs the
    // chunks actually used (a full generated 2112² world needs ~13k chunks,
    // far past a small fixed arena).
    std::vector<std::unique_ptr<uint8_t[]>> blocks_;
    std::unique_ptr<int32_t[]> chunkMap_;
    std::unique_ptr<uint8_t[]> dirtyFlags_;
    int dirtyCount_ = 0;
    std::unique_ptr<int32_t[]> freeList_;
    int freeTop_ = 0;
    std::unique_ptr<int16_t[]> heightMap_;
    std::unique_ptr<int16_t[]> topAnyMap_;
};

inline void VoxelWorld::markBlockDirty(int x, int y, int z, uint8_t flags) {
    int ci = chunkIndexAt(x, y, z);
    markChunkDirty(ci, flags);
    int lx = x & (kChunkX - 1);
    int ly = y & (kChunkY - 1);
    int lz = z & (kChunkZ - 1);
    int cx = x >> kChunkXShift;
    int cy = y >> kChunkYShift;
    int cz = z >> kChunkZShift;
    if (lx == 0 && cx > 0) markChunkDirty(ci - 1, flags);
    if (lx == kChunkX - 1 && cx < chunksX_ - 1) markChunkDirty(ci + 1, flags);
    if (lz == 0 && cz > 0) markChunkDirty(ci - chunksX_, flags);
    if (lz == kChunkZ - 1 && cz < chunksZ_ - 1) markChunkDirty(ci + chunksX_, flags);
    if (ly == 0 && cy > 0) markChunkDirty(ci - chunksX_ * chunksZ_, flags);
    if (ly == kChunkY - 1 && cy < chunksY_ - 1) markChunkDirty(ci + chunksX_ * chunksZ_, flags);
}

} // namespace sim
