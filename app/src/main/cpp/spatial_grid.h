#pragma once

#include "sim_types.h"
#include <algorithm>

namespace sim {

// Uniform spatial hash grid over XZ with pre-allocated buckets and entry
// arrays. Callers reuse one grid per entity category; clear() is O(cells).
class SpatialGrid {
public:
    static constexpr int kCapacity = 4096;
    static constexpr int kMaxHeads = 64 * 64;

    explicit SpatialGrid(float cellSize = 96.f) : cellSize_(cellSize) {
        std::fill(heads_, heads_ + kMaxHeads, -1);
    }

    void configure(int worldSizeX, int worldSizeZ, float cell = 96.f) {
        cellSize_ = std::max(1.f, cell);
        cols_ = static_cast<int>(worldSizeX / cellSize_) + 1;
        rows_ = static_cast<int>(worldSizeZ / cellSize_) + 1;
        if (cols_ > 64) cols_ = 64;
        if (rows_ > 64) rows_ = 64;
        std::fill(heads_, heads_ + kMaxHeads, -1);
        count_ = 0;
    }

    void clear() {
        std::fill(heads_, heads_ + cols_ * rows_, -1);
        count_ = 0;
    }

    void add(float x, float z, int handle) {
        if (count_ >= kCapacity || cols_ <= 0) return;
        int cx = static_cast<int>(x / cellSize_);
        int cz = static_cast<int>(z / cellSize_);
        if (cx < 0) cx = 0;
        if (cx >= cols_) cx = cols_ - 1;
        if (cz < 0) cz = 0;
        if (cz >= rows_) cz = rows_ - 1;
        int cell = cz * cols_ + cx;
        int e = count_++;
        px_[e] = x;
        pz_[e] = z;
        payload_[e] = handle;
        next_[e] = heads_[cell];
        heads_[cell] = e;
    }

    bool anyWithin(float x, float z, float radius) const {
        if (count_ == 0) return false;
        float r2 = radius * radius;
        int c0x = clampCellX((x - radius) / cellSize_);
        int c1x = clampCellX((x + radius) / cellSize_);
        int c0z = clampCellZ((z - radius) / cellSize_);
        int c1z = clampCellZ((z + radius) / cellSize_);
        for (int cz = c0z; cz <= c1z; ++cz) {
            int rowBase = cz * cols_;
            for (int cx = c0x; cx <= c1x; ++cx) {
                for (int e = heads_[rowBase + cx]; e >= 0; e = next_[e]) {
                    float dx = px_[e] - x;
                    float dz = pz_[e] - z;
                    if (dx * dx + dz * dz <= r2) return true;
                }
            }
        }
        return false;
    }

    // Visits every stored entry within radius without allocating.
    template <typename Fn>
    void forEachWithin(float x, float z, float radius, Fn&& fn) const {
        if (count_ == 0) return;
        float r2 = radius * radius;
        int c0x = clampCellX((x - radius) / cellSize_);
        int c1x = clampCellX((x + radius) / cellSize_);
        int c0z = clampCellZ((z - radius) / cellSize_);
        int c1z = clampCellZ((z + radius) / cellSize_);
        for (int cz = c0z; cz <= c1z; ++cz) {
            int rowBase = cz * cols_;
            for (int cx = c0x; cx <= c1x; ++cx) {
                for (int e = heads_[rowBase + cx]; e >= 0; e = next_[e]) {
                    float dx = px_[e] - x;
                    float dz = pz_[e] - z;
                    if (dx * dx + dz * dz <= r2) fn(px_[e], pz_[e], payload_[e]);
                }
            }
        }
    }

    int nearest(float x, float z, float maxRadius, int excludeHandle = -1) {
        bestX_ = 0.f;
        bestZ_ = 0.f;
        bestDist2_ = 3.4e38f;
        if (count_ == 0) return -1;
        bool unlimited = maxRadius >= 3.4e38f;
        float r2 = unlimited ? 3.4e38f : maxRadius * maxRadius;
        int c0x = unlimited ? 0 : clampCellX((x - maxRadius) / cellSize_);
        int c1x = unlimited ? cols_ - 1 : clampCellX((x + maxRadius) / cellSize_);
        int c0z = unlimited ? 0 : clampCellZ((z - maxRadius) / cellSize_);
        int c1z = unlimited ? rows_ - 1 : clampCellZ((z + maxRadius) / cellSize_);
        int bestHandle = -1;
        float bestD = r2;
        for (int cz = c0z; cz <= c1z; ++cz) {
            int rowBase = cz * cols_;
            for (int cx = c0x; cx <= c1x; ++cx) {
                for (int e = heads_[rowBase + cx]; e >= 0; e = next_[e]) {
                    if (payload_[e] == excludeHandle) continue;
                    float dx = px_[e] - x;
                    float dz = pz_[e] - z;
                    float d2 = dx * dx + dz * dz;
                    if (d2 <= bestD) {
                        bestD = d2;
                        bestHandle = payload_[e];
                        bestX_ = px_[e];
                        bestZ_ = pz_[e];
                    }
                }
            }
        }
        bestDist2_ = bestD;
        return bestHandle;
    }

    float bestX() const { return bestX_; }
    float bestZ() const { return bestZ_; }
    float bestDist2() const { return bestDist2_; }
    int count() const { return count_; }

private:
    int clampCellX(float v) const {
        int c = static_cast<int>(v);
        if (c < 0) c = 0;
        if (c >= cols_) c = cols_ - 1;
        return c;
    }
    int clampCellZ(float v) const {
        int c = static_cast<int>(v);
        if (c < 0) c = 0;
        if (c >= rows_) c = rows_ - 1;
        return c;
    }

    float cellSize_ = 96.f;
    int cols_ = 0, rows_ = 0;
    int heads_[kMaxHeads];
    int next_[kCapacity];
    float px_[kCapacity];
    float pz_[kCapacity];
    int payload_[kCapacity];
    int count_ = 0;
    float bestX_ = 0.f;
    float bestZ_ = 0.f;
    float bestDist2_ = 3.4e38f;
};

} // namespace sim
