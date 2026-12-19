#pragma once

#include "sim_types.h"
#include <memory>

namespace sim {

// Fixed-capacity Struct-of-Arrays water cell store.
// Parallel arrays hold cell coordinates/index and active flags; a pre-sized
// open-chain hash maps linear cell index -> slot. No allocations after init.
class WaterSystem {
public:
    static constexpr int kCapacity = 65536;
    static constexpr int kHashSize = 131072; // power of two

    WaterSystem();

    void reset();

    int cellCount() const { return count_; }
    int activeCount() const { return activeCount_; }

    bool contains(int idx) const { return findSlot(idx) >= 0; }
    int addCell(int idx, int sx, int sy, int sz);
    bool removeIndex(int idx);
    void wakeCell(int idx);
    void wakeAll();

    // Move queued active cells into the pre-allocated snapshot and clear their
    // active flags. Returns the snapshot count.
    int beginStep();
    const int32_t* snapshot() const { return snapshot_.get(); }

    int32_t cellIndex(int slot) const { return cellIdx_[slot]; }
    int32_t cellX(int slot) const { return cellX_[slot]; }
    int32_t cellY(int slot) const { return cellY_[slot]; }
    int32_t cellZ(int slot) const { return cellZ_[slot]; }

private:
    inline int bucketOf(int idx) const {
        uint32_t h = static_cast<uint32_t>(idx) * 2654435761u;
        return static_cast<int>(h & (kHashSize - 1));
    }
    int findSlot(int idx) const;
    void unlinkSlot(int slot);

    std::unique_ptr<int32_t[]> cellIdx_; // linear cell index per slot
    std::unique_ptr<int32_t[]> cellX_;
    std::unique_ptr<int32_t[]> cellY_;
    std::unique_ptr<int32_t[]> cellZ_;
    std::unique_ptr<uint8_t[]> cellActive_;
    std::unique_ptr<int32_t[]> chainNext_;
    std::unique_ptr<int32_t[]> buckets_;
    std::unique_ptr<int32_t[]> activeQueue_;
    std::unique_ptr<int32_t[]> snapshot_;
    int count_ = 0;
    int activeCount_ = 0;
};

} // namespace sim
