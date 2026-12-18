#include "simulation.h"
#include <algorithm>
#include <cmath>

namespace sim {

namespace {
constexpr float kStageCanopy[6] = {3.f, 5.5f, 8.5f, 11.5f, 14.5f, 17.5f};
constexpr int kStageTrunk[6] = {4, 12, 22, 36, 54, 74};
constexpr float kStageSeconds[5] = {4.f, 6.f, 8.f, 12.f, 16.f};

inline bool reached(float x, float z, float tx, float tz, float eps) {
    float dx = tx - x, dz = tz - z;
    return dx * dx + dz * dz < eps * eps;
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
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int baseY = spBaseY_[spIdx];
    int x0 = spX_[spIdx], z0 = spZ_[spIdx];
    int headroom = sy - 1 - baseY - 14;
    int trunkH = std::min(treeTrunkHeight(3, 5), std::max(3, headroom));
    for (int i = 0; i < count; ++i) {
        float ang = rng_.nextFloat() * 6.2831855f;
        float dist = maxR * (0.60f + rng_.nextFloat() * 0.60f);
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
            acLife_[i] += dt;
            if (acLife_[i] > kAcornRestSeconds) {
                remove = true;
            } else {
                int ix = std::max(1, std::min(sx - 2, static_cast<int>(std::floor(acX_[i]))));
                int iz = std::max(1, std::min(sz - 2, static_cast<int>(std::floor(acZ_[i]))));
                int ground = acornGroundY(ix, iz, std::min(sy - 1, static_cast<int>(acY_[i])));
                acY_[i] = static_cast<float>(ground);
            }
        }
        if (!remove) {
            int ix = std::max(1, std::min(sx - 2, static_cast<int>(std::floor(acX_[i]))));
            int iz = std::max(1, std::min(sz - 2, static_cast<int>(std::floor(acZ_[i]))));
            if (tryGerminateAcorn(ix, iz, static_cast<int>(acY_[i]))) remove = true;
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

bool Simulation::tryGerminateAcorn(int ix, int iz, int groundTop) {
    int sy = world_.sizeY();
    int soilY = groundTop - 1;
    if (soilY < 0 || groundTop >= sy - 8) return false;
    if (!isSoil(world_.getBlockId(ix, soilY, iz))) return false;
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

void Simulation::harvestResource(int resIdx, int kind, float fromX, float fromZ) {
    (void)fromX; (void)fromZ;
    if (resIdx < 0 || resIdx >= reCount_ || !reAlive_[resIdx]) return;
    if (kind == BERRY || kind == CROP) {
        reAlive_[resIdx] = 0;
        reAmount_[resIdx] = 0.f;
        uint8_t type = kind == BERRY ? kBerry : kCrop;
        clearCluster(static_cast<int>(reX_[resIdx]), static_cast<int>(reY_[resIdx]),
                     static_cast<int>(reZ_[resIdx]), type);
    } else if (kind == TREE) {
        const int half = 6;
        int tx = static_cast<int>(reX_[resIdx]) - half;
        int tz = static_cast<int>(reZ_[resIdx]) - half;
        int chopW = half * 2;
        int layer = std::max(0, static_cast<int>(reAmount_[resIdx]) - 1);
        int ty = static_cast<int>(reY_[resIdx]) + layer;
        reAmount_[resIdx] -= 1.f;
        for (int dx = 0; dx < chopW; ++dx) {
            for (int dz = 0; dz < chopW; ++dz) {
                int bx = tx + dx, bz = tz + dz;
                uint8_t b = world_.getBlockId(bx, ty, bz);
                if (b == kWood || b == kWoodDark) world_.setBlockId(bx, ty, bz, kAir);
            }
        }
        if (reAmount_[resIdx] <= 0.f) reAlive_[resIdx] = 0;
    } else {
        reAmount_[resIdx] -= 1.f;
        if (reAmount_[resIdx] <= 0.f) reAlive_[resIdx] = 0;
    }
}

void Simulation::placeHutBlock(int x, int z) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const int half = 18;
    int hx = x + half + 3;
    int hz = z + half + 3;
    if (hx < half + 2 || hx > sx - half - 3 || hz < half + 2 || hz > sz - half - 3) return;
    int baseY = static_cast<int>(world_.walkSurfaceY(hx, hz));
    if (baseY <= 0 || baseY >= sy - 36) return;
    // Simple 5x5x6 hut with an open interior + roof.
    for (int dy = 0; dy < 6; ++dy) {
        for (int dx = -2; dx <= 2; ++dx) {
            for (int dz = -2; dz <= 2; ++dz) {
                int bx = hx + dx, bz = hz + dz;
                if (!world_.inBounds(bx, baseY + dy, bz)) continue;
                bool wall = std::abs(dx) == 2 || std::abs(dz) == 2;
                if (dy == 5 || wall) {
                    if (world_.isAir(bx, baseY + dy, bz))
                        world_.setBlockId(bx, baseY + dy, bz, dy == 5 ? kHutRoof : kHutWall);
                }
            }
        }
    }
    awardXp(25);
}

void Simulation::placeCampfireCluster(int fx, int baseY, int fz) {
    (void)fx; (void)baseY; (void)fz;
}

void Simulation::spawnAmbience() {
    clCount_ = 0;
    ffCount_ = 0;
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    for (int i = 0; i < 12 && clCount_ < kMaxClouds; ++i) {
        int ci = clCount_++;
        clX_[ci] = rng_.nextFloat() * sx;
        clZ_[ci] = rng_.nextFloat() * sz;
        clY_[ci] = sy * 0.80f + rng_.nextFloat() * 5.f;
        clScale_[ci] = sx * (0.016f + rng_.nextFloat() * 0.012f);
        clSpeed_[ci] = 4.f + rng_.nextFloat() * 5.f;
        clSeed_[ci] = rng_.nextFloat() * 100.f;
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
}

// ---------------------------------------------------------------------------
// Entity storage (SoA)
// ---------------------------------------------------------------------------
int Simulation::addAnimal(int id, int kind, float x, float z, float y) {
    if (anCount_ >= kMaxAnimals) return -1;
    int i = anCount_++;
    const AnimalKindInfo& info = animalKindInfo(kind);
    Rng r(seed_ + 9000ULL + static_cast<uint64_t>(id) * 31ULL);
    anId_[i] = id;
    anKind_[i] = kind;
    anState_[i] = info.isHerbivore ? GRAZE : WANDER_A;
    anX_[i] = x; anZ_[i] = z; anY_[i] = y;
    anHunger_[i] = info.isHerbivore ? 0.25f : 0.4f;
    anHealth_[i] = 1.f;
    anYaw_[i] = r.nextFloat() * 360.f;
    anMoving_[i] = 0;
    anHopPhase_[i] = r.nextFloat() * 6.28f;
    anAge_[i] = info.isFarm ? info.maturitySeconds : 0.f;
    anGestation_[i] = 0.f;
    anBreedCd_[i] = 0.f;
    anHomeX_[i] = x; anHomeZ_[i] = z;
    anBirthReq_[i] = 0;
    anTargetX_[i] = x; anTargetZ_[i] = z;
    anStateTimer_[i] = 1.f + r.nextFloat() * 3.f;
    anPackX_[i] = x; anPackZ_[i] = z;
    anRng_[i] = r.exportState();
    return i;
}

int Simulation::addVillager(int id, float x, float z, float y) {
    if (viCount_ >= kMaxVillagers) return -1;
    int i = viCount_++;
    Rng r(seed_ + 5000ULL + static_cast<uint64_t>(id) * 97ULL);
    viId_[i] = id;
    viX_[i] = x; viZ_[i] = z; viY_[i] = y;
    viState_[i] = V_WANDER;
    viHunger_[i] = 0.35f;
    viEnergy_[i] = 0.85f;
    viHealth_[i] = 1.f;
    viYaw_[i] = r.nextFloat() * 360.f;
    viMoving_[i] = 0;
    viBobPhase_[i] = r.nextFloat() * 6.28f;
    viTargetX_[i] = x; viTargetZ_[i] = z;
    viStateTimer_[i] = r.nextFloat() * 2.f;
    viGatherTimer_[i] = 0.f;
    viHomeX_[i] = x; viHomeZ_[i] = z;
    viPreferredWood_[i] = 0.f;
    viRng_[i] = r.exportState();
    viHarvestReq_[i] = -1;
    viHarvestKind_[i] = BERRY;
    viHutReqX_[i] = INT32_MIN;
    viHutReqZ_[i] = 0;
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
    anRng_[idx] = anRng_[last];
}

void Simulation::removeVillagerAt(int idx) {
    if (idx < 0 || idx >= viCount_) return;
    int last = --viCount_;
    if (idx == last) return;
    viId_[idx] = viId_[last]; viState_[idx] = viState_[last];
    viX_[idx] = viX_[last]; viY_[idx] = viY_[last]; viZ_[idx] = viZ_[last];
    viHunger_[idx] = viHunger_[last]; viEnergy_[idx] = viEnergy_[last];
    viHealth_[idx] = viHealth_[last]; viYaw_[idx] = viYaw_[last];
    viMoving_[idx] = viMoving_[last]; viBobPhase_[idx] = viBobPhase_[last];
    viTargetX_[idx] = viTargetX_[last]; viTargetZ_[idx] = viTargetZ_[last];
    viStateTimer_[idx] = viStateTimer_[last]; viGatherTimer_[idx] = viGatherTimer_[last];
    viHomeX_[idx] = viHomeX_[last]; viHomeZ_[idx] = viHomeZ_[last];
    viPreferredWood_[idx] = viPreferredWood_[last]; viRng_[idx] = viRng_[last];
    viHarvestReq_[idx] = viHarvestReq_[last]; viHarvestKind_[idx] = viHarvestKind_[last];
    viHutReqX_[idx] = viHutReqX_[last]; viHutReqZ_[idx] = viHutReqZ_[last];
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
    for (int k = 0; k < ANIMAL_KIND_COUNT; ++k) {
        herdCX_[k] = 0.f; herdCZ_[k] = 0.f; herdCount_[k] = 0;
    }
    for (int i = 0; i < viCount_; ++i) {
        if (viHealth_[i] <= 0.f) continue;
        if (viState_[i] == V_WANDER || viState_[i] == V_CHOP_WOOD) {
            threatGrid_.add(viX_[i], viZ_[i], i);
        }
    }
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        int kind = anKind_[i];
        if (animalKindInfo(kind).isHerbivore) herbivoreGrid_.add(anX_[i], anZ_[i], i);
        else predatorGrid_.add(anX_[i], anZ_[i], i);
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
        else if (kind == TREE) treeGrid_.add(reX_[i], reZ_[i], i);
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

    hunger = std::min(1.f, hunger + dt * (isHerb ? 0.014f : 0.02f));
    stateTimer -= dt;

    if (info.isFarm) {
        age += dt;
        if (breedCd > 0.f) breedCd = std::max(0.f, breedCd - dt);
        if (gestation > 0.f) {
            hunger = std::min(1.f, hunger + dt * 0.010f);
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
            hunger = std::max(0.f, hunger - dt * 0.03f);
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
        if (!isHerb && hunger > 0.45f) {
            int pi = herbivoreGrid_.nearest(x, z, 84.f);
            if (pi >= 0 && pi < anCount_) {
                state = HUNT;
                stateTimer = 4.f;
                targetX = anX_[pi];
                targetZ = anZ_[pi];
            }
        }
        if (isHerb && hunger > 0.5f && stateTimer < 1.f) {
            state = GRAZE;
            stateTimer = 3.f + rng.nextFloat() * 3.f;
        }
    } else if (state == HUNT) {
        int pi = herbivoreGrid_.nearest(x, z, 3.4e38f);
        bool valid = pi >= 0 && pi < anCount_ && anHealth_[pi] > 0.f;
        if (!valid || stateTimer <= 0.f || hunger < 0.15f) {
            state = WANDER_A;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        } else {
            targetX = anX_[pi];
            targetZ = anZ_[pi];
            if (dist2(x, z, anX_[pi], anZ_[pi]) < 12.f * 12.f) {
                anHealth_[pi] = std::max(0.f, anHealth_[pi] - 0.45f);
                hunger = std::max(0.f, hunger - 0.55f);
                state = REST;
                stateTimer = 2.5f + rng.nextFloat() * 2.f;
            }
        }
    } else if (state == REST) {
        if (stateTimer <= 0.f) {
            state = isHerb ? GRAZE : WANDER_A;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        }
        hunger = std::max(0.f, hunger - dt * 0.01f);
    }

    float growth = 1.f;
    if (info.isFarm) {
        float m = info.maturitySeconds;
        growth = m <= 0.f ? 1.f : (0.45f + 0.55f * clampf(age / m, 0.f, 1.f));
    }
    float baseSpeed;
    if (state == FLEE) {
        if (kind == RABBIT) baseSpeed = 55.2f;
        else if (kind == CAMEL) baseSpeed = 36.f;
        else if (kind == CHICKEN) baseSpeed = 30.f;
        else baseSpeed = isHerb ? 45.6f : 38.4f;
    } else if (state == HUNT) {
        baseSpeed = 37.2f;
    } else if (state == GRAZE) {
        baseSpeed = 8.4f;
    } else if (state == REST) {
        baseSpeed = 2.4f;
    } else {
        if (kind == RABBIT) baseSpeed = 20.4f;
        else if (kind == CAMEL) baseSpeed = 12.6f;
        else if (kind == CHICKEN) baseSpeed = 12.f;
        else if (kind == COW) baseSpeed = 13.8f;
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
    float yaw = viYaw_[i], hunger = viHunger_[i], energy = viEnergy_[i];
    float health = viHealth_[i], bobPhase = viBobPhase_[i];
    float targetX = viTargetX_[i], targetZ = viTargetZ_[i];
    float stateTimer = viStateTimer_[i], gatherTimer = viGatherTimer_[i];
    float homeX = viHomeX_[i], homeZ = viHomeZ_[i];
    float preferredWood = viPreferredWood_[i];
    int state = viState_[i];
    bool moving = viMoving_[i] != 0;

    bool predatorsNearby = predatorGrid_.anyWithin(x, z, 20.f * kObjectRangeScale);
    float campfireX = cfCount_ > 0 ? cfX_[0] : 0.f;
    float campfireZ = cfCount_ > 0 ? cfZ_[0] : 0.f;
    bool hasCampfire = cfCount_ > 0;

    hunger = std::min(1.f, hunger + dt * 0.018f);
    energy = std::max(0.f, energy - dt * 0.012f);
    if (hunger > 0.92f) health = std::max(0.f, health - dt * 0.04f);
    if (energy < 0.08f && state != V_REST) {
        state = V_REST;
        stateTimer = 3.f + rng.nextFloat() * 3.f;
    }
    stateTimer -= dt;
    gatherTimer -= dt;

    if (state == V_FLEE) {
        if (!predatorsNearby && stateTimer <= 0.f) {
            state = V_WANDER;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        }
    } else if (state == V_REST) {
        if (stateTimer <= 0.f && energy > 0.55f) {
            state = hunger > 0.55f ? V_GATHER_FOOD : V_WANDER;
            stateTimer = 2.f + rng.nextFloat() * 4.f;
        }
    } else if (state == V_GATHER_FOOD) {
        if (hunger < 0.25f || stateTimer <= 0.f) {
            state = V_WANDER;
            stateTimer = 2.f + rng.nextFloat() * 3.f;
        }
    } else if (state == V_CHOP_WOOD) {
        if (preferredWood >= 4.f || stateTimer <= 0.f) {
            state = V_BUILD_SHELTER;
            stateTimer = 4.f + rng.nextFloat() * 3.f;
        }
    } else if (state == V_BUILD_SHELTER) {
        if (stateTimer <= 0.f) {
            state = V_REST;
            stateTimer = 2.5f + rng.nextFloat() * 2.f;
            if (hasCampfire) {
                homeX = campfireX;
                homeZ = campfireZ;
            }
        }
    } else if (state == V_WANDER) {
        if (predatorsNearby) {
            state = V_FLEE;
            stateTimer = 2.5f + rng.nextFloat() * 2.f;
        } else if (hunger > 0.55f) {
            state = V_GATHER_FOOD;
            stateTimer = 5.f + rng.nextFloat() * 3.f;
        } else if (stateTimer <= 0.f) {
            float r = rng.nextFloat();
            if (r < 0.28f) state = V_CHOP_WOOD;
            else if (r < 0.42f) state = V_BUILD_SHELTER;
            else if (r < 0.62f) state = V_REST;
            else state = V_WANDER;
            stateTimer = 2.5f + rng.nextFloat() * 4.f;
            if (state == V_CHOP_WOOD) preferredWood = 0.f;
        }
    }

    if (state == V_WANDER) {
        if (!moving || reached(x, z, targetX, targetZ, 0.7f)) {
            pickWander(rng, centerX, centerZ, worldBounds, 0.25f, 0.7f, targetX, targetZ);
        }
    } else if (state == V_GATHER_FOOD) {
        int ri = foodGrid_.nearest(x, z, 3.4e38f);
        if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
            targetX = reX_[ri];
            targetZ = reZ_[ri];
            if (reached(x, z, reX_[ri], reZ_[ri], 13.2f)) {
                if (gatherTimer <= 0.f) {
                    viHarvestReq_[i] = ri;
                    viHarvestKind_[i] = reKind_[ri];
                    hunger = std::max(0.f, hunger - 0.22f);
                    energy = std::min(1.f, energy + 0.05f);
                    gatherTimer = 0.8f;
                }
            }
        } else {
            pickWander(rng, centerX, centerZ, worldBounds, 0.25f, 0.7f, targetX, targetZ);
        }
    } else if (state == V_CHOP_WOOD) {
        int ri = treeGrid_.nearest(x, z, 3.4e38f);
        if (ri >= 0 && ri < reCount_ && reAlive_[ri]) {
            targetX = reX_[ri];
            targetZ = reZ_[ri];
            if (reached(x, z, reX_[ri], reZ_[ri], 14.4f)) {
                if (gatherTimer <= 0.f) {
                    viHarvestReq_[i] = ri;
                    viHarvestKind_[i] = TREE;
                    preferredWood += 1.f;
                    gatherTimer = 1.1f;
                }
            }
        } else {
            pickWander(rng, centerX, centerZ, worldBounds, 0.25f, 0.7f, targetX, targetZ);
        }
    } else if (state == V_BUILD_SHELTER) {
        float hx = hasCampfire ? campfireX : homeX;
        float hz = hasCampfire ? campfireZ : homeZ;
        targetX = hx + (rng.nextFloat() - 0.5f) * 36.f;
        targetZ = hz + (rng.nextFloat() - 0.5f) * 36.f;
        if (gatherTimer <= 0.f && reached(x, z, targetX, targetZ, 19.2f)) {
            viHutReqX_[i] = static_cast<int>(targetX);
            viHutReqZ_[i] = static_cast<int>(targetZ);
            gatherTimer = 1.4f;
        }
    } else if (state == V_REST) {
        if (hasCampfire) {
            targetX = campfireX + (rng.nextFloat() - 0.5f) * 14.4f;
            targetZ = campfireZ + (rng.nextFloat() - 0.5f) * 14.4f;
        } else {
            targetX = homeX;
            targetZ = homeZ;
        }
        energy = std::min(1.f, energy + dt * 0.07f);
        hunger = std::min(1.f, hunger + dt * 0.008f);
    } else if (state == V_FLEE) {
        float dirX = x - centerX, dirZ = z - centerZ;
        float len = std::max(0.1f, std::sqrt(dirX * dirX + dirZ * dirZ));
        targetX = centerX + (dirX / len) * worldBounds * 0.95f;
        targetZ = centerZ + (dirZ / len) * worldBounds * 0.95f;
    }

    float speed;
    if (state == V_FLEE) speed = 40.8f;
    else if (state == V_GATHER_FOOD || state == V_CHOP_WOOD) speed = 25.2f;
    else if (state == V_REST) speed = 6.6f;
    else speed = 18.6f;
    float dx = targetX - x, dz = targetZ - z;
    float dist = std::sqrt(dx * dx + dz * dz);
    moving = dist > 2.16f;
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
    viYaw_[i] = yaw; viHunger_[i] = hunger; viEnergy_[i] = energy;
    viHealth_[i] = health; viBobPhase_[i] = bobPhase;
    viTargetX_[i] = targetX; viTargetZ_[i] = targetZ;
    viStateTimer_[i] = stateTimer; viGatherTimer_[i] = gatherTimer;
    viHomeX_[i] = homeX; viHomeZ_[i] = homeZ;
    viPreferredWood_[i] = preferredWood;
    viState_[i] = state; viMoving_[i] = moving ? 1 : 0;
    viRng_[i] = rng.exportState();
}

void Simulation::farmMatchmaking() {
    if (anCount_ >= kMaxAnimals) return;
    int n = anCount_;
    for (int i = 0; i < n; ++i) {
        if (anCount_ >= kMaxAnimals) break;
        if (anHealth_[i] <= 0.f) continue;
        const AnimalKindInfo& info = animalKindInfo(anKind_[i]);
        if (!info.isFarm) continue;
        float growth = info.maturitySeconds <= 0.f ? 1.f :
            (0.45f + 0.55f * clampf(anAge_[i] / info.maturitySeconds, 0.f, 1.f));
        if (growth < 0.999f || anGestation_[i] > 0.f || anBreedCd_[i] > 0.f ||
            anHunger_[i] > 0.6f || anHealth_[i] < 0.5f) continue;
        int pi = herbivoreGrid_.nearest(anX_[i], anZ_[i], 46.f, i);
        if (pi < 0 || pi >= n || pi == i) continue;
        if (anKind_[pi] != anKind_[i] || anHealth_[pi] <= 0.f ||
            anGestation_[pi] > 0.f || anBreedCd_[pi] > 0.f ||
            anHunger_[pi] > 0.7f || anHealth_[pi] < 0.5f) continue;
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
            anHunger_[ni] = 0.2f;
            anHealth_[ni] = 1.f;
            anHomeX_[ni] = anHomeX_[i];
            anHomeZ_[ni] = anHomeZ_[i];
        }
    }
}

void Simulation::processDeadEntities() {
    for (int i = anCount_ - 1; i >= 0; --i) {
        if (anHealth_[i] <= 0.f) removeAnimalAt(i);
    }
    for (int i = viCount_ - 1; i >= 0; --i) {
        if (viHealth_[i] <= 0.f) removeVillagerAt(i);
    }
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

    rebuildSpatialGrids();
    auto aiStart = std::chrono::steady_clock::now();

    uint32_t cohort = (++aiTickCounter_) & 1u;
    float aiDt = dt * kAiStaggerDt;

    for (int i = 0; i < viCount_; ++i) {
        if ((static_cast<uint32_t>(viId_[i]) & 1u) != cohort) continue;
        if (viHealth_[i] <= 0.f) continue;
        updateVillager(i, aiDt, cx, cz, bounds);
    }
    for (int i = 0; i < viCount_; ++i) {
        if (viHarvestReq_[i] >= 0) {
            int req = viHarvestReq_[i];
            int kind = viHarvestKind_[i];
            viHarvestReq_[i] = -1;
            harvestResource(req, kind, viX_[i], viZ_[i]);
        }
        if (viHutReqX_[i] != INT32_MIN) {
            int hx = viHutReqX_[i];
            int hz = viHutReqZ_[i];
            viHutReqX_[i] = INT32_MIN;
            placeHutBlock(hx, hz);
        }
        if (viHealth_[i] > 0.f) {
            int ix = std::max(0, std::min(sxMax, static_cast<int>(viX_[i])));
            int iz = std::max(0, std::min(szMax, static_cast<int>(viZ_[i])));
            viY_[i] = world_.walkSurfaceY(ix, iz);
        }
    }

    int nAnimals = anCount_;
    for (int i = 0; i < nAnimals; ++i) {
        if ((static_cast<uint32_t>(anId_[i]) & 1u) != cohort) continue;
        if (anHealth_[i] <= 0.f) continue;
        int k = anKind_[i];
        if (k < 0 || k >= ANIMAL_KIND_COUNT) k = DEER;
        updateAnimal(i, aiDt, cx, cz, bounds, herdCX_[k], herdCZ_[k], herdCount_[k]);
    }
    farmMatchmaking();
    processBirths();
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        int ix = std::max(0, std::min(sxMax, static_cast<int>(anX_[i])));
        int iz = std::max(0, std::min(szMax, static_cast<int>(anZ_[i])));
        anY_[i] = world_.walkSurfaceY(ix, iz);
    }
    processDeadEntities();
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

    // Clouds + fireflies ambience.
    int sx = world_.sizeX(), sz = world_.sizeZ();
    for (int i = 0; i < clCount_; ++i) {
        clX_[i] += clSpeed_[i] * dt;
        if (clX_[i] > sx + 8.f) clX_[i] = -8.f;
    }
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

    captureSnapshot();
    auto total = std::chrono::steady_clock::now();
    double ns = std::chrono::duration<double, std::nano>(total - tickStart).count();
    profTickCount_++;
    profTickNsSum_ += ns;
    if (ns > profTickNsMax_) profTickNsMax_ = ns;
}

} // namespace sim
