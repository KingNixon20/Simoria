#include "simulation.h"
#include <algorithm>
#include <cmath>

namespace sim {

namespace {
constexpr float kStageCanopy[6] = {3.f, 5.5f, 8.5f, 11.5f, 14.5f, 17.5f};
constexpr int kStageTrunk[6] = {4, 12, 22, 36, 54, 74};
constexpr float kStageSeconds[5] = {4.f, 6.f, 8.f, 12.f, 16.f};
// Per-age house build costs [level-1][phase]. Age 1 is a cheap first hut so
// the opening discovery stays reachable; later ages trade up in stone and ore.
constexpr int kHouseReqWood[6][5] = {
    {0,  8, 16, 22,  0},   // L1 Dawn hut
    {0, 14, 30, 46, 54},   // L2 Settlement (original cost table)
    {0, 16, 34, 50, 58},   // L3 Forge
    {0, 18, 38, 56, 64},   // L4 Legacy hall
    {0, 22, 44, 64, 74},   // L5 Borough manor
    {0, 26, 50, 72, 84},   // L6 City hall residence
};
constexpr int kHouseReqRock[6][5] = {
    {6,  6,  6,  6,  0},
    {10, 10, 10, 10, 16},
    {12, 12, 14, 14, 20},
    {14, 14, 16, 16, 24},
    {16, 16, 18, 18, 28},
    {18, 18, 20, 20, 32},
};
constexpr int kHouseReqOre[6][5] = {
    {0, 0, 0, 0,  0},
    {0, 0, 0, 0,  6},
    {0, 0, 0, 4, 10},
    {0, 0, 4, 8, 14},
    {0, 0, 4, 10, 18},
    {0, 4, 6, 12, 22},
};

// --- Community buildings ---------------------------------------------------
// One civic structure per settlement age (see CommunityStyle). Each is
// staged by a self-driven clock — kCommunityPhaseSeconds per stage, five
// stages — instead of villager hauling, so the dwelling economy and its AI
// stay untouched while the structure visibly rises block by block.
constexpr float kCommunityPhaseSeconds = 12.f;
// Tallest block a community model stacks above its foundation pad; site
// selection rejects ground where pad + this would reach the world ceiling.
constexpr int kCommunityMaxY = 16;

// One visual model per settlement age (same 9x9 footprint for every age so
// site selection, clearing and resident assignment stay shared; ages differ
// in wall/roof materials, roof height and ornament).
struct HouseModel {
    uint8_t wall;       // wall courses material
    uint8_t roof;       // stepped roof slab material
    uint8_t trim;       // eave trim + door frame material
    uint8_t post;       // frame posts / pilasters
    int wallH;          // wall courses above the foundation
    int roofTiers;      // stepped roof layers (extras raise a cupola)
    bool chimney;       // stone chimney + ember vent
    bool lanterns;      // ember lanterns flanking the door
    bool oreInlay;      // ore corner inlays (+ ore roof cap)
    bool secondChimney; // twin chimneys on the Legacy hall
};
constexpr HouseModel kHouseModels[6] = {
    // L1 Dawn: humble plank hut, low roof, no ornament.
    {kHutWall, kHutRoof, kWoodDark, kWoodDark, 4, 3, false, false, false, false},
    // L2 Settlement: the original detailed house (timber frame, chimney).
    {kHutWall, kHutRoof, kWoodDark, kWoodDark, 5, 6, true, true, true, false},
    // L3 Forge: stone walls, taller slate roof, ore-lit corners.
    {kKeepStone, kKeepRoof, kWoodDark, kKeepStone, 5, 7, true, true, true, false},
    // L4 Legacy hall: tall stone keep, ore trim + roof cap, twin chimneys.
    {kKeepStone, kKeepRoof, kOre, kKeepStone, 6, 8, true, true, true, true},
    // L5 Borough manor: dark-stone walls, sandstone dressings, taller still.
    {kStoneDark, kKeepRoof, kSandstone, kKeepStone, 7, 9, true, true, true, true},
    // L6 City residence: ore-crowned keep, the grandest of the row.
    {kKeepStone, kKeepRoof, kOre, kOre, 8, 10, true, true, true, true},
};
static_assert(sizeof(kHouseModels) / sizeof(kHouseModels[0]) == kAgeCount,
              "one house model per settlement age");

inline bool isTreeLeafBlock(uint8_t b) {
    switch (b) {
        case kLeavesPine:
        case kLeavesOlive:
        case kLeavesAmber:
        case kLeavesOak:
        case kLeavesOakLight:
        case kLeavesOliveLight:
        case kLeavesAmberLight:
            return true;
        default:
            return false;
    }
}

inline bool reached(float x, float z, float tx, float tz, float eps) {
    float dx = tx - x, dz = tz - z;
    return dx * dx + dz * dz < eps * eps;
}
/**
 * Blocks a house rebuild may safely clear. Everything the house models emit
 * is erasable; neighbouring structures (barns, stockyard pads, graves) and
 * natural ground are not, so an age-up can never eat another building even
 * if the sites sit closer than the placement rules intended.
 */
inline bool isHouseErasable(uint8_t id) {
    if (id == kAir) return false;
    if (isTerrain(id)) return false;
    switch (id) {
        case kBarnWall:
        case kBarnRoof:
        case kStockpile:
        case kStockBorder:
        case kStockWood:
        case kStockFood:
        case kGrave:
            return false;
        default:
            return true;
    }
}
inline void pickWander(Rng& rng, float cx, float cz, float bounds,
                       float minFrac, float span, float& tx, float& tz) {
    float ang = rng.nextFloat() * 6.2831855f;
    float rad = (minFrac + rng.nextFloat() * span) * bounds;
    tx = cx + std::cos(ang) * rad;
    tz = cz + std::sin(ang) * rad;
}
} // namespace

// ---------------------------------------------------------------------------
// Trees / flora
// ---------------------------------------------------------------------------
int Simulation::treeTrunkHeight(int style, int stage) const {
    int st = std::max(0, std::min(5, stage));
    float f = style == 0 ? 1.12f : style == 1 ? 0.78f : style == 2 ? 0.86f : 1.f;
    return std::max(3, static_cast<int>(kStageTrunk[st] * f));
}

float Simulation::treeCanopyRadius(int style, int stage) const {
    int st = std::max(0, std::min(5, stage));
    float f = style == 0 ? 0.80f : style == 1 ? 1.f : style == 2 ? 0.92f : 1.f;
    return std::max(2.4f, kStageCanopy[st] * f);
}

void Simulation::fillWoodSquare(int x, int z, int y, int half, uint8_t type) {
    if (half <= 0) {
        if (world_.isAir(x, y, z)) world_.setBlockId(x, y, z, type);
        return;
    }
    for (int dz = -half; dz < half; ++dz) {
        for (int dx = -half; dx < half; ++dx) {
            int bx = x + dx, bz = z + dz;
            if (world_.isAir(bx, y, bz)) world_.setBlockId(bx, y, bz, type);
        }
    }
}

void Simulation::placeLeafCluster(int cx, int cy, int cz, float radius,
                                  uint8_t idA, uint8_t idB, int seedSalt) {
    float rx = radius;
    float ry = radius * 0.7f;
    int limX = static_cast<int>(std::ceil(rx));
    int limY = static_cast<int>(std::ceil(ry));
    int sy = world_.sizeY();
    int r2 = static_cast<int>(rx * rx);
    for (int dy = -limY; dy <= limY; ++dy) {
        int y = cy + dy;
        if (y < 0 || y >= sy) continue;
        for (int dz = -limX; dz <= limX; ++dz) {
            for (int dx = -limX; dx <= limX; ++dx) {
                if (dx * dx + dz * dz + dy * dy * 2 > r2) continue;
                int h = (dx * 73856093) ^ (dy * 19349663) ^ (dz * 83492791) ^ (seedSalt * 2654435);
                if ((h & 7) == 0) continue; // ragged edge
                int x = cx + dx, z = cz + dz;
                if (!world_.inBounds(x, y, z)) continue;
                if (world_.getBlockId(x, y, z) != kAir) continue;
                world_.setBlockId(x, y, z, ((h >> 3) & 3) == 0 ? idB : idA);
            }
        }
    }
}

void Simulation::placeSaplingStage(int x, int z, int baseY, int style, int stage) {
    int st = std::max(0, std::min(5, stage));
    int sp = std::max(0, std::min(3, style));
    int sy = world_.sizeY();
    int headroomCap = std::max(6, sy - 1 - baseY - 14);
    int maxTrunk = std::min(treeTrunkHeight(sp, 5), headroomCap);
    int trunkH = std::min(treeTrunkHeight(sp, st), headroomCap);
    float canopyR = treeCanopyRadius(sp, st);
    float maxCanopy = treeCanopyRadius(sp, 5);
    float progress = clampf(canopyR / maxCanopy, 0.28f, 1.f);

    uint32_t seedHash = static_cast<uint32_t>(x * 374761393) ^
                        static_cast<uint32_t>(z * 668265263) ^
                        static_cast<uint32_t>(sp * 2246822519u);
    Rng trng((static_cast<uint64_t>(seedHash) << 32) ^ 0x9E3779B97F4A7C15ULL);
    float phaseX = trng.nextFloat() * 6.283f;
    float phaseZ = trng.nextFloat() * 6.283f;
    float leanBase = sp == 1 ? 2.6f : sp == 2 ? 1.7f : sp == 3 ? 1.2f : 0.5f;
    float leanX = leanBase * (0.7f + trng.nextFloat() * 0.5f);
    float leanZ = leanBase * (0.7f + trng.nextFloat() * 0.5f);
    float maxTrunkF = std::max(1.f, static_cast<float>(maxTrunk));
    auto trunkOx = [&](int y) {
        return static_cast<int>(std::lround(std::sin(phaseX + y * 0.13f) * leanX * (y / maxTrunkF)));
    };
    auto trunkOz = [&](int y) {
        return static_cast<int>(std::lround(std::cos(phaseZ + y * 0.11f) * leanZ * (y / maxTrunkF)));
    };

    uint8_t leafA = sp == 0 ? kLeavesPine : sp == 1 ? kLeavesOlive : sp == 2 ? kLeavesAmber : kLeavesOak;
    uint8_t leafB = sp == 0 ? kLeavesPine : sp == 1 ? kLeavesOliveLight : sp == 2 ? kLeavesAmberLight : kLeavesOakLight;

    // Trunk: thin tapered column growing monotonically as stages advance.
    for (int y = 0; y < trunkH; ++y) {
        int yy = baseY + y;
        if (yy < 0 || yy >= sy) break;
        int ox = trunkOx(y);
        int oz = trunkOz(y);
        int half;
        if (y == 0) half = trunkH <= 6 ? 1 : 2;
        else if (trunkH <= 6) half = (y == trunkH - 1) ? 0 : 1;
        else if (y < 3) half = 1;
        else half = (y * 100 / trunkH >= 82) ? 0 : 1;
        uint8_t type = y <= 1 ? kWoodDark : kWood;
        fillWoodSquare(x + ox, z + oz, yy, half, type);
    }
    // Root collar for oak/amber.
    if (sp == 3 || sp == 2) {
        int reach = sp == 3 ? 4 : 3;
        for (int dir = 0; dir < 4; ++dir) {
            float ang = dir * 1.5708f + 0.78f;
            float dx = std::cos(ang), dz = std::sin(ang);
            for (int step = 2; step <= reach; ++step) {
                int rx = static_cast<int>(std::lround(x + dx * step));
                int rz = static_cast<int>(std::lround(z + dz * step));
                fillWoodSquare(rx, rz, baseY, step <= 2 ? 1 : 0, kWoodDark);
            }
        }
    }

    // Branches + leaf tufts (incremental: only air cells are filled).
    int branchCount = sp == 3 ? 7 : 6;
    float golden = 2.399963f + trng.nextFloat() * 0.5f;
    for (int i = 0; i < branchCount; ++i) {
        float t = static_cast<float>(i) / static_cast<float>(std::max(1, branchCount - 1));
        int attach = std::max(2, static_cast<int>(std::lround(maxTrunk * (sp == 0 ? (0.18f + 0.74f * t) : (0.36f + 0.46f * t)))));
        if (attach > trunkH - 1) continue;
        float ang = sp == 0 ? trng.nextFloat() * 6.283f
                            : (i * golden + (trng.nextFloat() - 0.5f) * 0.6f);
        float lenScale = sp == 1 ? 1.12f : sp == 2 ? 0.92f : 1.f;
        float len;
        float rise;
        if (sp == 0) {
            len = maxCanopy * (1.f - 0.78f * t) * (0.75f + trng.nextFloat() * 0.32f);
            rise = -0.08f;
        } else {
            len = maxCanopy * (0.42f + trng.nextFloat() * 0.28f) * (1.f - 0.16f * t) * lenScale;
            float riseBase = sp == 1 ? 0.24f : sp == 3 ? 0.42f : 0.46f;
            rise = riseBase * (0.8f + trng.nextFloat() * 0.4f);
        }
        len *= (0.40f + 0.60f * progress);
        if (len < 1.5f) continue;
        int ax = x + trunkOx(attach);
        int ay = baseY + attach;
        int az = z + trunkOz(attach);
        if (sp == 0) {
            for (int k = 0; k < 4; ++k) {
                float a2 = ang + k * 1.5708f;
                float dx = std::cos(a2), dz = std::sin(a2);
                float bl = len * 0.82f;
                int steps = std::max(1, static_cast<int>(bl));
                for (int s = 0; s <= steps; ++s) {
                    int bx = static_cast<int>(std::lround(ax + dx * s));
                    int by = static_cast<int>(std::lround(ay + rise * s));
                    int bz = static_cast<int>(std::lround(az + dz * s));
                    if (world_.inBounds(bx, by, bz) && world_.isAir(bx, by, bz))
                        world_.setBlockId(bx, by, bz, kWood);
                }
                int tipX = static_cast<int>(std::lround(ax + dx * bl));
                int tipZ = static_cast<int>(std::lround(az + dz * bl));
                int tipY = static_cast<int>(std::lround(ay + rise * bl));
                float tuftR = clampf(bl * 0.42f, 1.7f, 4.9f) * (0.55f + 0.45f * progress);
                placeLeafCluster(tipX, tipY + 1, tipZ, tuftR, leafA, leafB, i * 13 + k);
                if (progress > 0.5f) {
                    int midX = static_cast<int>(std::lround(ax + dx * bl * 0.6f));
                    int midZ = static_cast<int>(std::lround(az + dz * bl * 0.6f));
                    int midY = static_cast<int>(std::lround(ay + rise * bl * 0.6f));
                    float mr = std::max(1.4f, tuftR * 0.62f);
                    placeLeafCluster(midX, midY + 1, midZ, mr, leafA, leafB, i * 17 + k);
                }
            }
        } else {
            float dx = std::cos(ang), dz = std::sin(ang);
            int steps = std::max(1, static_cast<int>(len));
            for (int s = 0; s <= steps; ++s) {
                int bx = static_cast<int>(std::lround(ax + dx * s));
                int by = static_cast<int>(std::lround(ay + rise * s));
                int bz = static_cast<int>(std::lround(az + dz * s));
                if (world_.inBounds(bx, by, bz) && world_.isAir(bx, by, bz))
                    world_.setBlockId(bx, by, bz, kWood);
            }
            int tipX = static_cast<int>(std::lround(ax + dx * len));
            int tipZ = static_cast<int>(std::lround(az + dz * len));
            int tipY = static_cast<int>(std::lround(ay + rise * len));
            float cr = maxCanopy * (0.19f + trng.nextFloat() * 0.12f);
            cr = std::max(1.6f, cr * (0.42f + 0.58f * progress));
            placeLeafCluster(tipX, tipY + 1, tipZ, cr, leafA, leafB, i * 23);
            if (progress > 0.45f) {
                int midX = static_cast<int>(std::lround(ax + dx * len * 0.56f));
                int midZ = static_cast<int>(std::lround(az + dz * len * 0.56f));
                int midY = static_cast<int>(std::lround(ay + rise * len * 0.56f));
                float mr = std::max(1.3f, cr * 0.58f);
                placeLeafCluster(midX, midY + 1, midZ, mr, leafA, leafB, i * 29);
            }
            // Secondary twig.
            float twAng = ang + (i & 1 ? 0.85f : -0.85f);
            float twLen = len * 0.42f;
            if (twLen >= 1.2f) {
                float tdx = std::cos(twAng), tdz = std::sin(twAng);
                int sx0 = static_cast<int>(std::lround(ax + dx * len * 0.62f));
                int sz0 = static_cast<int>(std::lround(az + dz * len * 0.62f));
                int sy0 = static_cast<int>(std::lround(ay + rise * len * 0.62f));
                int tsteps = std::max(1, static_cast<int>(twLen));
                for (int s = 0; s <= tsteps; ++s) {
                    int bx = static_cast<int>(std::lround(sx0 + tdx * s));
                    int by = static_cast<int>(std::lround(sy0 + 0.35f * s));
                    int bz = static_cast<int>(std::lround(sz0 + tdz * s));
                    if (world_.inBounds(bx, by, bz) && world_.isAir(bx, by, bz))
                        world_.setBlockId(bx, by, bz, kWood);
                }
                float tr = std::max(1.4f, cr * 0.85f);
                placeLeafCluster(static_cast<int>(std::lround(sx0 + tdx * twLen)),
                                 static_cast<int>(std::lround(sy0 + 0.35f * twLen)) + 1,
                                 static_cast<int>(std::lround(sz0 + tdz * twLen)),
                                 tr, leafA, leafB, i * 31 + 7);
            }
        }
    }

    // Terminal crown / spire at the current trunk top.
    int topY = baseY + trunkH - 1;
    int topOx = trunkOx(std::max(0, trunkH - 1));
    int topOz = trunkOz(std::max(0, trunkH - 1));
    if (sp == 0) {
        int spireH = std::max(2, static_cast<int>(3.f + canopyR * 0.34f));
        for (int i = 0; i < spireH; ++i) {
            float t = static_cast<float>(i) / std::max(1, spireH - 1);
            float r = maxCanopy * 0.24f * (1.f - 0.72f * t) * (0.5f + 0.5f * progress);
            r = std::max(1.4f, r);
            placeLeafCluster(x + topOx, topY + 1 + i, z + topOz, r, leafA, leafB, 900 + i);
        }
    } else {
        float crownR = std::max(1.8f, maxCanopy * 0.34f * (0.45f + 0.55f * progress));
        placeLeafCluster(x + topOx, topY + 1, z + topOz, crownR, leafA, leafB, 950);
        placeLeafCluster(x + topOx, topY + 1 + static_cast<int>(crownR * 0.5f), z + topOz,
                         crownR * 0.7f, leafA, leafB, 951);
    }
}

void Simulation::fillBoxIfAir(int x, int y, int z, int sx, int sy, int sz, uint8_t type) {
    for (int yy = y; yy < y + sy; ++yy) {
        for (int zz = z; zz < z + sz; ++zz) {
            for (int xx = x; xx < x + sx; ++xx) {
                if (world_.isAir(xx, yy, zz)) world_.setBlockId(xx, yy, zz, type);
            }
        }
    }
}

void Simulation::placeCluster(int x, int y, int z, uint8_t type) {
    fillBoxIfAir(x, y, z, kObjectSize, kObjectSize, kObjectSize, type);
}

void Simulation::clearCluster(int x, int y, int z, uint8_t type) {
    for (int yy = y; yy < y + kObjectSize; ++yy) {
        for (int zz = z; zz < z + kObjectSize; ++zz) {
            for (int xx = x; xx < x + kObjectSize; ++xx) {
                if (world_.getBlockId(xx, yy, zz) == type) world_.setBlockId(xx, yy, zz, kAir);
            }
        }
    }
}

void Simulation::dropAcorns(int spIdx) {
    int slots = kMaxAcorns - acCount_;
    if (slots <= 0) return;
    int count = std::min(1 + rng_.nextInt(2), slots);
    float maxR = treeCanopyRadius(3, 5);
    // Land past the parent's crown *and* past the clear ring: an acorn that
    // drops inside kAcornClearRadius of its own parent can never germinate,
    // and the extra reach is what keeps new oaks spread off the parent.
    float minD = std::max(kAcornClearRadius + 2.f, maxR * 1.15f);
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int baseY = spBaseY_[spIdx];
    int x0 = spX_[spIdx], z0 = spZ_[spIdx];
    int headroom = sy - 1 - baseY - 14;
    int trunkH = std::min(treeTrunkHeight(3, 5), std::max(3, headroom));
    for (int i = 0; i < count; ++i) {
        float ang = rng_.nextFloat() * 6.2831855f;
        float dist = minD + rng_.nextFloat() * maxR * 0.25f;
        float ax = clampf(x0 + std::cos(ang) * dist, 2.f, sx - 3.f);
        float az = clampf(z0 + std::sin(ang) * dist, 2.f, sz - 3.f);
        float ay = std::min(baseY + trunkH * (0.55f + rng_.nextFloat() * 0.25f),
                            static_cast<float>(sy - 2));
        int i2 = acCount_++;
        acX_[i2] = ax; acY_[i2] = ay; acZ_[i2] = az;
        acVy_[i2] = 0.f;
        acVx_[i2] = (rng_.nextFloat() - 0.5f) * 2.5f;
        acVz_[i2] = (rng_.nextFloat() - 0.5f) * 2.5f;
        acLanded_[i2] = 0;
        acLife_[i2] = 0.f;
    }
}

int Simulation::acornGroundY(int x, int z, int fromY) const {
    int sy = world_.sizeY();
    int y = std::max(0, std::min(sy - 1, fromY));
    while (y >= 0) {
        uint8_t b = world_.getBlockId(x, y, z);
        if (b != kAir && !isFoliage(b) && !isLiquid(b)) return y + 1;
        --y;
    }
    return 1;
}

void Simulation::updateAcorns(float dt) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int i = 0;
    while (i < acCount_) {
        bool remove = false;
        // Germination (and its clearance ring walk) opens only on the frames
        // where the rest timer crosses a kAcornClearHz boundary.
        bool clearanceDue = false;
        if (!acLanded_[i]) {
            acVy_[i] = std::max(-90.f, acVy_[i] - kAcornGravity * dt);
            acX_[i] = clampf(acX_[i] + acVx_[i] * dt, 1.f, sx - 2.f);
            acZ_[i] = clampf(acZ_[i] + acVz_[i] * dt, 1.f, sz - 2.f);
            int ix = std::max(1, std::min(sx - 2, static_cast<int>(std::floor(acX_[i]))));
            int iz = std::max(1, std::min(sz - 2, static_cast<int>(std::floor(acZ_[i]))));
            int ground = acornGroundY(ix, iz, std::min(sy - 1, static_cast<int>(acY_[i])));
            acY_[i] += acVy_[i] * dt;
            if (acY_[i] <= static_cast<float>(ground)) {
                acY_[i] = static_cast<float>(ground);
                acVy_[i] = acVx_[i] = acVz_[i] = 0.f;
                acLanded_[i] = 1;
                acLife_[i] = 0.f;
            } else {
                ++i;
                continue;
            }
        } else {
            float prevLife = acLife_[i];
            acLife_[i] += dt;
            if (acLife_[i] > kAcornRestSeconds) {
                remove = true;
            } else {
                clearanceDue = static_cast<int>(prevLife * kAcornClearHz) !=
                              static_cast<int>(acLife_[i] * kAcornClearHz);
                int ix = std::max(1, std::min(sx - 2, static_cast<int>(std::floor(acX_[i]))));
                int iz = std::max(1, std::min(sz - 2, static_cast<int>(std::floor(acZ_[i]))));
                int ground = acornGroundY(ix, iz, std::min(sy - 1, static_cast<int>(acY_[i])));
                acY_[i] = static_cast<float>(ground);
            }
        }
        if (!remove) {
            int ix = std::max(1, std::min(sx - 2, static_cast<int>(std::floor(acX_[i]))));
            int iz = std::max(1, std::min(sz - 2, static_cast<int>(std::floor(acZ_[i]))));
            if (tryGerminateAcorn(ix, iz, static_cast<int>(acY_[i]), clearanceDue)) remove = true;
        }
        if (remove) {
            --acCount_;
            if (i < acCount_) {
                acX_[i] = acX_[acCount_]; acY_[i] = acY_[acCount_]; acZ_[i] = acZ_[acCount_];
                acVx_[i] = acVx_[acCount_]; acVy_[i] = acVy_[acCount_]; acVz_[i] = acVz_[acCount_];
                acLanded_[i] = acLanded_[acCount_]; acLife_[i] = acLife_[acCount_];
            }
        } else {
            ++i;
        }
    }
}

/**
 * True when nothing of the built world stands inside the acorn's clear ring:
 * no living tree trunk (world-gen, planted or grown-from-acorn) within
 * [kAcornClearRadius], and no house/barn footprint that close either. Foliage
 * and ground cover are ignored — they are not "trees or buildings".
 */
bool Simulation::acornAreaClear(int ix, int iz) const {
    const float clearR2 = kAcornClearRadius * kAcornClearRadius;
    for (int i = 0; i < reCount_; ++i) {
        if (!reAlive_[i] || reKind_[i] != TREE) continue;
        float dx = reX_[i] - static_cast<float>(ix);
        float dz = reZ_[i] - static_cast<float>(iz);
        if (dx * dx + dz * dz < clearR2) return false;
    }
    // Buildings keep the ring clear measured from their footprint edge:
    // houses are 9x9 (±kHouseHalf), barns 5x5 (±2).
    const float bR = kAcornClearRadius + static_cast<float>(kHouseHalf);
    const float bR2 = bR * bR;
    for (int i = 0; i < houseCount_; ++i) {
        float dx = static_cast<float>(houseX_[i]) - static_cast<float>(ix);
        float dz = static_cast<float>(houseZ_[i]) - static_cast<float>(iz);
        if (dx * dx + dz * dz < bR2) return false;
    }
    const float barnR = kAcornClearRadius + 2.f;
    const float barnR2 = barnR * barnR;
    for (int i = 0; i < barnCount_; ++i) {
        float dx = static_cast<float>(barnX_[i]) - static_cast<float>(ix);
        float dz = static_cast<float>(barnZ_[i]) - static_cast<float>(iz);
        if (dx * dx + dz * dz < barnR2) return false;
    }
    return true;
}

bool Simulation::tryGerminateAcorn(int ix, int iz, int groundTop, bool checkClearance) {
    // The caller throttles this gate to kAcornClearHz: on the frames it is
    // closed the acorn simply rests instead of re-walking the clear ring.
    if (!checkClearance) return false;
    int sy = world_.sizeY();
    int soilY = groundTop - 1;
    if (soilY < 0 || groundTop >= sy - 8) return false;
    if (!isSoil(world_.getBlockId(ix, soilY, iz))) return false;
    if (!acornAreaClear(ix, iz)) return false;
    for (int y = groundTop; y < sy; ++y) {
        if (world_.getBlockId(ix, y, iz) != kAir) return false;
    }
    int style = 3;
    placeSaplingStage(ix, iz, groundTop, style, 0);
    spreadGrass(ix, iz, 6.f);
    int headroom = sy - 1 - groundTop - 14;
    int trunkH = std::min(treeTrunkHeight(style, 0), std::max(3, headroom));
    if (reCount_ < kMaxResources && spCount_ < kMaxSaplings) {
        int ri = reCount_++;
        reId_[ri] = nextResourceId_++;
        reKind_[ri] = TREE;
        reX_[ri] = static_cast<float>(ix);
        reY_[ri] = static_cast<float>(groundTop);
        reZ_[ri] = static_cast<float>(iz);
        reAmount_[ri] = static_cast<float>(trunkH);
        reAlive_[ri] = 1;
        int si = spCount_++;
        spX_[si] = ix; spZ_[si] = iz; spBaseY_[si] = groundTop;
        spStyle_[si] = style; spStage_[si] = 0;
        spAge_[si] = 0.f; spAcornTimer_[si] = 0.f;
        spNode_[si] = ri;
    }
    awardXp(12);
    return true;
}

void Simulation::startTreeFall(int resIdx, float fromX, float fromZ, float fromY) {
    (void)fromY;
    if (resIdx < 0 || resIdx >= reCount_ || !reAlive_[resIdx]) return;
    if (reKind_[resIdx] != TREE) return;

    int sx = world_.sizeX(), sz = world_.sizeZ();
    int tx = static_cast<int>(std::lround(reX_[resIdx]));
    int tz = static_cast<int>(std::lround(reZ_[resIdx]));
    float baseY = reY_[resIdx];
    float trunkH = std::max(3.f, reAmount_[resIdx]);

    int style = 3;
    float canopyR = treeCanopyRadius(3, 5);
    // Detach the linked sapling record (style/canopy + no further acorns).
    for (int i = 0; i < spCount_; ++i) {
        if (spNode_[i] != resIdx) continue;
        style = spStyle_[i];
        canopyR = treeCanopyRadius(style, spStage_[i]);
        int last = --spCount_;
        if (i != last) {
            spX_[i] = spX_[last]; spZ_[i] = spZ_[last]; spBaseY_[i] = spBaseY_[last];
            spStyle_[i] = spStyle_[last]; spStage_[i] = spStage_[last];
            spAge_[i] = spAge_[last]; spAcornTimer_[i] = spAcornTimer_[last];
            spNode_[i] = spNode_[last];
        }
        break;
    }
    if (canopyR < 3.f) canopyR = 3.f;

    // Clear the standing tree from the world; the falling-tree entity mesh
    // takes over visually until it lands. Walk each column down from its top
    // solid block instead of scanning the whole rad×rad×height volume:
    // ground columns cost one probe and stop immediately, canopy columns stop
    // at the first non-tree block (air gap or ground below the roots).
    int rad = static_cast<int>(std::ceil(canopyR)) + 3;
    int x0 = std::max(1, tx - rad), x1 = std::min(sx - 2, tx + rad);
    int z0 = std::max(1, tz - rad), z1 = std::min(sz - 2, tz + rad);
    int y0 = std::max(1, static_cast<int>(baseY));
    for (int z = z0; z <= z1; ++z) {
        for (int x = x0; x <= x1; ++x) {
            for (int y = world_.surfaceY(x, z); y >= y0; --y) {
                uint8_t b = world_.getBlockId(x, y, z);
                if (b == kWood || b == kWoodDark || isTreeLeafBlock(b)) {
                    setBlockTracked(x, y, z, kAir);
                } else {
                    break;
                }
            }
        }
    }

    float dx = reX_[resIdx] - fromX;
    float dz = reZ_[resIdx] - fromZ;
    float d2 = dx * dx + dz * dz;
    float yaw = d2 > 0.01f ? std::atan2(dz, dx)
                           : rng_.nextFloat() * 6.2831855f;

    reAlive_[resIdx] = 0;
    reAmount_[resIdx] = 0.f;

    if (fallingCount_ >= kMaxFallingTrees) {
        // Extremely rare: retire the oldest animation immediately.
        dropLogsFromFallingTree(0);
        falling_[0] = falling_[fallingCount_ - 1];
        --fallingCount_;
    }
    FallingTree& ft = falling_[fallingCount_++];
    ft.x = reX_[resIdx]; ft.y = baseY; ft.z = reZ_[resIdx];
    ft.yaw = yaw;
    ft.timer = 0.f;
    ft.duration = kTreeFallDuration;
    ft.trunkH = trunkH;
    ft.canopyR = canopyR;
    ft.style = style;
    awardXp(10);
}

void Simulation::dropLogsFromFallingTree(int idx) {
    if (idx < 0 || idx >= fallingCount_) return;
    const FallingTree& ft = falling_[idx];
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    float dirX = std::cos(ft.yaw), dirZ = std::sin(ft.yaw);
    float perpX = -dirZ, perpZ = dirX;
    float fallLen = std::max(4.f, std::min(ft.trunkH * 0.75f, 44.f));
    int logCount = std::min(48, 16 + static_cast<int>(ft.trunkH * 0.5f));
    int placed = 0;
    for (int i = 0; i < logCount; ++i) {
        float t = (i + 0.5f) / static_cast<float>(logCount);
        float dist = t * fallLen;
        // Wider scatter toward the crown impact point.
        float width = 1.4f + t * (1.2f + ft.canopyR * 0.16f);
        float lateral = (rng_.nextFloat() - 0.5f) * 2.f * width;
        float gx = ft.x + dirX * dist + perpX * lateral;
        float gz = ft.z + dirZ * dist + perpZ * lateral;
        int ix = static_cast<int>(std::floor(gx));
        int iz = static_cast<int>(std::floor(gz));
        if (ix < 1 || ix >= sx - 1 || iz < 1 || iz >= sz - 1) continue;
        int top = world_.surfaceY(ix, iz);
        if (top < 1 || top >= sy - 2) continue;
        uint8_t tb = world_.getBlockId(ix, top, iz);
        if (isLiquid(tb)) continue;
        int y = top + 1;
        int stack = 0;
        while (y < sy - 1 && world_.getBlockId(ix, y, iz) == kLog && stack < 3) {
            ++y; ++stack;
        }
        if (y >= sy - 1) continue;
        uint8_t cur = world_.getBlockId(ix, y, iz);
        if (cur != kAir && !isFoliage(cur)) continue;
        setBlockTracked(ix, y, iz, kLog);
        ++placed;
    }
    if (placed > 0 && reCount_ < kMaxResources) {
        float cx = ft.x + dirX * fallLen * 0.45f;
        float cz = ft.z + dirZ * fallLen * 0.45f;
        int ix = std::max(2, std::min(sx - 3, static_cast<int>(std::floor(cx))));
        int iz = std::max(2, std::min(sz - 3, static_cast<int>(std::floor(cz))));
        int top = world_.surfaceY(ix, iz);
        int ri = reCount_++;
        reId_[ri] = nextResourceId_++;
        reKind_[ri] = WOOD;
        reX_[ri] = cx; reY_[ri] = static_cast<float>(top + 1); reZ_[ri] = cz;
        reAmount_[ri] = static_cast<float>(placed);
        reAlive_[ri] = 1;
    }
}

void Simulation::updateFallingTrees(float dt) {
    int i = 0;
    while (i < fallingCount_) {
        falling_[i].timer += dt;
        if (falling_[i].timer >= falling_[i].duration) {
            dropLogsFromFallingTree(i);
            falling_[i] = falling_[fallingCount_ - 1];
            --fallingCount_;
        } else {
            ++i;
        }
    }
}

int Simulation::harvestResource(int resIdx, int kind, float fromX, float fromZ) {
    (void)kind;
    if (resIdx < 0 || resIdx >= reCount_ || !reAlive_[resIdx]) return 0;
    int actualKind = reKind_[resIdx];
    if (actualKind == WOOD) {
        // Collect the whole dropped-log pile in one action.
        int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
        int cx = static_cast<int>(std::lround(reX_[resIdx]));
        int cz = static_cast<int>(std::lround(reZ_[resIdx]));
        const int R = 28;
        int removed = 0;
        int x0 = std::max(1, cx - R), x1 = std::min(sx - 2, cx + R);
        int z0 = std::max(1, cz - R), z1 = std::min(sz - 2, cz + R);
        for (int z = z0; z <= z1; ++z) {
            for (int x = x0; x <= x1; ++x) {
                int dx = x - cx, dz = z - cz;
                if (dx * dx + dz * dz > R * R) continue;
                int y = std::min(sy - 1, world_.surfaceY(x, z));
                while (y >= 1 && world_.getBlockId(x, y, z) == kLog) {
                    setBlockTracked(x, y, z, kAir);
                    ++removed;
                    --y;
                }
            }
        }
        reAlive_[resIdx] = 0;
        reAmount_[resIdx] = 0.f;
        return removed;
    }
    if (actualKind == TREE) {
        startTreeFall(resIdx, fromX, fromZ, 0.f);
        return 0;
    }
    if (actualKind == BERRY || actualKind == CROP) {
        reAlive_[resIdx] = 0;
        reAmount_[resIdx] = 0.f;
        uint8_t type = actualKind == BERRY ? kBerry : kCrop;
        clearCluster(static_cast<int>(reX_[resIdx]), static_cast<int>(reY_[resIdx]),
                     static_cast<int>(reZ_[resIdx]), type);
        return 0;
    }
    if (actualKind == ROCK || actualKind == ORE) {
        // Discovery: the first ore the settlement ever mines opens Age 3.
        if (actualKind == ORE) discoverAge(3);
        int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
        int cx = static_cast<int>(reX_[resIdx]);
        int cz = static_cast<int>(reZ_[resIdx]);
        int baseY = static_cast<int>(reY_[resIdx]);
        uint8_t block = actualKind == ORE ? kOre : kRock;
        int removed = 0;
        int yHi = std::min(sy - 2, baseY + 3);
        for (int y = yHi; y >= std::max(1, baseY); --y) {
            for (int dz = -2; dz <= 2; ++dz) {
                for (int dx = -2; dx <= 2; ++dx) {
                    int x = cx + dx, z = cz + dz;
                    if (world_.getBlockId(x, y, z) == block) {
                        setBlockTracked(x, y, z, kAir);
                        ++removed;
                    }
                }
            }
            if (removed > 0) break;
        }
        reAmount_[resIdx] -= 1.f;
        if (reAmount_[resIdx] <= 0.f) reAlive_[resIdx] = 0;
        return 0;
    }
    reAmount_[resIdx] -= 1.f;
    if (reAmount_[resIdx] <= 0.f) reAlive_[resIdx] = 0;
    return 0;
}

// ---------------------------------------------------------------------------
// Persistent storage: ground stockpiles + barns
// ---------------------------------------------------------------------------
int Simulation::totalStoredWood() const {
    int sum = 0;
    for (int i = 0; i < spileCount_; ++i) sum += spileWood_[i];
    for (int i = 0; i < barnCount_; ++i) sum += barnWood_[i];
    return sum;
}

int Simulation::totalStoredFood() const {
    int sum = 0;
    for (int i = 0; i < spileCount_; ++i) sum += spileFood_[i];
    for (int i = 0; i < barnCount_; ++i) sum += barnFood_[i];
    for (int i = 0; i < houseCount_; ++i) sum += houseFood_[i];
    return sum;
}

int Simulation::totalStoredRock() const {
    int sum = 0;
    for (int i = 0; i < spileCount_; ++i) sum += spileRock_[i];
    for (int i = 0; i < barnCount_; ++i) sum += barnRock_[i];
    return sum;
}

int Simulation::totalStoredOre() const {
    int sum = 0;
    for (int i = 0; i < spileCount_; ++i) sum += spileOre_[i];
    for (int i = 0; i < barnCount_; ++i) sum += barnOre_[i];
    return sum;
}

int Simulation::totalStorageCapacity() const {
    return spileCount_ * kStockpileCapacity + barnCount_ * kBarnCapacity;
}

int Simulation::totalFreeStorage() const {
    int freeUnits = 0;
    for (int i = 0; i < spileCount_; ++i) {
        int f = kStockpileCapacity - spileWood_[i] - spileFood_[i]
            - spileRock_[i] - spileOre_[i];
        if (f > 0) freeUnits += f;
    }
    for (int i = 0; i < barnCount_; ++i) {
        int f = kBarnCapacity - barnWood_[i] - barnFood_[i]
            - barnRock_[i] - barnOre_[i];
        if (f > 0) freeUnits += f;
    }
    for (int i = 0; i < houseCount_; ++i) {
        if (housePhase_[i] >= 5) {
            int f = kHouseFoodCapacity - houseFood_[i];
            if (f > 0) freeUnits += f;
        }
    }
    return freeUnits;
}

bool Simulation::storageNearlyFull() const {
    int cap = totalStorageCapacity();
    if (cap <= 0) return false;
    return totalFreeStorage() * 5 <= cap;
}

bool Simulation::storageFree(bool isBarn, int idx) const {
    if (isBarn) {
        if (idx < 0 || idx >= barnCount_) return false;
        return barnWood_[idx] + barnFood_[idx] + barnRock_[idx] + barnOre_[idx]
            < kBarnCapacity;
    }
    if (idx < 0 || idx >= spileCount_) return false;
    return spileWood_[idx] + spileFood_[idx] + spileRock_[idx] + spileOre_[idx]
        < kStockpileCapacity;
}

void Simulation::storageAdd(bool isBarn, int idx, int wood, int food, int rock, int ore) {
    if (isBarn) {
        if (idx < 0 || idx >= barnCount_) return;
        barnWood_[idx] += wood;
        barnFood_[idx] += food;
        barnRock_[idx] += rock;
        barnOre_[idx] += ore;
    } else {
        if (idx < 0 || idx >= spileCount_) return;
        spileWood_[idx] += wood;
        spileFood_[idx] += food;
        spileRock_[idx] += rock;
        spileOre_[idx] += ore;
        refreshStockpileVisual(idx);
    }
}

bool Simulation::storageTakeFood(bool isBarn, int idx) {
    if (isBarn) {
        if (idx < 0 || idx >= barnCount_ || barnFood_[idx] <= 0) return false;
        --barnFood_[idx];
        return true;
    }
    if (idx < 0 || idx >= spileCount_ || spileFood_[idx] <= 0) return false;
    --spileFood_[idx];
    refreshStockpileVisual(idx);
    return true;
}

void Simulation::removeWoodFromStorage(int amount) {
    int rem = amount;
    // Pull from ground stockpiles first, then barns.
    for (int i = 0; i < spileCount_ && rem > 0; ++i) {
        int take = std::min(rem, spileWood_[i]);
        if (take > 0) {
            spileWood_[i] -= take;
            rem -= take;
            refreshStockpileVisual(i);
        }
    }
    for (int i = 0; i < barnCount_ && rem > 0; ++i) {
        int take = std::min(rem, barnWood_[i]);
        if (take > 0) {
            barnWood_[i] -= take;
            rem -= take;
        }
    }
}

void Simulation::addWoodToStorage(int amount) {
    int rem = amount;
    for (int i = 0; i < spileCount_ && rem > 0; ++i) {
        int freeNow = kStockpileCapacity - spileWood_[i] - spileFood_[i]
            - spileRock_[i] - spileOre_[i];
        int take = std::min(rem, std::max(0, freeNow));
        if (take > 0) {
            spileWood_[i] += take;
            rem -= take;
            refreshStockpileVisual(i);
        }
    }
    for (int i = 0; i < barnCount_ && rem > 0; ++i) {
        int freeNow = kBarnCapacity - barnWood_[i] - barnFood_[i]
            - barnRock_[i] - barnOre_[i];
        int take = std::min(rem, std::max(0, freeNow));
        if (take > 0) {
            barnWood_[i] += take;
            rem -= take;
        }
    }
    // Reservation refund very rarely overflows; never drop units.
    if (rem > 0 && barnCount_ > 0) {
        barnWood_[barnCount_ - 1] += rem;
    } else if (rem > 0 && spileCount_ > 0) {
        spileWood_[0] += rem;
        refreshStockpileVisual(0);
    }
}

bool Simulation::findFreeStorage(float x, float z, bool preferStockpile, bool& isBarn,
                                 int& idx, float& tx, float& tz) {
    // Unchanged barn-first / stockpile-first searches; only the order flips
    // so surplus loads land in the fenced yards instead of the barns.
    auto tryBarn = [&]() -> bool {
        if (barnFreeGrid_.count() > 0) {
            int h = barnFreeGrid_.nearest(x, z, 3.4e38f);
            if (h >= 0 && h < barnCount_ && storageFree(true, h)) {
                isBarn = true; idx = h;
                tx = barnX_[h] + 0.5f; tz = barnZ_[h] + 0.5f;
                return true;
            }
        }
        int best = -1;
        float bestD = 3.4e38f;
        for (int i = 0; i < barnCount_; ++i) {
            if (!storageFree(true, i)) continue;
            float d = dist2(x, z, barnX_[i] + 0.5f, barnZ_[i] + 0.5f);
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best >= 0) {
            isBarn = true; idx = best;
            tx = barnX_[best] + 0.5f; tz = barnZ_[best] + 0.5f;
            return true;
        }
        return false;
    };
    auto tryStock = [&]() -> bool {
        if (stockpileFreeGrid_.count() > 0) {
            int h = stockpileFreeGrid_.nearest(x, z, 3.4e38f);
            if (h >= 0 && h < spileCount_ && storageFree(false, h)) {
                isBarn = false; idx = h;
                tx = spileX_[h] + 0.5f; tz = spileZ_[h] + 0.5f;
                return true;
            }
        }
        int best = -1;
        float bestD = 3.4e38f;
        for (int i = 0; i < spileCount_; ++i) {
            if (!storageFree(false, i)) continue;
            float d = dist2(x, z, spileX_[i] + 0.5f, spileZ_[i] + 0.5f);
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best >= 0) {
            isBarn = false; idx = best;
            tx = spileX_[best] + 0.5f; tz = spileZ_[best] + 0.5f;
            return true;
        }
        return false;
    };
    if (preferStockpile) return tryStock() || tryBarn();
    return tryBarn() || tryStock();
}

bool Simulation::findFoodStorage(float x, float z, bool& isBarn, int& idx,
                                 float& tx, float& tz) {
    if (storageFoodGrid_.count() > 0) {
        int h = storageFoodGrid_.nearest(x, z, 3.4e38f);
        if (h >= 0) {
            bool barn = h >= kMaxStockpiles;
            int si = barn ? h - kMaxStockpiles : h;
            if (barn && si >= 0 && si < barnCount_ && barnFood_[si] > 0) {
                isBarn = true; idx = si;
                tx = barnX_[si] + 0.5f; tz = barnZ_[si] + 0.5f;
                return true;
            }
            if (!barn && si >= 0 && si < spileCount_ && spileFood_[si] > 0) {
                isBarn = false; idx = si;
                tx = spileX_[si] + 0.5f; tz = spileZ_[si] + 0.5f;
                return true;
            }
        }
    }
    int bestBarn = -1, bestSpile = -1;
    float bestBarnD = 3.4e38f, bestSpileD = 3.4e38f;
    for (int i = 0; i < barnCount_; ++i) {
        if (barnFood_[i] <= 0) continue;
        float d = dist2(x, z, barnX_[i] + 0.5f, barnZ_[i] + 0.5f);
        if (d < bestBarnD) { bestBarnD = d; bestBarn = i; }
    }
    for (int i = 0; i < spileCount_; ++i) {
        if (spileFood_[i] <= 0) continue;
        float d = dist2(x, z, spileX_[i] + 0.5f, spileZ_[i] + 0.5f);
        if (d < bestSpileD) { bestSpileD = d; bestSpile = i; }
    }
    if (bestBarn >= 0 && bestBarnD <= bestSpileD) {
        isBarn = true; idx = bestBarn;
        tx = barnX_[bestBarn] + 0.5f; tz = barnZ_[bestBarn] + 0.5f;
        return true;
    }
    if (bestSpile >= 0) {
        isBarn = false; idx = bestSpile;
        tx = spileX_[bestSpile] + 0.5f; tz = spileZ_[bestSpile] + 0.5f;
        return true;
    }
    return false;
}

int Simulation::createStockpile(int cx, int cz) {
    if (spileCount_ >= kMaxStockpiles) return -1;
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    if (cx - 1 < 1 || cx + 1 >= sx - 1 || cz - 1 < 1 || cz + 1 >= sz - 1) return -1;
    for (int i = 0; i < spileCount_; ++i) {
        if (std::abs(spileX_[i] - cx) <= 2 && std::abs(spileZ_[i] - cz) <= 2) return i;
    }
    int s = spileCount_++;
    spileX_[s] = cx; spileZ_[s] = cz;
    spileWood_[s] = 0; spileFood_[s] = 0;
    spileRock_[s] = 0; spileOre_[s] = 0;
    for (int dz = -1; dz <= 1; ++dz) {
        for (int dx = -1; dx <= 1; ++dx) {
            int x = cx + dx, z = cz + dz;
            int top = world_.surfaceY(x, z);
            if (top < 1 || top >= sy - 2) continue;
            uint8_t b = world_.getBlockId(x, top, z);
            if (isLiquid(b)) continue;
            setBlockTracked(x, top, z, kStockpile);
        }
    }
    // Bright yellow outline ringing the chosen 3x3 storage area (5x5 frame).
    for (int dz = -2; dz <= 2; ++dz) {
        for (int dx = -2; dx <= 2; ++dx) {
            if (std::max(std::abs(dx), std::abs(dz)) != 2) continue;
            int x = cx + dx, z = cz + dz;
            if (x < 1 || x >= sx - 1 || z < 1 || z >= sz - 1) continue;
            int top = world_.surfaceY(x, z);
            if (top < 1 || top >= sy - 2) continue;
            uint8_t b = world_.getBlockId(x, top, z);
            if (isLiquid(b)) continue;
            setBlockTracked(x, top, z, kStockBorder);
        }
    }
    refreshStockpileVisual(s);
    ensureStockpileFence(s);
    return s;
}

/**
 * Ring the chosen (already yellow-outlined) 3x3 storage pad with a wooden
 * fence: a 7x7 ring at radius 3, posts every 2 cells standing two courses
 * tall with a single rail between them, and a three-wide gate on the north
 * side so the yard stays walkable. Idempotent — a column that already holds
 * fence is left alone — and it never overwrites this or a neighbouring
 * pad/outline, so tightly spaced yards simply share an edge.
 */
void Simulation::ensureStockpileFence(int idx) {
    if (idx < 0 || idx >= spileCount_) return;
    const int cx = spileX_[idx], cz = spileZ_[idx];
    const int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const int R = 3; // just outside the 5x5 outline
    if (cx - R < 1 || cx + R >= sx - 1 || cz - R < 1 || cz + R >= sz - 1) return;
    for (int dz = -R; dz <= R; ++dz) {
        for (int dx = -R; dx <= R; ++dx) {
            if (std::max(std::abs(dx), std::abs(dz)) != R) continue;
            // Three-wide gate on the north side.
            if (dz == -R && std::abs(dx) <= 1) continue;
            const int x = cx + dx, z = cz + dz;
            if (x < 1 || z < 1 || x >= sx - 1 || z >= sz - 1) continue;
            const int top = world_.surfaceY(x, z);
            if (top < 1 || top >= sy - 3) continue;
            const uint8_t here = world_.getBlockId(x, top, z);
            // Never eat a pad/outline/pip (this yard or a neighbour's) or a
            // grave; an existing fence means this column is already done.
            if (here == kStockpile || here == kStockBorder || here == kStockWood ||
                here == kStockFood || here == kGrave || here == kFence) {
                continue;
            }
            // Posts on the corners and every second cell along each edge.
            const int t = (std::abs(dx) == R) ? (dz + R) : (dx + R);
            const int h = (t % 2 == 0) ? 2 : 1;
            for (int k = 1; k <= h; ++k) {
                if (top + k >= sy - 1) break;
                setBlockTracked(x, top + k, z, kFence);
            }
        }
    }
}

void Simulation::ensureStockpilesNear(float cx, float cz) {
    for (int i = 0; i < spileCount_; ++i) {
        if (dist2(spileX_[i] + 0.5f, spileZ_[i] + 0.5f, cx, cz) < 14.f * 14.f) return;
    }
    int cxI = static_cast<int>(std::floor(cx));
    int czI = static_cast<int>(std::floor(cz));
    static constexpr int kOffX[3] = {-4, -4, 0};
    static constexpr int kOffZ[3] = {-3, 3, -4};
    for (int k = 0; k < 3; ++k) {
        createStockpile(cxI + kOffX[k], czI + kOffZ[k]);
    }
}

void Simulation::refreshStockpileVisual(int idx) {
    if (idx < 0 || idx >= spileCount_) return;
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int cx = spileX_[idx], cz = spileZ_[idx];
    int woodVis = std::min(2, (spileWood_[idx] + 2) / 3);
    int foodVis = std::min(2, (spileFood_[idx] + 2) / 3);
    int rockVis = std::min(2, (spileRock_[idx] + 2) / 3);
    int oreVis = std::min(2, (spileOre_[idx] + 2) / 3);
    static constexpr int kOx[8] = {-1, 0, 1, 1, 1, 0, -1, -1};
    static constexpr int kOz[8] = {-1, -1, -1, 0, 1, 1, 1, 0};
    for (int k = 0; k < 8; ++k) {
        int x = cx + kOx[k], z = cz + kOz[k];
        if (x < 1 || x >= sx - 1 || z < 1 || z >= sz - 1) continue;
        int top = world_.surfaceY(x, z);
        int padTop = -1;
        for (int y = top; y >= top - 3 && y >= 1; --y) {
            if (world_.getBlockId(x, y, z) == kStockpile) { padTop = y; break; }
        }
        if (padTop < 0) continue;
        int y = padTop + 1;
        if (y >= sy - 1) continue;
        uint8_t desired = kAir;
        if (k < woodVis) desired = kStockWood;
        else if (k >= 2 && k < 2 + foodVis) desired = kStockFood;
        else if (k >= 4 && k < 4 + rockVis) desired = kRock;
        else if (k >= 6 && k < 6 + oreVis) desired = kOre;
        uint8_t cur = world_.getBlockId(x, y, z);
        if (cur == desired) continue;
        bool isItemBlock = cur == kStockWood || cur == kStockFood ||
                           cur == kRock || cur == kOre;
        if (desired == kAir) {
            if (isItemBlock) world_.setBlockId(x, y, z, kAir);
        } else if (cur == kAir || isItemBlock) {
            world_.setBlockId(x, y, z, desired);
        }
    }
}

void Simulation::removeMaterialFromStorage(bool isBarn, int idx, int kind, int amount) {
    int rem = amount;
    if (isBarn) {
        if (idx < 0 || idx >= barnCount_) return;
        if (kind == TREE) {
            int take = std::min(rem, barnWood_[idx]);
            barnWood_[idx] -= take;
        } else if (kind == ROCK) {
            int take = std::min(rem, barnRock_[idx]);
            barnRock_[idx] -= take;
        } else if (kind == ORE) {
            int take = std::min(rem, barnOre_[idx]);
            barnOre_[idx] -= take;
        }
    } else {
        if (idx < 0 || idx >= spileCount_) return;
        if (kind == TREE) {
            int take = std::min(rem, spileWood_[idx]);
            spileWood_[idx] -= take;
        } else if (kind == ROCK) {
            int take = std::min(rem, spileRock_[idx]);
            spileRock_[idx] -= take;
        } else if (kind == ORE) {
            int take = std::min(rem, spileOre_[idx]);
            spileOre_[idx] -= take;
        } else if (kind == BERRY || kind == CROP) {
            int take = std::min(rem, spileFood_[idx]);
            spileFood_[idx] -= take;
        }
        refreshStockpileVisual(idx);
    }
}

bool Simulation::findMaterialStorage(float x, float z, int kind, bool& isBarn, int& idx,
                                     float& tx, float& tz) {
    auto amountAt = [&](bool barn, int i) -> int {
        if (barn) {
            if (kind == TREE) return barnWood_[i];
            if (kind == ROCK) return barnRock_[i];
            if (kind == ORE) return barnOre_[i];
            return barnFood_[i];
        }
        if (kind == TREE) return spileWood_[i];
        if (kind == ROCK) return spileRock_[i];
        if (kind == ORE) return spileOre_[i];
        return spileFood_[i];
    };
    // Stockpile priority: always draw from ground stockpiles first.
    int best = -1;
    float bestD = 3.4e38f;
    for (int i = 0; i < spileCount_; ++i) {
        if (amountAt(false, i) <= 0) continue;
        float d = dist2(x, z, spileX_[i] + 0.5f, spileZ_[i] + 0.5f);
        if (d < bestD) { bestD = d; best = i; }
    }
    if (best >= 0) {
        isBarn = false; idx = best;
        tx = spileX_[best] + 0.5f; tz = spileZ_[best] + 0.5f;
        return true;
    }
    best = -1;
    bestD = 3.4e38f;
    for (int i = 0; i < barnCount_; ++i) {
        if (amountAt(true, i) <= 0) continue;
        float d = dist2(x, z, barnX_[i] + 0.5f, barnZ_[i] + 0.5f);
        if (d < bestD) { bestD = d; best = i; }
    }
    if (best >= 0) {
        isBarn = true; idx = best;
        tx = barnX_[best] + 0.5f; tz = barnZ_[best] + 0.5f;
        return true;
    }
    return false;
}

bool Simulation::findHouseFood(float x, float z, int& idx, float& tx, float& tz) {
    int best = -1;
    float bestD = 3.4e38f;
    for (int i = 0; i < houseCount_; ++i) {
        if (housePhase_[i] < 5 || houseFood_[i] <= 0) continue;
        float d = dist2(x, z, houseX_[i] + 0.5f, houseZ_[i] + 0.5f);
        if (d < bestD) { bestD = d; best = i; }
    }
    if (best < 0) return false;
    idx = best;
    tx = houseX_[best] + 0.5f;
    tz = houseZ_[best] + 0.5f;
    return true;
}

int Simulation::findNearestRockNode(float x, float z, int kind) const {
    int best = -1;
    float bestD = 3.4e38f;
    for (int i = 0; i < reCount_; ++i) {
        if (!reAlive_[i]) continue;
        if (kind == ROCK && reKind_[i] != ROCK) continue;
        if (kind == ORE && reKind_[i] != ORE) continue;
        float d = dist2(x, z, reX_[i], reZ_[i]);
        if (d < bestD) { bestD = d; best = i; }
    }
    return best;
}

void Simulation::spawnGeneratedRocks() {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    if (sx < 64 || sz < 64) return;
    int want = std::min(kMaxRockNodes, std::max(12, (sx * sz) / 70000));
    int placed = 0;
    int attempts = 0;
    int maxAttempts = want * 30;
    while (placed < want && attempts < maxAttempts && reCount_ < kMaxResources) {
        ++attempts;
        int cx = 8 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sx - 16));
        int cz = 8 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sz - 16));
        int top = world_.surfaceY(cx, cz);
        if (top < 6 || top >= sy - 10) continue;
        uint8_t tb = world_.getBlockId(cx, top, cz);
        if (tb == kWater || !isSolid(tb) || isFoliage(tb)) continue;
        int minG = 999, maxG = -1;
        bool ok = true;
        for (int dz = -2; dz <= 2 && ok; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                int x = cx + dx, z = cz + dz;
                int t = world_.surfaceY(x, z);
                if (t < 1 || t >= sy - 8) { ok = false; break; }
                uint8_t b = world_.getBlockId(x, t, z);
                if (b == kWater || isLiquid(b) || isFoliage(b)) { ok = false; break; }
                if (t < minG) minG = t;
                if (t > maxG) maxG = t;
                if (maxG - minG > 3) { ok = false; break; }
            }
        }
        if (!ok) continue;
        bool near = false;
        for (int i = 0; i < reCount_ && !near; ++i) {
            if (!reAlive_[i]) continue;
            if (std::abs(static_cast<int>(reX_[i]) - cx) <= 8 &&
                std::abs(static_cast<int>(reZ_[i]) - cz) <= 8) {
                near = true;
            }
        }
        if (near) continue;
        bool oreNode = (placed % 4 == 3);
        uint8_t kind = oreNode ? ORE : ROCK;
        uint8_t block = oreNode ? kOre : kRock;
        // Mound: 5x5 footprint, heights 1/2/3 (center highest).
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                int d = std::max(std::abs(dx), std::abs(dz));
                int h = 3 - d;
                int base = world_.surfaceY(cx + dx, cz + dz);
                for (int k = 1; k <= h; ++k) {
                    int y = base + k;
                    if (y > 0 && y < sy - 1) world_.setBlockId(cx + dx, y, cz + dz, block);
                }
            }
        }
        int ri = reCount_++;
        reId_[ri] = nextResourceId_++;
        reKind_[ri] = kind;
        reX_[ri] = static_cast<float>(cx);
        reY_[ri] = static_cast<float>(top + 1);
        reZ_[ri] = static_cast<float>(cz);
        reAmount_[ri] = 3.f; // three mineable layers
        reAlive_[ri] = 1;
        ++placed;
    }
    // Scatter a handful of mature trees so generated worlds have wood to build with.
    int treesWant = std::min(48, std::max(8, (sx * sz) / 90000));
    int treesPlaced = 0;
    attempts = 0;
    while (treesPlaced < treesWant && attempts < treesWant * 20 &&
           reCount_ < kMaxResources && spCount_ < kMaxSaplings) {
        ++attempts;
        int cx = 6 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sx - 12));
        int cz = 6 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sz - 12));
        int top = world_.surfaceY(cx, cz);
        if (top < 6 || top >= sy - 22) continue;
        uint8_t tb = world_.getBlockId(cx, top, cz);
        if (!isSoil(tb)) continue;
        bool occupied = false;
        for (int i = 0; i < spCount_ && !occupied; ++i) {
            if (std::abs(spX_[i] - cx) <= 5 && std::abs(spZ_[i] - cz) <= 5) occupied = true;
        }
        for (int i = 0; i < reCount_ && !occupied; ++i) {
            if (!reAlive_[i] || reKind_[i] != ROCK) continue;
            if (std::abs(static_cast<int>(reX_[i]) - cx) <= 5 &&
                std::abs(static_cast<int>(reZ_[i]) - cz) <= 5) occupied = true;
        }
        if (occupied) continue;
        int style = static_cast<int>(rng_.nextFloat() * 4.f) & 3;
        placeSaplingStage(cx, cz, top + 1, style, 5);
        int headroom = sy - 1 - (top + 1) - 14;
        int trunkH = std::min(treeTrunkHeight(style, 5), std::max(3, headroom));
        int ri = reCount_++;
        reId_[ri] = nextResourceId_++;
        reKind_[ri] = TREE;
        reX_[ri] = static_cast<float>(cx);
        reY_[ri] = static_cast<float>(top + 1);
        reZ_[ri] = static_cast<float>(cz);
        reAmount_[ri] = static_cast<float>(trunkH);
        reAlive_[ri] = 1;
        int si = spCount_++;
        spX_[si] = cx; spZ_[si] = cz; spBaseY_[si] = top + 1;
        spStyle_[si] = style; spStage_[si] = 5;
        spAge_[si] = 0.f; spAcornTimer_[si] = 0.f;
        spNode_[si] = ri;
        ++treesPlaced;
    }
}

void Simulation::decorateGeneratedBiomes() {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    if (sx < 64 || sz < 64) return;

    int spawned[3] = {0, 0, 0};
    const int spawnCap = 12;
    const int maxAttempts = std::min(14000, std::max(1600, (sx * sz) / 450));

    for (int a = 0; a < maxAttempts; ++a) {
        int x = 8 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sx - 16));
        int z = 8 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sz - 16));
        int top = world_.surfaceY(x, z);
        if (top < 4 || top >= sy - 12) continue;
        uint8_t tb = world_.getBlockId(x, top, z);
        int biome = 0;
        if (tb == kAsh || tb == kBasalt || tb == kMagma) biome = 1;
        else if (tb == kFrost || tb == kIce) biome = 2;
        else if (tb == kMud || tb == kMoss) biome = 3;
        if (biome == 0) continue;

        int by = top + 1;
        if (!world_.isAir(x, by, z)) continue;

        // --- Biome scenery props ---------------------------------------
        float r = rng_.nextFloat();
        if (biome == 1 && tb != kMagma && r < 0.16f) {
            // Basalt column with an occasional glowing magma seam.
            int h = 2 + rng_.nextInt(4);
            for (int k = 0; k < h; ++k) {
                if (by + k >= sy - 1) break;
                world_.setBlockId(x, by + k, z, kBasalt);
                if (k == h - 1 && rng_.nextFloat() < 0.35f) {
                    world_.setBlockId(x, by + k + 1, z, kMagma);
                }
            }
        } else if (biome == 2 && r < 0.18f) {
            // Ice spire, thicker at the base and tapering to a point.
            int h = 2 + rng_.nextInt(5);
            for (int k = 0; k < h; ++k) {
                int y = by + k;
                if (y >= sy - 1) break;
                world_.setBlockId(x, y, z, kIce);
                if (k < 2) {
                    int dx = (k == 0) ? 1 : 0;
                    int dz = (k == 0) ? 0 : 1;
                    for (int sgn = -1; sgn <= 1; sgn += 2) {
                        int nx = x + dx * sgn, nz = z + dz * sgn;
                        if (world_.inBounds(nx, y, nz) && world_.isAir(nx, y, nz)) {
                            world_.setBlockId(nx, y, nz, kIce);
                        }
                    }
                }
            }
        } else if (biome == 3 && r < 0.24f) {
            // Reed clumps in shallow mire water/mud.
            int h = 1 + rng_.nextInt(3);
            for (int k = 0; k < h; ++k) {
                if (world_.inBounds(x, by + k, z) && world_.isAir(x, by + k, z)) {
                    world_.setBlockId(x, by + k, z, kReed);
                }
            }
            for (int n = 0; n < 2; ++n) {
                int ox = x + rng_.nextInt(3) - 1;
                int oz = z + rng_.nextInt(3) - 1;
                int ot = world_.surfaceY(ox, oz);
                if (ot < 1 || ot >= sy - 4) continue;
                uint8_t ob = world_.getBlockId(ox, ot, oz);
                if ((ob == kMud || ob == kMoss) && world_.isAir(ox, ot + 1, oz)) {
                    world_.setBlockId(ox, ot + 1, oz, kReed);
                }
            }
        }

        // --- Biome fauna ------------------------------------------------
        if (tb != kMagma && r > 0.55f && r < 0.75f) {
            int bi = biome - 1;
            if (spawned[bi] < spawnCap && anCount_ < kMaxAnimals) {
                int kind = biome == 1 ? EMBER_LIZARD
                         : biome == 2 ? SNOW_HARE : MARSH_FROG;
                int id = nextAnimalId_++;
                if (addAnimal(id, kind, x + 0.5f, z + 0.5f,
                              static_cast<float>(by)) >= 0) {
                    ++spawned[bi];
                }
            }
        }
    }
}

bool Simulation::selectHouseSite(int& bx, int& bz) {
    return selectSiteRing(bx, bz, rng_.nextFloat() * 6.2831855f, kHouseHalf);
}

bool Simulation::selectSiteRing(int& bx, int& bz, float a0, int halfProbe) {
    float vcx, vcz;
    villageCenter(vcx, vcz);
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const int half = halfProbe;
    static constexpr float kRadii[6] = {20.f, 29.f, 39.f, 50.f, 62.f, 76.f};
    for (int ri = 0; ri < 6; ++ri) {
        float rad = kRadii[ri];
        for (int k = 0; k < 16; ++k) {
            float ang = a0 + static_cast<float>(k) * (6.2831855f / 16.f);
            int cx = static_cast<int>(std::lround(vcx + std::cos(ang) * rad));
            int cz = static_cast<int>(std::lround(vcz + std::sin(ang) * rad));
            if (cx < half + 4 || cx >= sx - half - 4 ||
                cz < half + 4 || cz >= sz - half - 4) continue;
            int minH = 999, maxH = -1;
            bool ok = true;
            for (int dz = -half - 1; dz <= half + 1 && ok; ++dz) {
                for (int dx = -half - 1; dx <= half + 1; ++dx) {
                    int x = cx + dx, z = cz + dz;
                    int top = world_.surfaceY(x, z);
                    if (top < 1 || top >= sy - 18) { ok = false; break; }
                    uint8_t b = world_.getBlockId(x, top, z);
                    if (!isSolid(b) || isLiquid(b) || isFoliage(b)) { ok = false; break; }
                    if (top < minH) minH = top;
                    if (top > maxH) maxH = top;
                    if (maxH - minH > 4) { ok = false; break; }
                }
            }
            if (!ok) continue;
            bool near = false;
            for (int i = 0; i < spileCount_ && !near; ++i) {
                if (std::abs(spileX_[i] - cx) <= half + 4 &&
                    std::abs(spileZ_[i] - cz) <= half + 4) near = true;
            }
            for (int i = 0; i < barnCount_ && !near; ++i) {
                if (std::abs(barnX_[i] - cx) <= half + 6 &&
                    std::abs(barnZ_[i] - cz) <= half + 6) near = true;
            }
            for (int i = 0; i < houseCount_ && !near; ++i) {
                // Clearance uses each structure's own footprint: community
                // buildings are ±kCommunityHalf, dwellings ±kHouseHalf (and
                // a dwelling's age-up rebuild strips footprint + 2).
                int oh = houseStyle_[i] != COMM_NONE ? kCommunityHalf : kHouseHalf;
                if (std::abs(houseX_[i] - cx) <= half + oh + 3 &&
                    std::abs(houseZ_[i] - cz) <= half + oh + 3) near = true;
            }
            if (barnSitePending_ &&
                std::abs(barnSiteX_ - cx) <= half + 6 &&
                std::abs(barnSiteZ_ - cz) <= half + 6) continue;
            if (near) continue;
            bx = cx; bz = cz;
            return true;
        }
    }
    return false;
}

bool Simulation::planNewHouse() {
    if (houseCount_ >= kMaxHouses) return false;
    // The full-ring site scan is ~100 candidate footprints × 121 surface
    // probes; every jobless villager used to run it on every tick while the
    // 9×9 flat-site rule kept failing on hilly terrain. One scan per 32
    // ticks keeps house growth responsive without the per-tick cost.
    if (houseScanCooldown_ > 0) return false;
    houseScanCooldown_ = 32;
    int bx = 0, bz = 0;
    if (!selectHouseSite(bx, bz)) return false;
    int sy = world_.sizeY();
    int maxG = -1;
    for (int dz = -kHouseHalf; dz <= kHouseHalf; ++dz) {
        for (int dx = -kHouseHalf; dx <= kHouseHalf; ++dx) {
            int top = world_.surfaceY(bx + dx, bz + dz);
            if (top > maxG) maxG = top;
        }
    }
    int baseY = maxG + 1;
    if (baseY + houseModelMaxY(age_) >= sy) return false;
    int hi = houseCount_++;
    houseX_[hi] = bx; houseY_[hi] = baseY; houseZ_[hi] = bz;
    housePhase_[hi] = 0;
    houseLevel_[hi] = age_;   // built with the current age's model
    houseStyle_[hi] = COMM_NONE;
    houseWood_[hi] = 0; houseRock_[hi] = 0; houseOre_[hi] = 0;
    houseFood_[hi] = 0; houseResidents_[hi] = 0;
    return true;
}

void Simulation::buildHousePhase(int hIdx) {
    if (hIdx < 0 || hIdx >= houseCount_) return;
    int bx = houseX_[hIdx], bz = houseZ_[hIdx], baseY = houseY_[hIdx];
    int sy = world_.sizeY();
    int phase = housePhase_[hIdx];
    const int half = kHouseHalf;
    // The age decides materials and silhouette; the five phases (and their
    // pacing) are shared by every level, so an upgrade rebuilds the same
    // phase sequence with the new model.
    int lvl = houseLevel_[hIdx];
    if (lvl < 1 || lvl > kAgeCount) lvl = 1;
    const HouseModel& m = kHouseModels[lvl - 1];
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    if (phase == 0) {
        // Phase 1: raised 9x9 stone foundation with a dark border and porch step.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kKeepStone);
            }
        }
        for (int dx = -2; dx <= 2; ++dx) {
            put(bx + dx, baseY, bz + half + 1, kKeepStone);
        }
    } else if (phase == 1) {
        // Phase 2: structural frame — timber posts for the hut ages, stone
        // pilasters once the masons work in stone (age 3+).
        const int posts[8][2] = {
            {-half, -half}, {0, -half}, {half, -half},
            {-half, 0}, {half, 0},
            {-half, half}, {0, half}, {half, half}
        };
        for (int p = 0; p < 8; ++p) {
            for (int dy = 1; dy <= m.wallH; ++dy) {
                put(bx + posts[p][0], baseY + dy, bz + posts[p][1], m.post);
            }
        }
        for (int d = -half; d <= half; ++d) {
            put(bx + d, baseY + m.wallH, bz - half, m.post);
            put(bx + d, baseY + m.wallH, bz + half, m.post);
            put(bx - half, baseY + m.wallH, bz + d, m.post);
            put(bx + half, baseY + m.wallH, bz + d, m.post);
        }
        // Corner knee braces read as timber joinery — hut ages only.
        if (lvl <= 2) {
            for (int sx2 = -1; sx2 <= 1; sx2 += 2) {
                for (int sz2 = -1; sz2 <= 1; sz2 += 2) {
                    put(bx + sx2 * (half - 1), baseY + m.wallH - 1,
                        bz + sz2 * half, kWoodDark);
                    put(bx + sx2 * half, baseY + m.wallH - 1,
                        bz + sz2 * (half - 1), kWoodDark);
                }
            }
        }
    } else if (phase == 2) {
        // Phase 3: wall courses with front doorway and dark glass windows.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                bool corner = (std::abs(dx) == half && std::abs(dz) == half);
                bool midPost = (dx == 0 && std::abs(dz) == half) ||
                               (dz == 0 && std::abs(dx) == half);
                if (corner || midPost) continue;
                bool doorway = (dz == half && dx >= -1 && dx <= 1);
                bool frontWindow = (dz == half && (dx == -3 || dx == 3));
                bool sideWindow = (std::abs(dx) == half && (dz == -2 || dz == 2));
                for (int dy = 1; dy <= m.wallH - 1; ++dy) {
                    if (doorway && dy <= 3) continue;
                    uint8_t mat = m.wall;
                    if ((frontWindow || sideWindow) && (dy == 2 || dy == 3)) {
                        mat = kKeepRoof; // dark glazed window pane
                    }
                    put(bx + dx, baseY + dy, bz + dz, mat);
                }
            }
        }
    } else if (phase == 3) {
        // Phase 4: stepped roof. The first six layers step in from the
        // eave (identical to the original house); ages with a taller roof
        // stop at a 3x3 plateau and raise a cupola on the extra tiers.
        const int roofBase = baseY + m.wallH + 1;
        const int stopR = m.roofTiers > 6 ? 1 : 0;
        const int topLayer = m.roofTiers - 1;
        for (int layer = 0; layer < m.roofTiers; ++layer) {
            int hr = half + 1 - layer;
            if (hr > 5) hr = 5;
            if (hr < stopR) hr = stopR;
            int y = roofBase + layer;
            for (int dz = -hr; dz <= hr; ++dz) {
                for (int dx = -hr; dx <= hr; ++dx) {
                    bool edge = (std::max(std::abs(dx), std::abs(dz)) == hr);
                    uint8_t mat = (edge && layer == 0) ? m.trim : m.roof;
                    // The Legacy hall caps its cupola in ore.
                    if (m.oreInlay && layer == topLayer) mat = kOre;
                    put(bx + dx, y, bz + dz, mat);
                }
            }
        }
    } else if (phase == 4) {
        // Phase 5: door frame + awning for every age, then the ornament
        // each model asks for (chimney, ore inlays, lanterns).
        for (int dy = 1; dy <= 3; ++dy) {
            put(bx - 1, baseY + dy, bz + half, m.trim);
            put(bx + 1, baseY + dy, bz + half, m.trim);
        }
        for (int dx = -1; dx <= 1; ++dx) {
            put(bx + dx, baseY + 4, bz + half, m.trim);
        }
        // Front awning over the door.
        for (int dx = -2; dx <= 2; ++dx) {
            put(bx + dx, baseY + 5, bz + half + 1, m.roof);
        }
        if (m.chimney) {
            // Stone chimney rising through the roof with a glowing vent.
            const int chTop = m.wallH + 7;
            for (int dy = m.wallH; dy <= chTop; ++dy) {
                put(bx + 3, baseY + dy, bz - 3, dy == chTop ? kStoneDark : kKeepStone);
            }
            put(bx + 3, baseY + chTop + 1, bz - 3, kEmber);
            if (m.secondChimney) {
                for (int dy = m.wallH; dy <= chTop; ++dy) {
                    put(bx - 3, baseY + dy, bz - 3, dy == chTop ? kStoneDark : kKeepStone);
                }
                put(bx - 3, baseY + chTop + 1, bz - 3, kEmber);
            }
        }
        if (m.oreInlay) {
            // Ore corner inlays on the foundation.
            for (int sx2 = -1; sx2 <= 1; sx2 += 2) {
                for (int sz2 = -1; sz2 <= 1; sz2 += 2) {
                    put(bx + sx2 * half, baseY, bz + sz2 * half, kOre);
                }
            }
        }
        if (m.lanterns) {
            // Lantern blocks flanking the doorway.
            put(bx - 2, baseY + 3, bz + half, kEmber);
            put(bx + 2, baseY + 3, bz + half, kEmber);
        }
    }
    awardXp(25);
}

void Simulation::completeHouse(int hIdx) {
    housePhase_[hIdx] = 5;
    awardXp(80);
    int hx = houseX_[hIdx], hz = houseZ_[hIdx];
    for (int k = 0; k < 4; ++k) {
        int best = -1;
        float bestD = 3.4e38f;
        for (int i = 0; i < viCount_; ++i) {
            if (viHealth_[i] <= 0.f || viHouse_[i] >= 0) continue;
            float d = dist2(viX_[i], viZ_[i], hx + 0.5f, hz + 0.5f);
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best < 0) break;
        viHouse_[best] = hIdx;
        viHomeX_[best] = hx + 0.5f;
        viHomeZ_[best] = hz + 0.5f;
        ++houseResidents_[hIdx];
    }
    // Discovery: the first finished DWELLING opens Age 2, which rebuilds
    // every completed dwelling onto the new model. Community buildings are
    // never rebuilt — each age owns its own civic structure.
    if (houseStyle_[hIdx] != COMM_NONE) return;
    if (age_ < 2) discoverAge(2);
    else if (houseLevel_[hIdx] < age_) rebuildHouseModel(hIdx, age_);
}

void Simulation::advanceHousePhases(int hIdx) {
    while (hIdx >= 0 && hIdx < houseCount_ && housePhase_[hIdx] < 5) {
        int p = housePhase_[hIdx];
        int lvl = houseLevel_[hIdx];
        if (lvl < 1 || lvl > kAgeCount) lvl = 1;
        if (houseWood_[hIdx] < kHouseReqWood[lvl - 1][p] ||
            houseRock_[hIdx] < kHouseReqRock[lvl - 1][p] ||
            houseOre_[hIdx] < kHouseReqOre[lvl - 1][p]) break;
        buildHousePhase(hIdx);
        housePhase_[hIdx] = p + 1;
        if (housePhase_[hIdx] >= 5) completeHouse(hIdx);
    }
}

// ---------------------------------------------------------------------------
// Settlement ages: discovery-driven progression + per-age house models
// ---------------------------------------------------------------------------

/** Highest local Y a house of [level] can reach (roof top + chimney margin). */
int Simulation::houseModelMaxY(int level) {
    int lvl = level < 1 ? 1 : (level > kAgeCount ? kAgeCount : level);
    const HouseModel& m = kHouseModels[lvl - 1];
    int roofTop = m.wallH + 1 + std::max(0, m.roofTiers - 1);
    int top = roofTop;
    if (m.chimney) top = std::max(top, m.wallH + 8);
    return top + 2;
}

/**
 * Advance the settlement to [age] (if it is ahead of the current one) and
 * rebuild every completed house onto that age's model. The age-up upgrade is
 * automatic and free — only *building* a house costs resources.
 */
void Simulation::discoverAge(int age) {
    if (age <= age_ || age > kAgeCount) return;
    const int gained = age - age_;
    age_ = age;
    applyAgeUpgrades();
    // Found the civic buildings for every age the settlement just reached
    // (ages can jump, e.g. ore before the first dwelling completes).
    planCommunityBuildings(age_);
    awardXp(40 * gained);
}

/** Rebuild every completed dwelling that is still on an older age's model. */
void Simulation::applyAgeUpgrades() {
    for (int i = 0; i < houseCount_; ++i) {
        if (housePhase_[i] == 5 && houseStyle_[i] == COMM_NONE &&
            houseLevel_[i] < age_) {
            rebuildHouseModel(i, age_);
        }
    }
}

/**
 * Strip [hIdx]'s current model and re-run all five phases with [newLevel]'s
 * model. Everything from the foundation floor upward (inside footprint +
 * margin, so porch/awning/chimney overhangs clear too) returns to air; the
 * ground levelling fill below houseY_ stays. Delivered material totals are
 * kept — the age-up upgrade is free, they are history, not a new budget.
 */
void Simulation::rebuildHouseModel(int hIdx, int newLevel) {
    if (hIdx < 0 || hIdx >= houseCount_) return;
    int lvl = newLevel < 1 ? 1 : (newLevel > kAgeCount ? kAgeCount : newLevel);
    const int bx = houseX_[hIdx], bz = houseZ_[hIdx], baseY = houseY_[hIdx];
    const int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const int half = kHouseHalf;
    const int topY = std::min(sy - 2, baseY + houseModelMaxY(kAgeCount) + 2);
    for (int dz = -half - 2; dz <= half + 2; ++dz) {
        for (int dx = -half - 2; dx <= half + 2; ++dx) {
            const int x = bx + dx, z = bz + dz;
            if (x < 1 || z < 1 || x >= sx - 1 || z >= sz - 1) continue;
            for (int y = baseY; y <= topY; ++y) {
                if (!isHouseErasable(world_.getBlockId(x, y, z))) continue;
                setBlockTracked(x, y, z, kAir);
            }
        }
    }
    houseLevel_[hIdx] = lvl;
    housePhase_[hIdx] = 0;
    for (int p = 0; p < 5; ++p) {
        buildHousePhase(hIdx);
        housePhase_[hIdx] = p + 1;
    }
    housePhase_[hIdx] = 5;
}

// ---------------------------------------------------------------------------
// Community buildings — one civic structure per settlement age, each with
// its own five-stage construction model (foundation → frame → walls →
// roof → finish). Staging runs on a self-driven clock so villager hauling,
// dwelling quotas and the age-discovery chain are unaffected.
// ---------------------------------------------------------------------------

int Simulation::communityTotal() const {
    int n = 0;
    for (int i = 0; i < houseCount_; ++i) {
        if (houseStyle_[i] != COMM_NONE) ++n;
    }
    return n;
}

int Simulation::communityCompleted() const {
    int n = 0;
    for (int i = 0; i < houseCount_; ++i) {
        if (houseStyle_[i] != COMM_NONE && housePhase_[i] >= 5) ++n;
    }
    return n;
}

/**
 * Found the community building of every age in [1..throughAge] that does
 * not exist yet. Site selection reuses the dwelling ring scan (flat 9×9
 * footprint clear of stockpiles, barns and other structures); a failed
 * scan simply returns and the per-tick retry picks it up later.
 */
bool Simulation::planCommunityBuildings(int throughAge) {
    // Only a settlement can found civic buildings; the void-world gate also
    // keeps idle retries from touching site selection at all.
    if (viCount_ <= 0 && cfCount_ <= 0) return false;
    for (int age = 1; age <= throughAge && age <= kAgeCount; ++age) {
        bool have = false;
        for (int i = 0; i < houseCount_ && !have; ++i) {
            if (houseStyle_[i] == age) have = true;
        }
        if (have) continue;
        if (houseCount_ >= kMaxHouses) return false;
        int bx = 0, bz = 0;
        // Deterministic start angle (age + tick): community planning must not
        // advance the shared rng_ stream that chickens/eggs/animals follow.
        float a0 = static_cast<float>((static_cast<uint64_t>(tick_) * 37ULL +
                                       static_cast<uint64_t>(age) * 101ULL) % 360ULL) *
                   (3.14159265f / 180.f);
        if (!selectSiteRing(bx, bz, a0, kCommunityHalf)) return false;
        int sy = world_.sizeY();
        int maxG = -1;
        for (int dz = -kCommunityHalf; dz <= kCommunityHalf; ++dz) {
            for (int dx = -kCommunityHalf; dx <= kCommunityHalf; ++dx) {
                int top = world_.surfaceY(bx + dx, bz + dz);
                if (top > maxG) maxG = top;
            }
        }
        int baseY = maxG + 1;
        if (baseY + kCommunityMaxY >= sy - 1) return false;
        int hi = houseCount_++;
        houseX_[hi] = bx; houseY_[hi] = baseY; houseZ_[hi] = bz;
        housePhase_[hi] = 0;
        houseLevel_[hi] = age;
        houseStyle_[hi] = static_cast<uint8_t>(age);
        houseWood_[hi] = 0; houseRock_[hi] = 0; houseOre_[hi] = 0;
        houseFood_[hi] = 0; houseResidents_[hi] = 0;
    }
    return true;
}

/** One construction stage every kCommunityPhaseSeconds for each unfinished
 *  community building; finishing runs the shared completeHouse path. */
void Simulation::advanceCommunityBuildings(float dt) {
    bool any = false;
    for (int i = 0; i < houseCount_ && !any; ++i) {
        if (houseStyle_[i] != COMM_NONE && housePhase_[i] < 5) any = true;
    }
    if (!any) {
        communityAccum_ = 0.f;
        return;
    }
    communityAccum_ += dt;
    if (communityAccum_ < kCommunityPhaseSeconds) return;
    communityAccum_ = 0.f;
    for (int i = 0; i < houseCount_; ++i) {
        if (houseStyle_[i] == COMM_NONE || housePhase_[i] >= 5) continue;
        buildCommunityPhase(i);
        housePhase_[i] = housePhase_[i] + 1;
        if (housePhase_[i] >= 5) completeHouse(i);
    }
}

void Simulation::buildCommunityPhase(int hIdx) {
    if (hIdx < 0 || hIdx >= houseCount_) return;
    const int bx = houseX_[hIdx], baseY = houseY_[hIdx], bz = houseZ_[hIdx];
    const int phase = housePhase_[hIdx];
    switch (houseStyle_[hIdx]) {
        case COMM_DINING_HALL: stampDiningHall(bx, baseY, bz, phase); break;
        case COMM_MARKET_HALL: stampMarketHall(bx, baseY, bz, phase); break;
        case COMM_TOWNHOUSE:   stampTownhouse(bx, baseY, bz, phase);   break;
        case COMM_CASTLE:      stampCastle(bx, baseY, bz, phase);      break;
        case COMM_GUILD_HALL:  stampGuildHall(bx, baseY, bz, phase);   break;
        case COMM_CITY_HALL:   stampCityHall(bx, baseY, bz, phase);    break;
        default: return;
    }
    awardXp(40);
}

// --- Age I: Dining Hall — timber great hall with a gabled roof ------------
void Simulation::stampDiningHall(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int wallH = 6;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    if (phase == 0) {
        // Stone-rimmed pad with a plank great-hall floor + front step.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kWoodDark);
            }
        }
        for (int dx = -2; dx <= 2; ++dx) put(bx + dx, baseY, bz + half + 1, kKeepStone);
    } else if (phase == 1) {
        // Structural frame: perimeter posts, top-plate ring, cross ties.
        // No mid-post on the front/back centre lines — the doorway spans
        // dx -2..2 and needs that bay clear.
        static constexpr int kPosts[14][2] = {
            {-half, -half}, {half, -half}, {-half, half}, {half, half},
            {-half, -3}, {-half, 0}, {-half, 3},
            {half, -3}, {half, 0}, {half, 3},
            {-3, -half}, {3, -half},
            {-3, half}, {3, half}
        };
        for (int p = 0; p < 14; ++p) {
            for (int dy = 1; dy <= wallH; ++dy) {
                put(bx + kPosts[p][0], baseY + dy, bz + kPosts[p][1], kWoodDark);
            }
        }
        for (int d = -half; d <= half; ++d) {
            put(bx + d, baseY + wallH, bz - half, kWoodDark);
            put(bx + d, baseY + wallH, bz + half, kWoodDark);
            put(bx - half, baseY + wallH, bz + d, kWoodDark);
            put(bx + half, baseY + wallH, bz + d, kWoodDark);
        }
        for (int t = -3; t <= 3; t += 3) {
            for (int d = -half + 1; d < half; ++d) {
                put(bx + d, baseY + wallH, bz + t, kWood);
            }
        }
    } else if (phase == 2) {
        // Plank walls, gable ends, and the trestle-table interior.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                bool corner = (std::abs(dx) == half && std::abs(dz) == half);
                if (corner) continue;
                bool doorway = (dz == half && dx >= -2 && dx <= 2);
                bool window = (std::abs(dx) == half && std::abs(dz) == 2) ||
                              (dz == half && std::abs(dx) == 4) ||
                              (dz == -half && std::abs(dx) == 4);
                for (int dy = 1; dy <= wallH - 1; ++dy) {
                    if (doorway && dy <= 4) continue;
                    uint8_t mat = kHutWall;
                    if (window && (dy == 2 || dy == 3)) mat = kKeepRoof;
                    put(bx + dx, baseY + dy, bz + dz, mat);
                }
            }
        }
        // Gable triangles above the end walls.
        for (int end = -1; end <= 1; end += 2) {
            for (int dy = wallH + 1; dy <= wallH + 3; ++dy) {
                int lip = 5 - (dy - wallH - 1) * 2; // 5, 3, 1
                for (int dx = -lip; dx <= lip; ++dx) {
                    put(bx + dx, baseY + dy, bz + end * half, kHutWall);
                }
            }
        }
        // Two trestle tables with benches and platters (visible through the
        // doorway and windows while the roof is still missing).
        for (int t = -4; t <= 4; ++t) {
            put(bx - 3, baseY + 1, bz + t, kWoodDark);
            put(bx + 3, baseY + 1, bz + t, kWoodDark);
            put(bx - 5, baseY + 1, bz + t, kHutWall);
            put(bx + 5, baseY + 1, bz + t, kHutWall);
        }
        for (int t = -3; t <= 3; t += 3) {
            put(bx - 3, baseY + 2, bz + t, kStockFood);
            put(bx + 3, baseY + 2, bz + t, kStockFood);
        }
    } else if (phase == 3) {
        // Gabled roof: prism stepping in along X, ridge along Z, then the
        // plank gable faces re-laid over the recessed end walls.
        const int roofBase = baseY + wallH + 1;
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2; // 7, 5, 3, 1
            for (int dz = -half - 1; dz <= half + 1; ++dz) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    bool edge = (std::abs(dx) == lip);
                    uint8_t mat = (edge && layer == 0) ? kWoodDark : kHutRoof;
                    put(bx + dx, roofBase + layer, bz + dz, mat);
                }
            }
        }
        for (int dz = -half - 1; dz <= half + 1; ++dz) {
            put(bx, roofBase + 4, bz + dz, kHutRoof); // ridge cap
        }
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2;
            int y = roofBase + layer;
            for (int end = -1; end <= 1; end += 2) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    uint8_t mat = (layer == 0 && std::abs(dx) == lip)
                                      ? kWoodDark : kHutWall;
                    if (layer >= 1 && layer <= 2 && dx == 0) mat = kKeepRoof;
                    put(bx + dx, y, bz + end * half, mat);
                }
            }
        }
    } else {
        // Finish: door surround, porch hood, chimney, banners, lanterns.
        for (int dy = 1; dy <= 4; ++dy) {
            put(bx - 3, baseY + dy, bz + half, kWoodDark);
            put(bx + 3, baseY + dy, bz + half, kWoodDark);
        }
        for (int dx = -3; dx <= 3; ++dx) put(bx + dx, baseY + 5, bz + half, kWoodDark);
        for (int dx = -4; dx <= 4; ++dx) put(bx + dx, baseY + 6, bz + half + 1, kHutRoof);
        const int chTop = wallH + 8;
        for (int dy = wallH; dy <= chTop; ++dy) {
            put(bx + 3, baseY + dy, bz - 3, dy == chTop ? kStoneDark : kKeepStone);
        }
        put(bx + 3, baseY + chTop + 1, bz - 3, kEmber);
        put(bx - 5, baseY + 4, bz + half, kStockBorder); // heraldic banners
        put(bx + 5, baseY + 4, bz + half, kStockBorder);
        put(bx - 4, baseY + 4, bz + half, kEmber);       // door lanterns
        put(bx + 4, baseY + 4, bz + half, kEmber);
    }
}

// --- Age II: Market Hall — stone arcade under a clerestory roof -----------
void Simulation::stampMarketHall(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    // Pilaster layout: corners + two bays per side + end mids. The front
    // centre line stays clear — that is the gate bay.
    static constexpr int kPil[15][2] = {
        {-half, -half}, {half, -half}, {-half, half}, {half, half},
        {-half, -3}, {-half, 0}, {-half, 3},
        {half, -3}, {half, 0}, {half, 3},
        {-3, -half}, {0, -half}, {3, -half},
        {-3, half}, {3, half}
    };
    if (phase == 0) {
        // Paved plaza pad with a light apron ringing it.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kPlaza);
            }
        }
        for (int d = -half - 1; d <= half + 1; ++d) {
            put(bx + d, baseY, bz - half - 1, kPlaza);
            put(bx + d, baseY, bz + half + 1, kPlaza);
            put(bx - half - 1, baseY, bz + d, kPlaza);
            put(bx + half + 1, baseY, bz + d, kPlaza);
        }
    } else if (phase == 1) {
        // Stone pilasters, timber roof plate, two interior clerestory posts.
        for (int p = 0; p < 15; ++p) {
            for (int dy = 1; dy <= 4; ++dy) {
                put(bx + kPil[p][0], baseY + dy, bz + kPil[p][1], kKeepStone);
            }
        }
        for (int d = -half; d <= half; ++d) {
            put(bx + d, baseY + 5, bz - half, kWoodDark);
            put(bx + d, baseY + 5, bz + half, kWoodDark);
            put(bx - half, baseY + 5, bz + d, kWoodDark);
            put(bx + half, baseY + 5, bz + d, kWoodDark);
        }
        for (int dy = 1; dy <= 7; ++dy) {
            put(bx - 3, baseY + dy, bz, kKeepStone);
            put(bx + 3, baseY + dy, bz, kKeepStone);
        }
    } else if (phase == 2) {
        // Half-height arcade walls with open bays + the front gate, and
        // stall counters dressed with goods under yellow awnings.
        auto opening = [&](int dx, int dz) {
            if (std::abs(dx) == half && std::abs(dz) == half) return false;
            if (dz == half && std::abs(dx) <= 3) return true; // gate
            int along = (std::abs(dx) == half) ? dz : dx;
            return along == -4 || along == 4; // open bay on every side
        };
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge || opening(dx, dz)) continue;
                int wallTop = (dz == half && std::abs(dx) <= 3) ? 4 : 2;
                for (int dy = 1; dy <= wallTop; ++dy) {
                    put(bx + dx, baseY + dy, bz + dz, kKeepStone);
                }
            }
        }
        static constexpr uint8_t kGoods[3] = {kStockFood, kStockWood, kBerry};
        for (int t = -3, gi = 0; t <= 3; t += 3, ++gi) {
            for (int s = -1; s <= 1; s += 2) {
                put(bx + s * 4, baseY + 1, bz + t, kStockpile);
                put(bx + s * 4, baseY + 2, bz + t, kGoods[gi % 3]);
                for (int dy = 1; dy <= 3; ++dy) {
                    put(bx + s * 5, baseY + dy, bz + t, kWoodDark); // stall post
                }
                put(bx + s * 4, baseY + 4, bz + t, kStockBorder);   // awning
            }
        }
    } else if (phase == 3) {
        // Hipped roof stepping in from all four sides + glass clerestory.
        const int roofBase = baseY + 6;
        for (int layer = 0; layer < 7; ++layer) {
            int lip = half + 1 - layer; // 7 .. 1
            for (int dz = -lip; dz <= lip; ++dz) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    bool edge = (std::max(std::abs(dx), std::abs(dz)) == lip);
                    uint8_t mat = (edge && layer == 0) ? kWoodDark : kHutRoof;
                    put(bx + dx, roofBase + layer, bz + dz, mat);
                }
            }
        }
        // Glass lantern ring on the3x3 plateau, capped with a finial.
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                bool ring = (std::max(std::abs(dx), std::abs(dz)) == 1);
                if (ring) put(bx + dx, baseY + 13, bz + dz, kKeepRoof);
                put(bx + dx, baseY + 14, bz + dz, kHutRoof);
            }
        }
        put(bx, baseY + 15, bz, kEmber); // finial
    } else {
        // Finish: gate banner, corner lanterns, stall signs, crates.
        put(bx, baseY + 4, bz + half, kStockBorder);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                put(bx + sx * half, baseY + 5, bz + sz * half, kEmber);
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            put(bx + s * 5, baseY + 4, bz - 3, kStockBorder);
            put(bx + s * 5, baseY + 4, bz + 3, kStockBorder);
        }
        put(bx - 4, baseY + 1, bz + half + 1, kStockFood);
        put(bx + 4, baseY + 1, bz + half + 1, kStockWood);
    }
}

// --- Age III: Brick Townhouse — three storeys, flat roof, modern trim -----
void Simulation::stampTownhouse(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    // Front/side window columns (corners stay solid quoins).
    auto windowCol = [](int a) { return a == -4 || a == -2 || a == 2 || a == 4; };
    if (phase == 0) {
        // Concrete pad with a sidewalk apron across the front.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kStone);
            }
        }
        for (int dx = -5; dx <= 5; ++dx) put(bx + dx, baseY, bz + half + 1, kPath);
    } else if (phase == 1) {
        // Light-stone corner quoins full height + joist bands at each floor.
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                for (int dy = 1; dy <= 11; ++dy) {
                    put(bx + sx * half, baseY + dy, bz + sz * half, kKeepStone);
                }
            }
        }
        for (int band : {4, 8}) {
            for (int d = -half + 1; d <= half - 1; ++d) {
                for (int s = -1; s <= 1; s += 2) {
                    put(bx + d, baseY + band, bz + s * half, kWoodDark);
                    put(bx + s * half, baseY + band, bz + d, kWoodDark);
                }
            }
        }
    } else if (phase == 2) {
        // Brick walls for storeys 1-2 with a doorway and window rows.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                if (std::abs(dx) == half && std::abs(dz) == half) continue;
                bool door = (dz == half && std::abs(dx) <= 1);
                for (int dy = 1; dy <= 8; ++dy) {
                    if (door && dy <= 3) continue;
                    bool window =
                        (dy == 2 || dy == 3 || dy == 6 || dy == 7) &&
                        ((dz == half && windowCol(dx)) ||
                         (dz == -half && (dx == -3 || dx == 3)) ||
                         (std::abs(dx) == half && windowCol(dz)));
                    put(bx + dx, baseY + dy, bz + dz, window ? kKeepRoof : kHutRoof);
                }
            }
        }
    } else if (phase == 3) {
        // Third storey, flat tar roof, parapet with raised corners, bulkhead.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                if (std::abs(dx) == half && std::abs(dz) == half) continue;
                for (int dy = 9; dy <= 11; ++dy) {
                    bool window = dy >= 10 &&
                        ((dz == half && windowCol(dx)) ||
                         (std::abs(dx) == half && (dz == -2 || dz == 2)));
                    put(bx + dx, baseY + dy, bz + dz, window ? kKeepRoof : kHutRoof);
                }
            }
        }
        for (int dz = -half - 1; dz <= half + 1; ++dz) {
            for (int dx = -half - 1; dx <= half + 1; ++dx) {
                put(bx + dx, baseY + 12, bz + dz, kStoneDark);
            }
        }
        for (int d = -half - 1; d <= half + 1; ++d) {
            for (int s = -1; s <= 1; s += 2) {
                put(bx + d, baseY + 13, bz + s * (half + 1), kKeepStone);
                put(bx + s * (half + 1), baseY + 13, bz + d, kKeepStone);
            }
        }
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                put(bx + sx * (half + 1), baseY + 14, bz + sz * (half + 1), kKeepStone);
            }
        }
        // Roof-access bulkhead against the back-left parapet.
        for (int dz = -3; dz <= -1; ++dz) {
            for (int dx = -3; dx <= -1; ++dx) {
                bool ring = (dx == -3 || dx == -1 || dz == -3 || dz == -1);
                if (ring) put(bx + dx, baseY + 13, bz + dz, kStone);
                put(bx + dx, baseY + 14, bz + dz, kHutRoof);
            }
        }
    } else {
        // Modern finish: stoop, door, balcony, flower boxes, fire escape,
        // chimney stacks and a porch lamp.
        for (int dx = -1; dx <= 1; ++dx) put(bx + dx, baseY, bz + half + 1, kStone);
        for (int dy = 1; dy <= 3; ++dy) {
            put(bx - 2, baseY + dy, bz + half, kWoodDark);
            put(bx + 2, baseY + dy, bz + half, kWoodDark);
        }
        for (int dx = -1; dx <= 1; ++dx) {
            put(bx + dx, baseY + 1, bz + half, kWoodDark);
            put(bx + dx, baseY + 2, bz + half, kWoodDark);
            put(bx + dx, baseY + 4, bz + half, kKeepStone); // lintel
        }
        put(bx, baseY + 5, bz + half, kEmber); // porch lamp
        put(bx - 1, baseY + 5, bz + half, kKeepRoof);
        put(bx + 1, baseY + 5, bz + half, kKeepRoof);
        // Balcony slab + rail at the second storey.
        for (int dx = -2; dx <= 2; ++dx) {
            put(bx + dx, baseY + 5, bz + half + 1, kStone);
            put(bx + dx, baseY + 6, bz + half + 1, kFence);
        }
        // Window flower boxes along the front.
        for (int dx : {-4, -2, 2, 4}) {
            put(bx + dx, baseY + 1, bz + half + 1, kFlowerYellow);
        }
        // Fire-escape ladder on the east wall.
        for (int dy = 5; dy <= 8; ++dy) put(bx + half + 1, baseY + dy, bz, kFence);
        // Chimney stacks with furnace glow.
        for (int dy = 13; dy <= 15; ++dy) put(bx + 4, baseY + dy, bz - 4, kStone);
        put(bx + 4, baseY + 16, bz - 4, kEmber);
        for (int dy = 13; dy <= 14; ++dy) put(bx + 4, baseY + dy, bz + 3, kStoneDark);
        put(bx + 4, baseY + 15, bz + 3, kEmber);
    }
}

// --- Age IV: Castle — curtain walls, gatehouse, corner towers, keep -------
void Simulation::stampCastle(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    if (phase == 0) {
        // Solid plinth with raised corner bastion decks.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kKeepStone);
            }
        }
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                for (int dz = -1; dz <= 1; ++dz) {
                    for (int dx = -1; dx <= 1; ++dx) {
                        put(bx + sx * 4 + dx, baseY + 1, bz + sz * 4 + dz, kStoneDark);
                    }
                }
            }
        }
    } else if (phase == 1) {
        // Corner tower cores (2x2 on the wall line), gatehouse turrets, and
        // the curtain-wall walkway ring.
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                for (int i = 0; i <= 1; ++i) {
                    for (int j = 0; j <= 1; ++j) {
                        int tx = sx > 0 ? half - 1 + i : -half + i;
                        int tz = sz > 0 ? half - 1 + j : -half + j;
                        for (int dy = 1; dy <= 8; ++dy) {
                            put(bx + tx, baseY + dy, bz + tz, kKeepStone);
                        }
                    }
                }
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            for (int i = 0; i <= 1; ++i) {
                for (int j = 0; j <= 1; ++j) {
                    int tx = s > 0 ? 2 + i : -3 - i; // flanks the gate
                    for (int dy = 1; dy <= 7; ++dy) {
                        put(bx + tx, baseY + dy, bz + half - 1 + j, kKeepStone);
                    }
                }
            }
        }
        for (int d = -half; d <= half; ++d) {
            for (int s = -1; s <= 1; s += 2) {
                put(bx + d, baseY + 7, bz + s * half, kStoneDark);
                put(bx + s * half, baseY + 7, bz + d, kStoneDark);
            }
        }
    } else if (phase == 2) {
        // Curtain walls with gate opening + portcullis, arrow slits, then
        // crenellations and tower merlons.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                bool gate = (dz == half && std::abs(dx) <= 1);
                for (int dy = 1; dy <= 6; ++dy) {
                    if (gate && dy <= 3) continue;
                    put(bx + dx, baseY + dy, bz + dz, kKeepStone);
                }
                if (gate) put(bx + dx, baseY + 4, bz + dz, kStoneDark); // portcullis
                bool slit = ((std::abs(dx) == half &&
                              (dz == -3 || dz == 0 || dz == 3)) ||
                             (dz == -half && (dx == -3 || dx == 0 || dx == 3)));
                if (slit) {
                    put(bx + dx, baseY + 3, bz + dz, kKeepRoof);
                    put(bx + dx, baseY + 5, bz + dz, kKeepRoof);
                }
            }
        }
        // Walkway crenellations (merlon every other cell) + gatehouse cap.
        for (int d = -half; d <= half; ++d) {
            for (int s = -1; s <= 1; s += 2) {
                if ((d & 1) == 0) {
                    put(bx + d, baseY + 8, bz + s * half, kKeepStone);
                    put(bx + s * half, baseY + 8, bz + d, kKeepStone);
                }
            }
        }
        for (int dx = -1; dx <= 1; ++dx) put(bx + dx, baseY + 8, bz + half, kKeepStone);
        // Corner tower merlon crowns + solid gate-turret caps.
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                for (int i = 0; i <= 1; ++i) {
                    for (int j = 0; j <= 1; ++j) {
                        int tx = sx > 0 ? half - 1 + i : -half + i;
                        int tz = sz > 0 ? half - 1 + j : -half + j;
                        put(bx + tx, baseY + 9, bz + tz, kKeepStone);
                    }
                }
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            for (int i = 0; i <= 1; ++i) {
                for (int j = 0; j <= 1; ++j) {
                    int tx = s > 0 ? 2 + i : -3 - i;
                    put(bx + tx, baseY + 8, bz + half - 1 + j, kKeepStone);
                }
            }
        }
    } else if (phase == 3) {
        // Central keep: 5x5 walls with a front door and window rows, capped
        // by a stepped slate roof.
        for (int dz = -2; dz <= 2; ++dz) {
            for (int dx = -2; dx <= 2; ++dx) {
                bool edge = (std::abs(dx) == 2 || std::abs(dz) == 2);
                if (!edge) continue;
                bool door = (dz == 2 && std::abs(dx) <= 1);
                for (int dy = 1; dy <= 9; ++dy) {
                    if (door && dy <= 3) continue;
                    bool window = (dy == 5 || dy == 8) &&
                        ((std::abs(dz) == 2 && std::abs(dx) <= 1) ||
                         (std::abs(dx) == 2 && std::abs(dz) <= 1));
                    put(bx + dx, baseY + dy, bz + dz, window ? kKeepRoof : kKeepStone);
                }
            }
        }
        for (int layer = 0; layer < 3; ++layer) {
            int lip = 2 - layer; // 2, 1, 0
            for (int dz = -lip; dz <= lip; ++dz) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    put(bx + dx, baseY + 10 + layer, bz + dz, kKeepRoof);
                }
            }
        }
    } else {
        // Royal finish: ore finials, gate braziers, banners, keep flag.
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                int tx = sx > 0 ? half - 1 : -half;
                int tz = sz > 0 ? half - 1 : -half;
                put(bx + tx, baseY + 9, bz + tz, kOre);
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            put(bx + s * 4, baseY + 7, bz + half, kCampfire);
            put(bx + s * 4, baseY + 8, bz + half, kEmber);
        }
        put(bx, baseY + 5, bz + half, kStockBorder); // gatehouse banner
        for (int dy = 4; dy <= 6; ++dy) {
            put(bx - 2, baseY + dy, bz + 2, kStockBorder); // keep banners
            put(bx + 2, baseY + dy, bz + 2, kStockBorder);
        }
        put(bx, baseY + 4, bz + 2, kEmber); // glowing keep doorway
        put(bx, baseY + 13, bz, kWood);     // flag pole
        put(bx + 1, baseY + 13, bz, kStockBorder);
        put(bx + 1, baseY + 12, bz, kStockBorder);
    }
}

// --- Age V: Guild Hall — half-timbered guild house with charter dais ------
void Simulation::stampGuildHall(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int wallH = 6;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    if (phase == 0) {
        // Stone pad, dark-timber floor, front step.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, edge ? kStoneDark : kWoodDark);
            }
        }
        for (int dx = -2; dx <= 2; ++dx) put(bx + dx, baseY, bz + half + 1, kKeepStone);
    } else if (phase == 1) {
        // Heavy corner posts + mid posts, ring beam, cross ties.
        static constexpr int kPosts[12][2] = {
            {-half, -half}, {half, -half}, {-half, half}, {half, half},
            {-half, 0}, {half, 0}, {0, -half}, {0, half},
            {-3, -half}, {3, -half}, {-3, half}, {3, half}
        };
        for (int p = 0; p < 12; ++p) {
            for (int dy = 1; dy <= wallH; ++dy) {
                put(bx + kPosts[p][0], baseY + dy, bz + kPosts[p][1], kWoodDark);
            }
        }
        for (int d = -half; d <= half; ++d) {
            put(bx + d, baseY + wallH, bz - half, kWoodDark);
            put(bx + d, baseY + wallH, bz + half, kWoodDark);
            put(bx - half, baseY + wallH, bz + d, kWoodDark);
            put(bx + half, baseY + wallH, bz + d, kWoodDark);
        }
        for (int t = -3; t <= 3; t += 3) {
            for (int d = -half + 1; d < half; ++d) {
                put(bx + d, baseY + wallH, bz + t, kWood);
            }
        }
    } else if (phase == 2) {
        // Half-timbered walls (plank infill between the dark frame), the
        // guild charter dais at the back, and long meeting tables.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                bool corner = (std::abs(dx) == half && std::abs(dz) == half);
                if (corner) continue;
                bool doorway = (dz == half && dx >= -2 && dx <= 2);
                bool window = (std::abs(dx) == half && std::abs(dz) == 3) ||
                              (dz == -half && std::abs(dx) == 3);
                bool frame = (dx == -3 || dx == 3 || dz == -3 || dz == 3) &&
                             std::abs(dx) < half && std::abs(dz) < half;
                for (int dy = 1; dy <= wallH - 1; ++dy) {
                    if (doorway && dy <= 4) continue;
                    uint8_t mat = kHutWall;
                    if (frame && dy > 1) mat = kWoodDark;
                    if (window && (dy == 2 || dy == 3)) mat = kKeepRoof;
                    put(bx + dx, baseY + dy, bz + dz, mat);
                }
            }
        }
        // Charter dais: raised stone platform with the guild seal.
        for (int dx = -3; dx <= 3; ++dx) {
            for (int dz = -half + 1; dz <= -half + 3; ++dz) {
                put(bx + dx, baseY + 1, bz + dz, kKeepStone);
            }
        }
        put(bx, baseY + 2, bz - half + 2, kOre); // guild seal
        put(bx - 3, baseY + 2, bz - half + 2, kStockBorder);
        put(bx + 3, baseY + 2, bz - half + 2, kStockBorder);
        // Two long meeting tables with benches.
        for (int t = -3; t <= 3; ++t) {
            put(bx - 3, baseY + 1, bz + t + 1, kWoodDark);
            put(bx + 3, baseY + 1, bz + t + 1, kWoodDark);
            put(bx - 5, baseY + 1, bz + t + 1, kHutWall);
            put(bx + 5, baseY + 1, bz + t + 1, kHutWall);
        }
        for (int t = -2; t <= 2; t += 2) {
            put(bx - 3, baseY + 2, bz + t + 1, kStockFood);
            put(bx + 3, baseY + 2, bz + t + 1, kStockFood);
        }
    } else if (phase == 3) {
        // Slate gable roof: prism stepping in along X, ridge along Z.
        const int roofBase = baseY + wallH + 1;
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2;
            for (int dz = -half - 1; dz <= half + 1; ++dz) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    bool edge = (std::abs(dx) == lip);
                    uint8_t mat = (edge && layer == 0) ? kStoneDark : kKeepRoof;
                    put(bx + dx, roofBase + layer, bz + dz, mat);
                }
            }
        }
        for (int dz = -half - 1; dz <= half + 1; ++dz) {
            put(bx, roofBase + 4, bz + dz, kKeepRoof);
        }
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2;
            int y = roofBase + layer;
            for (int end = -1; end <= 1; end += 2) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    uint8_t mat = (layer == 0 && std::abs(dx) == lip)
                                      ? kStoneDark : kHutWall;
                    if (layer >= 1 && layer <= 2 && dx == 0) mat = kKeepRoof;
                    put(bx + dx, y, bz + end * half, mat);
                }
            }
        }
    } else {
        // Finish: door surround, guild banner, chimney, lanterns.
        for (int dy = 1; dy <= 4; ++dy) {
            put(bx - 3, baseY + dy, bz + half, kWoodDark);
            put(bx + 3, baseY + dy, bz + half, kWoodDark);
        }
        for (int dx = -3; dx <= 3; ++dx) put(bx + dx, baseY + 5, bz + half, kWoodDark);
        for (int dx = -4; dx <= 4; ++dx) put(bx + dx, baseY + 6, bz + half + 1, kKeepRoof);
        const int chTop = wallH + 8;
        for (int dy = wallH; dy <= chTop; ++dy) {
            put(bx - 3, baseY + dy, bz - 3, dy == chTop ? kStoneDark : kKeepStone);
        }
        put(bx - 3, baseY + chTop + 1, bz - 3, kEmber);
        put(bx, baseY + 6, bz + half + 1, kStockBorder); // guild banner
        put(bx, baseY + 5, bz + half + 1, kStockBorder);
        put(bx - 4, baseY + 4, bz + half, kEmber);       // door lanterns
        put(bx + 4, baseY + 4, bz + half, kEmber);
    }
}

// --- Age VI: City Hall — plaza civic building with clock-tower cupola ------
void Simulation::stampCityHall(int bx, int baseY, int bz, int phase) {
    const int half = kCommunityHalf;
    const int wallH = 7;
    const int sy = world_.sizeY();
    auto put = [&](int x, int y, int z, uint8_t type) {
        if (y > 0 && y < sy - 1) setBlockTracked(x, y, z, type);
    };
    if (phase == 0) {
        // Broad plaza apron: paved centre, stone rim, front steps.
        for (int dz = -half - 1; dz <= half + 1; ++dz) {
            for (int dx = -half - 1; dx <= half + 1; ++dx) {
                int x = bx + dx, z = bz + dz;
                int g = world_.surfaceY(x, z);
                if (g < 0) g = baseY - 1;
                for (int y = g + 1; y < baseY; ++y) put(x, y, z, kRock);
                bool outer = (std::abs(dx) == half + 1 || std::abs(dz) == half + 1);
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                put(x, baseY, z, outer ? kStoneDark : (edge ? kStone : kPlaza));
            }
        }
        for (int dx = -3; dx <= 3; ++dx) put(bx + dx, baseY, bz + half + 2, kKeepStone);
    } else if (phase == 1) {
        // Stone pilasters at corners and midpoints, ring beam on top.
        static constexpr int kPiers[8][2] = {
            {-half, -half}, {half, -half}, {-half, half}, {half, half},
            {0, -half}, {0, half}, {-half, 0}, {half, 0}
        };
        for (int p = 0; p < 8; ++p) {
            for (int dy = 1; dy <= wallH; ++dy) {
                put(bx + kPiers[p][0], baseY + dy, bz + kPiers[p][1], kKeepStone);
            }
        }
        for (int d = -half; d <= half; ++d) {
            put(bx + d, baseY + wallH, bz - half, kStoneDark);
            put(bx + d, baseY + wallH, bz + half, kStoneDark);
            put(bx - half, baseY + wallH, bz + d, kStoneDark);
            put(bx + half, baseY + wallH, bz + d, kStoneDark);
        }
        for (int t = -3; t <= 3; t += 3) {
            for (int d = -half + 1; d < half; ++d) {
                put(bx + d, baseY + wallH, bz + t, kKeepStone);
            }
        }
    } else if (phase == 2) {
        // Keep-stone walls, tall windows, arched doorway; interior dais and
        // counters for the civic business of a city.
        for (int dz = -half; dz <= half; ++dz) {
            for (int dx = -half; dx <= half; ++dx) {
                bool edge = (std::abs(dx) == half || std::abs(dz) == half);
                if (!edge) continue;
                bool corner = (std::abs(dx) == half && std::abs(dz) == half);
                if (corner) continue;
                bool doorway = (dz == half && dx >= -2 && dx <= 2);
                bool window = (std::abs(dx) == half && std::abs(dz) == 3) ||
                              (dz == -half && std::abs(dx) == 3);
                for (int dy = 1; dy <= wallH - 1; ++dy) {
                    if (doorway && dy <= 5) continue;
                    uint8_t mat = kKeepStone;
                    if (window && (dy == 2 || dy == 3 || dy == 4)) mat = kKeepRoof;
                    if (dy == wallH - 1) mat = kStoneDark;
                    put(bx + dx, baseY + dy, bz + dz, mat);
                }
            }
        }
        // Civic dais + service counters.
        for (int dx = -4; dx <= 4; ++dx) {
            for (int dz = -half + 1; dz <= -half + 2; ++dz) {
                put(bx + dx, baseY + 1, bz + dz, kStoneDark);
            }
        }
        put(bx, baseY + 2, bz - half + 1, kOre); // city seal
        for (int dx = -4; dx <= 4; dx += 2) {
            put(bx + dx, baseY + 1, bz - 2, kStockpile);
            put(bx + dx, baseY + 2, bz - 2, kStockFood);
        }
    } else if (phase == 3) {
        // Tiered keep roof + central clock-tower stack rising from the ridge.
        const int roofBase = baseY + wallH + 1;
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2;
            for (int dz = -half - 1; dz <= half + 1; ++dz) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    bool edge = (std::abs(dx) == lip);
                    uint8_t mat = (edge && layer == 0) ? kOre : kKeepRoof;
                    put(bx + dx, roofBase + layer, bz + dz, mat);
                }
            }
        }
        for (int dz = -3; dz <= 3; ++dz) {
            put(bx, roofBase + 4, bz + dz, kKeepRoof);
        }
        // Clock tower: 3×3 keep-stone shaft with ore cornice.
        for (int dy = 5; dy <= 9; ++dy) {
            for (int dx = -1; dx <= 1; ++dx) {
                for (int dz = -1; dz <= 1; ++dz) {
                    bool shell = (dx == 0 || dz == 0 || dy == 9);
                    if (!shell) continue;
                    put(bx + dx, roofBase + dy, bz + dz, kKeepStone);
                }
            }
        }
        for (int dx = -1; dx <= 1; ++dx) {
            for (int dz = -1; dz <= 1; ++dz) {
                put(bx + dx, roofBase + 10, bz + dz, kOre); // cornice
            }
        }
        // Gable faces over the end walls.
        for (int layer = 0; layer < 4; ++layer) {
            int lip = half + 1 - layer * 2;
            int y = roofBase + layer;
            for (int end = -1; end <= 1; end += 2) {
                for (int dx = -lip; dx <= lip; ++dx) {
                    uint8_t mat = (layer == 0 && std::abs(dx) == lip)
                                      ? kOre : kKeepStone;
                    put(bx + dx, y, bz + end * half, mat);
                }
            }
        }
    } else {
        // Finish: clock face, spire, plaza braziers, door lanterns.
        const int roofBase = baseY + wallH + 1;
        put(bx, roofBase + 8, bz + 2, kStockBorder); // clock face
        put(bx, roofBase + 7, bz + 2, kStockBorder);
        put(bx, roofBase + 11, bz, kKeepRoof);       // spire
        put(bx, roofBase + 12, bz, kStockBorder);    // pennant
        for (int dy = 1; dy <= 5; ++dy) {
            put(bx - 3, baseY + dy, bz + half, kStoneDark);
            put(bx + 3, baseY + dy, bz + half, kStoneDark);
        }
        for (int dx = -3; dx <= 3; ++dx) put(bx + dx, baseY + 6, bz + half, kOre);
        // Plaza braziers on stone posts at the front corners of the apron.
        for (int s = -1; s <= 1; s += 2) {
            put(bx + s * 8, baseY + 1, bz + half + 1, kKeepStone);
            put(bx + s * 8, baseY + 2, bz + half + 1, kKeepStone);
            put(bx + s * 8, baseY + 3, bz + half + 1, kEmber);
        }
        put(bx - 4, baseY + 4, bz + half, kEmber); // door lanterns
        put(bx + 4, baseY + 4, bz + half, kEmber);
    }
}

void Simulation::recordHumanDeath(int cause, float x, float z) {
    ++deathSerial_;
    deathCause_ = cause;
    deathX_ = x;
    deathZ_ = z;
}

void Simulation::handleHumanDeath(int idx) {
    if (idx < 0 || idx >= viCount_) return;
    float x = viX_[idx], z = viZ_[idx];
    int cause = viDeathCause_[idx];
    recordHumanDeath(cause, x, z);
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int ix = std::max(2, std::min(sx - 3, static_cast<int>(std::floor(x))));
    int iz = std::max(2, std::min(sz - 3, static_cast<int>(std::floor(z))));
    int top = world_.surfaceY(ix, iz);
    if (top > 0 && top < sy - 3 && !isLiquid(world_.getBlockId(ix, top, iz))) {
        setBlockTracked(ix, top + 1, iz, kGrave);
        if (top + 2 < sy - 1) setBlockTracked(ix, top + 2, iz, kGrave);
    }
    int wood = viCarryWood_[idx];
    int food = viCarryApple_[idx] + viCarryMeat_[idx];
    int rock = viCarryRock_[idx];
    int ore = viCarryOre_[idx];
    viCarryWood_[idx] = viCarryApple_[idx] = viCarryMeat_[idx] = 0;
    viCarryRock_[idx] = viCarryOre_[idx] = 0;
    if (wood + food + rock + ore > 0) {
        int sp = createStockpile(ix + 2, iz);
        if (sp < 0) sp = createStockpile(ix - 2, iz);
        if (sp < 0) sp = createStockpile(ix, iz + 2);
        if (sp < 0) {
            int best = -1;
            float bestD = 3.4e38f;
            for (int i = 0; i < spileCount_; ++i) {
                if (!storageFree(false, i)) continue;
                float d = dist2(x, z, spileX_[i] + 0.5f, spileZ_[i] + 0.5f);
                if (d < bestD) { bestD = d; best = i; }
            }
            sp = best;
        }
        if (sp >= 0) {
            storageAdd(false, sp, wood, food, rock, ore);
        } else {
            // Last resort: drop item blocks around the grave.
            int px = ix + 1, pz = iz;
            auto dropBlock = [&](uint8_t type) {
                for (int r = 0; r < 4; ++r) {
                    int x2 = px + (r % 2) * 2, z2 = pz + (r / 2) * 2;
                    if (x2 < 1 || x2 >= sx - 1 || z2 < 1 || z2 >= sz - 1) continue;
                    int t = world_.surfaceY(x2, z2);
                    if (t > 0 && t < sy - 2 && world_.isAir(x2, t + 1, z2)) {
                        setBlockTracked(x2, t + 1, z2, type);
                        return;
                    }
                }
            };
            for (int i = 0; i < wood; ++i) dropBlock(kStockWood);
            for (int i = 0; i < food; ++i) dropBlock(kStockFood);
            for (int i = 0; i < rock; ++i) dropBlock(kRock);
            for (int i = 0; i < ore; ++i) dropBlock(kOre);
        }
    }
}

void Simulation::villageCenter(float& cx, float& cz) const {
    if (cfCount_ > 0) {
        cx = cfX_[0] + 0.5f;
        cz = cfZ_[0] + 0.5f;
        return;
    }
    if (viCount_ > 0) {
        cx = viHomeX_[0];
        cz = viHomeZ_[0];
        return;
    }
    cx = world_.centerX();
    cz = world_.centerZ();
}

bool Simulation::selectBarnSite(int& bx, int& bz) {
    float vcx, vcz;
    villageCenter(vcx, vcz);
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    static constexpr float kRadii[6] = {20.f, 28.f, 36.f, 44.f, 54.f, 66.f};
    float a0 = rng_.nextFloat() * 6.2831855f;
    for (int ri = 0; ri < 6; ++ri) {
        float rad = kRadii[ri];
        for (int k = 0; k < 16; ++k) {
            float ang = a0 + static_cast<float>(k) * (6.2831855f / 16.f);
            int cx = static_cast<int>(std::lround(vcx + std::cos(ang) * rad));
            int cz = static_cast<int>(std::lround(vcz + std::sin(ang) * rad));
            if (cx < 4 || cx >= sx - 4 || cz < 4 || cz >= sz - 4) continue;
            int minH = 999, maxH = -1;
            bool ok = true;
            for (int dz = -2; dz <= 2 && ok; ++dz) {
                for (int dx = -2; dx <= 2; ++dx) {
                    int x = cx + dx, z = cz + dz;
                    int top = world_.surfaceY(x, z);
                    if (top < 1 || top >= sy - 7) { ok = false; break; }
                    uint8_t b = world_.getBlockId(x, top, z);
                    if (!isSolid(b) || isLiquid(b) || isFoliage(b)) { ok = false; break; }
                    if (top < minH) minH = top;
                    if (top > maxH) maxH = top;
                    if (maxH - minH > 1) { ok = false; break; }
                }
            }
            if (!ok) continue;
            bool near = false;
            for (int i = 0; i < spileCount_; ++i) {
                if (std::abs(spileX_[i] - cx) <= 5 && std::abs(spileZ_[i] - cz) <= 5) {
                    near = true; break;
                }
            }
            for (int i = 0; i < barnCount_ && !near; ++i) {
                if (std::abs(barnX_[i] - cx) <= 6 && std::abs(barnZ_[i] - cz) <= 6) {
                    near = true; break;
                }
            }
            // Keep barns clear of house footprints: an age-up rebuild strips
            // everything from the foundation up within footprint + margin.
            for (int i = 0; i < houseCount_ && !near; ++i) {
                if (std::abs(houseX_[i] - cx) <= 8 && std::abs(houseZ_[i] - cz) <= 8) {
                    near = true; break;
                }
            }
            if (near) continue;
            if (barnSitePending_ &&
                std::abs(barnSiteX_ - cx) <= 6 && std::abs(barnSiteZ_ - cz) <= 6) continue;
            bx = cx; bz = cz;
            return true;
        }
    }
    return false;
}

void Simulation::finishBarnConstruction(int bx, int bz) {
    int sy = world_.sizeY();
    int minG = 999, maxG = -1;
    for (int dz = -2; dz <= 2; ++dz) {
        for (int dx = -2; dx <= 2; ++dx) {
            int top = world_.surfaceY(bx + dx, bz + dz);
            if (top < 0) continue;
            if (top < minG) minG = top;
            if (top > maxG) maxG = top;
        }
    }
    if (maxG < 1) return;
    int baseY = maxG + 1;
    if (baseY + 5 >= sy) return;
    (void)minG;
    for (int dz = -2; dz <= 2; ++dz) {
        for (int dx = -2; dx <= 2; ++dx) {
            int x = bx + dx, z = bz + dz;
            int g = world_.surfaceY(x, z);
            if (g < 0) g = maxG;
            for (int y = g + 1; y < baseY; ++y) setBlockTracked(x, y, z, kBarnWall);
            for (int dy = 0; dy <= 4; ++dy) {
                int y = baseY + dy;
                if (y >= sy - 1) continue;
                bool wall = std::abs(dx) == 2 || std::abs(dz) == 2;
                bool doorway = (dz == -2 && dx == 0 && dy <= 2);
                if (dy == 4) {
                    setBlockTracked(x, y, z, kBarnRoof);
                } else if (wall && !doorway) {
                    setBlockTracked(x, y, z, kBarnWall);
                } else {
                    uint8_t b = world_.getBlockId(x, y, z);
                    if (b != kAir && !isLiquid(b)) setBlockTracked(x, y, z, kAir);
                }
            }
        }
    }
    for (int dz = -1; dz <= 1; ++dz) {
        for (int dx = -1; dx <= 1; ++dx) {
            if (baseY + 5 < sy - 1) setBlockTracked(bx + dx, baseY + 5, bz + dz, kBarnRoof);
        }
    }
    if (barnCount_ < kMaxBarns) {
        int bi = barnCount_++;
        barnX_[bi] = bx;
        barnY_[bi] = baseY;
        barnZ_[bi] = bz;
        barnWood_[bi] = 0;
        barnFood_[bi] = 0;
        // Discovery: finishing the first barn opens Age 4.
        discoverAge(4);
    }
    awardXp(60);
}

void Simulation::refundBarnReservation() {
    if (barnReservedWood_ > 0) addWoodToStorage(barnReservedWood_);
    barnReservedWood_ = 0;
    barnSitePending_ = false;
    barnBuilderId_ = -1;
}

bool Simulation::hasAdjacentWater(float x, float z, int shoreY) const {
    int ix = static_cast<int>(std::floor(x));
    int iz = static_cast<int>(std::floor(z));
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    if (ix < 0 || ix >= sx || iz < 0 || iz >= sz) return false;
    static constexpr int kDx[4] = {1, -1, 0, 0};
    static constexpr int kDz[4] = {0, 0, 1, -1};
    int yLo = std::max(0, shoreY - 1);
    int yHi = std::min(sy - 1, shoreY + 1);
    for (int d = 0; d < 4; ++d) {
        int nx = ix + kDx[d], nz = iz + kDz[d];
        if (nx < 0 || nx >= sx || nz < 0 || nz >= sz) continue;
        for (int y = yLo; y <= yHi; ++y) {
            if (world_.getBlockId(nx, y, nz) == kWater) return true;
        }
    }
    return false;
}

void Simulation::rebuildShoreGrid() {
    shoreGrid_.clear();
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    size_t bits = static_cast<size_t>(sx) * static_cast<size_t>(sz);
    if (!shoreBits_) shoreBits_.reset(new uint8_t[(bits + 7) / 8]);
    std::memset(shoreBits_.get(), 0, (bits + 7) / 8);
    int n = water_.cellCount();
    for (int i = 0; i < n; ++i) {
        int x = water_.cellX(i), y = water_.cellY(i), z = water_.cellZ(i);
        for (int d = 0; d < 4; ++d) {
            int nx = x + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int nz = z + (d == 2 ? 1 : d == 3 ? -1 : 0);
            if (nx < 1 || nx >= sx - 1 || nz < 1 || nz >= sz - 1) continue;
            uint8_t b = world_.getBlockId(nx, y, nz);
            int standY = -1;
            if (b == kAir) {
                uint8_t below = y > 0 ? world_.getBlockId(nx, y - 1, nz) : kAir;
                if (below != kAir && !isLiquid(below)) standY = y;
            } else if (b != kWater && isSolid(b)) {
                if (y + 1 < sy && world_.getBlockId(nx, y + 1, nz) == kAir) standY = y + 1;
            }
            if (standY > 0) {
                size_t col = static_cast<size_t>(nz) * static_cast<size_t>(sx) + nx;
                uint8_t mask = static_cast<uint8_t>(1u << (col & 7));
                if ((shoreBits_[col >> 3] & mask) == 0) {
                    shoreBits_[col >> 3] |= mask;
                    shoreGrid_.add(nx + 0.5f, nz + 0.5f, standY);
                }
            }
        }
    }
    shoreDirty_ = false;
    lastShoreRebuildTick_ = tick_;
}

int Simulation::findEligiblePartner(int viIdx) const {
    if (viIdx < 0 || viIdx >= viCount_) return -1;
    int mySex = viSex_[viIdx];
    int best = -1;
    float bestD = 3.4e38f;
    for (int j = 0; j < viCount_; ++j) {
        if (j == viIdx || viHealth_[j] <= 0.f) continue;
        if (viSex_[j] == mySex) continue;
        if (viMateCd_[j] > 0) continue;
        float d = dist2(viX_[viIdx], viZ_[viIdx], viX_[j], viZ_[j]);
        if (d < bestD) { bestD = d; best = j; }
    }
    return best;
}

int Simulation::spawnChild(int parentIdx) {
    if (viCount_ >= kMaxVillagers || livingVillagerCount() >= kMaxHumans ||
        parentIdx < 0 || parentIdx >= viCount_) return -1;
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float bx = clampf(viX_[parentIdx] + (rng_.nextFloat() - 0.5f) * 4.f, 2.f, sx - 3.f);
    float bz = clampf(viZ_[parentIdx] + (rng_.nextFloat() - 0.5f) * 4.f, 2.f, sz - 3.f);
    int id = nextVillagerId_++;
    float by = world_.walkSurfaceY(static_cast<int>(bx), static_cast<int>(bz));
    int ci = addVillager(id, bx, bz, by);
    if (ci >= 0) {
        viHunger_[ci] = 85.f;
        viThirst_[ci] = 85.f;
        viHomeX_[ci] = viHomeX_[parentIdx];
        viHomeZ_[ci] = viHomeZ_[parentIdx];
        viMateCd_[ci] = 0;
        awardXp(20);
        ++birthCount_;
    }
    return ci;
}

void Simulation::tryWeeklyMate(int i) {
    if (mateCheckedWeek_ || i < 0 || i >= viCount_ || viMateCd_[i] > 0) return;
    int j = findEligiblePartner(i);
    if (j < 0) return;
    viMateCd_[i] = kMateCooldownTicks;
    viMateCd_[j] = kMateCooldownTicks;
    mateCheckedWeek_ = true;
    ++mateCheckCount_;
    if (rng_.nextFloat() < 0.5f) {
        int c = spawnChild(i);
        if (c >= 0) {
            viState_[i] = H_MATE;
            viStateTimer_[i] = 2.5f;
            viTargetId_[i] = viId_[j];
            viTargetX_[i] = viX_[j];
            viTargetZ_[i] = viZ_[j];
            viState_[j] = H_MATE;
            viStateTimer_[j] = 2.5f;
            viTargetId_[j] = viId_[i];
            viTargetX_[j] = viX_[i];
            viTargetZ_[j] = viZ_[i];
        }
    }
}

void Simulation::placeCampfireCluster(int fx, int baseY, int fz) {
    (void)fx; (void)baseY; (void)fz;
}

void Simulation::spawnAmbience() {
    clCount_ = 0;
    ffCount_ = 0;
    brCount_ = 0;
    // Seed the bird RNG from the main stream WITHOUT advancing it, so the
    // rest of the sim's RNG sequence matches pre-bird builds (host tests).
    brRng_.importState(rng_.exportState() ^ 0x00C0FFEE5EEDULL);
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const float maxSpan = static_cast<float>(std::max(sx, sz));
    // Exactly 12×6 rng_ draws (same as pre-change) so the main stream stays
    // bit-identical for host tests. Extra storm cover is spawned later from
    // wxRng_ (weather stream), which does not touch rng_.
    for (int i = 0; i < 12 && clCount_ < kMaxClouds; ++i) {
        int ci = clCount_++;
        clX_[ci] = rng_.nextFloat() * sx;
        clZ_[ci] = rng_.nextFloat() * sz;
        // Varied altitudes, floating well above the tallest peaks (scale-invariant
        // relative to the map span so they read high above any map shape).
        clY_[ci] = maxSpan * (0.075f + rng_.nextFloat() * 0.075f);
        // Mass band: some fat cauliflower and some thin wisps so the sky
        // never looks like one stamped puff style (uses the same draw).
        float massRoll = rng_.nextFloat();
        clScale_[ci] = maxSpan * (0.022f + massRoll * massRoll * 0.036f);
        clSpeed_[ci] = 4.f + rng_.nextFloat() * 5.f;
        clSeed_[ci] = rng_.nextFloat() * 100.f;
    }
    // Spread the initial cloud cover across the weather cells so banks form
    // independently (no RNG draws — the main stream stays untouched).
    for (int i = 0; i < clCount_; ++i) {
        clCell_[i] = static_cast<uint8_t>(i % kMaxStormCells);
        clDark_[i] = 0.f;
    }
    for (int i = 0; i < 48 && ffCount_ < kMaxFireflies; ++i) {
        float fx = rng_.nextFloat() * sx;
        float fz = rng_.nextFloat() * sz;
        int ix = std::max(0, std::min(sx - 1, static_cast<int>(fx)));
        int iz = std::max(0, std::min(sz - 1, static_cast<int>(fz)));
        float ground = world_.walkSurfaceY(ix, iz);
        int fi = ffCount_++;
        ffX_[fi] = fx;
        ffY_[fi] = ground + (0.5f + rng_.nextFloat() * 1.5f) * kObjectRangeScale;
        ffZ_[fi] = fz;
        ffPhase_[fi] = rng_.nextFloat() * 6.28f;
        ffSpeed_[fi] = 0.4f + rng_.nextFloat() * 0.8f;
    }
    spawnBirds();
}

// ---------------------------------------------------------------------------
// Birds — flock inside the atmosphere dome, occasional landing
// ---------------------------------------------------------------------------

float Simulation::atmosphereCeilingY(float x, float z) const {
    const float sx = static_cast<float>(world_.sizeX());
    const float sz = static_cast<float>(world_.sizeZ());
    const float span = std::max(sx, sz);
    const float rx = (sx - 1.f) * 0.5f;
    const float ry = span * kAtmosHeightFrac;
    const float rz = (sz - 1.f) * 0.5f;
    const float cx = world_.centerX();
    const float cz = world_.centerZ();
    const float nx = (x - cx) / std::max(1.f, rx);
    const float nz = (z - cz) / std::max(1.f, rz);
    const float horiz = nx * nx + nz * nz;
    if (horiz >= 1.f) return 0.f;
    return ry * std::sqrt(1.f - horiz);
}

bool Simulation::inAtmosphere(float x, float y, float z) const {
    if (y < 1.f) return false;
    const float ceiling = atmosphereCeilingY(x, z);
    return ceiling > 1.f && y <= ceiling;
}

void Simulation::spawnBirds() {
    brCount_ = 0;
    int sx = world_.sizeX(), sz = world_.sizeZ();
    const float cx = world_.centerX();
    const float cz = world_.centerZ();
    // Three to four flocks of 3–5 birds, usually grouped.
    const int flocks = 3 + brRng_.nextInt(2);
    for (int f = 0; f < kBirdFlockCount; ++f) {
        float ang = brRng_.nextFloat() * 6.2831855f;
        float rad = std::min(sx, sz) * (0.12f + brRng_.nextFloat() * 0.28f);
        flockAnchorX_[f] = cx + std::cos(ang) * rad;
        flockAnchorZ_[f] = cz + std::sin(ang) * rad;
        float ceil = atmosphereCeilingY(flockAnchorX_[f], flockAnchorZ_[f]);
        int ix = std::max(0, std::min(sx - 1, static_cast<int>(flockAnchorX_[f])));
        int iz = std::max(0, std::min(sz - 1, static_cast<int>(flockAnchorZ_[f])));
        float ground = world_.walkSurfaceY(ix, iz);
        float mid = ground + (ceil - ground) * (0.35f + brRng_.nextFloat() * 0.25f);
        flockAnchorY_[f] = std::max(ground + 8.f, std::min(ceil - 6.f, mid));
    }
    for (int f = 0; f < flocks && brCount_ < kMaxBirds; ++f) {
        int group = 3 + brRng_.nextInt(3); // 3–5 birds per flock
        for (int g = 0; g < group && brCount_ < kMaxBirds; ++g) {
            int i = brCount_++;
            float spread = 4.f + g * 2.5f + brRng_.nextFloat() * 3.f;
            float a = brRng_.nextFloat() * 6.2831855f;
            brX_[i] = flockAnchorX_[f] + std::cos(a) * spread;
            brZ_[i] = flockAnchorZ_[f] + std::sin(a) * spread;
            brY_[i] = flockAnchorY_[f] + (brRng_.nextFloat() - 0.5f) * 6.f;
            float speed = 10.f + brRng_.nextFloat() * 6.f;
            brVx_[i] = std::cos(a + 1.57f) * speed;
            brVz_[i] = std::sin(a + 1.57f) * speed;
            brVy_[i] = 0.f;
            brYaw_[i] = a;
            brFlap_[i] = brRng_.nextFloat() * 6.28f;
            brTimer_[i] = 8.f + brRng_.nextFloat() * 25.f; // time until first landing try
            brState_[i] = BIRD_FLY;
            brFlock_[i] = static_cast<int8_t>(f);
            // Keep the spawn inside the dome.
            if (!inAtmosphere(brX_[i], brY_[i], brZ_[i])) {
                brX_[i] = flockAnchorX_[f];
                brZ_[i] = flockAnchorZ_[f];
                brY_[i] = flockAnchorY_[f];
            }
        }
    }
}

void Simulation::updateBirds(float dt) {
    if (brCount_ <= 0) return;
    int sx = world_.sizeX(), sz = world_.sizeZ();
    const float cx = world_.centerX();
    const float cz = world_.centerZ();

    // Drift flock anchors slowly so groups roam the map without leaving the dome.
    for (int f = 0; f < kBirdFlockCount; ++f) {
        float t = static_cast<float>(tick_) * 0.002f + f * 1.7f;
        float rad = std::min(sx, sz) * (0.18f + 0.12f * std::sin(t * 0.37f + f));
        float ang = t * (0.15f + f * 0.03f);
        float ax = cx + std::cos(ang) * rad;
        float az = cz + std::sin(ang * 0.9f) * rad;
        float ceil = atmosphereCeilingY(ax, az);
        int ix = std::max(0, std::min(sx - 1, static_cast<int>(ax)));
        int iz = std::max(0, std::min(sz - 1, static_cast<int>(az)));
        float ground = world_.walkSurfaceY(ix, iz);
        float ay = ground + (std::max(ground + 10.f, ceil - 8.f) - ground) * 0.45f;
        flockAnchorX_[f] += (ax - flockAnchorX_[f]) * std::min(1.f, dt * 0.4f);
        flockAnchorZ_[f] += (az - flockAnchorZ_[f]) * std::min(1.f, dt * 0.4f);
        flockAnchorY_[f] += (ay - flockAnchorY_[f]) * std::min(1.f, dt * 0.3f);
    }

    // Per-flock centroid / heading of birds currently airborne.
    float cenX[kBirdFlockCount], cenY[kBirdFlockCount], cenZ[kBirdFlockCount];
    float avgVx[kBirdFlockCount], avgVy[kBirdFlockCount], avgVz[kBirdFlockCount];
    int cenN[kBirdFlockCount];
    for (int f = 0; f < kBirdFlockCount; ++f) {
        cenX[f] = cenY[f] = cenZ[f] = 0.f;
        avgVx[f] = avgVy[f] = avgVz[f] = 0.f;
        cenN[f] = 0;
    }
    for (int i = 0; i < brCount_; ++i) {
        if (brState_[i] != BIRD_FLY) continue;
        int f = brFlock_[i];
        if (f < 0 || f >= kBirdFlockCount) continue;
        cenX[f] += brX_[i]; cenY[f] += brY_[i]; cenZ[f] += brZ_[i];
        avgVx[f] += brVx_[i]; avgVy[f] += brVy_[i]; avgVz[f] += brVz_[i];
        ++cenN[f];
    }
    for (int f = 0; f < kBirdFlockCount; ++f) {
        if (cenN[f] > 0) {
            float inv = 1.f / static_cast<float>(cenN[f]);
            cenX[f] *= inv; cenY[f] *= inv; cenZ[f] *= inv;
            avgVx[f] *= inv; avgVy[f] *= inv; avgVz[f] *= inv;
        } else {
            cenX[f] = flockAnchorX_[f];
            cenY[f] = flockAnchorY_[f];
            cenZ[f] = flockAnchorZ_[f];
            avgVx[f] = avgVy[f] = avgVz[f] = 0.f;
        }
    }

    for (int i = 0; i < brCount_; ++i) {
        int f = brFlock_[i];
        if (f < 0 || f >= kBirdFlockCount) f = 0;
        int ix = std::max(0, std::min(sx - 1, static_cast<int>(brX_[i])));
        int iz = std::max(0, std::min(sz - 1, static_cast<int>(brZ_[i])));
        float ground = world_.walkSurfaceY(ix, iz);
        float ceil = atmosphereCeilingY(brX_[i], brZ_[i]);
        float minY = ground + 2.f;
        float maxY = ceil > minY + 4.f ? ceil - 3.f : minY + 4.f;

        brFlap_[i] += dt * (brState_[i] == BIRD_FLY ? 9.f : 3.f);
        brTimer_[i] -= dt;

        if (brState_[i] == BIRD_FLY) {
            // Steer: wander anchor + cohesion + mild alignment + separation.
            float tx = flockAnchorX_[f] + std::sin(brFlap_[i] * 0.15f + i) * 10.f;
            float ty = flockAnchorY_[f] + std::sin(brFlap_[i] * 0.2f + i * 0.7f) * 4.f;
            float tz = flockAnchorZ_[f] + std::cos(brFlap_[i] * 0.13f + i) * 10.f;
            float dx = (tx - brX_[i]) + (cenX[f] - brX_[i]) * 0.55f;
            float dy = (ty - brY_[i]) * 0.7f + (cenY[f] - brY_[i]) * 0.35f;
            float dz = (tz - brZ_[i]) + (cenZ[f] - brZ_[i]) * 0.55f;
            // Alignment with flock heading.
            dx += (avgVx[f] - brVx_[i]) * 0.25f;
            dy += (avgVy[f] - brVy_[i]) * 0.2f;
            dz += (avgVz[f] - brVz_[i]) * 0.25f;
            // Separation from flock-mates.
            for (int j = 0; j < brCount_; ++j) {
                if (j == i || brFlock_[j] != brFlock_[i]) continue;
                float sxo = brX_[i] - brX_[j];
                float syo = brY_[i] - brY_[j];
                float szo = brZ_[i] - brZ_[j];
                float d2 = sxo * sxo + syo * syo + szo * szo;
                if (d2 < 36.f && d2 > 0.01f) {
                    float inv = 1.f / std::sqrt(d2);
                    dx += sxo * inv * 8.f;
                    dy += syo * inv * 5.f;
                    dz += szo * inv * 8.f;
                }
            }
            // Containment: pull back inside the atmosphere dome + altitude band.
            float ceilHere = atmosphereCeilingY(brX_[i], brZ_[i]);
            if (ceilHere < 8.f || brY_[i] > ceilHere - 2.f || brY_[i] < minY) {
                dx += (cx - brX_[i]) * 0.15f;
                dz += (cz - brZ_[i]) * 0.15f;
                dy += ((minY + maxY) * 0.5f - brY_[i]) * 0.4f;
            }
            // Hard clamp if somehow outside.
            if (!inAtmosphere(brX_[i], brY_[i], brZ_[i])) {
                brX_[i] = cx + (brX_[i] - cx) * 0.92f;
                brZ_[i] = cz + (brZ_[i] - cz) * 0.92f;
                if (brY_[i] > maxY) brY_[i] = maxY;
                if (brY_[i] < minY) brY_[i] = minY;
            }

            float dl = std::sqrt(dx * dx + dy * dy + dz * dz);
            if (dl > 1e-3f) {
                float speed = 12.f + (i % 5) * 1.2f;
                float desVx = dx / dl * speed;
                float desVy = dy / dl * speed * 0.55f;
                float desVz = dz / dl * speed;
                float k = std::min(1.f, dt * 1.8f);
                brVx_[i] += (desVx - brVx_[i]) * k;
                brVy_[i] += (desVy - brVy_[i]) * k;
                brVz_[i] += (desVz - brVz_[i]) * k;
            }
            brX_[i] += brVx_[i] * dt;
            brY_[i] += brVy_[i] * dt;
            brZ_[i] += brVz_[i] * dt;
            // Final atmosphere + ground guards every step.
            if (brY_[i] < minY) { brY_[i] = minY; brVy_[i] = std::fabs(brVy_[i]) * 0.5f; }
            if (brY_[i] > maxY) { brY_[i] = maxY; brVy_[i] = -std::fabs(brVy_[i]) * 0.5f; }
            if (!inAtmosphere(brX_[i], brY_[i], brZ_[i])) {
                brX_[i] += (cx - brX_[i]) * 0.08f;
                brZ_[i] += (cz - brZ_[i]) * 0.08f;
                float c2 = atmosphereCeilingY(brX_[i], brZ_[i]);
                if (brY_[i] > c2 - 2.f) brY_[i] = std::max(minY, c2 - 2.f);
            }

            float sp = std::sqrt(brVx_[i] * brVx_[i] + brVz_[i] * brVz_[i]);
            if (sp > 0.5f) brYaw_[i] = std::atan2(brVx_[i], brVz_[i]);

            // Occasional landing attempt (usually only a few at a time).
            if (brTimer_[i] <= 0.f) {
                brTimer_[i] = 18.f + brRng_.nextFloat() * 30.f;
                // ~35% of expiries actually land so most birds stay airborne.
                if (brRng_.nextFloat() < 0.35f && brY_[i] > ground + 6.f) {
                    brState_[i] = BIRD_LAND;
                    brVx_[i] *= 0.3f;
                    brVz_[i] *= 0.3f;
                }
            }
        } else if (brState_[i] == BIRD_LAND) {
            float targetY = ground + 1.f;
            brX_[i] += brVx_[i] * dt * 0.5f;
            brZ_[i] += brVz_[i] * dt * 0.5f;
            brY_[i] += (targetY - brY_[i]) * std::min(1.f, dt * 2.5f);
            brVy_[i] = 0.f;
            if (brY_[i] <= targetY + 0.35f) {
                brY_[i] = targetY;
                brVx_[i] = brVy_[i] = brVz_[i] = 0.f;
                brState_[i] = BIRD_SIT;
                brTimer_[i] = 4.f + brRng_.nextFloat() * 8.f;
            }
            if (!inAtmosphere(brX_[i], std::max(brY_[i], 1.f), brZ_[i]) &&
                ceil < 4.f) {
                // Landed outside the dome footprint — take off again.
                brState_[i] = BIRD_TAKEOFF;
                brTimer_[i] = 2.f;
            }
        } else if (brState_[i] == BIRD_SIT) {
            brY_[i] = ground + 1.f;
            brVx_[i] = brVy_[i] = brVz_[i] = 0.f;
            if (brTimer_[i] <= 0.f) {
                brState_[i] = BIRD_TAKEOFF;
                brTimer_[i] = 2.5f;
                brVy_[i] = 6.f;
            }
        } else { // BIRD_TAKEOFF
            float climb = std::min(maxY, flockAnchorY_[f]);
            brY_[i] += (climb - brY_[i]) * std::min(1.f, dt * 1.6f) + 4.f * dt;
            // Drift back toward the flock.
            brX_[i] += (flockAnchorX_[f] - brX_[i]) * dt * 0.8f;
            brZ_[i] += (flockAnchorZ_[f] - brZ_[i]) * dt * 0.8f;
            brVx_[i] = (flockAnchorX_[f] - brX_[i]) * 0.4f;
            brVz_[i] = (flockAnchorZ_[f] - brZ_[i]) * 0.4f;
            brVy_[i] = 4.f;
            if (brY_[i] >= climb - 2.f || brTimer_[i] <= 0.f) {
                brState_[i] = BIRD_FLY;
                brTimer_[i] = 15.f + brRng_.nextFloat() * 35.f;
                float a = brRng_.nextFloat() * 6.28f;
                brVx_[i] = std::cos(a) * 12.f;
                brVz_[i] = std::sin(a) * 12.f;
                brVy_[i] = 1.f;
            }
            if (!inAtmosphere(brX_[i], brY_[i], brZ_[i])) {
                brX_[i] += (cx - brX_[i]) * 0.1f;
                brZ_[i] += (cz - brZ_[i]) * 0.1f;
                float c2 = atmosphereCeilingY(brX_[i], brZ_[i]);
                if (c2 > minY + 2.f) brY_[i] = std::min(brY_[i], c2 - 2.f);
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Weather cells — cloud grouping → rain → storm
// ---------------------------------------------------------------------------

void Simulation::initWeatherCells() {
    const float cx = world_.centerX();
    const float cz = world_.centerZ();
    const float span = static_cast<float>(std::max(world_.sizeX(), world_.sizeZ()));
    for (int c = 0; c < kMaxStormCells; ++c) {
        float ang = static_cast<float>(c) * 2.0944f; // 120° apart
        wcAng_[c] = ang;
        wcX_[c] = cx + std::cos(ang) * span * 0.16f;
        wcZ_[c] = cz + std::sin(ang) * span * 0.16f;
        wcMoist_[c] = 0.f;
        wcRainT_[c] = 0.f;
        // Fresh worlds open with a staggered dry spell — sunny skies first,
        // the first shower arrives after the diorama has settled.
        wcDryT_[c] = 40.f + static_cast<float>(c) * 25.f;
        wcStorm_[c] = 0.f;
    }
    for (int i = 0; i < kMaxClouds; ++i) {
        clCell_[i] = static_cast<uint8_t>(i % kMaxStormCells);
        clDark_[i] = 0.f;
    }
    lightningFlash_ = 0.f;
}

bool Simulation::rainAt(float x, float z) const {
    if (raining_) return true;
    const float r2 = kStormRainRadius * kStormRainRadius;
    for (int c = 0; c < kMaxStormCells; ++c) {
        if (wcRainT_[c] <= 0.f) continue;
        if (dist2(x, z, wcX_[c], wcZ_[c]) < r2) return true;
    }
    return false;
}

int Simulation::rainParticleCount() const {
    int n = 0;
    for (int i = 0; i < ptCount_; ++i) {
        if (ptKind_[i] == kVisualRainKind) ++n;
    }
    return n;
}

void Simulation::addRainDrop(float x, float y, float z, float vy, int flavor) {
    if (ptCount_ >= kMaxParticles) return;
    int i = ptCount_++;
    ptX_[i] = x;
    ptY_[i] = y;
    ptZ_[i] = z;
    ptVy_[i] = vy;
    ptKind_[i] = kVisualRainKind;
    ptBrush_[i] = flavor; // 1 = raindrop, 2 = lightning streak
}

void Simulation::updateWeather(float dt) {
    if (!weatherEnabled_) {
        // Bleed every cell dry so the sky clears the moment weather is off
        // (used by tests that model plain dry-world ecology).
        for (int c = 0; c < kMaxStormCells; ++c) {
            wcMoist_[c] = 0.f;
            wcRainT_[c] = 0.f;
            wcDryT_[c] = 0.f;
            wcStorm_[c] = 0.f;
        }
        for (int i = 0; i < kMaxClouds; ++i) clDark_[i] = 0.f;
        lightningFlash_ = 0.f;
        return;
    }
    const float sx = static_cast<float>(world_.sizeX());
    const float sz = static_cast<float>(world_.sizeZ());
    const float margin = 72.f;
    const float massR2 = kStormCloudRadius * kStormCloudRadius;

    // 1) Wander the cell anchors as slow rotating fronts, reflected at the
    //    map margins so storms always stay over the diorama.
    for (int c = 0; c < kMaxStormCells; ++c) {
        wcAng_[c] += dt * 0.045f * ((c & 1) ? -1.f : 1.f);
        wcX_[c] += std::cos(wcAng_[c]) * 2.4f * dt;
        wcZ_[c] += std::sin(wcAng_[c]) * 2.4f * dt;
        if (wcX_[c] < margin) { wcX_[c] = margin; wcAng_[c] = 3.14159265f - wcAng_[c]; }
        if (wcX_[c] > sx - margin) { wcX_[c] = sx - margin; wcAng_[c] = 3.14159265f - wcAng_[c]; }
        if (wcZ_[c] < margin) { wcZ_[c] = margin; wcAng_[c] = -wcAng_[c]; }
        if (wcZ_[c] > sz - margin) { wcZ_[c] = sz - margin; wcAng_[c] = -wcAng_[c]; }
    }

    // 2) Clustered cloud mass builds moisture; moisture sheds rain; rain over
    //    a heavy bank escalates into a storm (and vice versa as mass thins).
    //    After each shower the cell takes a dry break and the storm bleeds
    //    off, so weather clears between cells instead of pinning the sky at
    //    full intensity forever.
    for (int c = 0; c < kMaxStormCells; ++c) {
        int mass = 0;
        for (int i = 0; i < clCount_; ++i) {
            if (dist2(clX_[i], clZ_[i], wcX_[c], wcZ_[c]) < massR2) ++mass;
        }
        float target = clampf((mass - 1) * 0.4f, 0.f, 1.f); // 4+ clouds → full
        if (wcRainT_[c] <= 0.f) {
            if (wcDryT_[c] > 0.f) {
                wcDryT_[c] -= dt;
            } else {
                float step = (target > wcMoist_[c]) ? 0.06f * target : -0.08f;
                wcMoist_[c] = clampf(wcMoist_[c] + step * dt, 0.f, 1.f);
                if (wcMoist_[c] >= 1.f) {
                    wcRainT_[c] = 26.f + wxRng_.range(0.f, 20.f);
                    wcMoist_[c] = 0.3f;
                }
            }
            wcStorm_[c] = std::max(0.f, wcStorm_[c] - dt * 0.25f);
        } else {
            wcRainT_[c] -= dt;
            float stormTarget = mass >= 4 ? 1.f : (mass >= 2 ? 0.45f : 0.15f);
            wcStorm_[c] += (stormTarget - wcStorm_[c]) * std::min(1.f, dt * 0.35f);
            if (wcRainT_[c] <= 0.f) {
                wcRainT_[c] = 0.f;
                wcMoist_[c] = std::min(wcMoist_[c], 0.45f);
                wcDryT_[c] = 90.f + wxRng_.range(0.f, 90.f);
            }
        }
    }

    // 3) Per-cloud darkness follows its cell while the cloud is banked close.
    const float darkR = kStormCloudRadius * 1.5f;
    const float darkR2 = darkR * darkR;
    for (int i = 0; i < clCount_; ++i) {
        int c = clCell_[i] % kMaxStormCells;
        float d = 0.f;
        if (dist2(clX_[i], clZ_[i], wcX_[c], wcZ_[c]) < darkR2) {
            d = wcStorm_[c];
            if (d < 0.35f && wcRainT_[c] > 0.f) d = 0.35f; // wet grey in rain
        }
        clDark_[i] += (d - clDark_[i]) * std::min(1.f, dt * 0.6f);
    }

    // 4) Shed visual rain under raining cells (and across the map during a
    //    global god-rain), bounded by the shared weather particle budget.
    //    Raining cells also keep topping up a wide cloud deck so showers
    //    cover a larger footprint instead of a thin local pimple.
    int budget = kMaxRainParticles - rainParticleCount();
    if (budget > 0) {
        for (int c = 0; c < kMaxStormCells && budget > 0; ++c) {
            if (wcRainT_[c] <= 0.f) continue;
            int want = wcStorm_[c] > 0.6f ? 10 : 6;
            for (int n = 0; n < want && budget > 0; ++n, --budget) {
                float rx = wcX_[c] + wxRng_.range(-kStormRainRadius, kStormRainRadius);
                float rz = wcZ_[c] + wxRng_.range(-kStormRainRadius, kStormRainRadius);
                int ix = std::max(0, std::min(world_.sizeX() - 1, static_cast<int>(rx)));
                int iz = std::max(0, std::min(world_.sizeZ() - 1, static_cast<int>(rz)));
                addRainDrop(rx, world_.walkSurfaceY(ix, iz) + wxRng_.range(30.f, 42.f),
                            rz, -8.f, 1);
            }
            // Keep a dense deck over wet cells (cheap: only when room remains).
            int nearby = 0;
            const float coverR2 = kStormRainRadius * kStormRainRadius * 2.5f;
            for (int i = 0; i < clCount_; ++i) {
                if (dist2(clX_[i], clZ_[i], wcX_[c], wcZ_[c]) < coverR2) ++nearby;
            }
            int wantClouds = wcStorm_[c] > 0.6f ? 12 : 8;
            for (int n = 0; n < wantClouds - nearby && clCount_ < kMaxClouds; ++n) {
                int i = clCount_++;
                float ang = wxRng_.range(0.f, 6.2831855f);
                float rad = wxRng_.range(20.f, kStormRainRadius * 1.8f);
                clX_[i] = wcX_[c] + std::cos(ang) * rad;
                clZ_[i] = wcZ_[c] + std::sin(ang) * rad;
                clY_[i] = static_cast<float>(std::max(world_.sizeX(), world_.sizeZ())) *
                          (0.085f + wxRng_.range(0.f, 0.05f));
                clScale_[i] = static_cast<float>(std::max(world_.sizeX(), world_.sizeZ())) *
                              wxRng_.range(0.028f, 0.052f);
                clSpeed_[i] = wxRng_.range(2.5f, 5.f);
                clSeed_[i] = wxRng_.range(0.f, 100.f);
                clCell_[i] = static_cast<uint8_t>(c);
                clDark_[i] = 0.45f;
            }
        }
        if (raining_) {
            for (int n = 0; n < 6 && budget > 0; ++n, --budget) {
                float rx = wxRng_.range(8.f, sx - 8.f);
                float rz = wxRng_.range(8.f, sz - 8.f);
                int ix = std::max(0, std::min(world_.sizeX() - 1, static_cast<int>(rx)));
                int iz = std::max(0, std::min(world_.sizeZ() - 1, static_cast<int>(rz)));
                addRainDrop(rx, world_.walkSurfaceY(ix, iz) + wxRng_.range(30.f, 42.f),
                            rz, -8.f, 1);
            }
        }
    }

    // 5) Lightning: bright streaks torn from the heaviest cloud of a storm.
    for (int c = 0; c < kMaxStormCells; ++c) {
        if (wcStorm_[c] < 0.65f || wcRainT_[c] <= 0.f) continue;
        if (wxRng_.nextFloat() >= dt * 0.4f) continue;
        float lx = wcX_[c], lz = wcZ_[c], ly = 0.f;
        float best = -1.f;
        for (int i = 0; i < clCount_; ++i) {
            if (dist2(clX_[i], clZ_[i], wcX_[c], wcZ_[c]) < massR2 &&
                clScale_[i] > best) {
                best = clScale_[i];
                lx = clX_[i];
                lz = clZ_[i];
                ly = clY_[i];
            }
        }
        if (best < 0.f) {
            int ix = std::max(0, std::min(world_.sizeX() - 1, static_cast<int>(lx)));
            int iz = std::max(0, std::min(world_.sizeZ() - 1, static_cast<int>(lz)));
            ly = world_.walkSurfaceY(ix, iz) + 34.f;
        }
        for (int n = 0; n < 5; ++n) {
            addRainDrop(lx + wxRng_.range(-14.f, 14.f),
                        ly - wxRng_.range(0.f, 12.f),
                        lz + wxRng_.range(-14.f, 14.f), -55.f, 2);
        }
        lightningFlash_ = 1.f;
    }

    // 6) Storm mood: dim the daylight while a storm sits overhead, then
    //    punch a decaying white flash through it when a bolt just fired.
    lightningFlash_ = std::max(0.f, lightningFlash_ - dt * 3.5f);
    float sf = 0.f;
    for (int c = 0; c < kMaxStormCells; ++c) {
        if (wcStorm_[c] > sf) sf = wcStorm_[c];
    }
    if (sf > 0.01f) {
        ambient_ *= 1.f - 0.24f * sf;
        lightColorR_ *= 1.f - 0.20f * sf;
        lightColorG_ *= 1.f - 0.20f * sf;
        lightColorB_ *= 1.f - 0.12f * sf;
        skyTintR_ *= 1.f - 0.30f * sf;
        skyTintG_ *= 1.f - 0.30f * sf;
        skyTintB_ *= 1.f - 0.22f * sf;
    }
    if (lightningFlash_ > 0.001f) {
        const float f = lightningFlash_ * lightningFlash_;
        ambient_ = std::min(1.4f, ambient_ * (1.f + 0.55f * f));
        lightColorR_ = std::min(1.5f, lightColorR_ * (1.f + 0.70f * f));
        lightColorG_ = std::min(1.5f, lightColorG_ * (1.f + 0.70f * f));
        lightColorB_ = std::min(1.5f, lightColorB_ * (1.f + 0.85f * f));
        skyTintR_ = std::min(1.f, skyTintR_ + 0.45f * f);
        skyTintG_ = std::min(1.f, skyTintG_ + 0.48f * f);
        skyTintB_ = std::min(1.f, skyTintB_ + 0.55f * f);
    }
}

// ---------------------------------------------------------------------------
// Entity storage (SoA)
// ---------------------------------------------------------------------------
int Simulation::livingKindCount(int kind) const {
    int n = 0;
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] > 0.f && anKind_[i] == kind) ++n;
    }
    return n;
}

int Simulation::livingVillagerCount() const {
    int n = 0;
    for (int i = 0; i < viCount_; ++i) {
        if (viHealth_[i] > 0.f) ++n;
    }
    return n;
}

int Simulation::addAnimal(int id, int kind, float x, float z, float y) {
    if (anCount_ >= kMaxAnimals) return -1;
    if (kind == CHICKEN && livingKindCount(CHICKEN) >= kMaxChickens) return -1;
    int i = anCount_++;
    const AnimalKindInfo& info = animalKindInfo(kind);
    Rng r(seed_ + 9000ULL + static_cast<uint64_t>(id) * 31ULL);
    anId_[i] = id;
    anKind_[i] = kind;
    anState_[i] = info.isHerbivore ? GRAZE : WANDER_A;
    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    // Hunger/thirst are 0..100 satiety/fullness (100 = full/quenched).
    anHunger_[i] = info.isHerbivore ? 75.f : 60.f;
    anThirst_[i] = 75.f;
    anHealth_[i] = 1.f;
    anYaw_[i] = r.nextFloat() * 360.f;
    anMoving_[i] = 0;
    anHopPhase_[i] = r.nextFloat() * 6.28f;
    anAge_[i] = info.isFarm ? info.maturitySeconds : 0.f;
    float mat = info.maturitySeconds;
    anGrowth_[i] = (!info.isFarm || mat <= 0.f) ? 1.f : clampf(anAge_[i] / mat, 0.f, 1.f);
    anStage_[i] = (anGrowth_[i] >= 0.999f) ? STAGE_ADULT : STAGE_JUVENILE;
    // Deterministic alternating sex so small mixed groups can breed.
    anSex_[i] = (id & 1) ? ANIMAL_SEX_FEMALE : ANIMAL_SEX_MALE;
    anGestation_[i] = 0.f;
    anBreedCd_[i] = 0.f;
    anHomeX_[i] = x; anHomeZ_[i] = z;
    anBirthReq_[i] = 0;
    anTargetX_[i] = x; anTargetZ_[i] = z;
    anTargetId_[i] = -1;
    anStateTimer_[i] = 1.f + r.nextFloat() * 3.f;
    anPackX_[i] = x; anPackZ_[i] = z;
    anNextEggTime_[i] = wallClockSeconds_ + kChickenEggIntervalSeconds;
    anNextMateTime_[i] = wallClockSeconds_;
    anRng_[i] = r.exportState();
    return i;
}

int Simulation::addVillager(int id, float x, float z, float y) {
    if (viCount_ >= kMaxVillagers) return -1;
    if (livingVillagerCount() >= kMaxHumans) return -1;
    int i = viCount_++;
    Rng r(seed_ + 5000ULL + static_cast<uint64_t>(id) * 97ULL);
    viId_[i] = id;
    viX_[i] = x; viZ_[i] = z; viY_[i] = y;
    viState_[i] = H_ROAM;
    // Alternate sexes by id so any pair of humans can satisfy the weekly pairing.
    viSex_[i] = (id & 1) ? SEX_FEMALE : SEX_MALE;
    viHunger_[i] = 72.f;
    viThirst_[i] = 68.f;
    viEnergy_[i] = 0.85f;
    viHealth_[i] = 1.f;
    viYaw_[i] = r.nextFloat() * 360.f;
    viMoving_[i] = 0;
    viBobPhase_[i] = r.nextFloat() * 6.28f;
    viTargetX_[i] = x; viTargetZ_[i] = z;
    viTargetId_[i] = -1;
    viStateTimer_[i] = 0.f;
    viGatherTimer_[i] = 0.f;
    viBuildTimer_[i] = 0.f;
    viHomeX_[i] = x; viHomeZ_[i] = z;
    viCarryWood_[i] = 0;
    viCarryApple_[i] = 0;
    viCarryMeat_[i] = 0;
    viCarryRock_[i] = 0;
    viCarryOre_[i] = 0;
    viHouse_[i] = -1;
    viDeathCause_[i] = 0;
    viMateCd_[i] = 0;
    viRng_[i] = r.exportState();
    return i;
}

void Simulation::removeAnimalAt(int idx) {
    if (idx < 0 || idx >= anCount_) return;
    int last = --anCount_;
    if (idx == last) return;
    anId_[idx] = anId_[last]; anKind_[idx] = anKind_[last]; anState_[idx] = anState_[last];
    anX_[idx] = anX_[last]; anY_[idx] = anY_[last]; anZ_[idx] = anZ_[last];
    anHunger_[idx] = anHunger_[last]; anHealth_[idx] = anHealth_[last];
    anYaw_[idx] = anYaw_[last]; anMoving_[idx] = anMoving_[last];
    anHopPhase_[idx] = anHopPhase_[last]; anAge_[idx] = anAge_[last];
    anGestation_[idx] = anGestation_[last]; anBreedCd_[idx] = anBreedCd_[last];
    anHomeX_[idx] = anHomeX_[last]; anHomeZ_[idx] = anHomeZ_[last];
    anBirthReq_[idx] = anBirthReq_[last];
    anTargetX_[idx] = anTargetX_[last]; anTargetZ_[idx] = anTargetZ_[last];
    anStateTimer_[idx] = anStateTimer_[last];
    anPackX_[idx] = anPackX_[last]; anPackZ_[idx] = anPackZ_[last];
    anSex_[idx] = anSex_[last]; anStage_[idx] = anStage_[last];
    anThirst_[idx] = anThirst_[last]; anGrowth_[idx] = anGrowth_[last];
    anTargetId_[idx] = anTargetId_[last];
    anNextEggTime_[idx] = anNextEggTime_[last];
    anNextMateTime_[idx] = anNextMateTime_[last];
    anRng_[idx] = anRng_[last];
}

void Simulation::removeVillagerAt(int idx) {
    if (idx < 0 || idx >= viCount_) return;
    int removedId = viId_[idx];
    int last = --viCount_;
    if (barnBuilderId_ == removedId) barnBuilderId_ = -1;
    if (idx == last) return;
    viId_[idx] = viId_[last]; viState_[idx] = viState_[last];
    viCarryRock_[idx] = viCarryRock_[last]; viCarryOre_[idx] = viCarryOre_[last];
    viHouse_[idx] = viHouse_[last]; viDeathCause_[idx] = viDeathCause_[last];
    viSex_[idx] = viSex_[last];
    viX_[idx] = viX_[last]; viY_[idx] = viY_[last]; viZ_[idx] = viZ_[last];
    viHunger_[idx] = viHunger_[last]; viThirst_[idx] = viThirst_[last];
    viEnergy_[idx] = viEnergy_[last];
    viHealth_[idx] = viHealth_[last]; viYaw_[idx] = viYaw_[last];
    viMoving_[idx] = viMoving_[last]; viBobPhase_[idx] = viBobPhase_[last];
    viTargetX_[idx] = viTargetX_[last]; viTargetZ_[idx] = viTargetZ_[last];
    viTargetId_[idx] = viTargetId_[last];
    viStateTimer_[idx] = viStateTimer_[last]; viGatherTimer_[idx] = viGatherTimer_[last];
    viBuildTimer_[idx] = viBuildTimer_[last];
    viHomeX_[idx] = viHomeX_[last]; viHomeZ_[idx] = viHomeZ_[last];
    viCarryWood_[idx] = viCarryWood_[last];
    viCarryApple_[idx] = viCarryApple_[last];
    viCarryMeat_[idx] = viCarryMeat_[last];
    viMateCd_[idx] = viMateCd_[last];
    viRng_[idx] = viRng_[last];
}

// ---------------------------------------------------------------------------
// AI updates
// ---------------------------------------------------------------------------
void Simulation::rebuildSpatialGrids() {
    predatorGrid_.clear();
    herbivoreGrid_.clear();
    threatGrid_.clear();
    foodGrid_.clear();
    treeGrid_.clear();
    barnFreeGrid_.clear();
    stockpileFreeGrid_.clear();
    storageFoodGrid_.clear();
    chickenGrid_->clear();
    cowGrid_->clear();
    pigGrid_->clear();
    duckGrid_->clear();
    goatGrid_->clear();
    eggGrid_->clear();
    for (int k = 0; k < ANIMAL_KIND_COUNT; ++k) {
        herdCX_[k] = 0.f; herdCZ_[k] = 0.f; herdCount_[k] = 0;
    }
    for (int i = 0; i < viCount_; ++i) {
        if (viHealth_[i] <= 0.f) continue;
        // Hunting humans are intentionally not registered as threats so prey
        // does not flee out of reach; roamers/woodcutters still spook animals.
        if (viState_[i] == H_ROAM || viState_[i] == H_GATHER_WOOD ||
            viState_[i] == H_DEPOSIT) {
            threatGrid_.add(viX_[i], viZ_[i], i);
        }
    }
    for (int i = 0; i < spileCount_; ++i) {
        float sx = spileX_[i] + 0.5f, sz = spileZ_[i] + 0.5f;
        if (storageFree(false, i)) stockpileFreeGrid_.add(sx, sz, i);
        if (spileFood_[i] > 0) storageFoodGrid_.add(sx, sz, i);
    }
    for (int i = 0; i < barnCount_; ++i) {
        float bx = barnX_[i] + 0.5f, bz = barnZ_[i] + 0.5f;
        if (storageFree(true, i)) barnFreeGrid_.add(bx, bz, i);
        if (barnFood_[i] > 0) storageFoodGrid_.add(bx, bz, kMaxStockpiles + i);
    }
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        int kind = anKind_[i];
        if (animalKindInfo(kind).isHerbivore) herbivoreGrid_.add(anX_[i], anZ_[i], i);
        else predatorGrid_.add(anX_[i], anZ_[i], i);
        if (kind == CHICKEN) chickenGrid_->add(anX_[i], anZ_[i], i);
        else if (kind == COW) cowGrid_->add(anX_[i], anZ_[i], i);
        else if (kind == PIG) pigGrid_->add(anX_[i], anZ_[i], i);
        else if (kind == DUCK) duckGrid_->add(anX_[i], anZ_[i], i);
        else if (kind == GOAT) goatGrid_->add(anX_[i], anZ_[i], i);
        herdCX_[kind] += anX_[i];
        herdCZ_[kind] += anZ_[i];
        herdCount_[kind]++;
    }
    for (int k = 0; k < ANIMAL_KIND_COUNT; ++k) {
        if (herdCount_[k] > 0) {
            float inv = 1.f / herdCount_[k];
            herdCX_[k] *= inv;
            herdCZ_[k] *= inv;
        }
    }
    for (int i = 0; i < reCount_; ++i) {
        if (!reAlive_[i]) continue;
        int kind = reKind_[i];
        if (kind == BERRY || kind == CROP) foodGrid_.add(reX_[i], reZ_[i], i);
        else if (kind == TREE || kind == WOOD) treeGrid_.add(reX_[i], reZ_[i], i);
    }
    for (int i = 0; i < eggCount_; ++i) {
        eggGrid_->add(eggX_[i], eggZ_[i], i);
    }
}

void Simulation::updateAnimal(int i, float dt, float centerX, float centerZ,
                              float worldBounds, float herdCX, float herdCZ, int herdCount) {
    if (anHealth_[i] <= 0.f) return;
    int kind = anKind_[i];
    const AnimalKindInfo& info = animalKindInfo(kind);
    bool isHerb = info.isHerbivore;
    Rng rng(anRng_[i]);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i], gestation = anGestation_[i];
    float breedCd = anBreedCd_[i], homeX = anHomeX_[i], homeZ = anHomeZ_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    float packX = anPackX_[i], packZ = anPackZ_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;

    hunger = std::max(0.f, hunger - dt * (isHerb ? 1.4f : 2.0f));
    stateTimer -= dt;

    if (info.isFarm) {
        age += dt;
        float gm = info.maturitySeconds;
        float gp = gm <= 0.f ? 1.f : clampf(age / gm, 0.f, 1.f);
        anGrowth_[i] = gp;
        anStage_[i] = gp >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
        if (breedCd > 0.f) breedCd = std::max(0.f, breedCd - dt);
        if (gestation > 0.f) {
            hunger = std::max(0.f, hunger - dt * 1.0f);
            gestation -= dt;
            if (gestation <= 0.f) {
                gestation = 0.f;
                anBirthReq_[i] = 1;
                state = REST;
                stateTimer = 3.f + rng.nextFloat() * 2.f;
            }
        }
        if (age >= info.lifespanSeconds) {
            anHealth_[i] = 0.f;
            anRng_[i] = rng.exportState();
            return;
        }
    }

    int threatHandle = threatGrid_.nearest(x, z, 150.f);
    bool hasThreat = threatHandle >= 0;
    float threatDist = hasThreat ? std::sqrt(threatGrid_.bestDist2()) : 3.4e38f;
    if (isHerb && threatDist < 66.f) {
        if (state != FLEE) {
            state = FLEE;
            stateTimer = 2.2f + rng.nextFloat() * 1.5f;
        }
    }

    if (state == FLEE) {
        if (threatDist > 102.f && stateTimer <= 0.f) {
            state = isHerb ? GRAZE : WANDER_A;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        } else if (hasThreat) {
            float dx = x - threatGrid_.bestX();
            float dz = z - threatGrid_.bestZ();
            float len = std::max(0.01f, std::sqrt(dx * dx + dz * dz));
            targetX = x + (dx / len) * 48.f;
            targetZ = z + (dz / len) * 48.f;
        }
    } else if (state == GRAZE) {
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 1.5f + rng.nextFloat() * 3.f;
            pickWander(rng, centerX, centerZ, worldBounds * 0.85f, 0.2f, 0.75f, targetX, targetZ);
        } else {
            hunger = std::min(100.f, hunger + dt * 3.0f);
            if (!moving && rng.nextFloat() < 0.02f) {
                if (info.isFarm) {
                    float hx = clampf(homeX - x, -14.4f, 14.4f);
                    float hz = clampf(homeZ - z, -14.4f, 14.4f);
                    targetX = x + hx * 0.35f + (rng.nextFloat() - 0.5f) * 14.4f;
                    targetZ = z + hz * 0.35f + (rng.nextFloat() - 0.5f) * 14.4f;
                } else {
                    targetX = x + (rng.nextFloat() - 0.5f) * 14.4f;
                    targetZ = z + (rng.nextFloat() - 0.5f) * 14.4f;
                }
            }
        }
    } else if (state == WANDER_A) {
        if (reached(x, z, targetX, targetZ, 0.8f) || stateTimer <= 0.f) {
            if (isHerb) {
                if (info.isFarm) {
                    pickWander(rng, homeX, homeZ, info.farmRange, 0.2f, 0.75f, targetX, targetZ);
                } else if (herdCount > 1) {
                    targetX = herdCX + (rng.nextFloat() - 0.5f) * 36.f;
                    targetZ = herdCZ + (rng.nextFloat() - 0.5f) * 36.f;
                } else {
                    pickWander(rng, centerX, centerZ, worldBounds * 0.8f, 0.2f, 0.75f, targetX, targetZ);
                }
            } else {
                float ang = rng.nextFloat() * 6.2831855f;
                float rad = worldBounds * (0.55f + rng.nextFloat() * 0.4f);
                targetX = centerX + std::cos(ang) * rad;
                targetZ = centerZ + std::sin(ang) * rad;
            }
            stateTimer = 2.5f + rng.nextFloat() * 4.f;
        }
        // Predators steal/eat persistent chicken eggs when hungry.
        if (!isHerb && hunger < 85.f && eggGrid_->count() > 0) {
            int ei = eggGrid_->nearest(x, z, 60.f);
            if (ei >= 0 && ei < eggCount_) {
                targetX = eggX_[ei];
                targetZ = eggZ_[ei];
                if (dist2(x, z, eggX_[ei], eggZ_[ei]) < 4.5f * 4.5f) {
                    removeEggAt(ei);
                    ++eggsStolenCount_;
                    hunger = std::min(100.f, hunger + 30.f);
                    state = REST;
                    stateTimer = 1.5f + rng.nextFloat();
                    targetX = x; targetZ = z;
                }
            }
        }
        if (state != REST && !isHerb && hunger < 55.f) {
            int pi = herbivoreGrid_.nearest(x, z, 84.f);
            if (pi >= 0 && pi < anCount_) {
                state = HUNT;
                stateTimer = 4.f;
                targetX = anX_[pi];
                targetZ = anZ_[pi];
            }
        }
        if (isHerb && hunger < 50.f && stateTimer < 1.f) {
            state = GRAZE;
            stateTimer = 3.f + rng.nextFloat() * 3.f;
        }
    } else if (state == HUNT) {
        int pi = herbivoreGrid_.nearest(x, z, 3.4e38f);
        bool valid = pi >= 0 && pi < anCount_ && anHealth_[pi] > 0.f;
        if (!valid || stateTimer <= 0.f || hunger > 85.f) {
            state = WANDER_A;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        } else {
            targetX = anX_[pi];
            targetZ = anZ_[pi];
            if (dist2(x, z, anX_[pi], anZ_[pi]) < 12.f * 12.f) {
                anHealth_[pi] = std::max(0.f, anHealth_[pi] - 0.45f);
                hunger = std::min(100.f, hunger + 55.f);
                state = REST;
                stateTimer = 2.5f + rng.nextFloat() * 2.f;
            }
        }
    } else if (state == REST) {
        if (stateTimer <= 0.f) {
            state = isHerb ? GRAZE : WANDER_A;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        }
        hunger = std::min(100.f, hunger + dt * 1.0f);
    }

    float growth = 1.f;
    if (info.isFarm) {
        float m = info.maturitySeconds;
        growth = m <= 0.f ? 1.f : (0.45f + 0.55f * clampf(age / m, 0.f, 1.f));
    }
    float baseSpeed;
    if (state == FLEE) {
        if (kind == RABBIT) baseSpeed = 55.2f;
        else if (kind == SNOW_HARE) baseSpeed = 57.6f;
        else if (kind == MARSH_FROG) baseSpeed = 38.4f;
        else if (kind == CAMEL) baseSpeed = 36.f;
        else if (kind == CHICKEN) baseSpeed = 30.f;
        else if (kind == DRAGON || kind == DRAGON_VOXEL) baseSpeed = 48.f;
        else baseSpeed = isHerb ? 45.6f : 38.4f;
    } else if (state == HUNT) {
        if (kind == DRAGON || kind == DRAGON_VOXEL) baseSpeed = 42.f;
        else baseSpeed = 37.2f;
    } else if (state == GRAZE) {
        baseSpeed = 8.4f;
    } else if (state == REST) {
        baseSpeed = 2.4f;
    } else {
        if (kind == RABBIT) baseSpeed = 20.4f;
        else if (kind == SNOW_HARE) baseSpeed = 21.6f;
        else if (kind == MARSH_FROG) baseSpeed = 15.f;
        else if (kind == EMBER_LIZARD) baseSpeed = 14.4f;
        else if (kind == CAMEL) baseSpeed = 12.6f;
        else if (kind == CHICKEN) baseSpeed = 12.f;
        else if (kind == COW) baseSpeed = 13.8f;
        else if (kind == DRAGON || kind == DRAGON_VOXEL) baseSpeed = 18.f;
        else baseSpeed = isHerb ? 16.2f : 20.4f;
    }
    float speed = info.isFarm ? baseSpeed * (0.55f + 0.45f * growth) : baseSpeed;
    float dx = targetX - x, dz = targetZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 1.8f;
    if (moving) {
        float step = std::min(speed * dt, d);
        x += (dx / d) * step;
        z += (dz / d) * step;
        yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
        hopPhase += dt * (isHerb ? 8.f : 10.f) + (state == FLEE ? dt * 6.f : 0.f);
    } else {
        hopPhase += dt * 1.4f;
    }
    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    if (info.isFarm) {
        float hdx = x - homeX, hdz = z - homeZ;
        float hr = std::sqrt(hdx * hdx + hdz * hdz);
        float lim = info.farmRange * 1.25f;
        if (hr > lim && hr > 1e-4f) {
            x = homeX + hdx / hr * lim;
            z = homeZ + hdz / hr * lim;
        }
    }
    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw; anHunger_[i] = hunger; anHealth_[i] = health;
    anHopPhase_[i] = hopPhase; anAge_[i] = age; anGestation_[i] = gestation;
    anBreedCd_[i] = breedCd; anHomeX_[i] = homeX; anHomeZ_[i] = homeZ;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anStateTimer_[i] = stateTimer; anPackX_[i] = packX; anPackZ_[i] = packZ;
    anState_[i] = state; anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

void Simulation::updateVillager(int i, float dt, float centerX, float centerZ,
                                float worldBounds) {
    if (viHealth_[i] <= 0.f) return;
    Rng rng(viRng_[i]);
    float x = viX_[i], z = viZ_[i], y = viY_[i];
    float yaw = viYaw_[i], hunger = viHunger_[i], thirst = viThirst_[i];
    float energy = viEnergy_[i], health = viHealth_[i], bobPhase = viBobPhase_[i];
    float targetX = viTargetX_[i], targetZ = viTargetZ_[i];
    int targetId = viTargetId_[i];
    float stateTimer = viStateTimer_[i], gatherTimer = viGatherTimer_[i];
    float buildTimer = viBuildTimer_[i];
    float homeX = viHomeX_[i], homeZ = viHomeZ_[i];
    int carryWood = viCarryWood_[i];
    int carryApple = viCarryApple_[i];
    int carryMeat = viCarryMeat_[i];
    int carryRock = viCarryRock_[i];
    int carryOre = viCarryOre_[i];
    int deathCause = viDeathCause_[i];
    int state = viState_[i];
    bool moving = viMoving_[i] != 0;
    int myId = viId_[i];

    hunger = std::max(0.f, hunger - dt * kHumanHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kHumanThirstDecayPerSec);
    energy = std::max(0.f, energy - dt * 0.008f);
    if (hunger <= 0.f) {
        health = std::max(0.f, health - dt * kHumanStarveDamagePerSec);
        if (health <= 0.f) deathCause = 1;
    }
    if (thirst <= 0.f) {
        health = std::max(0.f, health - dt * kHumanDehydrateDamagePerSec);
        if (health <= 0.f && deathCause == 0) deathCause = 2;
    }
    // Predators that catch a fleeing human wound them.
    {
        int pred = predatorGrid_.nearest(x, z, 26.f);
        if (pred >= 0) {
            float pd = std::sqrt(predatorGrid_.bestDist2());
            if (pd < 22.f) {
                health = std::max(0.f, health - dt * 0.22f);
                if (health <= 0.f) deathCause = 3;
            }
        }
    }
    stateTimer -= dt;
    if (gatherTimer > 0.f) gatherTimer -= dt;

    // Age VI sentinel: while a watchman is on duty the whole village's
    // alarm rings wider (120u -> 160u) so people scatter before danger
    // lands. Daytime or no watch keeps the normal radius.
    float detectR = 20.f * kObjectRangeScale;
    if (age_ >= 6 && watchId_ >= 0) detectR *= 4.f / 3.f;
    bool predatorsNearby = predatorGrid_.anyWithin(x, z, detectR);
    auto carryTotal = [&]() {
        return carryWood + carryApple + carryMeat + carryRock + carryOre;
    };

    // --- Emergency flee overrides the survival priority chain ------------
    bool handled = false;
    if (state == H_FLEE) {
        if (!predatorsNearby && stateTimer <= 0.f) {
            state = H_ROAM;
        } else {
            handled = true;
            int pi = predatorGrid_.nearest(x, z, 3.4e38f);
            if (pi >= 0) {
                float dx = x - predatorGrid_.bestX();
                float dz = z - predatorGrid_.bestZ();
                float len = std::max(0.01f, std::sqrt(dx * dx + dz * dz));
                targetX = x + (dx / len) * 48.f;
                targetZ = z + (dz / len) * 48.f;
            } else {
                float dx = x - centerX, dz = z - centerZ;
                float len = std::max(0.1f, std::sqrt(dx * dx + dz * dz));
                targetX = centerX + (dx / len) * worldBounds * 0.95f;
                targetZ = centerZ + (dz / len) * worldBounds * 0.95f;
            }
        }
    } else if (predatorsNearby) {
        state = H_FLEE;
        stateTimer = 2.5f + rng.nextFloat() * 2.f;
        handled = true;
        int pi = predatorGrid_.nearest(x, z, 3.4e38f);
        if (pi >= 0) {
            float dx = x - predatorGrid_.bestX();
            float dz = z - predatorGrid_.bestZ();
            float len = std::max(0.01f, std::sqrt(dx * dx + dz * dz));
            targetX = x + (dx / len) * 48.f;
            targetZ = z + (dz / len) * 48.f;
        }
    }

    // 1) DRINK: critical thirst -> nearest walkable water shoreline tile.
    if (!handled) {
        bool needDrink = thirst < kThirstCritical ||
                         (state == H_DRINK && thirst < kThirstSatisfied);
        if (needDrink) {
            int shoreY = shoreGrid_.nearest(x, z, 3.4e38f);
            if (shoreY >= 0) {
                state = H_DRINK;
                handled = true;
                targetX = shoreGrid_.bestX();
                targetZ = shoreGrid_.bestZ();
                targetId = shoreY;
                if (reached(x, z, targetX, targetZ, 2.6f)) {
                    if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                        thirst = std::min(100.f, thirst + kHumanDrinkRatePerSec * dt);
                        energy = std::min(1.f, energy + 0.01f * dt);
                        if (thirst >= kThirstSatisfied) state = H_ROAM;
                    } else {
                        shoreDirty_ = true;
                    }
                }
            }
        }
    }

    // 2) EAT: stored food -> carried food -> plant food -> hunt animal.
    if (!handled) {
        bool needEat = hunger < kHungerCritical ||
                       (state == H_EAT && hunger < kHungerSatisfied);
        if (needEat) {
            bool eh = false;
            bool sb = false;
            int si = -1;
            float stx = 0.f, stz = 0.f;
            if (findFoodStorage(x, z, sb, si, stx, stz)) {
                state = H_EAT;
                handled = true;
                eh = true;
                targetX = stx;
                targetZ = stz;
                targetId = sb ? (kMaxStockpiles + si) : si;
                if (reached(x, z, targetX, targetZ, 4.5f)) {
                    if (storageTakeFood(sb, si)) {
                        hunger = std::min(100.f, hunger + kHumanEatAppleRestore);
                    }
                }
            }
            if (!eh) {
                int hi = -1;
                float htx = 0.f, htz = 0.f;
                if (findHouseFood(x, z, hi, htx, htz)) {
                    state = H_EAT;
                    handled = true;
                    eh = true;
                    targetX = htx;
                    targetZ = htz;
                    targetId = 3000 + hi;
                    if (reached(x, z, targetX, targetZ, 4.5f) && houseFood_[hi] > 0) {
                        --houseFood_[hi];
                        hunger = std::min(100.f, hunger + kHumanEatAppleRestore);
                    }
                }
            }
            if (!eh && (carryApple + carryMeat) > 0) {
                state = H_EAT;
                handled = true;
                eh = true;
                if (carryMeat > 0) {
                    --carryMeat;
                    hunger = std::min(100.f, hunger + kHumanEatMeatRestore);
                } else {
                    --carryApple;
                    hunger = std::min(100.f, hunger + kHumanEatAppleRestore);
                }
                targetX = x;
                targetZ = z;
                targetId = -1;
            }
            if (!eh) {
                int ri = foodGrid_.nearest(x, z, 3.4e38f);
                if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                    state = H_EAT;
                    handled = true;
                    eh = true;
                    targetX = reX_[ri];
                    targetZ = reZ_[ri];
                    targetId = ri;
                    if (reached(x, z, targetX, targetZ, 13.2f) && gatherTimer <= 0.f) {
                        int rk = reKind_[ri];
                        harvestResource(ri, rk, x, z);
                        if (carryTotal() < kCarryCapacity) {
                            ++carryApple;
                        } else {
                            hunger = std::min(100.f, hunger + kHumanEatAppleRestore);
                        }
                        gatherTimer = 0.8f;
                    }
                }
            }
            // Collect persistent chicken eggs as food before hunting.
            if (!eh && eggGrid_->count() > 0) {
                int ei = eggGrid_->nearest(x, z, 3.4e38f);
                if (ei >= 0 && ei < eggCount_) {
                    state = H_EAT;
                    handled = true;
                    eh = true;
                    targetX = eggX_[ei];
                    targetZ = eggZ_[ei];
                    targetId = -100 - eggId_[ei];
                    if (dist2(x, z, eggX_[ei], eggZ_[ei]) < 4.5f * 4.5f) {
                        removeEggAt(ei);
                        ++eggsCollectedCount_;
                        hunger = std::min(100.f, hunger + 30.f);
                        gatherTimer = 0.6f;
                    }
                }
            }
            if (!eh) {
                int ai = herbivoreGrid_.nearest(x, z, 3.4e38f);
                if (ai >= 0 && ai < anCount_ && anHealth_[ai] > 0.f &&
                    animalKindInfo(anKind_[ai]).isHerbivore) {
                    state = H_EAT;
                    handled = true;
                    eh = true;
                    targetX = anX_[ai];
                    targetZ = anZ_[ai];
                    targetId = ai;
                    if (dist2(x, z, anX_[ai], anZ_[ai]) < 12.f * 12.f &&
                        gatherTimer <= 0.f) {
                        anHealth_[ai] = 0.f;
                        int room = kCarryCapacity - carryTotal();
                        int toCarry = std::min(kHumanMeatPerKill, std::max(0, room));
                        carryMeat += toCarry;
                        int consumed = kHumanMeatPerKill - toCarry;
                        if (consumed > 0) {
                            hunger = std::min(100.f,
                                hunger + consumed * kHumanEatMeatRestore);
                        }
                        gatherTimer = 1.2f;
                    }
                }
            }
        }
    }

    // 2.5) REST (Age III): wounded villagers go home and recover before
    // taking up any more work (drink, eat and fleeing still preempt).
    if (!handled && age_ >= 3 && health < 70.f &&
        hunger >= kHungerCritical && thirst >= kThirstCritical) {
        state = H_ROAM;
        handled = true;
        targetX = homeX;
        targetZ = homeZ;
        if (reached(x, z, targetX, targetZ, 3.5f)) {
            health = std::min(100.f, health + dt * 0.9f);
            energy = std::min(1.f, energy + dt * 0.06f);
        }
    }

    // 2.8) PROCESSION (Age VI): while the festival runs, every adult walks
    // to the nearest completed civic building and gathers there — the
    // village-wide flag is set on the weekly clock (XP burst paid there).
    if (!handled && age_ >= 6 && processionT_ > 0.f) {
        int ci = -1;
        float bestCD = 3.4e38f;
        for (int h = 0; h < houseCount_; ++h) {
            if (houseStyle_[h] == COMM_NONE || housePhase_[h] < 5) continue;
            float d = dist2(x, z, houseX_[h] + 0.5f, houseZ_[h] + 0.5f);
            if (d < bestCD) { bestCD = d; ci = h; }
        }
        if (ci >= 0) {
            state = H_ROAM;
            handled = true;
            targetX = houseX_[ci] + 0.5f;
            targetZ = houseZ_[ci] + 0.5f;
            targetId = 3000 + ci;
        } else {
            processionT_ = 0.f; // no completed civic building — cancel
        }
    }

    // 2.6) NIGHT REST (Age IV): after dark, housed villagers sleep at
    // home and recharge — the village keeps night hours for the watch.
    // Survivors' needs and fleeing still preempt; once charged (>= 0.95)
    // they may resume work for the rest of the night.
    if (!handled && age_ >= 4 && nightFactor(timeOfDay_) > 0.45f &&
        viHouse_[i] >= 0 && viHouse_[i] < houseCount_ &&
        housePhase_[viHouse_[i]] >= 5 && watchId_ != myId &&
        energy < 0.95f) {
        state = H_ROAM;
        handled = true;
        targetX = homeX;
        targetZ = homeZ;
        if (reached(x, z, targetX, targetZ, 3.5f)) {
            energy = std::min(1.f, energy + dt * 0.06f);
        }
    }

    // 2.7) WATCH (Age IV): the on-duty watchman patrols the settlement
    // centre all night instead of working or sleeping (duty set in
    // tickOnce; released there at dawn or when he runs out of juice).
    if (!handled && age_ >= 4 && nightFactor(timeOfDay_) > 0.45f &&
        watchId_ == myId) {
        bool freshPatrol = state != H_ROAM;
        state = H_ROAM;
        handled = true;
        if (freshPatrol || !moving || reached(x, z, targetX, targetZ, 0.7f) ||
            stateTimer <= 0.f) {
            pickWander(rng, centerX, centerZ, 16.f, 0.30f, 0.90f,
                       targetX, targetZ);
            stateTimer = 2.5f + rng.nextFloat() * 3.f;
        }
    }

    // 3) DEPOSIT_RESOURCES: haul full/surplus carry to Barn then stockpile.
    if (!handled) {
        // Humans mid-run to a house keep their load: diverting them back to a
        // stockpile whenever the village wood reserve is full starves house
        // construction of the wood they just picked up. Fence posts keep
        // their quarried stone for the perimeter the same way.
        bool houseBound = state == H_BUILD_HOUSE || state == H_FENCE;
        bool carryFull = carryTotal() >= kCarryCapacity;
        bool carrySurplus = ((carryApple + carryMeat) > 0 && hunger >= kHungerSatisfied) ||
                            (carryWood > 0 && totalStoredWood() >= kWoodReserveTarget);
        bool wantDeposit = (state == H_DEPOSIT && carryTotal() > 0) ||
                           (!houseBound && (carryFull || carrySurplus));
        if (wantDeposit && carryTotal() > 0) {
            // Pure food loads go into a completed house's pantry first.
            bool onlyFood = carryWood == 0 && carryRock == 0 && carryOre == 0 &&
                            (carryApple + carryMeat) > 0;
            if (onlyFood) {
                int bestH = -1;
                float bestHD = 3.4e38f;
                for (int hi = 0; hi < houseCount_; ++hi) {
                    if (housePhase_[hi] < 5) continue;
                    if (houseFood_[hi] >= kHouseFoodCapacity) continue;
                    float d = dist2(x, z, houseX_[hi] + 0.5f, houseZ_[hi] + 0.5f);
                    if (d < bestHD) { bestHD = d; bestH = hi; }
                }
                if (bestH >= 0) {
                    state = H_DEPOSIT;
                    handled = true;
                    targetX = houseX_[bestH] + 0.5f;
                    targetZ = houseZ_[bestH] + 0.5f;
                    targetId = 3000 + bestH;
                    if (reached(x, z, targetX, targetZ, 4.5f)) {
                        int room = std::max(0, kHouseFoodCapacity - houseFood_[bestH]);
                        int take = std::min(room, carryApple + carryMeat);
                        if (take > 0) {
                            int ta = std::min(carryApple, take);
                            carryApple -= ta;
                            carryMeat -= (take - ta);
                            houseFood_[bestH] += take;
                        }
                        if (carryTotal() == 0) state = H_ROAM;
                    }
                }
            }
            bool sb = false;
            int si = -1;
            float stx = 0.f, stz = 0.f;
            // Surplus loads (the village is already at/above its reserve, or
            // the food is extra) go to the fenced ground yards first — that
            // is what the stockyard exists for. Construction supply and the
            // plain gather loop keep the barn-first default.
            bool surplus = (carryWood > 0 && totalStoredWood() >= kWoodReserveTarget) ||
                           (carryRock > 0 && totalStoredRock() > 0) ||
                           (carryOre > 0 && totalStoredOre() > 0) ||
                           ((carryApple + carryMeat) > 0 && hunger >= kHungerSatisfied);
            // Age IV barn-first: once a barn stands, wood surplus fills the
            // roomy barn (cap 120) before the fenced yards; other surplus
            // still prefers the yards.
            bool preferStock = surplus && !(age_ >= 4 && barnCount_ > 0 &&
                                            carryWood > 0);
            if (!handled && findFreeStorage(x, z, preferStock, sb, si, stx, stz)) {
                state = H_DEPOSIT;
                handled = true;
                targetX = stx;
                targetZ = stz;
                targetId = sb ? (kMaxStockpiles + si) : si;
                if (reached(x, z, targetX, targetZ, 4.5f)) {
                    int cap = sb ? kBarnCapacity : kStockpileCapacity;
                    int used = sb ? (barnWood_[si] + barnFood_[si] + barnRock_[si] + barnOre_[si])
                                  : (spileWood_[si] + spileFood_[si] + spileRock_[si] + spileOre_[si]);
                    int room = std::max(0, cap - used);
                    if (room > 0) {
                        int takeW = std::min(carryWood, room);
                        room -= takeW;
                        int takeF = std::min(carryApple + carryMeat, room);
                        if (takeF > 0) {
                            int ta = std::min(carryApple, takeF);
                            carryApple -= ta;
                            carryMeat -= (takeF - ta);
                        }
                        room -= takeF;
                        // Rock and ore must withdraw too: leaving them in the
                        // carry wedges the human in H_DEPOSIT forever.
                        int takeR = std::min(carryRock, room);
                        room -= takeR;
                        int takeO = std::min(carryOre, room);
                        carryWood -= takeW;
                        carryRock -= takeR;
                        carryOre -= takeO;
                        storageAdd(sb, si, takeW, takeF, takeR, takeO);
                    }
                    if (carryTotal() == 0) state = H_ROAM;
                }
            }
        }
    }

    // 4) BUILD_BARN: enough saved wood + (no barn or storage nearly full).
    if (!handled) {
        if (barnSitePending_) {
            if (barnBuilderId_ < 0 && viCount_ > 0) {
                barnBuilderId_ = myId;
                buildTimer = kBarnBuildSeconds;
            }
            if (barnBuilderId_ < 0 || barnBuilderId_ == myId) {
                state = H_BUILD_BARN;
                handled = true;
                targetX = barnSiteX_ + 0.5f;
                targetZ = barnSiteZ_ + 0.5f;
                targetId = 0;
                if (reached(x, z, targetX, targetZ, 7.0f)) {
                    buildTimer -= dt;
                    if (buildTimer <= 0.f) {
                        finishBarnConstruction(barnSiteX_, barnSiteZ_);
                        barnSitePending_ = false;
                        barnReservedWood_ = 0;
                        barnBuilderId_ = -1;
                        buildTimer = 0.f;
                        state = H_ROAM;
                    }
                }
            }
        } else {
            bool needBarn = barnCount_ < kMaxBarns &&
                            totalStoredWood() >= kBarnWoodCost &&
                            (barnCount_ == 0 || storageNearlyFull());
            if (needBarn) {
                int bx = 0, bz = 0;
                if (selectBarnSite(bx, bz)) {
                    removeWoodFromStorage(kBarnWoodCost);
                    barnReservedWood_ = kBarnWoodCost;
                    barnSitePending_ = true;
                    barnSiteX_ = bx;
                    barnSiteZ_ = bz;
                    barnBuilderId_ = myId;
                    buildTimer = kBarnBuildSeconds;
                    state = H_BUILD_BARN;
                    handled = true;
                    targetX = bx + 0.5f;
                    targetZ = bz + 0.5f;
                    targetId = 0;
                }
            }
        }
    }

    // 4b) BUILD_HOUSE: 5-phase house built as materials are hauled to the
    //     site. Materials come from storage first (stockpile priority) or are
    //     gathered from the world (trees for wood, rock/ore outcrops for stone).
    if (!handled) {
        int buildHouse = -1;
        for (int hi = 0; hi < houseCount_; ++hi) {
            // Community buildings stage themselves on their own clock —
            // villagers only haul materials for dwellings.
            if (housePhase_[hi] < 5 && houseStyle_[hi] == COMM_NONE) {
                buildHouse = hi;
                break;
            }
        }
        if (buildHouse < 0 && houseCount_ < kMaxHouses) {
            int dwellings = 0;
            for (int hi = 0; hi < houseCount_; ++hi) {
                if (houseStyle_[hi] == COMM_NONE) ++dwellings;
            }
            if (dwellings * 4 < std::max(1, viCount_) && planNewHouse()) {
                buildHouse = houseCount_ - 1;
            }
        }
        if (buildHouse >= 0 && buildHouse < houseCount_ &&
            housePhase_[buildHouse] < 5) {
            int p = housePhase_[buildHouse];
            int lvl = houseLevel_[buildHouse];
            if (lvl < 1 || lvl > kAgeCount) lvl = 1;
            int needKind = 0; // 1 wood, 2 rock, 3 ore
            if (houseOre_[buildHouse] < kHouseReqOre[lvl - 1][p]) needKind = 3;
            else if (houseRock_[buildHouse] < kHouseReqRock[lvl - 1][p]) needKind = 2;
            else if (houseWood_[buildHouse] < kHouseReqWood[lvl - 1][p]) needKind = 1;
            if (needKind != 0) {
                float htx = houseX_[buildHouse] + 0.5f;
                float htz = houseZ_[buildHouse] + 0.5f;
                int have = needKind == 1 ? carryWood
                         : needKind == 2 ? carryRock : carryOre;
                if (have > 0) {
                    state = H_BUILD_HOUSE;
                    handled = true;
                    targetX = htx;
                    targetZ = htz;
                    targetId = 2000 + buildHouse;
                    if (reached(x, z, targetX, targetZ, 6.0f)) {
                        int missing = needKind == 1
                                ? (kHouseReqWood[lvl - 1][p] - houseWood_[buildHouse])
                                : needKind == 2
                                ? (kHouseReqRock[lvl - 1][p] - houseRock_[buildHouse])
                                : (kHouseReqOre[lvl - 1][p] - houseOre_[buildHouse]);
                        int give = std::min(std::max(0, missing), have);
                        if (give > 0) {
                            if (needKind == 1) {
                                carryWood -= give;
                                houseWood_[buildHouse] += give;
                            } else if (needKind == 2) {
                                carryRock -= give;
                                houseRock_[buildHouse] += give;
                            } else {
                                carryOre -= give;
                                houseOre_[buildHouse] += give;
                            }
                            advanceHousePhases(buildHouse);
                        }
                    }
                } else {
                    int storeKind = needKind == 1 ? TREE
                                  : needKind == 2 ? ROCK : ORE;
                    bool sb = false;
                    int si = -1;
                    float stx = 0.f, stz = 0.f;
                    if (findMaterialStorage(x, z, storeKind, sb, si, stx, stz)) {
                        state = H_BUILD_HOUSE;
                        handled = true;
                        targetX = stx;
                        targetZ = stz;
                        targetId = sb ? (kMaxStockpiles + si) : si;
                        if (reached(x, z, targetX, targetZ, 4.5f) &&
                            carryTotal() < kCarryCapacity) {
                            removeMaterialFromStorage(sb, si, storeKind, 1);
                            if (needKind == 1) ++carryWood;
                            else if (needKind == 2) ++carryRock;
                            else ++carryOre;
                        }
                    } else if (needKind == 1 && treeGrid_.count() > 0) {
                        int ri = treeGrid_.nearest(x, z, 3.4e38f);
                        if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                            state = H_BUILD_HOUSE;
                            handled = true;
                            targetX = reX_[ri];
                            targetZ = reZ_[ri];
                            targetId = ri;
                            if (reached(x, z, targetX, targetZ, 14.4f) &&
                                gatherTimer <= 0.f && carryTotal() < kCarryCapacity) {
                                int woodYield = harvestResource(ri, TREE, x, z);
                                if (woodYield > 0) {
                                    carryWood = std::min(240, carryWood + woodYield);
                                }
                                gatherTimer = 1.05f;
                            }
                        }
                    } else if (needKind >= 2) {
                        int nodeKind = needKind == 2 ? ROCK : ORE;
                        int ri = findNearestRockNode(x, z, nodeKind);
                        if (ri >= 0) {
                            state = needKind == 2 ? H_GATHER_ROCK : H_GATHER_ORE;
                            handled = true;
                            targetX = reX_[ri];
                            targetZ = reZ_[ri];
                            targetId = ri;
                            if (reached(x, z, targetX, targetZ, 16.f) &&
                                gatherTimer <= 0.f && carryTotal() < kCarryCapacity) {
                                harvestResource(ri, nodeKind, x, z);
                                if (carryTotal() < kCarryCapacity) {
                                    if (needKind == 2) ++carryRock;
                                    else ++carryOre;
                                }
                                gatherTimer = 1.25f;
                            }
                        }
                    }
                }
            }
        }
    }

    // 5) GATHER_WOOD: chop nearest tree -> carry wood -> deposit.
    if (!handled) {
        bool needWood = carryTotal() < kCarryCapacity &&
                        totalFreeStorage() > 0 &&
                        totalStoredWood() < kWoodReserveTarget &&
                        treeGrid_.count() > 0;
        if (needWood) {
            int ri = treeGrid_.nearest(x, z, 3.4e38f);
            if (age_ >= 3) {
                // Forge-age efficiency: prefer sheltered trees near the
                // settlement (short hauls) over whatever lies closest to a
                // villager who has wandered out to the far treeline.
                int near = -1;
                float bestD = 3.4e38f;
                treeGrid_.forEachWithin(centerX, centerZ, 40.f,
                                        [&](float tx, float tz, int idx) {
                    if (idx < 0 || idx >= reCount_ || !reAlive_[idx]) return;
                    float d = dist2(x, z, reX_[idx], reZ_[idx]);
                    if (d < bestD) { bestD = d; near = idx; }
                });
                if (near >= 0) ri = near;
            }
            if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                state = H_GATHER_WOOD;
                handled = true;
                targetX = reX_[ri];
                targetZ = reZ_[ri];
                targetId = ri;
                if (reached(x, z, targetX, targetZ, 14.4f) &&
                    gatherTimer <= 0.f && carryTotal() < kCarryCapacity) {
                    int woodYield = harvestResource(ri, TREE, x, z);
                    if (woodYield > 0) {
                        carryWood = std::min(240, carryWood + woodYield);
                    }
                    gatherTimer = 1.05f;
                    bool felled = !reAlive_[ri] || reAmount_[ri] <= 0.f;
                    if (felled && carryTotal() > 0) {
                        bool sb = false;
                        int si = -1;
                        float stx = 0.f, stz = 0.f;
                        if (findFreeStorage(x, z, false, sb, si, stx, stz)) {
                            state = H_DEPOSIT;
                            targetX = stx;
                            targetZ = stz;
                            targetId = sb ? (kMaxStockpiles + si) : si;
                        }
                    }
                }
            }
        }
    }

    // 5b) STOCK_PANTRY (Age II): provision an under-filled house pantry —
    // load four food (yard surplus first, else harvest a berry bush) and
    // deliver them. Survival still preempts: EAT takes the load if the
    // villager starves mid-errand. Daylight only — nights belong to the
    // roam/rest/watch block.
    if (!handled && age_ >= 2 && hunger >= 60.f &&
        nightFactor(timeOfDay_) < 0.45f &&
        (carryApple + carryMeat == 0 || state == H_STOCK_PANTRY)) {
        if (carryApple + carryMeat >= 4) {
            // Leg B: deliver the full load to the neediest pantry.
            int hi = -1;
            float bestHD = 3.4e38f;
            for (int h = 0; h < houseCount_; ++h) {
                if (housePhase_[h] < 5) continue;
                if (houseFood_[h] >= kHouseFoodCapacity) continue;
                float d = dist2(x, z, houseX_[h] + 0.5f, houseZ_[h] + 0.5f);
                if (d < bestHD) { bestHD = d; hi = h; }
            }
            if (hi >= 0) {
                state = H_STOCK_PANTRY;
                handled = true;
                targetX = houseX_[hi] + 0.5f;
                targetZ = houseZ_[hi] + 0.5f;
                targetId = 3000 + hi;
                if (reached(x, z, targetX, targetZ, 4.5f)) {
                    int room = kHouseFoodCapacity - houseFood_[hi];
                    int take = std::min(room, carryApple + carryMeat);
                    int ta = std::min(carryApple, take);
                    carryApple -= ta;
                    carryMeat -= (take - ta);
                    houseFood_[hi] += take;
                    if (carryTotal() == 0) state = H_ROAM;
                }
            } else {
                state = H_ROAM; // pantries all full — let deposit re-home it
            }
        } else {
            // Leg A: fill the carry to four — yard surplus, else berries.
            bool pantryLow = false;
            for (int h = 0; h < houseCount_ && !pantryLow; ++h) {
                pantryLow = housePhase_[h] >= 5 &&
                            houseFood_[h] < kHouseFoodCapacity / 2;
            }
            bool loading = state == H_STOCK_PANTRY;
            if (pantryLow || loading) {
                bool sb = false;
                int si = -1;
                float stx = 0.f, stz = 0.f;
                bool yardFood = findFoodStorage(x, z, sb, si, stx, stz) &&
                                (sb ? barnFood_[si] : spileFood_[si]) >= 8;
                if (yardFood && !loading) {
                    state = H_STOCK_PANTRY;
                    handled = true;
                    targetX = stx;
                    targetZ = stz;
                    targetId = sb ? (kMaxStockpiles + si) : si;
                    if (reached(x, z, targetX, targetZ, 4.5f)) {
                        carryApple += 4;
                        if (sb) barnFood_[si] -= 4;
                        else spileFood_[si] -= 4;
                    }
                } else {
                    int ri = foodGrid_.count() > 0
                                 ? foodGrid_.nearest(x, z, 3.4e38f) : -1;
                    if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                        state = H_STOCK_PANTRY;
                        handled = true;
                        targetX = reX_[ri];
                        targetZ = reZ_[ri];
                        targetId = ri;
                        if (reached(x, z, targetX, targetZ, 13.2f) &&
                            gatherTimer <= 0.f && carryApple + carryMeat < 4) {
                            harvestResource(ri, reKind_[ri], x, z);
                            ++carryApple;
                            gatherTimer = 0.8f;
                        }
                    }
                }
            }
        }
    }

    // 5c) TEND_FIELD (Age II): while fed with no hauling work, walk out to
    // a registered regrow plot inside the home range and triple its clock
    // for a short stint (worn pasture recovers visibly faster). Uses
    // gatherTimer as the between-stints cooldown so villagers still roam,
    // mate and rest normally. Daylight only.
    if (!handled && age_ >= 2 && hunger >= 55.f && gatherTimer <= 0.f &&
        nightFactor(timeOfDay_) < 0.45f && grassRegrowCount_ > 0) {
        int gj = -1;
        float bestD = (state == H_TEND_FIELD) ? 10.f * 10.f : 44.f * 44.f;
        for (int g = 0; g < grassRegrowCount_; ++g) {
            float d = dist2(x, z, grX_[g] + 0.5f, grZ_[g] + 0.5f);
            if (d < bestD) { bestD = d; gj = g; }
        }
        if (gj >= 0 || state == H_TEND_FIELD) {
            bool wasTending = state == H_TEND_FIELD;
            state = H_TEND_FIELD;
            handled = true;
            if (!wasTending) stateTimer = 8.f;
            if (gj >= 0) {
                targetX = grX_[gj] + 0.5f;
                targetZ = grZ_[gj] + 0.5f;
            }
            if (reached(x, z, targetX, targetZ, 4.5f)) {
                for (int g = 0; g < grassRegrowCount_; ++g) {
                    if (dist2(x, z, grX_[g] + 0.5f, grZ_[g] + 0.5f) < 6.f * 6.f) {
                        grTimer_[g] -= dt * 3.f;
                    }
                }
                hunger = std::min(100.f, hunger + dt * 1.2f);
            }
            if (stateTimer <= 0.f) {
                state = H_ROAM;
                stateTimer = 3.f;
                gatherTimer = 7.f;
            }
        }
    }

    // 5d) BANK_ORE (Age III): keep a working ore reserve flowing without
    // waiting for a house order — mine a node and hand the load straight
    // to H_DEPOSIT's continuation. Daylight only.
    if (!handled && age_ >= 3 && carryTotal() == 0 && hunger >= 50.f &&
        nightFactor(timeOfDay_) < 0.45f && totalStoredOre() < 8) {
        int ri = findNearestRockNode(x, z, ORE);
        if (ri >= 0) {
            state = H_GATHER_ORE;
            handled = true;
            targetX = reX_[ri];
            targetZ = reZ_[ri];
            targetId = ri;
            if (reached(x, z, targetX, targetZ, 16.f) &&
                gatherTimer <= 0.f && carryTotal() < kCarryCapacity) {
                harvestResource(ri, ORE, x, z);
                if (carryTotal() < kCarryCapacity) ++carryOre;
                gatherTimer = 1.25f;
                if (carryOre > 0) {
                    bool sb = false;
                    int si = -1;
                    float stx = 0.f, stz = 0.f;
                    if (findFreeStorage(x, z, false, sb, si, stx, stz)) {
                        state = H_DEPOSIT;
                        targetX = stx;
                        targetZ = stz;
                        targetId = sb ? (kMaxStockpiles + si) : si;
                    }
                }
            }
        }
    }

    // 6) MATE: weekly 50% pairing roll resets both parents' cooldowns.
    if (!handled) {
        // Mating couples head to their house when one is available.
        int mateHouse = -1;
        if (viHouse_[i] >= 0 && viHouse_[i] < houseCount_ &&
            housePhase_[viHouse_[i]] >= 5) {
            mateHouse = viHouse_[i];
        } else {
            for (int hi = 0; hi < houseCount_; ++hi) {
                if (housePhase_[hi] >= 5) { mateHouse = hi; break; }
            }
        }
        if (state == H_MATE && stateTimer > 0.f) {
            handled = true;
            int pi = -1;
            for (int j = 0; j < viCount_; ++j) {
                if (viId_[j] == targetId && viHealth_[j] > 0.f) { pi = j; break; }
            }
            if (mateHouse >= 0) {
                targetX = houseX_[mateHouse] + 0.5f;
                targetZ = houseZ_[mateHouse] + 0.5f;
            } else if (pi >= 0) {
                targetX = viX_[pi];
                targetZ = viZ_[pi];
            } else {
                targetX = x;
                targetZ = z;
            }
        } else if (!mateCheckedWeek_ && viMateCd_[i] == 0) {
            int partner = findEligiblePartner(i);
            if (partner >= 0) {
                handled = true;
                int birthsBefore = birthCount_;
                tryWeeklyMate(i);
                if (birthCount_ > birthsBefore && viState_[i] == H_MATE) {
                    state = H_MATE;
                    stateTimer = 2.5f;
                    targetId = viId_[partner];
                    if (mateHouse >= 0) {
                        targetX = houseX_[mateHouse] + 0.5f;
                        targetZ = houseZ_[mateHouse] + 0.5f;
                    } else {
                        targetX = viX_[partner];
                        targetZ = viZ_[partner];
                    }
                } else {
                    state = H_ROAM;
                }
            }
        }
    }

    // 6.5) FEAST (Age IV): one adult answers the weekly call, walks to the
    // dining hall and eats from its pantry (+15 village XP).
    if (!handled && feastActive_ && age_ >= 4 &&
        (feastClaimId_ < 0 || feastClaimId_ == myId)) {
        int hi = -1;
        float bestHD = 3.4e38f;
        for (int h = 0; h < houseCount_; ++h) {
            if (houseStyle_[h] != COMM_DINING_HALL || housePhase_[h] < 5) continue;
            float d = dist2(x, z, houseX_[h] + 0.5f, houseZ_[h] + 0.5f);
            if (d < bestHD) { bestHD = d; hi = h; }
        }
        if (hi >= 0) {
            if (feastClaimId_ < 0) feastClaimId_ = myId;
            state = H_ROAM;
            handled = true;
            targetX = houseX_[hi] + 0.5f;
            targetZ = houseZ_[hi] + 0.5f;
            targetId = 3000 + hi;
            if (reached(x, z, targetX, targetZ, 5.0f)) {
                // Eat from the hall's own pantry first, else any larder.
                if (houseFood_[hi] > 0) {
                    --houseFood_[hi];
                } else {
                    bool sb = false;
                    int si = -1;
                    float stx = 0.f, stz = 0.f;
                    if (findFoodStorage(x, z, sb, si, stx, stz)) {
                        storageTakeFood(sb, si);
                    }
                }
                hunger = std::min(100.f, hunger + kHumanEatAppleRestore);
                awardXp(15);
                feastActive_ = false;
                feastClaimId_ = -1;
            }
        } else {
            feastActive_ = false; // no hall after all — cancel the call
        }
    }

    // 6.6) FENCE (Age V): ring the settlement with stone posts. By day a
    // villager quarries up to four rocks and stamps the next open slot of
    // a 28-post perimeter circle; stored rock is never touched, so house
    // hauling keeps its reserves. Sits after mate/feast so courtship and
    // celebrations keep priority over this long-running chore.
    if (!handled && age_ >= 5 && hunger >= 55.f &&
        nightFactor(timeOfDay_) < 0.45f && !fenceDone_ &&
        (carryRock > 0 || state == H_FENCE ||
         (carryRock == 0 && state != H_FENCE &&
          findNearestRockNode(x, z, ROCK) >= 0))) {
        state = H_FENCE;
        handled = true;
        if (carryRock > 0) {
            // Leg B: stamp the load at the next open perimeter slot.
            const int kSlots = 28;
            const float fenceR = clampf(worldBounds * 0.42f, 42.f, 96.f);
            bool found = false;
            for (int t = 0; t < kSlots; ++t) {
                int n = fenceNext_ % kSlots;
                float ang = static_cast<float>(n) * (6.2831855f / kSlots);
                int px = static_cast<int>(
                    std::floor(centerX + std::cos(ang) * fenceR));
                int pz = static_cast<int>(
                    std::floor(centerZ + std::sin(ang) * fenceR));
                if (px < 2 || pz < 2 || px >= world_.sizeX() - 2 ||
                    pz >= world_.sizeZ() - 2 || isWaterColumn(px, pz)) {
                    fenceNext_ = n + 1; // unbuildable slot — skip it
                    continue;
                }
                int g = world_.surfaceY(px, pz);
                if (g < 0 || g + 1 >= world_.sizeY() - 1) {
                    fenceNext_ = n + 1;
                    continue;
                }
                uint8_t at = world_.getBlockId(px, g + 1, pz);
                if (at == kStockBorder) {
                    fenceNext_ = n + 1; // already posted
                    continue;
                }
                if (at != kAir) {
                    fenceNext_ = n + 1; // slot occupied — skip
                    continue;
                }
                found = true;
                targetX = px + 0.5f;
                targetZ = pz + 0.5f;
                targetId = -1;
                if (reached(x, z, targetX, targetZ, 3.0f)) {
                    setBlockTracked(px, g + 1, pz, kStockBorder);
                    --carryRock;
                    fenceNext_ = n + 1;
                }
                break;
            }
            if (!found) {
                // Every slot posted (or blocked) — the ring is complete.
                fenceDone_ = true;
                state = H_ROAM;
            }
        } else {
            // Leg A: quarry up to four rocks from the nearest node.
            int ri = findNearestRockNode(x, z, ROCK);
            if (ri >= 0) {
                targetX = reX_[ri];
                targetZ = reZ_[ri];
                targetId = ri;
                if (reached(x, z, targetX, targetZ, 16.f) &&
                    gatherTimer <= 0.f && carryRock < 4) {
                    harvestResource(ri, ROCK, x, z);
                    if (carryRock < 4) ++carryRock;
                    gatherTimer = 1.25f;
                }
            } else {
                state = H_ROAM; // no stone left to quarry
            }
        }
    }

    // 7) ROAM: fallback wander around the settlement / rest at home.
    if (!handled) {
        state = H_ROAM;
        bool housed = viHouse_[i] >= 0 && viHouse_[i] < houseCount_ &&
                      housePhase_[viHouse_[i]] >= 5;
        bool restAtHome = housed &&
            (nightFactor(timeOfDay_) > 0.45f || energy < 0.25f);
        if (restAtHome) {
            targetX = homeX;
            targetZ = homeZ;
            // Bed rest rebuilds energy — the Age IV watch needs the charge.
            if (reached(x, z, targetX, targetZ, 3.5f)) {
                energy = std::min(1.f, energy + dt * 0.05f);
            }
        } else if (!moving || reached(x, z, targetX, targetZ, 0.7f) || stateTimer <= 0.f) {
            if (housed) {
                pickWander(rng, homeX, homeZ, 30.f, 0.10f, 0.80f, targetX, targetZ);
            } else {
                pickWander(rng, homeX, homeZ, 55.f, 0.12f, 0.85f, targetX, targetZ);
            }
            stateTimer = 2.5f + rng.nextFloat() * 4.f;
        }
    }

    // Human walking speeds reduced (~30% slower across all tasks).
    float speed;
    if (state == H_FLEE) speed = 28.0f;
    else if (state == H_DRINK || state == H_EAT || state == H_DEPOSIT ||
             state == H_BUILD_BARN || state == H_BUILD_HOUSE ||
             state == H_GATHER_WOOD || state == H_GATHER_ROCK ||
             state == H_GATHER_ORE || state == H_TEND_FIELD ||
             state == H_STOCK_PANTRY || state == H_FENCE) speed = 17.5f;
    else if (state == H_MATE) speed = 10.0f;
    else speed = 12.8f;
    float dx = targetX - x, dz = targetZ - z;
    float dist = std::sqrt(dx * dx + dz * dz);
    float stopDist = (state == H_DRINK) ? 0.75f : 2.16f;
    moving = dist > stopDist;
    if (moving) {
        float step = std::min(speed * dt, dist);
        x += (dx / dist) * step;
        z += (dz / dist) * step;
        yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
        bobPhase += dt * (7.5f + speed * 0.9f);
    } else {
        bobPhase += dt * 1.2f;
    }
    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    viX_[i] = x; viZ_[i] = z; viY_[i] = y;
    viYaw_[i] = yaw;
    viHunger_[i] = hunger;
    viThirst_[i] = thirst;
    viEnergy_[i] = energy;
    viHealth_[i] = health; viBobPhase_[i] = bobPhase;
    viTargetX_[i] = targetX; viTargetZ_[i] = targetZ;
    viTargetId_[i] = targetId;
    viStateTimer_[i] = stateTimer; viGatherTimer_[i] = gatherTimer;
    viBuildTimer_[i] = buildTimer;
    viHomeX_[i] = homeX; viHomeZ_[i] = homeZ;
    viCarryWood_[i] = static_cast<uint8_t>(std::max(0, std::min(255, carryWood)));
    viCarryApple_[i] = static_cast<uint8_t>(std::max(0, std::min(255, carryApple)));
    viCarryMeat_[i] = static_cast<uint8_t>(std::max(0, std::min(255, carryMeat)));
    viCarryRock_[i] = static_cast<uint8_t>(std::max(0, std::min(255, carryRock)));
    viCarryOre_[i] = static_cast<uint8_t>(std::max(0, std::min(255, carryOre)));
    viDeathCause_[i] = static_cast<uint8_t>(deathCause);
    viState_[i] = state; viMoving_[i] = moving ? 1 : 0;
    viRng_[i] = rng.exportState();
}

void Simulation::farmMatchmaking() {
    if (anCount_ >= kMaxAnimals) return;
    int n = anCount_;
    for (int i = 0; i < n; ++i) {
        if (anCount_ >= kMaxAnimals) break;
        if (anHealth_[i] <= 0.f) continue;
        int kind = anKind_[i];
        // Chicken egg-laying, cow mating and pig mating run in their
        // dedicated AIs.
        if (kind == CHICKEN || kind == COW || kind == PIG) continue;
        const AnimalKindInfo& info = animalKindInfo(kind);
        if (!info.isFarm) continue;
        float growth = info.maturitySeconds <= 0.f ? 1.f :
            (0.45f + 0.55f * clampf(anAge_[i] / info.maturitySeconds, 0.f, 1.f));
        if (growth < 0.999f || anGestation_[i] > 0.f || anBreedCd_[i] > 0.f ||
            anHunger_[i] < 40.f || anHealth_[i] < 0.5f) continue;
        int pi = herbivoreGrid_.nearest(anX_[i], anZ_[i], 46.f, i);
        if (pi < 0 || pi >= n || pi == i) continue;
        if (anKind_[pi] != kind || anHealth_[pi] <= 0.f ||
            anGestation_[pi] > 0.f || anBreedCd_[pi] > 0.f ||
            anHunger_[pi] < 30.f || anHealth_[pi] < 0.5f) continue;
        const AnimalKindInfo& pinfo = animalKindInfo(anKind_[pi]);
        if (!pinfo.isFarm) continue;
        anGestation_[i] = info.gestationSeconds;
        anBreedCd_[i] = info.breedCooldownSeconds;
        anBreedCd_[pi] = pinfo.breedCooldownSeconds;
    }
}

void Simulation::processBirths() {
    int n = anCount_;
    for (int i = 0; i < n; ++i) {
        if (anHealth_[i] <= 0.f || !anBirthReq_[i]) continue;
        anBirthReq_[i] = 0;
        if (anCount_ >= kMaxAnimals) continue;
        int sx = world_.sizeX(), sz = world_.sizeZ();
        float bx = clampf(anX_[i] + (rng_.nextFloat() - 0.5f) * 10.f, 1.f, sx - 2.f);
        float bz = clampf(anZ_[i] + (rng_.nextFloat() - 0.5f) * 10.f, 1.f, sz - 2.f);
        int id = nextAnimalId_++;
        float by = world_.walkSurfaceY(static_cast<int>(bx), static_cast<int>(bz));
        int ni = addAnimal(id, anKind_[i], bx, bz, by);
        if (ni >= 0) {
            anAge_[ni] = 0.f;
            anGrowth_[ni] = 0.f;
            anStage_[ni] = STAGE_JUVENILE;
            anHunger_[ni] = 70.f;
            anThirst_[ni] = 75.f;
            anHealth_[ni] = 1.f;
            anHomeX_[ni] = anHomeX_[i];
            anHomeZ_[ni] = anHomeZ_[i];
            anTargetId_[ni] = -1;
            if (anKind_[ni] == COW) ++cowBirthsCount_;
        }
    }
}

void Simulation::processDeadEntities() {
    for (int i = anCount_ - 1; i >= 0; --i) {
        if (anHealth_[i] <= 0.f) removeAnimalAt(i);
    }
    for (int i = viCount_ - 1; i >= 0; --i) {
        if (viHealth_[i] <= 0.f) {
            int hid = viHouse_[i];
            if (hid >= 0 && hid < houseCount_ && houseResidents_[hid] > 0) {
                --houseResidents_[hid];
            }
            handleHumanDeath(i);
            removeVillagerAt(i);
        }
    }
}


// ---------------------------------------------------------------------------
// Chickens, cows, eggs and grass regrowth
// ---------------------------------------------------------------------------
bool Simulation::isWaterColumn(int ix, int iz) const {
    if (ix < 0 || iz < 0 || ix >= world_.sizeX() || iz >= world_.sizeZ()) return true;
    int topAny = world_.topAnyY(ix, iz);
    if (topAny >= 0 && world_.getBlockId(ix, topAny, iz) == kWater) return true;
    int surf = world_.surfaceY(ix, iz);
    if (surf >= 0 && world_.getBlockId(ix, surf + 1, iz) == kWater) return true;
    return false;
}

bool Simulation::isWalkableLand(float x, float z) const {
    int ix = static_cast<int>(std::floor(x));
    int iz = static_cast<int>(std::floor(z));
    if (ix < 1 || iz < 1 || ix >= world_.sizeX() - 1 || iz >= world_.sizeZ() - 1) return false;
    return !isWaterColumn(ix, iz);
}

bool Simulation::isNearWaterTile(int ix, int iy, int iz) const {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    for (int dz = -2; dz <= 2; ++dz) {
        for (int dx = -2; dx <= 2; ++dx) {
            int x = ix + dx, z = iz + dz;
            if (x < 0 || z < 0 || x >= sx || z >= sz) continue;
            for (int y = std::max(0, iy - 1); y <= std::min(sy - 1, iy + 1); ++y) {
                if (world_.getBlockId(x, y, z) == kWater) return true;
            }
        }
    }
    return false;
}

bool Simulation::findNearbyGrassTile(float x, float z, int maxRadius, int& gx, int& gz) const {
    int cx = static_cast<int>(std::floor(x));
    int cz = static_cast<int>(std::floor(z));
    int sx = world_.sizeX(), sz = world_.sizeZ();
    int bestX = -1, bestZ = -1;
    int bestD = 1 << 30;
    int r = std::max(0, maxRadius);
    for (int dz = -r; dz <= r; ++dz) {
        int zz = cz + dz;
        if (zz < 1 || zz >= sz - 1) continue;
        for (int dx = -r; dx <= r; ++dx) {
            int xx = cx + dx;
            if (xx < 1 || xx >= sx - 1) continue;
            int d2 = dx * dx + dz * dz;
            if (d2 >= bestD) continue;
            if (isWaterColumn(xx, zz)) continue;
            int top = world_.terrainTop(xx, zz);
            if (top < 0 || top >= world_.sizeY() - 1) continue;
            if (!isGrass(world_.getBlockId(xx, top, zz))) continue;
            bestD = d2;
            bestX = xx; bestZ = zz;
        }
    }
    if (bestX < 0) return false;
    gx = bestX; gz = bestZ;
    return true;
}

void Simulation::registerGrassRegrow(int gx, int gy, int gz) {
    if (grassRegrowCount_ >= kMaxGrassRegrow) return;
    int e = grassRegrowCount_++;
    grX_[e] = gx; grY_[e] = gy; grZ_[e] = gz;
    grTimer_[e] = isNearWaterTile(gx, gy, gz)
        ? kGrassRegrowNearWaterSeconds : kGrassRegrowSeconds;
}

void Simulation::convertGrassToDirt(int gx, int gy, int gz) {
    uint8_t b = world_.getBlockId(gx, gy, gz);
    if (!isGrass(b)) return;
    setBlockTracked(gx, gy, gz, kDirt);
    ++grassToDirtCount_;
    registerGrassRegrow(gx, gy, gz);
}

void Simulation::processGrassRegrowth(float dt) {
    if (grassRegrowCount_ <= 0) return;
    // Wet ground regrows faster: global rain everywhere, cell rain only
    // under the bank's footprint (checked per queued tile — cheap at cap).
    int i = 0;
    while (i < grassRegrowCount_) {
        float rate = raining_ ? 2.5f
                   : (rainAt(static_cast<float>(grX_[i]) + 0.5f,
                             static_cast<float>(grZ_[i]) + 0.5f) ? 1.7f : 1.f);
        grTimer_[i] -= dt * rate;
        bool remove = false;
        if (grTimer_[i] <= 0.f) {
            int x = grX_[i], y = grY_[i], z = grZ_[i];
            if (world_.inBounds(x, y, z)) {
                uint8_t b = world_.getBlockId(x, y, z);
                if (b == kDirt || b == kDirtDark) {
                    setBlockTracked(x, y, z, kGrass);
                    ++grassRegrownCount_;
                }
            }
            remove = true;
        }
        if (remove) {
            int last = --grassRegrowCount_;
            if (i < last) {
                grX_[i] = grX_[last]; grY_[i] = grY_[last]; grZ_[i] = grZ_[last];
                grTimer_[i] = grTimer_[last];
            }
        } else {
            ++i;
        }
    }
}

int Simulation::spawnEgg(float x, float y, float z, bool fertile) {
    (void)y;
    if (eggCount_ >= kMaxEggs) return -1;
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float ex = clampf(x, 2.f, sx - 3.f);
    float ez = clampf(z, 2.f, sz - 3.f);
    int ix = static_cast<int>(std::floor(ex));
    int iz = static_cast<int>(std::floor(ez));
    if (isWaterColumn(ix, iz)) {
        // Nudge the egg onto the nearest walkable column.
        bool found = false;
        for (int r = 1; r <= 3 && !found; ++r) {
            for (int dz = -r; dz <= r && !found; ++dz) {
                for (int dx = -r; dx <= r && !found; ++dx) {
                    int nx = ix + dx, nz = iz + dz;
                    if (!isWaterColumn(nx, nz)) {
                        ix = nx; iz = nz; found = true;
                    }
                }
            }
        }
        if (!found) return -1;
        ex = ix + 0.5f; ez = iz + 0.5f;
    }
    int e = eggCount_++;
    eggId_[e] = nextEggId_++;
    eggX_[e] = ex; eggZ_[e] = ez;
    eggY_[e] = world_.walkSurfaceY(ix, iz);
    eggAge_[e] = 0.f;
    eggSpoil_[e] = kChickenEggSpoilSeconds;
    eggFertile_[e] = fertile ? 1 : 0;
    return e;
}

void Simulation::removeEggAt(int idx) {
    if (idx < 0 || idx >= eggCount_) return;
    int last = --eggCount_;
    if (idx == last) return;
    eggId_[idx] = eggId_[last];
    eggX_[idx] = eggX_[last]; eggY_[idx] = eggY_[last]; eggZ_[idx] = eggZ_[last];
    eggAge_[idx] = eggAge_[last]; eggSpoil_[idx] = eggSpoil_[last];
    eggFertile_[idx] = eggFertile_[last];
}

void Simulation::updateEggs(float dt) {
    int i = 0;
    while (i < eggCount_) {
        eggAge_[i] += dt;
        eggSpoil_[i] -= dt;
        bool remove = false;
        if (eggSpoil_[i] <= 0.f) {
            ++eggsSpoiledCount_;
            remove = true;
        } else if (eggFertile_[i] && eggAge_[i] >= kChickenIncubationSeconds &&
                   livingKindCount(CHICKEN) < kMaxChickens &&
                   anCount_ < kMaxAnimals) {
            int id = nextAnimalId_++;
            float by = eggY_[i];
            int ci = addAnimal(id, CHICKEN, eggX_[i], eggZ_[i], by);
            if (ci >= 0) {
                anAge_[ci] = 0.f;
                anGrowth_[ci] = 0.f;
                anStage_[ci] = STAGE_JUVENILE;
                anHunger_[ci] = 70.f;
                anThirst_[ci] = 75.f;
                anHomeX_[ci] = eggX_[i];
                anHomeZ_[ci] = eggZ_[i];
                anTargetX_[ci] = eggX_[i]; anTargetZ_[ci] = eggZ_[i];
                ++eggsHatchedCount_;
                remove = true;
            }
        }
        if (remove) removeEggAt(i);
        else ++i;
    }
}

void Simulation::addSeparation(float x, float z, float radius, int selfIdx,
                               const SpatialGrid& grid, float& tx, float& tz) const {
    float sepX = 0.f, sepZ = 0.f;
    grid.forEachWithin(x, z, radius, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != anKind_[selfIdx] || anHealth_[idx] <= 0.f) return;
        float dx = x - nx, dz = z - nz;
        float d2 = dx * dx + dz * dz;
        if (d2 < 1e-4f) return;
        float d = std::sqrt(d2);
        float w = (radius - d) / radius;
        sepX += (dx / d) * w;
        sepZ += (dz / d) * w;
    });
    tx += sepX * 6.f;
    tz += sepZ * 6.f;
}

void Simulation::applyFleeStep(float& tx, float& tz, float x, float z,
                               float threatX, float threatZ, float dist) {
    float dx = x - threatX, dz = z - threatZ;
    float len = std::sqrt(dx * dx + dz * dz);
    if (len < 1e-3f) { dx = 1.f; dz = 0.f; len = 1.f; }
    tx = x + (dx / len) * dist;
    tz = z + (dz / len) * dist;
}

int Simulation::findChickenFlockTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                                       float homeRange, float& tx, float& tz, Rng& rng) const {
    float sumX = x, sumZ = z;
    int count = 1;
    chickenGrid_->forEachWithin(x, z, 26.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != CHICKEN || anHealth_[idx] <= 0.f) return;
        sumX += nx; sumZ += nz;
        ++count;
    });
    float baseX = count > 1 ? sumX / static_cast<float>(count) : homeX;
    float baseZ = count > 1 ? sumZ / static_cast<float>(count) : homeZ;
    if (dist2(baseX, baseZ, homeX, homeZ) > homeRange * homeRange) {
        baseX = homeX; baseZ = homeZ;
    }
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float reach = count > 1 ? 18.f : 16.f;
    for (int attempt = 0; attempt < 6; ++attempt) {
        float ang = rng.nextFloat() * 6.2831855f;
        float rad = reach * (0.25f + rng.nextFloat() * 0.75f);
        float cx = clampf(baseX + std::cos(ang) * rad, 2.f, sx - 3.f);
        float cz = clampf(baseZ + std::sin(ang) * rad, 2.f, sz - 3.f);
        if (isWalkableLand(cx, cz)) {
            tx = cx; tz = cz;
            return count;
        }
    }
    tx = x; tz = z;
    return count;
}

int Simulation::findCowHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                                  float homeRange, float& tx, float& tz, Rng& rng) const {
    float sumX = x, sumZ = z;
    int count = 1;
    cowGrid_->forEachWithin(x, z, 42.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != COW || anHealth_[idx] <= 0.f) return;
        sumX += nx; sumZ += nz;
        ++count;
    });
    float baseX = count > 1 ? sumX / static_cast<float>(count) : homeX;
    float baseZ = count > 1 ? sumZ / static_cast<float>(count) : homeZ;
    if (dist2(baseX, baseZ, homeX, homeZ) > homeRange * homeRange) {
        baseX = homeX; baseZ = homeZ;
    }
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float reach = count > 1 ? 26.f : 24.f;
    for (int attempt = 0; attempt < 6; ++attempt) {
        float ang = rng.nextFloat() * 6.2831855f;
        float rad = reach * (0.25f + rng.nextFloat() * 0.75f);
        float cx = clampf(baseX + std::cos(ang) * rad, 2.f, sx - 3.f);
        float cz = clampf(baseZ + std::sin(ang) * rad, 2.f, sz - 3.f);
        if (isWalkableLand(cx, cz)) {
            tx = cx; tz = cz;
            return count;
        }
    }
    tx = x; tz = z;
    return count;
}

int Simulation::findCowMatePartner(int selfIdx, float x, float z, float& px, float& pz) const {
    int best = -1;
    float bestD = 30.f * 30.f;
    cowGrid_->forEachWithin(x, z, 30.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != COW || anHealth_[idx] <= 0.f) return;
        if (anSex_[idx] != ANIMAL_SEX_MALE || anStage_[idx] != STAGE_ADULT) return;
        if (wallClockSeconds_ < anNextMateTime_[idx]) return;
        if (anGestation_[idx] > 0.f) return;
        float d = dist2(x, z, nx, nz);
        if (d < bestD) { bestD = d; best = idx; px = nx; pz = nz; }
    });
    return best;
}

int Simulation::findPigHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                                  float homeRange, float& tx, float& tz, Rng& rng) const {
    float sumX = x, sumZ = z;
    int count = 1;
    pigGrid_->forEachWithin(x, z, 34.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != PIG || anHealth_[idx] <= 0.f) return;
        sumX += nx; sumZ += nz;
        ++count;
    });
    float baseX = count > 1 ? sumX / static_cast<float>(count) : homeX;
    float baseZ = count > 1 ? sumZ / static_cast<float>(count) : homeZ;
    if (dist2(baseX, baseZ, homeX, homeZ) > homeRange * homeRange) {
        baseX = homeX; baseZ = homeZ;
    }
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float reach = count > 1 ? 20.f : 18.f;
    for (int attempt = 0; attempt < 6; ++attempt) {
        float ang = rng.nextFloat() * 6.2831855f;
        float rad = reach * (0.25f + rng.nextFloat() * 0.75f);
        float cx = clampf(baseX + std::cos(ang) * rad, 2.f, sx - 3.f);
        float cz = clampf(baseZ + std::sin(ang) * rad, 2.f, sz - 3.f);
        if (isWalkableLand(cx, cz)) {
            tx = cx; tz = cz;
            return count;
        }
    }
    tx = x; tz = z;
    return count;
}

int Simulation::findPigMatePartner(int selfIdx, float x, float z, float& px, float& pz) const {
    int best = -1;
    float bestD = 26.f * 26.f;
    pigGrid_->forEachWithin(x, z, 26.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != PIG || anHealth_[idx] <= 0.f) return;
        if (anSex_[idx] != ANIMAL_SEX_MALE || anStage_[idx] != STAGE_ADULT) return;
        if (wallClockSeconds_ < anNextMateTime_[idx]) return;
        if (anGestation_[idx] > 0.f) return;
        float d = dist2(x, z, nx, nz);
        if (d < bestD) { bestD = d; best = idx; px = nx; pz = nz; }
    });
    return best;
}

int Simulation::findDuckHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                                   float homeRange, bool preferWater, float& tx, float& tz,
                                   Rng& rng) const {
    float sumX = x, sumZ = z;
    int count = 1;
    duckGrid_->forEachWithin(x, z, 30.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != DUCK || anHealth_[idx] <= 0.f) return;
        sumX += nx; sumZ += nz;
        ++count;
    });
    float baseX = count > 1 ? sumX / static_cast<float>(count) : homeX;
    float baseZ = count > 1 ? sumZ / static_cast<float>(count) : homeZ;
    if (dist2(baseX, baseZ, homeX, homeZ) > homeRange * homeRange) {
        baseX = homeX; baseZ = homeZ;
    }
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float reach = count > 1 ? 18.f : 16.f;
    // First pass honours the mood (pond paddle vs grass loaf); the second
    // accepts anything so a duck far from water still finds a target.
    for (int pass = 0; pass < 2; ++pass) {
        for (int attempt = 0; attempt < 8; ++attempt) {
            float ang = rng.nextFloat() * 6.2831855f;
            float rad = reach * (0.25f + rng.nextFloat() * 0.75f);
            float cx = clampf(baseX + std::cos(ang) * rad, 2.f, sx - 3.f);
            float cz = clampf(baseZ + std::sin(ang) * rad, 2.f, sz - 3.f);
            bool water = isWaterColumn(static_cast<int>(cx), static_cast<int>(cz));
            if (pass == 0 && water != preferWater) continue;
            tx = cx; tz = cz;
            return count;
        }
    }
    tx = x; tz = z;
    return count;
}

int Simulation::findGoatHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                                   float homeRange, float& tx, float& tz, Rng& rng) const {
    float sumX = x, sumZ = z;
    int count = 1;
    goatGrid_->forEachWithin(x, z, 36.f, [&](float nx, float nz, int idx) {
        if (idx == selfIdx || idx < 0 || idx >= anCount_) return;
        if (anKind_[idx] != GOAT || anHealth_[idx] <= 0.f) return;
        sumX += nx; sumZ += nz;
        ++count;
    });
    float baseX = count > 1 ? sumX / static_cast<float>(count) : homeX;
    float baseZ = count > 1 ? sumZ / static_cast<float>(count) : homeZ;
    if (dist2(baseX, baseZ, homeX, homeZ) > homeRange * homeRange) {
        baseX = homeX; baseZ = homeZ;
    }
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float reach = count > 1 ? 24.f : 22.f;
    // Sure-footed instinct: score every candidate by elevation and climb to
    // the highest ledge it can find near the herd.
    float bestScore = -3.4e38f;
    bool found = false;
    for (int attempt = 0; attempt < 10; ++attempt) {
        float ang = rng.nextFloat() * 6.2831855f;
        float rad = reach * (0.25f + rng.nextFloat() * 0.75f);
        float cx = clampf(baseX + std::cos(ang) * rad, 2.f, sx - 3.f);
        float cz = clampf(baseZ + std::sin(ang) * rad, 2.f, sz - 3.f);
        if (!isWalkableLand(cx, cz)) continue;
        int top = world_.surfaceY(static_cast<int>(cx), static_cast<int>(cz));
        float score = static_cast<float>(top) + rng.nextFloat() * 1.5f;
        if (score > bestScore) {
            bestScore = score;
            tx = cx; tz = cz;
            found = true;
        }
    }
    if (!found) { tx = homeX; tz = homeZ; }
    return count;
}

void Simulation::updateChickenAI(int i, float dt, float centerX, float centerZ, float worldBounds) {
    if (i < 0 || i >= anCount_ || anHealth_[i] <= 0.f) return;
    Rng rng(anRng_[i]);
    const AnimalKindInfo& info = animalKindInfo(CHICKEN);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], thirst = anThirst_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    int targetId = anTargetId_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;
    float homeX = anHomeX_[i], homeZ = anHomeZ_[i];

    hunger = std::max(0.f, hunger - dt * kChickenHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kChickenThirstDecayPerSec);
    if (rainAt(x, z)) thirst = std::min(100.f, thirst + dt * kRainThirstRestorePerSec);
    if (hunger <= 0.f || thirst <= 0.f) health = std::max(0.f, health - dt * 0.015f);
    age += dt;
    stateTimer -= dt;
    float maturity = info.maturitySeconds;
    float growth = maturity <= 0.f ? 1.f : clampf(age / maturity, 0.f, 1.f);
    uint8_t stage = growth >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
    if (age >= info.lifespanSeconds) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }
    if (health <= 0.f) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }

    int threat = predatorGrid_.nearest(x, z, 70.f);
    float threatDist = threat >= 0 ? std::sqrt(predatorGrid_.bestDist2()) : 3.4e38f;
    bool threatActive = false;
    if (threat >= 0) {
        threatActive = true;
        if (state != FLEE && state != PANIC) {
            state = threatDist < 26.f ? PANIC : FLEE;
            stateTimer = 3.f + rng.nextFloat() * 2.f;
            ++predatorFleeCount_;
        }
        applyFleeStep(targetX, targetZ, x, z, predatorGrid_.bestX(), predatorGrid_.bestZ(), 44.f);
        targetId = -1;
    } else if (state == FLEE || state == PANIC) {
        threatActive = true;
        if (stateTimer <= 0.f) {
            state = ALERTED;
            stateTimer = 2.2f + rng.nextFloat() * 1.5f;
            targetX = x; targetZ = z;
        }
    } else if (state == ALERTED) {
        threatActive = true;
        targetX = x; targetZ = z;
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 0.5f;
        }
    }

    if (!threatActive) {
        if (state == DOZE || state == REST) {
            if (hunger < 45.f || thirst < 40.f || stateTimer <= 0.f) {
                state = WANDER_A;
                stateTimer = 0.f;
            } else {
                targetX = x; targetZ = z;
            }
        }
        if (state != DOZE && state != REST) {
            if (thirst < 45.f || (state == DRINK && thirst < 88.f)) {
                int shoreY = shoreGrid_.count() > 0 ? shoreGrid_.nearest(x, z, 3.4e38f) : -1;
                if (shoreY >= 0) {
                    state = DRINK;
                    targetX = shoreGrid_.bestX();
                    targetZ = shoreGrid_.bestZ();
                    targetId = shoreY;
                    if (reached(x, z, targetX, targetZ, 1.8f)) {
                        if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                            thirst = std::min(100.f, thirst + dt * kAnimalDrinkRatePerSec);
                            if (thirst >= 88.f) { state = WANDER_A; stateTimer = 0.2f; }
                        } else {
                            shoreDirty_ = true;
                        }
                    }
                } else {
                    state = WANDER_A;
                    stateTimer = 0.f;
                }
            } else if (hunger < 55.f || state == GRAZE) {
                if (state == GRAZE && hunger >= 88.f) {
                    state = WANDER_A;
                    stateTimer = 0.2f;
                } else {
                    int ri = foodGrid_.count() > 0 ? foodGrid_.nearest(x, z, 140.f) : -1;
                    if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                        state = GRAZE;
                        targetX = reX_[ri]; targetZ = reZ_[ri];
                        targetId = ri;
                        if (dist2(x, z, reX_[ri], reZ_[ri]) < 3.4f * 3.4f) {
                            hunger = std::min(100.f, hunger + dt * 16.f);
                            if (hunger >= 88.f) { state = WANDER_A; stateTimer = 0.2f; }
                        }
                    } else {
                        int ix = static_cast<int>(std::floor(x));
                        int iz = static_cast<int>(std::floor(z));
                        int top = world_.terrainTop(ix, iz);
                        bool onGrass = top >= 0 && isGrass(world_.getBlockId(ix, top, iz));
                        if (onGrass) {
                            state = GRAZE;
                            targetX = x; targetZ = z; targetId = -1;
                            hunger = std::min(100.f, hunger + dt * 5.f);
                            if (hunger >= 88.f) { state = WANDER_A; stateTimer = 0.2f; }
                        } else {
                            state = WANDER_A;
                            if (stateTimer <= 0.f || reached(x, z, targetX, targetZ, 1.2f)) {
                                int gx = 0, gz = 0;
                                if (findNearbyGrassTile(x, z, 10, gx, gz)) {
                                    targetX = gx + 0.5f; targetZ = gz + 0.5f;
                                } else {
                                    findChickenFlockTarget(i, x, z, homeX, homeZ,
                                                           info.farmRange, targetX, targetZ, rng);
                                }
                                stateTimer = 2.f + rng.nextFloat() * 3.f;
                                targetId = -1;
                            }
                        }
                    }
                }
            } else {
                state = WANDER_A;
                if (reached(x, z, targetX, targetZ, 1.2f) || stateTimer <= 0.f) {
                    int gx = 0, gz = 0;
                    if (hunger < 85.f && rng.nextFloat() < 0.5f &&
                        findNearbyGrassTile(x, z, 7, gx, gz)) {
                        targetX = gx + 0.5f; targetZ = gz + 0.5f;
                    } else {
                        findChickenFlockTarget(i, x, z, homeX, homeZ,
                                               info.farmRange, targetX, targetZ, rng);
                    }
                    targetId = -1;
                    stateTimer = 2.5f + rng.nextFloat() * 4.f;
                    if (hunger >= 78.f && thirst >= 68.f && rng.nextFloat() < 0.14f) {
                        state = DOZE;
                        stateTimer = 4.f + rng.nextFloat() * 4.f;
                        targetX = x; targetZ = z;
                    }
                }
            }
        }
    }

    // Egg laying: female adults on a wall-clock 5-minute timer, 50% roll when
    // hunger >= 70%, egg gets 30% chance to be fertile and hatch later.
    if (anSex_[i] == ANIMAL_SEX_FEMALE && stage == STAGE_ADULT &&
        wallClockSeconds_ >= anNextEggTime_[i] &&
        state != FLEE && state != PANIC && state != ALERTED) {
        anNextEggTime_[i] = wallClockSeconds_ + kChickenEggIntervalSeconds;
        if (hunger >= 70.f && rng.nextFloat() < 0.5f) {
            int sx = world_.sizeX(), sz = world_.sizeZ();
            float ex = clampf(x + (rng.nextFloat() - 0.5f) * 3.f, 2.f, sx - 3.f);
            float ez = clampf(z + (rng.nextFloat() - 0.5f) * 3.f, 2.f, sz - 3.f);
            int e = spawnEgg(ex, y, ez, rng.nextFloat() < 0.30f);
            if (e >= 0) ++eggsLaidCount_;
        }
    }

    float speed;
    if (state == PANIC) speed = 36.f;
    else if (state == FLEE) speed = 30.f;
    else if (state == GRAZE) speed = 6.f;
    else if (state == DRINK) speed = 15.f;
    else if (state == REST || state == DOZE) speed = 0.f;
    else speed = 12.f;
    speed *= (0.55f + 0.45f * growth);

    float desiredX = targetX, desiredZ = targetZ;
    if (state == WANDER_A || state == GRAZE || state == DRINK) {
        addSeparation(x, z, 2.6f, i, *chickenGrid_, desiredX, desiredZ);
    }
    float dx = desiredX - x, dz = desiredZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 0.35f && speed > 0.01f;
    if (moving) {
        float step = std::min(speed * dt, d);
        float nx = x + (dx / d) * step;
        float nz = z + (dz / d) * step;
        if (!isWalkableLand(nx, nz)) {
            if (isWalkableLand(x + (dx / d) * step, z)) {
                nx = x + (dx / d) * step; nz = z;
            } else if (isWalkableLand(x, z + (dz / d) * step)) {
                nx = x; nz = z + (dz / d) * step;
            } else {
                nx = x; nz = z; moving = false;
                targetX = x; targetZ = z; stateTimer = 0.f;
            }
        }
        x = nx; z = nz;
        if (moving) {
            yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
            hopPhase += dt * ((state == FLEE || state == PANIC) ? 15.f : 9.f);
        }
    } else {
        hopPhase += dt * 1.5f;
    }

    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    float hdx = x - homeX, hdz = z - homeZ;
    float hr = std::sqrt(hdx * hdx + hdz * hdz);
    float lim = info.farmRange * 1.25f;
    if (hr > lim && hr > 1e-4f) {
        x = homeX + hdx / hr * lim;
        z = homeZ + hdz / hr * lim;
    }

    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw;
    anHunger_[i] = hunger;
    anThirst_[i] = thirst;
    anHealth_[i] = health;
    anHopPhase_[i] = hopPhase;
    anAge_[i] = age;
    anGrowth_[i] = growth;
    anStage_[i] = stage;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anTargetId_[i] = targetId;
    anStateTimer_[i] = stateTimer;
    anState_[i] = state;
    anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

void Simulation::updateCowAI(int i, float dt, float centerX, float centerZ, float worldBounds) {
    if (i < 0 || i >= anCount_ || anHealth_[i] <= 0.f) return;
    Rng rng(anRng_[i]);
    const AnimalKindInfo& info = animalKindInfo(COW);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], thirst = anThirst_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i];
    float gestation = anGestation_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    int targetId = anTargetId_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;
    float homeX = anHomeX_[i], homeZ = anHomeZ_[i];

    hunger = std::max(0.f, hunger - dt * kCowHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kCowThirstDecayPerSec);
    if (rainAt(x, z)) thirst = std::min(100.f, thirst + dt * kRainThirstRestorePerSec);
    if (hunger <= 0.f || thirst <= 0.f) health = std::max(0.f, health - dt * 0.012f);
    age += dt;
    stateTimer -= dt;
    if (gestation > 0.f) {
        hunger = std::max(0.f, hunger - dt * 0.4f);
        gestation -= dt;
        if (gestation <= 0.f) {
            gestation = 0.f;
            anBirthReq_[i] = 1;
            state = REST;
            stateTimer = 3.f + rng.nextFloat() * 2.f;
        }
    }
    float maturity = info.maturitySeconds;
    float growth = maturity <= 0.f ? 1.f : clampf(age / maturity, 0.f, 1.f);
    uint8_t stage = growth >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
    if (age >= info.lifespanSeconds) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }
    if (health <= 0.f) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }

    int threat = predatorGrid_.nearest(x, z, 82.f);
    float threatDist = threat >= 0 ? std::sqrt(predatorGrid_.bestDist2()) : 3.4e38f;
    bool threatActive = false;
    if (threat >= 0) {
        threatActive = true;
        if (state != FLEE && state != PANIC) {
            state = threatDist < 34.f ? PANIC : FLEE;
            stateTimer = 3.2f + rng.nextFloat() * 2.f;
            ++predatorFleeCount_;
        }
        applyFleeStep(targetX, targetZ, x, z, predatorGrid_.bestX(), predatorGrid_.bestZ(), 50.f);
        targetId = -1;
    } else if (state == FLEE || state == PANIC) {
        threatActive = true;
        if (stateTimer <= 0.f) {
            state = ALERTED;
            stateTimer = 2.4f + rng.nextFloat() * 1.6f;
            targetX = x; targetZ = z;
        }
    } else if (state == ALERTED) {
        threatActive = true;
        targetX = x; targetZ = z;
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 0.5f;
        }
    }

    if (!threatActive) {
        if (state == DOZE || state == REST) {
            if (hunger < 45.f || thirst < 40.f || stateTimer <= 0.f) {
                state = WANDER_A;
                stateTimer = 0.f;
            } else {
                targetX = x; targetZ = z;
            }
        }
        if (state != DOZE && state != REST) {
            if (thirst < 42.f || (state == DRINK && thirst < 88.f)) {
                int shoreY = shoreGrid_.count() > 0 ? shoreGrid_.nearest(x, z, 3.4e38f) : -1;
                if (shoreY >= 0) {
                    state = DRINK;
                    targetX = shoreGrid_.bestX();
                    targetZ = shoreGrid_.bestZ();
                    targetId = shoreY;
                    if (reached(x, z, targetX, targetZ, 2.0f)) {
                        if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                            thirst = std::min(100.f, thirst + dt * (kAnimalDrinkRatePerSec * 0.8f));
                            if (thirst >= 88.f) { state = WANDER_A; stateTimer = 0.2f; }
                        } else {
                            shoreDirty_ = true;
                        }
                    }
                } else {
                    state = WANDER_A;
                    stateTimer = 0.f;
                }
            } else if (hunger < 58.f || state == GRAZE) {
                if (state == GRAZE && hunger >= 88.f) {
                    state = WANDER_A;
                    stateTimer = 0.2f;
                } else {
                    int ix = static_cast<int>(std::floor(x));
                    int iz = static_cast<int>(std::floor(z));
                    int top = world_.terrainTop(ix, iz);
                    bool ate = false;
                    if (top >= 0 && isGrass(world_.getBlockId(ix, top, iz))) {
                        convertGrassToDirt(ix, top, iz);
                        hunger = std::min(100.f, hunger + 24.f);
                        state = GRAZE;
                        targetX = x; targetZ = z; targetId = -1;
                        stateTimer = 1.4f + rng.nextFloat() * 1.4f;
                        ate = true;
                        // Slow graze-walk: after a bite, occasionally step to
                        // a nearby tuft so the herd drifts across the pasture
                        // instead of standing frozen on one tile.
                        if (rng.nextFloat() < 0.45f) {
                            int gx = 0, gz = 0;
                            if (findNearbyGrassTile(x, z, 5, gx, gz)) {
                                targetX = gx + 0.5f; targetZ = gz + 0.5f;
                            }
                        }
                    }
                    if (!ate) {
                        // Dietary supplement: berry bushes when grass is gone.
                        int ri = foodGrid_.count() > 0 ? foodGrid_.nearest(x, z, 90.f) : -1;
                        if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                            state = GRAZE;
                            targetX = reX_[ri]; targetZ = reZ_[ri];
                            targetId = ri;
                            if (dist2(x, z, reX_[ri], reZ_[ri]) < 3.2f * 3.2f) {
                                hunger = std::min(100.f, hunger + dt * 14.f);
                                if (hunger >= 88.f) { state = WANDER_A; stateTimer = 0.2f; }
                            }
                        } else {
                            state = GRAZE;
                            int tgx = static_cast<int>(std::floor(targetX));
                            int tgz = static_cast<int>(std::floor(targetZ));
                            int tt = world_.terrainTop(tgx, tgz);
                            bool targetGrass = tt >= 0 && isGrass(world_.getBlockId(tgx, tt, tgz));
                            if (!targetGrass) {
                                int gx = 0, gz = 0;
                                if (findNearbyGrassTile(x, z, 14, gx, gz)) {
                                    targetX = gx + 0.5f; targetZ = gz + 0.5f;
                                } else {
                                    findCowHerdTarget(i, x, z, homeX, homeZ,
                                                      info.farmRange, targetX, targetZ, rng);
                                }
                                targetId = -1;
                            }
                        }
                    }
                }
            } else {
                // Mating: eligible adult females attempt once per 30 wall-clock
                // minutes when well fed and watered; cooldown resets on attempt.
                bool didMate = false;
                if (anSex_[i] == ANIMAL_SEX_FEMALE && stage == STAGE_ADULT &&
                    hunger >= 70.f && thirst >= 50.f && gestation <= 0.f &&
                    wallClockSeconds_ >= anNextMateTime_[i]) {
                    float px = 0.f, pz = 0.f;
                    int pi = findCowMatePartner(i, x, z, px, pz);
                    if (pi >= 0) {
                        anNextMateTime_[i] = wallClockSeconds_ + kCowMateCooldownSeconds;
                        anNextMateTime_[pi] = wallClockSeconds_ + kCowMateCooldownSeconds;
                        ++cowMateAttempts_;
                        state = MATE;
                        stateTimer = 4.f;
                        targetX = px; targetZ = pz;
                        targetId = anId_[pi];
                        if (rng.nextFloat() < 0.65f) {
                            gestation = kCowGestationSeconds;
                            ++cowMateSuccess_;
                            anNextMateTime_[i] = wallClockSeconds_ + kCowMateCooldownSeconds;
                        }
                        didMate = true;
                    }
                }
                if (!didMate) {
                    if (state == MATE && stateTimer > 0.f) {
                        // Finish the short pairing animation in place.
                    } else {
                        state = WANDER_A;
                        if (reached(x, z, targetX, targetZ, 1.8f) || stateTimer <= 0.f) {
                            findCowHerdTarget(i, x, z, homeX, homeZ,
                                              info.farmRange, targetX, targetZ, rng);
                            targetId = -1;
                            stateTimer = 3.5f + rng.nextFloat() * 5.f;
                            float nf = nightFactor(timeOfDay_);
                            if (hunger >= 76.f && thirst >= 66.f &&
                                (nf > 0.3f || rng.nextFloat() < 0.12f)) {
                                state = DOZE;
                                stateTimer = 5.f + rng.nextFloat() * 5.f;
                                targetX = x; targetZ = z;
                            }
                        }
                    }
                }
            }
        }
    }

    float speed;
    if (state == PANIC) speed = 34.f;
    else if (state == FLEE) speed = 29.f;
    else if (state == MATE) speed = 8.f;
    else if (state == GRAZE) speed = 5.5f;
    else if (state == DRINK) speed = 14.f;
    else if (state == REST || state == DOZE) speed = 0.f;
    else speed = 7.5f;
    speed *= (0.55f + 0.45f * growth);

    float desiredX = targetX, desiredZ = targetZ;
    if (state == WANDER_A || state == GRAZE || state == DRINK) {
        addSeparation(x, z, 5.2f, i, *cowGrid_, desiredX, desiredZ);
    }
    float dx = desiredX - x, dz = desiredZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 0.8f && speed > 0.01f;
    if (moving) {
        float step = std::min(speed * dt, d);
        float nx = x + (dx / d) * step;
        float nz = z + (dz / d) * step;
        if (!isWalkableLand(nx, nz)) {
            if (isWalkableLand(x + (dx / d) * step, z)) {
                nx = x + (dx / d) * step; nz = z;
            } else if (isWalkableLand(x, z + (dz / d) * step)) {
                nx = x; nz = z + (dz / d) * step;
            } else {
                nx = x; nz = z; moving = false;
                targetX = x; targetZ = z; stateTimer = 0.f;
            }
        }
        x = nx; z = nz;
        if (moving) {
            yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
            hopPhase += dt * ((state == FLEE || state == PANIC) ? 11.f : 5.f);
        }
    } else {
        hopPhase += dt * 1.1f;
    }

    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    float hdx = x - homeX, hdz = z - homeZ;
    float hr = std::sqrt(hdx * hdx + hdz * hdz);
    float lim = info.farmRange * 1.25f;
    if (hr > lim && hr > 1e-4f) {
        x = homeX + hdx / hr * lim;
        z = homeZ + hdz / hr * lim;
    }

    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw;
    anHunger_[i] = hunger;
    anThirst_[i] = thirst;
    anHealth_[i] = health;
    anHopPhase_[i] = hopPhase;
    anAge_[i] = age;
    anGestation_[i] = gestation;
    anGrowth_[i] = growth;
    anStage_[i] = stage;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anTargetId_[i] = targetId;
    anStateTimer_[i] = stateTimer;
    anState_[i] = state;
    anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

/**
 * Dedicated pig AI — omnivore forager with rooting, wallowing and a tight
 * sounder (herd). Distinct from cows: pigs dig for truffles in dirt, seek
 * berry/crop bushes, cool off at the water's edge, and breed on a shorter
 * wall-clock cycle.
 */
void Simulation::updatePigAI(int i, float dt, float centerX, float centerZ, float worldBounds) {
    if (i < 0 || i >= anCount_ || anHealth_[i] <= 0.f) return;
    Rng rng(anRng_[i]);
    const AnimalKindInfo& info = animalKindInfo(PIG);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], thirst = anThirst_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i];
    float gestation = anGestation_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    int targetId = anTargetId_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;
    float homeX = anHomeX_[i], homeZ = anHomeZ_[i];

    hunger = std::max(0.f, hunger - dt * kPigHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kPigThirstDecayPerSec);
    if (rainAt(x, z)) thirst = std::min(100.f, thirst + dt * kRainThirstRestorePerSec);
    if (hunger <= 0.f || thirst <= 0.f) health = std::max(0.f, health - dt * 0.014f);
    age += dt;
    stateTimer -= dt;
    if (gestation > 0.f) {
        hunger = std::max(0.f, hunger - dt * 0.45f);
        gestation -= dt;
        if (gestation <= 0.f) {
            gestation = 0.f;
            anBirthReq_[i] = 1;
            state = REST;
            stateTimer = 3.f + rng.nextFloat() * 2.f;
        }
    }
    float maturity = info.maturitySeconds;
    float growth = maturity <= 0.f ? 1.f : clampf(age / maturity, 0.f, 1.f);
    uint8_t stage = growth >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
    if (age >= info.lifespanSeconds) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }
    if (health <= 0.f) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }

    int threat = predatorGrid_.nearest(x, z, 72.f);
    float threatDist = threat >= 0 ? std::sqrt(predatorGrid_.bestDist2()) : 3.4e38f;
    bool threatActive = false;
    if (threat >= 0) {
        threatActive = true;
        if (state != FLEE && state != PANIC) {
            state = threatDist < 28.f ? PANIC : FLEE;
            stateTimer = 3.0f + rng.nextFloat() * 2.f;
            ++predatorFleeCount_;
        }
        applyFleeStep(targetX, targetZ, x, z, predatorGrid_.bestX(), predatorGrid_.bestZ(), 48.f);
        targetId = -1;
    } else if (state == FLEE || state == PANIC) {
        threatActive = true;
        if (stateTimer <= 0.f) {
            state = ALERTED;
            stateTimer = 2.2f + rng.nextFloat() * 1.5f;
            targetX = x; targetZ = z;
        }
    } else if (state == ALERTED) {
        threatActive = true;
        targetX = x; targetZ = z;
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 0.5f;
        }
    }

    if (!threatActive) {
        if (state == DOZE || state == REST) {
            if (hunger < 45.f || thirst < 40.f || stateTimer <= 0.f) {
                state = WANDER_A;
                stateTimer = 0.f;
            } else {
                targetX = x; targetZ = z;
            }
        }
        if (state != DOZE && state != REST) {
            if (thirst < 42.f || (state == DRINK && thirst < 88.f)) {
                int shoreY = shoreGrid_.count() > 0 ? shoreGrid_.nearest(x, z, 3.4e38f) : -1;
                if (shoreY >= 0) {
                    state = DRINK;
                    targetX = shoreGrid_.bestX();
                    targetZ = shoreGrid_.bestZ();
                    targetId = shoreY;
                    if (reached(x, z, targetX, targetZ, 2.0f)) {
                        if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                            thirst = std::min(100.f, thirst + dt * (kAnimalDrinkRatePerSec * 0.85f));
                            // Pigs also wallow while at the water's edge:
                            // a short cool-down rest between drinks.
                            if (thirst >= 88.f) {
                                if (rng.nextFloat() < 0.35f) {
                                    state = REST;
                                    stateTimer = 3.f + rng.nextFloat() * 3.f;
                                } else {
                                    state = WANDER_A;
                                    stateTimer = 0.2f;
                                }
                            }
                        } else {
                            shoreDirty_ = true;
                        }
                    }
                } else {
                    state = WANDER_A;
                    stateTimer = 0.f;
                }
            } else if (hunger < 62.f || state == GRAZE) {
                if (state == GRAZE && hunger >= 90.f) {
                    state = WANDER_A;
                    stateTimer = 0.2f;
                } else {
                    // Omnivore first choice: berry / crop bushes.
                    int ri = foodGrid_.count() > 0 ? foodGrid_.nearest(x, z, 110.f) : -1;
                    if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                        state = GRAZE;
                        targetX = reX_[ri]; targetZ = reZ_[ri];
                        targetId = ri;
                        if (dist2(x, z, reX_[ri], reZ_[ri]) < 3.2f * 3.2f) {
                            hunger = std::min(100.f, hunger + dt * 18.f);
                            if (hunger >= 90.f) { state = WANDER_A; stateTimer = 0.2f; }
                        }
                    } else {
                        // Rooting: dig the tile underfoot. Grass converts to
                        // dirt like a cow bite; bare dirt has a chance to
                        // yield a truffle (large hunger bonus).
                        int ix = static_cast<int>(std::floor(x));
                        int iz = static_cast<int>(std::floor(z));
                        int top = world_.terrainTop(ix, iz);
                        bool rooted = false;
                        if (top >= 0) {
                            uint8_t b = world_.getBlockId(ix, top, iz);
                            if (isGrass(b)) {
                                convertGrassToDirt(ix, top, iz);
                                hunger = std::min(100.f, hunger + 18.f);
                                rooted = true;
                            } else if (b == kDirt || b == kSand || b == kMud) {
                                // Truffle find — the pig's signature reward.
                                if (rng.nextFloat() < 0.28f) {
                                    hunger = std::min(100.f, hunger + kPigRootBonus);
                                } else {
                                    hunger = std::min(100.f, hunger + 8.f);
                                }
                                rooted = true;
                            }
                        }
                        if (rooted) {
                            state = GRAZE;
                            targetX = x; targetZ = z; targetId = -1;
                            stateTimer = 1.2f + rng.nextFloat() * 1.4f;
                        } else {
                            state = GRAZE;
                            int tgx = static_cast<int>(std::floor(targetX));
                            int tgz = static_cast<int>(std::floor(targetZ));
                            int tt = world_.terrainTop(tgx, tgz);
                            bool targetRootable = tt >= 0 && (isGrass(world_.getBlockId(tgx, tt, tgz)) ||
                                                              world_.getBlockId(tgx, tt, tgz) == kDirt);
                            if (!targetRootable) {
                                int gx = 0, gz = 0;
                                if (rng.nextFloat() < 0.55f && findNearbyGrassTile(x, z, 12, gx, gz)) {
                                    targetX = gx + 0.5f; targetZ = gz + 0.5f;
                                } else {
                                    findPigHerdTarget(i, x, z, homeX, homeZ,
                                                      info.farmRange, targetX, targetZ, rng);
                                }
                                targetId = -1;
                            }
                        }
                    }
                }
            } else {
                // Mating: adult females attempt once per 15 wall-clock minutes
                // when well fed and watered.
                bool didMate = false;
                if (anSex_[i] == ANIMAL_SEX_FEMALE && stage == STAGE_ADULT &&
                    hunger >= 65.f && thirst >= 50.f && gestation <= 0.f &&
                    wallClockSeconds_ >= anNextMateTime_[i]) {
                    float px = 0.f, pz = 0.f;
                    int pi = findPigMatePartner(i, x, z, px, pz);
                    if (pi >= 0) {
                        anNextMateTime_[i] = wallClockSeconds_ + kPigMateCooldownSeconds;
                        anNextMateTime_[pi] = wallClockSeconds_ + kPigMateCooldownSeconds;
                        state = MATE;
                        stateTimer = 3.5f;
                        targetX = px; targetZ = pz;
                        targetId = anId_[pi];
                        if (rng.nextFloat() < 0.72f) {
                            gestation = kPigGestationSeconds;
                        }
                        didMate = true;
                    }
                }
                if (!didMate) {
                    if (state == MATE && stateTimer > 0.f) {
                        // Finish the short pairing animation in place.
                    } else {
                        state = WANDER_A;
                        if (reached(x, z, targetX, targetZ, 1.6f) || stateTimer <= 0.f) {
                            findPigHerdTarget(i, x, z, homeX, homeZ,
                                              info.farmRange, targetX, targetZ, rng);
                            targetId = -1;
                            stateTimer = 3.0f + rng.nextFloat() * 4.5f;
                            float nf = nightFactor(timeOfDay_);
                            if (hunger >= 74.f && thirst >= 64.f &&
                                (nf > 0.3f || rng.nextFloat() < 0.14f)) {
                                state = DOZE;
                                stateTimer = 5.f + rng.nextFloat() * 5.f;
                                targetX = x; targetZ = z;
                            }
                        }
                    }
                }
            }
        }
    }

    float speed;
    if (state == PANIC) speed = 36.f;
    else if (state == FLEE) speed = 30.f;
    else if (state == MATE) speed = 9.f;
    else if (state == GRAZE) speed = 5.f;
    else if (state == DRINK) speed = 14.f;
    else if (state == REST || state == DOZE) speed = 0.f;
    else speed = 9.f;
    speed *= (0.55f + 0.45f * growth);

    float desiredX = targetX, desiredZ = targetZ;
    if (state == WANDER_A || state == GRAZE || state == DRINK) {
        addSeparation(x, z, 4.2f, i, *pigGrid_, desiredX, desiredZ);
    }
    float dx = desiredX - x, dz = desiredZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 0.7f && speed > 0.01f;
    if (moving) {
        float step = std::min(speed * dt, d);
        float nx = x + (dx / d) * step;
        float nz = z + (dz / d) * step;
        if (!isWalkableLand(nx, nz)) {
            if (isWalkableLand(x + (dx / d) * step, z)) {
                nx = x + (dx / d) * step; nz = z;
            } else if (isWalkableLand(x, z + (dz / d) * step)) {
                nx = x; nz = z + (dz / d) * step;
            } else {
                nx = x; nz = z; moving = false;
                targetX = x; targetZ = z; stateTimer = 0.f;
            }
        }
        x = nx; z = nz;
        if (moving) {
            yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
            hopPhase += dt * ((state == FLEE || state == PANIC) ? 13.f : 6.5f);
        }
    } else {
        hopPhase += dt * 1.2f;
    }

    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    float hdx = x - homeX, hdz = z - homeZ;
    float hr = std::sqrt(hdx * hdx + hdz * hdz);
    float lim = info.farmRange * 1.25f;
    if (hr > lim && hr > 1e-4f) {
        x = homeX + hdx / hr * lim;
        z = homeZ + hdz / hr * lim;
    }

    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw;
    anHunger_[i] = hunger;
    anThirst_[i] = thirst;
    anHealth_[i] = health;
    anHopPhase_[i] = hopPhase;
    anAge_[i] = age;
    anGestation_[i] = gestation;
    anGrowth_[i] = growth;
    anStage_[i] = stage;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anTargetId_[i] = targetId;
    anStateTimer_[i] = stateTimer;
    anState_[i] = state;
    anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

// ---------------------------------------------------------------------------
// Ducks — pond birds. They paddle across water, dabble for food, hydrate
// straight from the pond, and flock between shore and grass. Mating runs on
// the generic farm clock; this brain only ticks gestation/breed cool-down
// and drives the daily rhythm.
// ---------------------------------------------------------------------------
void Simulation::updateDuckAI(int i, float dt, float centerX, float centerZ, float worldBounds) {
    if (i < 0 || i >= anCount_ || anHealth_[i] <= 0.f) return;
    Rng rng(anRng_[i]);
    const AnimalKindInfo& info = animalKindInfo(DUCK);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], thirst = anThirst_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i];
    float gestation = anGestation_[i], breedCd = anBreedCd_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    int targetId = anTargetId_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;
    float homeX = anHomeX_[i], homeZ = anHomeZ_[i];

    hunger = std::max(0.f, hunger - dt * kDuckHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kDuckThirstDecayPerSec);
    if (rainAt(x, z)) thirst = std::min(100.f, thirst + dt * kRainThirstRestorePerSec);
    if (hunger <= 0.f || thirst <= 0.f) health = std::max(0.f, health - dt * 0.014f);
    age += dt;
    stateTimer -= dt;
    if (breedCd > 0.f) breedCd = std::max(0.f, breedCd - dt);
    if (gestation > 0.f) {
        hunger = std::max(0.f, hunger - dt * 0.4f);
        gestation -= dt;
        if (gestation <= 0.f) {
            gestation = 0.f;
            anBirthReq_[i] = 1;
            state = REST;
            stateTimer = 3.f + rng.nextFloat() * 2.f;
        }
    }
    float maturity = info.maturitySeconds;
    float growth = maturity <= 0.f ? 1.f : clampf(age / maturity, 0.f, 1.f);
    uint8_t stage = growth >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
    if (age >= info.lifespanSeconds) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }
    if (health <= 0.f) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }

    int threat = predatorGrid_.nearest(x, z, 72.f);
    float threatDist = threat >= 0 ? std::sqrt(predatorGrid_.bestDist2()) : 3.4e38f;
    bool threatActive = false;
    if (threat >= 0) {
        threatActive = true;
        if (state != FLEE && state != PANIC) {
            state = threatDist < 26.f ? PANIC : FLEE;
            stateTimer = 2.8f + rng.nextFloat() * 2.f;
            ++predatorFleeCount_;
        }
        applyFleeStep(targetX, targetZ, x, z, predatorGrid_.bestX(), predatorGrid_.bestZ(), 46.f);
        targetId = -1;
    } else if (state == FLEE || state == PANIC) {
        threatActive = true;
        if (stateTimer <= 0.f) {
            state = ALERTED;
            stateTimer = 2.0f + rng.nextFloat() * 1.5f;
            targetX = x; targetZ = z;
        }
    } else if (state == ALERTED) {
        threatActive = true;
        targetX = x; targetZ = z;
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 0.5f;
        }
    }

    int ix = static_cast<int>(std::floor(x));
    int iz = static_cast<int>(std::floor(z));
    bool inWater = isWaterColumn(ix, iz);

    if (!threatActive) {
        if (state == DOZE || state == REST) {
            if (hunger < 45.f || thirst < 40.f || stateTimer <= 0.f) {
                state = WANDER_A;
                stateTimer = 0.f;
            } else {
                targetX = x; targetZ = z;
            }
        }
        if (state != DOZE && state != REST) {
            if (inWater) {
                // Pond life: hydrate with every paddle and dabble up weeds.
                thirst = std::min(100.f, thirst + dt * 5.5f);
                if (hunger < 92.f) hunger = std::min(100.f, hunger + dt * 5.f);
                state = GRAZE;
                if (reached(x, z, targetX, targetZ, 1.4f) || stateTimer <= 0.f) {
                    // Paddle on while foraging; hop ashore to loaf when done.
                    bool stayWet = !(hunger >= 94.f && thirst >= 90.f);
                    findDuckHerdTarget(i, x, z, homeX, homeZ, info.farmRange,
                                       stayWet, targetX, targetZ, rng);
                    stateTimer = 3.f + rng.nextFloat() * 3.5f;
                }
                float nf = nightFactor(timeOfDay_);
                if (hunger >= 78.f && thirst >= 70.f &&
                    (nf > 0.35f || (hunger >= 94.f && rng.nextFloat() < 0.15f))) {
                    state = nf > 0.35f ? DOZE : REST;
                    stateTimer = 5.f + rng.nextFloat() * 5.f;
                    targetX = x; targetZ = z;
                }
            } else if (thirst < 48.f || (state == DRINK && thirst < 90.f)) {
                int shoreY = shoreGrid_.count() > 0 ? shoreGrid_.nearest(x, z, 3.4e38f) : -1;
                if (shoreY >= 0) {
                    state = DRINK;
                    targetX = shoreGrid_.bestX();
                    targetZ = shoreGrid_.bestZ();
                    targetId = shoreY;
                    if (reached(x, z, targetX, targetZ, 2.0f)) {
                        if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                            thirst = std::min(100.f, thirst + dt * (kAnimalDrinkRatePerSec * 0.9f));
                            if (thirst >= 90.f) {
                                state = WANDER_A;
                                stateTimer = 0.3f;
                            }
                        } else {
                            shoreDirty_ = true;
                        }
                    }
                } else {
                    state = WANDER_A;
                    stateTimer = 0.f;
                }
            } else if (hunger < 60.f || state == GRAZE) {
                if (state == GRAZE && hunger >= 92.f) {
                    state = WANDER_A;
                    stateTimer = 0.2f;
                } else {
                    int top = world_.terrainTop(ix, iz);
                    if (top >= 0 && isGrass(world_.getBlockId(ix, top, iz))) {
                        state = GRAZE;
                        targetX = x; targetZ = z; targetId = -1;
                        hunger = std::min(100.f, hunger + dt * 5.5f);
                    } else {
                        state = GRAZE;
                        int gx = 0, gz = 0;
                        if (rng.nextFloat() < 0.6f && findNearbyGrassTile(x, z, 12, gx, gz)) {
                            targetX = gx + 0.5f; targetZ = gz + 0.5f;
                        } else {
                            findDuckHerdTarget(i, x, z, homeX, homeZ, info.farmRange,
                                               false, targetX, targetZ, rng);
                        }
                        targetId = -1;
                    }
                }
            } else {
                // Flock & loaf — occasionally the whole gaggle paddles off.
                state = WANDER_A;
                if (reached(x, z, targetX, targetZ, 1.6f) || stateTimer <= 0.f) {
                    findDuckHerdTarget(i, x, z, homeX, homeZ, info.farmRange,
                                       rng.nextFloat() < 0.4f, targetX, targetZ, rng);
                    targetId = -1;
                    stateTimer = 3.0f + rng.nextFloat() * 4.0f;
                    float nf = nightFactor(timeOfDay_);
                    if (hunger >= 74.f && thirst >= 64.f && nf > 0.3f) {
                        state = DOZE;
                        stateTimer = 5.f + rng.nextFloat() * 5.f;
                        targetX = x; targetZ = z;
                    }
                }
            }
        }
    }

    float speed;
    if (state == PANIC) speed = 32.f;
    else if (state == FLEE) speed = 28.f;
    else if (state == DRINK) speed = 12.f;
    else if (state == GRAZE) speed = inWater ? 6.5f : 4.5f;
    else if (state == REST || state == DOZE) speed = 0.f;
    else speed = inWater ? 6.5f : 10.f;
    speed *= (0.55f + 0.45f * growth);

    float desiredX = targetX, desiredZ = targetZ;
    if (state == WANDER_A || state == GRAZE || state == DRINK) {
        addSeparation(x, z, 3.8f, i, *duckGrid_, desiredX, desiredZ);
    }
    float dx = desiredX - x, dz = desiredZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 0.7f && speed > 0.01f;
    if (moving) {
        float step = std::min(speed * dt, d);
        float nx = x + (dx / d) * step;
        float nz = z + (dz / d) * step;
        // Ducks may paddle across shallow water; land stays walkable too.
        if (!isWalkableLand(nx, nz) && !isWaterColumn(nx, nz)) {
            if (isWalkableLand(x + (dx / d) * step, z) || isWaterColumn(x + (dx / d) * step, z)) {
                nx = x + (dx / d) * step; nz = z;
            } else if (isWalkableLand(x, z + (dz / d) * step) || isWaterColumn(x, z + (dz / d) * step)) {
                nx = x; nz = z + (dz / d) * step;
            } else {
                nx = x; nz = z; moving = false;
                targetX = x; targetZ = z; stateTimer = 0.f;
            }
        }
        x = nx; z = nz;
        if (moving) {
            yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
            hopPhase += dt * (inWater ? 4.f : ((state == FLEE || state == PANIC) ? 13.f : 7.f));
        }
    } else {
        hopPhase += dt * (inWater ? 1.6f : 1.2f);
    }

    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    float hdx = x - homeX, hdz = z - homeZ;
    float hr = std::sqrt(hdx * hdx + hdz * hdz);
    float lim = info.farmRange * 1.25f;
    if (hr > lim && hr > 1e-4f) {
        x = homeX + hdx / hr * lim;
        z = homeZ + hdz / hr * lim;
    }

    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw;
    anHunger_[i] = hunger;
    anThirst_[i] = thirst;
    anHealth_[i] = health;
    anHopPhase_[i] = hopPhase;
    anAge_[i] = age;
    anGestation_[i] = gestation;
    anBreedCd_[i] = breedCd;
    anGrowth_[i] = growth;
    anStage_[i] = stage;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anTargetId_[i] = targetId;
    anStateTimer_[i] = stateTimer;
    anState_[i] = state;
    anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

// ---------------------------------------------------------------------------
// Goats — sure-footed browsers. They browse shrubs, drink rarely, and their
// wander targets bias toward the highest ground nearby so the herd drifts up
// onto rocky overlooks; well-fed goats perch on an outcrop to rest. Mating
// runs on the generic farm clock (gestation ticks here).
// ---------------------------------------------------------------------------
void Simulation::updateGoatAI(int i, float dt, float centerX, float centerZ, float worldBounds) {
    if (i < 0 || i >= anCount_ || anHealth_[i] <= 0.f) return;
    Rng rng(anRng_[i]);
    const AnimalKindInfo& info = animalKindInfo(GOAT);
    float x = anX_[i], z = anZ_[i], y = anY_[i];
    float yaw = anYaw_[i], hunger = anHunger_[i], thirst = anThirst_[i], health = anHealth_[i];
    float hopPhase = anHopPhase_[i], age = anAge_[i];
    float gestation = anGestation_[i], breedCd = anBreedCd_[i];
    float targetX = anTargetX_[i], targetZ = anTargetZ_[i];
    float stateTimer = anStateTimer_[i];
    int targetId = anTargetId_[i];
    int state = anState_[i];
    bool moving = anMoving_[i] != 0;
    float homeX = anHomeX_[i], homeZ = anHomeZ_[i];

    hunger = std::max(0.f, hunger - dt * kGoatHungerDecayPerSec);
    thirst = std::max(0.f, thirst - dt * kGoatThirstDecayPerSec);
    if (rainAt(x, z)) thirst = std::min(100.f, thirst + dt * kRainThirstRestorePerSec);
    if (hunger <= 0.f || thirst <= 0.f) health = std::max(0.f, health - dt * 0.014f);
    age += dt;
    stateTimer -= dt;
    if (breedCd > 0.f) breedCd = std::max(0.f, breedCd - dt);
    if (gestation > 0.f) {
        hunger = std::max(0.f, hunger - dt * 0.4f);
        gestation -= dt;
        if (gestation <= 0.f) {
            gestation = 0.f;
            anBirthReq_[i] = 1;
            state = REST;
            stateTimer = 3.f + rng.nextFloat() * 2.f;
        }
    }
    float maturity = info.maturitySeconds;
    float growth = maturity <= 0.f ? 1.f : clampf(age / maturity, 0.f, 1.f);
    uint8_t stage = growth >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
    if (age >= info.lifespanSeconds) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }
    if (health <= 0.f) {
        anHealth_[i] = 0.f;
        anRng_[i] = rng.exportState();
        return;
    }

    int threat = predatorGrid_.nearest(x, z, 72.f);
    float threatDist = threat >= 0 ? std::sqrt(predatorGrid_.bestDist2()) : 3.4e38f;
    bool threatActive = false;
    if (threat >= 0) {
        threatActive = true;
        if (state != FLEE && state != PANIC) {
            state = threatDist < 30.f ? PANIC : FLEE;
            stateTimer = 3.0f + rng.nextFloat() * 2.f;
            ++predatorFleeCount_;
        }
        applyFleeStep(targetX, targetZ, x, z, predatorGrid_.bestX(), predatorGrid_.bestZ(), 52.f);
        targetId = -1;
    } else if (state == FLEE || state == PANIC) {
        threatActive = true;
        if (stateTimer <= 0.f) {
            state = ALERTED;
            stateTimer = 2.2f + rng.nextFloat() * 1.5f;
            targetX = x; targetZ = z;
        }
    } else if (state == ALERTED) {
        threatActive = true;
        targetX = x; targetZ = z;
        if (stateTimer <= 0.f) {
            state = WANDER_A;
            stateTimer = 0.5f;
        }
    }

    if (!threatActive) {
        if (state == DOZE || state == REST) {
            if (hunger < 42.f || thirst < 35.f || stateTimer <= 0.f) {
                state = WANDER_A;
                stateTimer = 0.f;
            } else {
                targetX = x; targetZ = z;
            }
        }
        if (state != DOZE && state != REST) {
            if (thirst < 38.f || (state == DRINK && thirst < 88.f)) {
                // Goats drink rarely — a hardy browser's short shore visit.
                int shoreY = shoreGrid_.count() > 0 ? shoreGrid_.nearest(x, z, 3.4e38f) : -1;
                if (shoreY >= 0) {
                    state = DRINK;
                    targetX = shoreGrid_.bestX();
                    targetZ = shoreGrid_.bestZ();
                    targetId = shoreY;
                    if (reached(x, z, targetX, targetZ, 2.0f)) {
                        if (hasAdjacentWater(targetX, targetZ, shoreY)) {
                            thirst = std::min(100.f, thirst + dt * (kAnimalDrinkRatePerSec * 0.95f));
                            if (thirst >= 88.f) {
                                state = WANDER_A;
                                stateTimer = 0.3f;
                            }
                        } else {
                            shoreDirty_ = true;
                        }
                    }
                } else {
                    state = WANDER_A;
                    stateTimer = 0.f;
                }
            } else if (hunger < 58.f || state == GRAZE) {
                if (state == GRAZE && hunger >= 92.f) {
                    state = WANDER_A;
                    stateTimer = 0.2f;
                } else {
                    // Browse first: berry/crop bushes make the tastiest bite.
                    int ri = foodGrid_.count() > 0 ? foodGrid_.nearest(x, z, 90.f) : -1;
                    if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
                        state = GRAZE;
                        targetX = reX_[ri]; targetZ = reZ_[ri];
                        targetId = ri;
                        if (dist2(x, z, reX_[ri], reZ_[ri]) < 3.0f * 3.0f) {
                            hunger = std::min(100.f, hunger + dt * 14.f);
                            if (hunger >= 92.f) { state = WANDER_A; stateTimer = 0.2f; }
                        }
                    } else {
                        int ix = static_cast<int>(std::floor(x));
                        int iz = static_cast<int>(std::floor(z));
                        int top = world_.terrainTop(ix, iz);
                        if (top >= 0 && isGrass(world_.getBlockId(ix, top, iz))) {
                            state = GRAZE;
                            targetX = x; targetZ = z; targetId = -1;
                            hunger = std::min(100.f, hunger + dt * 5.5f);
                        } else {
                            state = GRAZE;
                            int gx = 0, gz = 0;
                            if (rng.nextFloat() < 0.55f && findNearbyGrassTile(x, z, 12, gx, gz)) {
                                targetX = gx + 0.5f; targetZ = gz + 0.5f;
                            } else {
                                findGoatHerdTarget(i, x, z, homeX, homeZ,
                                                   info.farmRange, targetX, targetZ, rng);
                            }
                            targetId = -1;
                        }
                    }
                }
            } else {
                // Climb & perch: wander targets bias uphill; a goat that
                // reaches an outcrop above home pauses to stand on it.
                state = WANDER_A;
                if (reached(x, z, targetX, targetZ, 1.6f) || stateTimer <= 0.f) {
                    findGoatHerdTarget(i, x, z, homeX, homeZ,
                                       info.farmRange, targetX, targetZ, rng);
                    targetId = -1;
                    stateTimer = 3.0f + rng.nextFloat() * 4.0f;
                    int ix = static_cast<int>(std::floor(x));
                    int iz = static_cast<int>(std::floor(z));
                    int here = world_.surfaceY(ix, iz);
                    int hx = static_cast<int>(clampf(homeX, 1.f, world_.sizeX() - 2.f));
                    int hz = static_cast<int>(clampf(homeZ, 1.f, world_.sizeZ() - 2.f));
                    int homeTop = world_.surfaceY(hx, hz);
                    if (here >= homeTop + 4 && hunger >= 60.f && rng.nextFloat() < 0.55f) {
                        state = REST;
                        stateTimer = 3.f + rng.nextFloat() * 3.f;
                        targetX = x; targetZ = z;
                    } else {
                        float nf = nightFactor(timeOfDay_);
                        if (hunger >= 70.f && thirst >= 60.f && nf > 0.3f) {
                            state = DOZE;
                            stateTimer = 5.f + rng.nextFloat() * 5.f;
                            targetX = x; targetZ = z;
                        }
                    }
                }
            }
        }
    }

    float speed;
    if (state == PANIC) speed = 42.f;
    else if (state == FLEE) speed = 36.f;
    else if (state == DRINK) speed = 13.f;
    else if (state == GRAZE) speed = 5.f;
    else if (state == REST || state == DOZE) speed = 0.f;
    else speed = 11.5f;
    speed *= (0.55f + 0.45f * growth);

    float desiredX = targetX, desiredZ = targetZ;
    if (state == WANDER_A || state == GRAZE || state == DRINK) {
        addSeparation(x, z, 4.0f, i, *goatGrid_, desiredX, desiredZ);
    }
    float dx = desiredX - x, dz = desiredZ - z;
    float d = std::sqrt(dx * dx + dz * dz);
    moving = d > 0.7f && speed > 0.01f;
    if (moving) {
        float step = std::min(speed * dt, d);
        float nx = x + (dx / d) * step;
        float nz = z + (dz / d) * step;
        if (!isWalkableLand(nx, nz)) {
            if (isWalkableLand(x + (dx / d) * step, z)) {
                nx = x + (dx / d) * step; nz = z;
            } else if (isWalkableLand(x, z + (dz / d) * step)) {
                nx = x; nz = z + (dz / d) * step;
            } else {
                nx = x; nz = z; moving = false;
                targetX = x; targetZ = z; stateTimer = 0.f;
            }
        }
        x = nx; z = nz;
        if (moving) {
            yaw = static_cast<float>(std::atan2(dz, dx) * 180.0 / 3.14159265358979323846);
            hopPhase += dt * ((state == FLEE || state == PANIC) ? 14.f : 8.5f);
        }
    } else {
        hopPhase += dt * 1.3f;
    }

    float ox = x - centerX, oz = z - centerZ;
    float r = std::sqrt(ox * ox + oz * oz);
    if (r > worldBounds && r > 1e-4f) {
        x = centerX + ox / r * worldBounds;
        z = centerZ + oz / r * worldBounds;
    }
    float hdx = x - homeX, hdz = z - homeZ;
    float hr = std::sqrt(hdx * hdx + hdz * hdz);
    float lim = info.farmRange * 1.25f;
    if (hr > lim && hr > 1e-4f) {
        x = homeX + hdx / hr * lim;
        z = homeZ + hdz / hr * lim;
    }

    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anYaw_[i] = yaw;
    anHunger_[i] = hunger;
    anThirst_[i] = thirst;
    anHealth_[i] = health;
    anHopPhase_[i] = hopPhase;
    anAge_[i] = age;
    anGestation_[i] = gestation;
    anBreedCd_[i] = breedCd;
    anGrowth_[i] = growth;
    anStage_[i] = stage;
    anTargetX_[i] = targetX; anTargetZ_[i] = targetZ;
    anTargetId_[i] = targetId;
    anStateTimer_[i] = stateTimer;
    anState_[i] = state;
    anMoving_[i] = moving ? 1 : 0;
    anRng_[i] = rng.exportState();
}

// ---------------------------------------------------------------------------
// Fixed simulation tick
// ---------------------------------------------------------------------------
void Simulation::tickOnce(float dt) {
    auto tickStart = std::chrono::steady_clock::now();
    ++tick_;
    timeOfDay_ = std::fmod(timeOfDay_ + dt / kDayLengthSeconds, 1.f);
    updateDayTint(timeOfDay_);

    float cx = world_.centerX();
    float cz = world_.centerZ();
    float bounds = std::min(world_.sizeX(), world_.sizeZ()) * 0.46f;
    int sxMax = world_.sizeX() - 1;
    int szMax = world_.sizeZ() - 1;

    // Weekly mating clock + per-human cooldown ticks.
    if (mateWeekTicks_ + 1 >= static_cast<uint32_t>(kMateCooldownTicks)) {
        mateWeekTicks_ = 0;
        mateCheckedWeek_ = false;
        // Age IV: the weekly feast — a full larder and a finished dining
        // hall call the village to table (one claimant runs it in the chain).
        if (age_ >= 4 && totalStoredFood() >= 12) {
            bool hall = false;
            for (int h = 0; h < houseCount_ && !hall; ++h) {
                hall = houseStyle_[h] == COMM_DINING_HALL && housePhase_[h] >= 5;
            }
            if (hall) {
                feastActive_ = true;
                feastClaimId_ = -1;
            }
        }
        // Age VI: the civic procession — the whole village gathers at a
        // completed hall for a turn (XP burst up front; three provisions
        // drawn from the larders for the table).
        if (age_ >= 6 && totalStoredFood() >= 24) {
            bool civic = false;
            for (int h = 0; h < houseCount_ && !civic; ++h) {
                civic = houseStyle_[h] != COMM_NONE && housePhase_[h] >= 5;
            }
            if (civic) {
                processionT_ = 10.f;
                awardXp(30);
                int taken = 0;
                for (int h = 0; h < houseCount_ && taken < 3; ++h) {
                    while (houseFood_[h] > 0 && taken < 3) {
                        --houseFood_[h];
                        ++taken;
                    }
                }
                while (taken < 3) {
                    bool sb = false;
                    int si = -1;
                    float stx = 0.f, stz = 0.f;
                    if (!findFoodStorage(0.f, 0.f, sb, si, stx, stz)) break;
                    if (!storageTakeFood(sb, si)) break;
                    ++taken;
                }
            }
        }
    } else {
        ++mateWeekTicks_;
    }
    if (processionT_ > 0.f) processionT_ -= dt;

    // Night watch (Age IV+): claim/release run here — independent of each
    // villager's errand chain — so busy villages still post a watchman.
    // The first claim at Age VI lights the centre beacon once.
    if (age_ >= 4) {
        bool nightW = nightFactor(timeOfDay_) > 0.45f;
        if (watchId_ >= 0) {
            bool stillFit = false;
            if (nightW) {
                for (int i = 0; i < viCount_; ++i) {
                    if (viId_[i] == watchId_ && viEnergy_[i] > 0.15f &&
                        viHealth_[i] >= 70.f) {
                        stillFit = true;
                        break;
                    }
                }
            }
            if (!stillFit) watchId_ = -1;
        }
        if (watchId_ < 0 && nightW) {
            for (int i = 0; i < viCount_; ++i) {
                if (viHealth_[i] >= 70.f && viEnergy_[i] > 0.4f) {
                    watchId_ = viId_[i];
                    if (age_ >= 6 && !watchBeaconLit_) {
                        int bx = static_cast<int>(world_.centerX());
                        int bz = static_cast<int>(world_.centerZ());
                        int gy = world_.surfaceY(bx, bz) + 1;
                        if (gy > 0 && gy < world_.sizeY() - 2) {
                            setBlockTracked(bx, gy, bz, kKeepStone);
                            setBlockTracked(bx, gy + 1, bz, kEmber);
                        }
                        watchBeaconLit_ = true;
                    }
                    break;
                }
            }
        }
    }
    for (int i = 0; i < viCount_; ++i) {
        if (viMateCd_[i] > 0) --viMateCd_[i];
    }
    if (houseScanCooldown_ > 0) --houseScanCooldown_;

    // Weather hook: rain restores thirst and speeds grass regrowth.
    if (raining_) {
        rainTimer_ -= dt;
        if (rainTimer_ <= 0.f) {
            raining_ = false;
            rainTimer_ = 0.f;
        }
    }

    // Rebuild shoreline tile cache lazily (throttled; needed by humans and
    // drinking chickens/cows).
    if (shoreDirty_ && (viCount_ > 0 || anCount_ > 0) &&
        (shoreGrid_.count() == 0 || tick_ - lastShoreRebuildTick_ >= 8)) {
        rebuildShoreGrid();
    }

    rebuildSpatialGrids();
    auto aiStart = std::chrono::steady_clock::now();

    // Staggered cohorts: evaluate when id % k == tick % k.
    ++aiTickCounter_;
    uint32_t cohort = static_cast<uint32_t>(tick_ % kAiStaggerCohorts);
    float aiDt = dt * kAiStaggerDt;

    for (int i = 0; i < viCount_; ++i) {
        if ((static_cast<uint32_t>(viId_[i]) % kAiStaggerCohorts) != cohort) continue;
        if (viHealth_[i] <= 0.f) continue;
        updateVillager(i, aiDt, cx, cz, bounds);
    }
    for (int i = 0; i < viCount_; ++i) {
        if (viHealth_[i] > 0.f) {
            int ix = std::max(0, std::min(sxMax, static_cast<int>(viX_[i])));
            int iz = std::max(0, std::min(szMax, static_cast<int>(viZ_[i])));
            viY_[i] = world_.walkSurfaceY(ix, iz);
        }
    }

    int nAnimals = anCount_;
    for (int i = 0; i < nAnimals; ++i) {
        if ((static_cast<uint32_t>(anId_[i]) % kAiStaggerCohorts) != cohort) continue;
        if (anHealth_[i] <= 0.f) continue;
        int k = anKind_[i];
        if (k < 0 || k >= ANIMAL_KIND_COUNT) k = DEER;
        if (k == CHICKEN) {
            updateChickenAI(i, aiDt, cx, cz, bounds);
        } else if (k == COW) {
            updateCowAI(i, aiDt, cx, cz, bounds);
        } else if (k == PIG) {
            updatePigAI(i, aiDt, cx, cz, bounds);
        } else if (k == DUCK) {
            updateDuckAI(i, aiDt, cx, cz, bounds);
        } else if (k == GOAT) {
            updateGoatAI(i, aiDt, cx, cz, bounds);
        } else {
            updateAnimal(i, aiDt, cx, cz, bounds, herdCX_[k], herdCZ_[k], herdCount_[k]);
        }
    }
    updateEggs(dt);
    processGrassRegrowth(dt);
    // Community civic buildings: found any age the settlement has reached
    // but has no structure for (site scans can fail early and retry here),
    // then advance the self-driven construction clock.
    if ((tick_ & 127ULL) == 0ULL) {
        planCommunityBuildings(age_);
        // Age V/VI triggers: population and infrastructure milestones that
        // only read counters the economy already keeps (no new state).
        if (age_ < 5 && livingVillagerCount() >= 12) discoverAge(5);
        // Age VI: a barn stands, eight ground stockpiles serve the camps,
        // and sixteen people call it a city. (A second barn is unreachable
        // by design — the wood-reserve economy keeps storage open — so the
        // barn count is a sanity gate, not the bottleneck.)
        if (age_ < 6 && barnCount_ >= 1 && spileCount_ >= 8 &&
            livingVillagerCount() >= 16) {
            discoverAge(6);
        }
    }
    advanceCommunityBuildings(dt);
    farmMatchmaking();
    processBirths();
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        int ix = std::max(0, std::min(sxMax, static_cast<int>(anX_[i])));
        int iz = std::max(0, std::min(szMax, static_cast<int>(anZ_[i])));
        // Ducks ride ON the water surface; everything else stands on the bed.
        int topAny = world_.topAnyY(ix, iz);
        if (anKind_[i] == DUCK && topAny >= 0 && world_.getBlockId(ix, topAny, iz) == kWater) {
            anY_[i] = static_cast<float>(topAny + 1);
        } else {
            anY_[i] = world_.walkSurfaceY(ix, iz);
        }
    }
    processDeadEntities();
    if (barnSitePending_) {
        bool builderAlive = false;
        if (barnBuilderId_ >= 0) {
            for (int i = 0; i < viCount_; ++i) {
                if (viId_[i] == barnBuilderId_ && viHealth_[i] > 0.f) {
                    builderAlive = true;
                    break;
                }
            }
        }
        if (!builderAlive) {
            barnBuilderId_ = -1;
            if (viCount_ == 0) refundBarnReservation();
        }
    }
    auto aiEnd = std::chrono::steady_clock::now();
    profAiNsSum_ += std::chrono::duration<double, std::nano>(aiEnd - aiStart).count();

    // Resource regen (berry bushes) every 200 ticks.
    if (tick_ % 200ULL == 0ULL) {
        for (int i = 0; i < reCount_; ++i) {
            if (!reAlive_[i] && reKind_[i] == BERRY) {
                reAlive_[i] = 1;
                reAmount_[i] = 1.f;
                placeCluster(static_cast<int>(reX_[i]), static_cast<int>(reY_[i]),
                             static_cast<int>(reZ_[i]), kBerry);
            }
        }
    }

    // Sapling growth.
    for (int i = 0; i < spCount_; ++i) {
        if (spStage_[i] >= 5) continue;
        spAge_[i] += dt;
        if (spAge_[i] >= kStageSeconds[std::max(0, std::min(4, spStage_[i]))]) {
            spAge_[i] = 0.f;
            spStage_[i]++;
            placeSaplingStage(spX_[i], spZ_[i], spBaseY_[i], spStyle_[i], spStage_[i]);
            float canopyR = treeCanopyRadius(spStyle_[i], spStage_[i]);
            spreadGrass(spX_[i], spZ_[i], canopyR * 1.15f);
            int node = spNode_[i];
            if (node >= 0 && node < reCount_ && reAlive_[node]) {
                int headroom = world_.sizeY() - 1 - spBaseY_[i] - 14;
                int cap = std::max(3, headroom);
                reAmount_[node] = static_cast<float>(
                    std::min(treeTrunkHeight(spStyle_[i], spStage_[i]), cap));
            }
            if (spStyle_[i] == 3 && spStage_[i] >= 5) {
                spAcornTimer_[i] = 4.f + rng_.nextFloat() * 4.f;
            }
            awardXp(15);
        }
    }

    // Mature oaks drop acorns.
    for (int i = 0; i < spCount_; ++i) {
        if (spStyle_[i] != 3) continue;
        if (spStage_[i] < 5) continue;
        int node = spNode_[i];
        if (node < 0 || node >= reCount_ || !reAlive_[node]) continue;
        spAcornTimer_[i] -= dt;
        if (spAcornTimer_[i] <= 0.f) {
            spAcornTimer_[i] = 10.f + rng_.nextFloat() * 6.f;
            dropAcorns(i);
        }
    }

    // Advance any felled trees still tipping over; landing spawns log piles.
    updateFallingTrees(dt);

    // Grass front: each mature grass cell has a 50% chance to cover a
    // bordering exposed dirt column (staggered budget per AI tick).
    processGrassSpread(192);

    // Clouds + fireflies + birds ambience.
    int sx = world_.sizeX(), sz = world_.sizeZ();
    for (int i = 0; i < clCount_; ++i) {
        // Drift rotated 90° from +X onto +Z: on the default free camera
        // (yaw 32°) that reads as right-to-left across the screen.
        clZ_[i] += clSpeed_[i] * dt;
        if (clZ_[i] > sz + 8.f) clZ_[i] = -8.f;
        // Grouping: each cloud eases toward its weather-cell anchor so
        // cloud banks form instead of an even sky scrim.
        int wc = clCell_[i] % kMaxStormCells;
        clX_[i] += (wcX_[wc] - clX_[i]) * dt * 0.05f;
        clZ_[i] += (wcZ_[wc] - clZ_[i]) * dt * 0.035f;
    }
    updateWeather(dt);
    for (int i = 0; i < ffCount_; ++i) {
        ffPhase_[i] += dt * ffSpeed_[i] * 2.2f;
        ffX_[i] += std::sin(ffPhase_[i] * 0.7f) * dt * 0.6f * kObjectRangeScale;
        ffZ_[i] += std::cos(ffPhase_[i] * 0.5f) * dt * 0.6f * kObjectRangeScale;
        ffY_[i] += std::sin(ffPhase_[i]) * dt * 0.35f * kObjectRangeScale;
        int ix = std::max(0, std::min(sx - 1, static_cast<int>(ffX_[i])));
        int iz = std::max(0, std::min(sz - 1, static_cast<int>(ffZ_[i])));
        float ground = world_.walkSurfaceY(ix, iz);
        if (ffY_[i] < ground + 0.4f * kObjectRangeScale ||
            ffY_[i] > ground + 3.5f * kObjectRangeScale) {
            ffY_[i] = ground + (0.8f + rng_.nextFloat() * 1.2f) * kObjectRangeScale;
        }
    }
    updateBirds(dt);

    captureSnapshot();
    auto total = std::chrono::steady_clock::now();
    double ns = std::chrono::duration<double, std::nano>(total - tickStart).count();
    profTickCount_++;
    profTickNsSum_ += ns;
    if (ns > profTickNsMax_) profTickNsMax_ = ns;
}

} // namespace sim
