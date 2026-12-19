#include "voxel_world.h"
#include <algorithm>
#include <cstring>

namespace sim {

VoxelWorld::VoxelWorld(int sizeX, int sizeY, int sizeZ, int maxChunks)
    : sx_(sizeX), sy_(sizeY), sz_(sizeZ), maxChunks_(maxChunks) {
    allocateBuffers();
}

void VoxelWorld::allocateBuffers() {
    chunksX_ = (sx_ + kChunkX - 1) >> kChunkXShift;
    chunksY_ = (sy_ + kChunkY - 1) >> kChunkYShift;
    chunksZ_ = (sz_ + kChunkZ - 1) >> kChunkZShift;
    totalChunks_ = chunksX_ * chunksY_ * chunksZ_;
    if (maxChunks_ <= 0 || maxChunks_ > totalChunks_) maxChunks_ = totalChunks_;

    blocks_.clear();
    blocks_.reserve(static_cast<size_t>((maxChunks_ + kSlotBlock - 1) >> kSlotBlockShift));
    chunkMap_.reset(new int32_t[totalChunks_]);
    dirtyFlags_.reset(new uint8_t[totalChunks_]);
    freeList_.reset(new int32_t[maxChunks_]);
    heightMap_.reset(new int16_t[static_cast<size_t>(sx_) * sz_]);
    topAnyMap_.reset(new int16_t[static_cast<size_t>(sx_) * sz_]);

    clearAllChunks();
}

void VoxelWorld::resetDimensions(int sizeX, int sizeY, int sizeZ) {
    if (sizeX == sx_ && sizeY == sy_ && sizeZ == sz_) return;
    sx_ = sizeX;
    sy_ = sizeY;
    sz_ = sizeZ;
    allocateBuffers();
}

void VoxelWorld::clearAllChunks() {
    std::fill(chunkMap_.get(), chunkMap_.get() + totalChunks_, -1);
    std::fill(dirtyFlags_.get(), dirtyFlags_.get() + totalChunks_, 0);
    dirtyCount_ = 0;
    allocatedChunks_ = 0;
    nextFreshSlot_ = 0;
    freeTop_ = 0;
    waterBlocks_ = 0;
    std::fill(heightMap_.get(), heightMap_.get() + static_cast<size_t>(sx_) * sz_, int16_t(-1));
    std::fill(topAnyMap_.get(), topAnyMap_.get() + static_cast<size_t>(sx_) * sz_, int16_t(-1));
}

void VoxelWorld::resetFlat(int layers, uint8_t baseId, uint8_t fillId) {
    clearAllChunks();
    int n = std::max(1, std::min(layers, sy_));
    int cyMax = (n - 1) >> kChunkYShift;
    for (int cy = 0; cy <= cyMax; ++cy) {
        int yStart = cy << kChunkYShift;
        int yEnd = std::min(n - 1, yStart + kChunkY - 1);
        for (int cz = 0; cz < chunksZ_; ++cz) {
            int zStart = cz << kChunkZShift;
            int zEnd = std::min(sz_, zStart + kChunkZ);
            for (int cx = 0; cx < chunksX_; ++cx) {
                int ci = (cy * chunksZ_ + cz) * chunksX_ + cx;
                int slot = allocChunk();
                if (slot < 0) continue;
                chunkMap_[ci] = slot;
                uint8_t* c = chunkBytesBySlot(slot);
                std::memset(c, 0, kChunkVolume);
                int xStart = cx << kChunkXShift;
                int xEnd = std::min(sx_, xStart + kChunkX);
                for (int y = yStart; y <= yEnd; ++y) {
                    uint8_t id = (y == 0) ? baseId : fillId;
                    int ly = y & (kChunkY - 1);
                    for (int z = zStart; z < zEnd; ++z) {
                        int row = (ly << (kChunkXShift + kChunkZShift)) |
                                  ((z & (kChunkZ - 1)) << kChunkXShift);
                        for (int x = xStart; x < xEnd; ++x) {
                            c[row | (x & (kChunkX - 1))] = id;
                        }
                    }
                }
            }
        }
    }
    int16_t top = static_cast<int16_t>(n - 1);
    size_t cols = static_cast<size_t>(sx_) * sz_;
    for (size_t i = 0; i < cols; ++i) {
        heightMap_[i] = top;
        topAnyMap_[i] = top;
    }
    waterBlocks_ = 0;
    ++terrainVersion_;
}

int VoxelWorld::allocChunk() {
    int slot;
    if (freeTop_ > 0) {
        slot = freeList_[--freeTop_];
    } else {
        if (nextFreshSlot_ >= maxChunks_) return -1;
        slot = nextFreshSlot_++;
        int block = slot >> kSlotBlockShift;
        while (static_cast<int>(blocks_.size()) <= block) {
            blocks_.emplace_back(new uint8_t[static_cast<size_t>(kSlotBlock) * kChunkVolume]());
        }
    }
    std::memset(chunkBytesBySlot(slot), 0, kChunkVolume);
    ++allocatedChunks_;
    return slot;
}

void VoxelWorld::freeChunkSlot(int slot) {
    if (freeTop_ < maxChunks_) freeList_[freeTop_++] = slot;
    --allocatedChunks_;
}

bool VoxelWorld::setBlockId(int x, int y, int z, uint8_t newId) {
    if (!inBounds(x, y, z)) return false;
    int ci = chunkIndexAt(x, y, z);
    int li = localIndexAt(x, y, z);
    int slot = chunkMap_[ci];
    uint8_t oldId = kAir;
    if (slot < 0) {
        if (newId == kAir) return false;
        slot = allocChunk();
        if (slot < 0) return false;
        chunkMap_[ci] = slot;
    } else {
        oldId = chunkBytesBySlot(slot)[li];
    }
    if (oldId == newId) return false;
    chunkBytesBySlot(slot)[li] = newId;

    bool oldLiquid = isLiquid(oldId);
    bool newLiquid = isLiquid(newId);
    if (oldLiquid != newLiquid) waterBlocks_ += newLiquid ? 1 : -1;
    bool oldSolid = oldId != kAir && !oldLiquid;
    bool newSolid = newId != kAir && !newLiquid;
    if (oldSolid || newSolid) ++terrainVersion_;

    uint8_t flags = 0;
    if (oldSolid || newSolid) flags |= kDirtyOpaque;
    if (oldLiquid || newLiquid || oldSolid || newSolid) flags |= kDirtyWater;
    if (flags) markBlockDirty(x, y, z, flags);

    // Incremental height map maintenance (matches TerrainWorld semantics).
    size_t col = static_cast<size_t>(z) * sx_ + x;
    bool nonAir = newId != kAir;
    if (newSolid) {
        if (y > heightMap_[col]) heightMap_[col] = static_cast<int16_t>(y);
    } else if (y == heightMap_[col]) {
        int ny = y;
        while (ny >= 0) {
            uint8_t id = getBlockId(x, ny, z);
            if (id != kAir && !isLiquid(id)) break;
            --ny;
        }
        heightMap_[col] = static_cast<int16_t>(ny);
    }
    if (nonAir) {
        if (y > topAnyMap_[col]) topAnyMap_[col] = static_cast<int16_t>(y);
    } else if (y == topAnyMap_[col]) {
        int ny = y;
        while (ny >= 0) {
            if (getBlockId(x, ny, z) != kAir) break;
            --ny;
        }
        topAnyMap_[col] = static_cast<int16_t>(ny);
    }
    return true;
}

int VoxelWorld::surfaceY(int x, int z) const {
    if (x < 0 || x >= sx_ || z < 0 || z >= sz_) return -1;
    return heightMap_[static_cast<size_t>(z) * sx_ + x];
}

int VoxelWorld::topAnyY(int x, int z) const {
    if (x < 0 || x >= sx_ || z < 0 || z >= sz_) return -1;
    return topAnyMap_[static_cast<size_t>(z) * sx_ + x];
}

float VoxelWorld::walkSurfaceY(int x, int z) const {
    int h = surfaceY(x, z);
    return h < 0 ? 0.f : static_cast<float>(h + 1);
}

int VoxelWorld::terrainTop(int x, int z) const {
    int y = surfaceY(x, z);
    while (y >= 0 && !isTerrain(getBlockId(x, y, z))) --y;
    return y;
}

void VoxelWorld::markChunkDirty(int ci, uint8_t flags) {
    if (ci < 0 || ci >= totalChunks_) return;
    uint8_t prev = dirtyFlags_[ci];
    if ((prev & flags) == flags) return;
    if (prev == 0) ++dirtyCount_;
    dirtyFlags_[ci] = static_cast<uint8_t>(prev | flags);
}

void VoxelWorld::clearDirty(int ci) {
    if (ci < 0 || ci >= totalChunks_) return;
    if (dirtyFlags_[ci] != 0) {
        dirtyFlags_[ci] = 0;
        --dirtyCount_;
    }
}

void VoxelWorld::rebuildMapsFromChunks() {
    std::fill(heightMap_.get(), heightMap_.get() + static_cast<size_t>(sx_) * sz_, int16_t(-1));
    std::fill(topAnyMap_.get(), topAnyMap_.get() + static_cast<size_t>(sx_) * sz_, int16_t(-1));
    int liquids = 0;
    for (int ci = 0; ci < totalChunks_; ++ci) {
        int slot = chunkMap_[ci];
        if (slot < 0) continue;
        int cx = ci % chunksX_;
        int rem = ci / chunksX_;
        int cz = rem % chunksZ_;
        int cy = rem / chunksZ_;
        const uint8_t* c = chunkBytesBySlot(slot);
        int xBase = cx << kChunkXShift;
        int yBase = cy << kChunkYShift;
        int zBase = cz << kChunkZShift;
        for (int ly = 0; ly < kChunkY; ++ly) {
            int y = yBase + ly;
            if (y >= sy_) continue;
            int yRow = ly << (kChunkXShift + kChunkZShift);
            for (int lz = 0; lz < kChunkZ; ++lz) {
                int z = zBase + lz;
                if (z >= sz_) continue;
                int row = yRow | (lz << kChunkXShift);
                size_t colRow = static_cast<size_t>(z) * sx_;
                for (int lx = 0; lx < kChunkX; ++lx) {
                    int x = xBase + lx;
                    if (x >= sx_) break;
                    uint8_t id = c[row | lx];
                    if (id == kAir) continue;
                    size_t col = colRow + x;
                    if (y > topAnyMap_[col]) topAnyMap_[col] = static_cast<int16_t>(y);
                    if (isLiquid(id)) {
                        ++liquids;
                    } else if (y > heightMap_[col]) {
                        heightMap_[col] = static_cast<int16_t>(y);
                    }
                }
            }
        }
    }
    waterBlocks_ = liquids;
    ++terrainVersion_;
}

void VoxelWorld::uploadChunks(const uint8_t* packed, int count) {
    // Preserve dirty flags? Load replaces the world, renderer does a full rebuild.
    std::fill(chunkMap_.get(), chunkMap_.get() + totalChunks_, -1);
    std::fill(dirtyFlags_.get(), dirtyFlags_.get() + totalChunks_, 0);
    dirtyCount_ = 0;
    allocatedChunks_ = 0;
    nextFreshSlot_ = 0;
    freeTop_ = 0;
    waterBlocks_ = 0;

    const uint8_t* p = packed;
    for (int i = 0; i < count; ++i) {
        int32_t ci = 0;
        std::memcpy(&ci, p, sizeof(int32_t));
        p += sizeof(int32_t);
        if (ci >= 0 && ci < totalChunks_) {
            int slot = allocChunk();
            if (slot >= 0) {
                chunkMap_[ci] = slot;
                std::memcpy(chunkBytesBySlot(slot), p, kChunkVolume);
            }
        }
        p += kChunkVolume;
    }
    rebuildMapsFromChunks();
}


void VoxelWorld::clearAllDirty() {
    std::fill(dirtyFlags_.get(), dirtyFlags_.get() + totalChunks_, uint8_t(0));
    dirtyCount_ = 0;
}

void VoxelWorld::buildTerrain(const int16_t* heights, const uint8_t* topIds, int waterLevel) {
    clearAllChunks();
    int maxCy = chunksY_ - 1;
    for (int cz = 0; cz < chunksZ_; ++cz) {
        int zStart = cz << kChunkZShift;
        int zEnd = std::min(sz_, zStart + kChunkZ);
        for (int cx = 0; cx < chunksX_; ++cx) {
            int xStart = cx << kChunkXShift;
            int xEnd = std::min(sx_, xStart + kChunkX);
            int maxH = 0;
            for (int z = zStart; z < zEnd; ++z) {
                size_t row = static_cast<size_t>(z) * sx_;
                for (int x = xStart; x < xEnd; ++x) {
                    int h = heights[row + x];
                    int colTop = h < waterLevel ? waterLevel : h;
                    if (colTop > maxH) maxH = colTop;
                }
            }
            if (maxH < 1) continue;
            int topCy = std::min(maxCy, maxH >> kChunkYShift);
            for (int cy = 0; cy <= topCy; ++cy) {
                int ci = (cy * chunksZ_ + cz) * chunksX_ + cx;
                int slot = allocChunk();
                if (slot < 0) continue;
                chunkMap_[ci] = slot;
                uint8_t* c = chunkBytesBySlot(slot);
                int yBase = cy << kChunkYShift;
                int yEnd = std::min(sy_ - 1, yBase + kChunkY - 1);
                for (int lz = 0; lz < kChunkZ; ++lz) {
                    int z = zStart + lz;
                    if (z >= sz_) break;
                    int rowBase = lz << kChunkXShift;
                    size_t colRow = static_cast<size_t>(z) * sx_;
                    for (int lx = 0; lx < kChunkX; ++lx) {
                        int x = xStart + lx;
                        if (x >= sx_) break;
                        int h = heights[colRow + x];
                        uint8_t top = topIds[colRow + x];
                        int colTop = h < waterLevel ? waterLevel : h;
                        if (colTop < yBase) continue;
                        int hi = std::min(colTop, yEnd);
                        for (int y = yBase; y <= hi; ++y) {
                            uint8_t id;
                            // Five-layer stone bedrock floor under every
                            // column (matches generateTerrainInternal's
                            // kBedrockLift): shallow/mire columns that would
                            // otherwise be all topsoil still read a thick
                            // stone base in the map's cross-section.
                            constexpr int kBedrock = 5;
                            if (y > h) {
                                id = kWater;
                                if (y < sy_) ++waterBlocks_;
                            } else if (y == h) id = top;
                            else if (y < kBedrock) id = (y == 0) ? kStoneDark : kStone;
                            else if (y > h - 4) {
                                if (top == kSand || top == kSandstone) id = kSandstone;
                                else if (top == kStone || top == kStoneDark || top == kSnow)
                                    id = (y > h - 2) ? kStoneDark : kStone;
                                else if (top == kBasalt || top == kMagma)
                                    id = kBasalt;
                                else if (top == kAsh)
                                    id = (y > h - 3) ? kAsh : kBasalt;
                                else if (top == kIce || top == kFrost)
                                    id = (y > h - 3) ? kFrost : kIce;
                                else if (top == kMud || top == kMoss)
                                    id = kMud;
                                else id = kDirt;
                            } else {
                                id = kStone;
                            }
                            int ly = y & (kChunkY - 1);
                            c[(ly << (kChunkXShift + kChunkZShift)) | rowBase | lx] = id;
                        }
                    }
                }
            }
        }
    }
    size_t cols = static_cast<size_t>(sx_) * sz_;
    for (size_t i = 0; i < cols; ++i) {
        int h = heights[i];
        heightMap_[i] = static_cast<int16_t>(h);
        topAnyMap_[i] = static_cast<int16_t>(h < waterLevel ? waterLevel : h);
    }
    ++terrainVersion_;
}

void VoxelWorld::copyColumnMaps(int startCol, int count, int16_t* heights, int16_t* tops) const {
    size_t total = static_cast<size_t>(sx_) * sz_;
    if (startCol < 0) startCol = 0;
    if (startCol >= static_cast<int>(total) || count <= 0) return;
    int n = static_cast<int>(std::min<size_t>(count, total - static_cast<size_t>(startCol)));
    std::memcpy(heights, heightMap_.get() + startCol, sizeof(int16_t) * n);
    std::memcpy(tops, topAnyMap_.get() + startCol, sizeof(int16_t) * n);
}

} // namespace sim
