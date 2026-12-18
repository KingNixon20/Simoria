#include "water.h"
#include <algorithm>
#include <cstring>

namespace sim {

WaterSystem::WaterSystem() {
    cellIdx_.reset(new int32_t[kCapacity]);
    cellX_.reset(new int32_t[kCapacity]);
    cellY_.reset(new int32_t[kCapacity]);
    cellZ_.reset(new int32_t[kCapacity]);
    cellActive_.reset(new uint8_t[kCapacity]);
    chainNext_.reset(new int32_t[kCapacity]);
    buckets_.reset(new int32_t[kHashSize]);
    activeQueue_.reset(new int32_t[kCapacity]);
    snapshot_.reset(new int32_t[kCapacity]);
    reset();
}

void WaterSystem::reset() {
    count_ = 0;
    activeCount_ = 0;
    std::fill(buckets_.get(), buckets_.get() + kHashSize, -1);
    std::fill(cellActive_.get(), cellActive_.get() + kCapacity, uint8_t(0));
}

int WaterSystem::findSlot(int idx) const {
    int b = bucketOf(idx);
    for (int s = buckets_[b]; s >= 0; s = chainNext_[s]) {
        if (cellIdx_[s] == idx) return s;
    }
    return -1;
}

int WaterSystem::addCell(int idx, int sx, int sy, int sz) {
    int existing = findSlot(idx);
    if (existing >= 0) return existing;
    if (count_ >= kCapacity) return -1;
    int slot = count_++;
    cellIdx_[slot] = idx;
    int x = idx % sx;
    int rest = idx / sx;
    int z = rest % sz;
    int y = rest / sz;
    cellX_[slot] = x;
    cellY_[slot] = y;
    cellZ_[slot] = z;
    cellActive_[slot] = 0;
    int b = bucketOf(idx);
    chainNext_[slot] = buckets_[b];
    buckets_[b] = slot;
    (void)sy;
    return slot;
}

void WaterSystem::unlinkSlot(int slot) {
    int b = bucketOf(cellIdx_[slot]);
    int* p = &buckets_[b];
    while (*p >= 0 && *p != slot) p = &chainNext_[*p];
    if (*p == slot) *p = chainNext_[slot];
}

bool WaterSystem::removeIndex(int idx) {
    int slot = findSlot(idx);
    if (slot < 0) return false;
    unlinkSlot(slot);
    int last = --count_;
    if (last != slot) {
        int movedIdx = cellIdx_[last];
        cellIdx_[slot] = movedIdx;
        cellX_[slot] = cellX_[last];
        cellY_[slot] = cellY_[last];
        cellZ_[slot] = cellZ_[last];
        cellActive_[slot] = cellActive_[last];
        chainNext_[slot] = chainNext_[last];
        int b = bucketOf(movedIdx);
        int* p = &buckets_[b];
        while (*p >= 0 && *p != last) p = &chainNext_[*p];
        if (*p == last) *p = slot;
    }
    return true;
}

void WaterSystem::wakeCell(int idx) {
    int slot = findSlot(idx);
    if (slot < 0 || cellActive_[slot]) return;
    cellActive_[slot] = 1;
    if (activeCount_ < kCapacity) activeQueue_[activeCount_++] = idx;
}

void WaterSystem::wakeAll() {
    int n = count_;
    for (int s = 0; s < n; ++s) {
        if (!cellActive_[s]) {
            cellActive_[s] = 1;
            if (activeCount_ < kCapacity) activeQueue_[activeCount_++] = cellIdx_[s];
        }
    }
}

int WaterSystem::beginStep() {
    int n = activeCount_;
    activeCount_ = 0;
    for (int i = 0; i < n; ++i) {
        int idx = activeQueue_[i];
        snapshot_[i] = idx;
        int slot = findSlot(idx);
        if (slot >= 0) cellActive_[slot] = 0;
    }
    return n;
}

} // namespace sim
