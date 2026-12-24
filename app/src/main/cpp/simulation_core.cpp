#include "simulation.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <vector>

namespace sim {

namespace {
constexpr int kWaterDx[4] = {1, -1, 0, 0};
constexpr int kWaterDz[4] = {0, 0, 1, -1};

inline uint32_t hashBits(uint32_t x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

inline float hash01(int x, int z, uint64_t seed) {
    uint32_t h = static_cast<uint32_t>(seed) ^
                 static_cast<uint32_t>(seed >> 32) * 0x9E3779B1u;
    h ^= static_cast<uint32_t>(x) * 0x85EBCA77u;
    h ^= static_cast<uint32_t>(z) * 0xC2B2AE3Du;
    h ^= h >> 15;
    h *= 0x2C1B3C6Du;
    h ^= h >> 12;
    h *= 0x297A2D39u;
    h ^= h >> 15;
    return static_cast<float>(h & 0xFFFFFFu) * (1.f / 16777216.f);
}

// Coarse grid helper: low/mid-frequency noise fields are evaluated every
// kFieldStep world-noise units and bilinearly sampled per column. This cuts
// per-column noise evaluations by ~13x with no visible change to the terrain.
constexpr float kFieldStep = 4.f;
constexpr float kFieldInvStep = 1.f / kFieldStep;

struct CoarseField {
    int gw = 0;
    std::vector<float> v;
    void init(int w, int h) {
        gw = w;
        v.assign(static_cast<size_t>(w) * h, 0.5f);
    }
    inline float sample(int ix, int iz, float tx, float tz) const {
        const float* row = v.data() + static_cast<size_t>(iz) * gw + ix;
        float a = row[0];
        float b = row[1];
        float c = row[gw];
        float d = row[gw + 1];
        float top = a + (b - a) * tx;
        float bot = c + (d - c) * tx;
        return top + (bot - top) * tz;
    }
};

inline float valueNoise2(float x, float z, uint64_t seed) {
    int ix = static_cast<int>(std::floor(x));
    int iz = static_cast<int>(std::floor(z));
    float fx = x - ix;
    float fz = z - iz;
    float ux = fx * fx * (3.f - 2.f * fx);
    float uz = fz * fz * (3.f - 2.f * fz);
    float a = hash01(ix, iz, seed);
    float b = hash01(ix + 1, iz, seed);
    float c = hash01(ix, iz + 1, seed);
    float d = hash01(ix + 1, iz + 1, seed);
    return lerp(lerp(a, b, ux), lerp(c, d, ux), uz);
}

float fbm2(float x, float z, uint64_t seed, int octaves) {
    float amp = 0.5f;
    float freq = 1.f;
    float sum = 0.f;
    float norm = 0.f;
    for (int i = 0; i < octaves; ++i) {
        sum += amp * valueNoise2(x * freq, z * freq, seed + static_cast<uint64_t>(i) * 0x9E3779B9ULL);
        norm += amp;
        amp *= 0.5f;
        freq *= 2.03f;
    }
    return norm > 0.f ? sum / norm : 0.f;
}
} // namespace

Simulation::Simulation(uint64_t seed, int sizeX, int sizeY, int sizeZ, bool startWorker)
    : async_(startWorker),
      world_(sizeX, sizeY, sizeZ),
      rng_(seed ^ 0xA5A5A5A5ULL) {
    frameBuf_[0].reset(new uint8_t[kFrameBytes]);
    frameBuf_[1].reset(new uint8_t[kFrameBytes]);
    std::memset(frameBuf_[0].get(), 0, kFrameBytes);
    std::memset(frameBuf_[1].get(), 0, kFrameBytes);
    resetLocked(seed, sizeX, sizeY, sizeZ, 0);
    if (startWorker) this->startWorker();
}

Simulation::~Simulation() {
    stopWorker_.store(true, std::memory_order_relaxed);
    if (worker_.joinable()) worker_.join();
}

void Simulation::startWorker() {
    worker_ = std::thread([this]() { workerLoop(); });
}

void Simulation::workerLoop() {
    using Clock = std::chrono::steady_clock;
    const auto step = std::chrono::microseconds(16667);
    auto next = Clock::now();
    while (!stopWorker_.load(std::memory_order_relaxed)) {
        if (!activityActive_.load(std::memory_order_relaxed)) {
            auto now = Clock::now();
            next = now + step;
            std::this_thread::sleep_until(next);
            continue;
        }
        next += step;
        advance(1.f / 60.f);
        auto now = Clock::now();
        if (next > now) {
            std::this_thread::sleep_until(next);
        } else {
            next = now;
        }
    }
}

void Simulation::generateTerrainInternal() {
    terrainGenerating_.store(true, std::memory_order_relaxed);
    terrainGenProgress_.store(0.f, std::memory_order_relaxed);
    uint64_t seedSnap;
    uint64_t rngSnap;
    int sx, sy, sz;
    uint64_t genCounter;
    {
        std::lock_guard<std::mutex> lk(stateMutex_);
        sx = world_.sizeX();
        sy = world_.sizeY();
        sz = world_.sizeZ();
        seedSnap = seed_;
        rngSnap = rng_.exportState();
        genCounter = ++terrainGenCounter_;
    }
    const size_t cols = static_cast<size_t>(sx) * sz;
    std::vector<int16_t> heights(cols);
    std::vector<uint8_t> tops(cols);

    uint64_t genSeed = seedSnap ^ (0x9E3779B97F4A7C15ULL * genCounter);
    genSeed ^= rngSnap * 0xBF58476D1CE4E5B9ULL;

    const int waterLevel = std::min(5, sy - 2);
    // Bedrock lift: after tops are resolved the whole column stack shifts
    // up by K layers so every column grows a fresh K-layer stone base and
    // the map reads K deeper. maxH reserves the headroom so peaks stay at
    // or below sy-3 after the shift; the table rim rises by the same K
    // (AntiqueTableBuilder BEDROCK_LIFT) to keep the same reveal.
    constexpr int kBedrockLift = 5;
    const float worldScale = 2112.f / static_cast<float>(std::max(1, std::max(sx, sz)));
    const float worldScaleX = worldScale;
    const float worldScaleZ = worldScale;

    const float fxMax = static_cast<float>(sx - 1) * worldScaleX;
    const float fzMax = static_cast<float>(sz - 1) * worldScaleZ;
    const int gw = static_cast<int>(std::floor(fxMax * kFieldInvStep)) + 2;
    const int gh = static_cast<int>(std::floor(fzMax * kFieldInvStep)) + 2;

    CoarseField broadF, detailF, mtnMaskF, ridgeF, lakeMaskF, riverF, tempF, moistF, bumpF;
    CoarseField emberF, frostF, mireF, coneF;
    broadF.init(gw, gh);
    detailF.init(gw, gh);
    mtnMaskF.init(gw, gh);
    ridgeF.init(gw, gh);
    lakeMaskF.init(gw, gh);
    riverF.init(gw, gh);
    tempF.init(gw, gh);
    moistF.init(gw, gh);
    bumpF.init(gw, gh);
    emberF.init(gw, gh);
    frostF.init(gw, gh);
    mireF.init(gw, gh);
    coneF.init(gw, gh);

    // Every world features the classic biome plus exactly TWO of the three
    // regional biomes, chosen from the generation seed: any one map then
    // carries at most three biome types (was up to five with all three
    // competing), and the two survivors get the whole regional area as one
    // or two giant territories instead of a speckled mix of all three.
    const uint64_t regionalPick = genSeed % 3ULL;
    const bool emberOn = regionalPick != 0ULL;
    const bool frostOn = regionalPick != 1ULL;
    const bool mireOn = regionalPick != 2ULL;

    // Phase 1 (lock-free): evaluate every noise field on the coarse grid.
    for (int iz = 0; iz < gh; ++iz) {
        float fz = static_cast<float>(iz) * kFieldStep;
        size_t row = static_cast<size_t>(iz) * gw;
        for (int ix = 0; ix < gw; ++ix) {
            float fx = static_cast<float>(ix) * kFieldStep;
            size_t i = row + ix;
            broadF.v[i] = fbm2(fx / 150.f, fz / 150.f, genSeed, 3);
            detailF.v[i] = fbm2(fx / 52.f + 17.3f, fz / 52.f - 9.1f, genSeed ^ 0xA1B2ULL, 2);
            mtnMaskF.v[i] = fbm2(fx / 170.f + 51.f, fz / 170.f - 37.f, genSeed ^ 0x6D2BULL, 2);
            ridgeF.v[i] = fbm2(fx / 74.f - 31.f, fz / 74.f + 23.f, genSeed ^ 0x51C3ULL, 2);
            lakeMaskF.v[i] = fbm2(fx / 120.f + 77.f, fz / 120.f - 63.f, genSeed ^ 0x1A4EULL, 2);
            riverF.v[i] = fbm2(fx / 185.f - 91.f, fz / 185.f + 43.f, genSeed ^ 0x3C5DULL, 2);
            tempF.v[i] = fbm2(fx / 520.f + 11.f, fz / 520.f - 7.f, genSeed ^ 0x1234ULL, 2);
            moistF.v[i] = fbm2(fx / 430.f - 19.f, fz / 430.f + 23.f, genSeed ^ 0x77AAULL, 2);
            bumpF.v[i] = fbm2(fx / 24.f + 9.7f, fz / 24.f - 13.4f, genSeed ^ 0x4E21ULL, 2);
            // Very long-wavelength single-octave masks (~3 features across
            // the normalized 2112-unit field): each enabled biome reads as
            // one or two map-sized blobs with slow, clean borders instead
            // of the earlier speckled medium-frequency patches. Disabled
            // biomes stay at 0 and never claim a column.
            emberF.v[i] = emberOn
                ? fbm2(fx / 680.f + 7.f, fz / 680.f - 11.f, genSeed ^ 0xE3B1ULL, 1)
                : 0.f;
            frostF.v[i] = frostOn
                ? fbm2(fx / 740.f - 43.f, fz / 740.f + 19.f, genSeed ^ 0x4F9DULL, 1)
                : 0.f;
            mireF.v[i] = mireOn
                ? fbm2(fx / 640.f + 61.f, fz / 640.f - 29.f, genSeed ^ 0x7C2AULL, 1)
                : 0.f;
            // Mid-frequency cinder-cone field for Ember Wastes landforms.
            coneF.v[i] = fbm2(fx / 72.f - 17.f, fz / 72.f + 41.f, genSeed ^ 0x3A71ULL, 2);
        }
        if ((iz & 7) == 0) {
            terrainGenProgress_.store(
                0.04f + 0.26f * (static_cast<float>(iz + 1) / static_cast<float>(gh)),
                std::memory_order_relaxed
            );
        }
    }

    // Phase 2 (lock-free): resolve per-column heights/top blocks.
    for (int z = 0; z < sz; ++z) {
        float fz = static_cast<float>(z) * worldScaleZ;
        float vz = fz * kFieldInvStep;
        int iz = static_cast<int>(vz);
        if (iz < 0) iz = 0;
        if (iz > gh - 2) iz = gh - 2;
        float tz = vz - static_cast<float>(iz);
        tz = tz < 0.f ? 0.f : (tz > 1.f ? 1.f : tz);
        size_t row = static_cast<size_t>(z) * sx;
        for (int x = 0; x < sx; ++x) {
            float fx = static_cast<float>(x) * worldScaleX;
            float vx = fx * kFieldInvStep;
            int ix = static_cast<int>(vx);
            if (ix < 0) ix = 0;
            if (ix > gw - 2) ix = gw - 2;
            float tx = vx - static_cast<float>(ix);
            tx = tx < 0.f ? 0.f : (tx > 1.f ? 1.f : tx);

            float broad = broadF.sample(ix, iz, tx, tz);
            float detail = detailF.sample(ix, iz, tx, tz);
            float bump = bumpF.sample(ix, iz, tx, tz);
            float hf = broad * 0.68f + detail * 0.32f;
            // Wider, lower-threshold hill ramp: more of the map rolls into
            // larger hills while flanks stay gentle.
            float hill = smoothstep(clampf((hf - 0.47f) / 0.34f, 0.f, 1.f));
            float mtnMask = mtnMaskF.sample(ix, iz, tx, tz);
            // Much wider mountain ramp than the old cliff-like threshold:
            // slopes ease in gradually instead of jumping up at a hard edge.
            float mtnRaw = clampf((mtnMask - 0.45f) / 0.34f, 0.f, 1.f);
            float mtn = mtnRaw * mtnRaw * (3.f - 2.f * mtnRaw);
            float ridge = mtn > 0.01f ? ridgeF.sample(ix, iz, tx, tz) : 0.5f;
            // Pointy summit profile: ridged (cusp-shaped) crests concentrate
            // height into sharp tips instead of a broad flat plateau.
            float crest = 1.f - std::fabs(clampf(ridge, 0.f, 1.f) * 2.f - 1.f);
            float detCrest = 1.f - std::fabs(clampf(detail, 0.f, 1.f) * 2.f - 1.f);
            float peak = mtn * mtn * crest * (0.45f + 0.55f * detCrest);
            // Uneven rolling ground: stronger mid-frequency detail plus a
            // small high-frequency bump layer keep even lowlands undulating,
            // while larger hills roll higher overall.
            float hBase = 4.9f + broad * 1.9f
                + (detail - 0.5f) * 1.9f + (bump - 0.5f) * 2.9f;
            // Scaled-up mountain ranges: taller summit term and broader
            // foothills so peaks tower much higher over the lowlands.
            float hv = hBase + hill * (17.0f + broad * 4.0f)
                + mtn * (18.0f + ridge * 13.0f) + peak * 58.0f;
            int h = static_cast<int>(hv + 0.5f);
            if (h < waterLevel + 1) h = waterLevel + 1;

            // Resolve regional biome (max-scoring mask above a common noise
            // floor; ties fall back to the classic temperature/moisture mix).
            float ember = emberF.sample(ix, iz, tx, tz);
            float frost = frostF.sample(ix, iz, tx, tz);
            float mire = mireF.sample(ix, iz, tx, tz);
            float biomeFloor = 0.525f;
            int biome = 0; // 0 classic, 1 Ember Wastes, 2 Frozen Reach, 3 Mire
            float biomeBest = biomeFloor;
            if (ember > biomeBest && h < 40) { biome = 1; biomeBest = ember; }
            if (frost > biomeBest) { biome = 2; biomeBest = frost; }
            if (mire > biomeBest && mtn < 0.45f) { biome = 3; biomeBest = mire; }

            float temp = tempF.sample(ix, iz, tx, tz);
            float moist = moistF.sample(ix, iz, tx, tz);
            float lavaCrater = 0.f; // Ember caldera glow (top-block rule)
            bool duneZone = false;  // Classic hot-dry dune band (top = sand)

            if (biome == 1) {
                // Ember Wastes: rugged volcanic benches lifted above the basin.
                float emberStr = clampf((ember - biomeFloor) / 0.06f, 0.f, 1.f);
                float lift = clampf((ember - biomeFloor) / 0.08f, 0.f, 1.f);
                h += static_cast<int>(std::lround(lift * (2.f + bump * 4.f)));
                // Cinder cones: rounded mid-frequency swells with a crater
                // rim; the crater center digs back down and pools lava.
                float cone = coneF.sample(ix, iz, tx, tz);
                float coneUp = smoothstep(clampf((cone - 0.54f) / 0.16f, 0.f, 1.f));
                lavaCrater = smoothstep(clampf((cone - 0.74f) / 0.10f, 0.f, 1.f));
                h += static_cast<int>(std::lround(
                    coneUp * coneUp * (9.f + detail * 7.f) * emberStr));
                h -= static_cast<int>(std::lround(lavaCrater * 11.f * emberStr));
                // Basalt bench terraces: partial quantization into flat
                // volcanic shelves instead of uniform slope.
                float bench = std::floor(h / 5.f) * 5.f;
                h = static_cast<int>(std::lround(
                    h + (bench - h) * 0.5f * emberStr));
            } else if (biome == 2) {
                // Frozen Reach: wind-scoured terraces with slight relief.
                float frostStr = clampf((frost - biomeFloor) / 0.06f, 0.f, 1.f);
                // Sastrugi: long wind-drift ridges along the ridge field
                // (sampled directly — the mountain `ridge` is 0.5 off-range).
                float fRidge = ridgeF.sample(ix, iz, tx, tz);
                float drift = 1.f - std::fabs(clampf(fRidge, 0.f, 1.f) * 2.f - 1.f);
                h += static_cast<int>(std::lround(drift * 3.4f * frostStr));
                // Glacial steps: broad wind-cut shelves.
                float bench = std::floor(h / 4.f) * 4.f;
                h = static_cast<int>(std::lround(
                    h + (bench - h) * 0.45f * frostStr));
                h += static_cast<int>(std::lround((bump - 0.5f) * 2.4f));
            } else if (biome == 3) {
                // Mire: depress the water table into shallow marsh pools.
                float mireStr = clampf((mire - biomeFloor) / 0.06f, 0.f, 1.f);
                float depth = clampf((mire - biomeFloor) / 0.07f, 0.f, 1.f);
                h -= static_cast<int>(std::lround(depth * 3.6f));
                // Bog pools: sharp low-bump dips that sink below the water
                // table and hold standing black water.
                if (bump < 0.42f) {
                    h -= static_cast<int>(std::lround(
                        (0.42f - bump) * 14.f * mireStr));
                }
                // Peat hummocks: dry tussock islands raised out of the pools.
                if (bump > 0.66f) {
                    h += static_cast<int>(std::lround(
                        (bump - 0.66f) * 12.f * mireStr));
                }
                // Peat shelves: gentle partial terracing of the bog floor.
                float bench = std::floor(h / 6.f) * 6.f;
                h = static_cast<int>(std::lround(
                    h + (bench - h) * 0.35f * mireStr));
            }
            if (h < waterLevel + 1 && biome != 3) h = waterLevel + 1;

            // Classic hot-dry lowlands: rolling sand dunes (ripple relief).
            if (biome == 0 && temp > 0.60f && moist < 0.46f &&
                h >= waterLevel + 2 && h <= waterLevel + 9) {
                h += static_cast<int>(std::lround((bump - 0.45f) * 4.0f));
                if (h < waterLevel + 1) h = waterLevel + 1;
                duneZone = true;
            }

            // Carve lake basins in lowland areas (wider mask => real lakes).
            // Ember stays dry (lava lives in its craters); Frozen and Mire
            // get frozen ponds and marsh open water.
            float lakeMask = lakeMaskF.sample(ix, iz, tx, tz);
            float lake = smoothstep(clampf((lakeMask - 0.76f) / 0.05f, 0.f, 1.f));
            if (lake > 0.01f && mtn < 0.45f && hill < 0.55f && biome != 1) {
                int lakeH = static_cast<int>(std::floor(
                    waterLevel - 1.f - lake * 3.5f));
                lakeH = std::max(1, lakeH);
                if (h > lakeH) h = lakeH;
            }

            // Winding stream/river channels follow zero-crossings of a
            // medium-frequency field and always carve below the water table.
            float riverField = riverF.sample(ix, iz, tx, tz);
            float riverBand = 1.f - smoothstep(clampf(
                std::fabs(riverField - 0.5f) / 0.006f, 0.f, 1.f));
            if (riverBand > 0.05f && mtn < 0.68f && h < 46) {
                int riverH = static_cast<int>(std::floor(
                    waterLevel - 1.f - riverBand * 1.6f));
                // Glacial cuts and mire channels run deeper than the
                // classic stream bed.
                if (biome == 2 || biome == 3) riverH -= 1;
                riverH = std::max(1, riverH);
                if (h > riverH) h = riverH;
            }
            if (h < 1) h = 1;
            int maxH = std::min(124, sy - 3 - kBedrockLift);
            if (h > maxH) h = maxH;

            uint8_t top;
            if (biome == 1 && h >= waterLevel) {
                // Ashen flats, dark basalt ridges, glowing caldera pools and
                // magma veins.
                if (lavaCrater > 0.45f) top = kMagma;
                else if (bump > 0.60f && (detail > 0.54f || h < 14)) top = kMagma;
                else if (bump > 0.48f) top = kBasalt;
                else if (detCrest > 0.72f) top = kBasalt;
                else top = kAsh;
            } else if (biome == 2) {
                // Packed frost with glacier-blue ice sheets, frozen ponds
                // and glazed wind-crust on the drift crests.
                if (h < waterLevel) top = kIce;
                else if (bump > 0.56f || (detail > 0.60f && h > waterLevel + 2))
                    top = kIce;
                else if (detCrest > 0.76f) top = kIce;
                else top = kFrost;
            } else if (biome == 3) {
                // Standing water and peat mud in the pools, mossy hummocks
                // and banks above the waterline.
                if (h < waterLevel) top = kMud;
                else if (bump > 0.66f) top = kMoss;
                else top = (bump < 0.54f) ? kMud : kMoss;
            } else if (duneZone) {
                top = kSand;
            } else if (h < waterLevel) {
                top = (h <= 2 || moist < 0.52f) ? kSand : kDirtDark;
            } else if (h >= 48) {
                top = temp < 0.50f ? kSnow : kStone;
            } else if (h >= 32) {
                top = kStone;
            } else if (h >= 20) {
                top = (moist > 0.60f && temp < 0.62f) ? kGrassForest : kStone;
            } else if (h <= waterLevel + 2 && (temp > 0.52f || moist < 0.42f)) {
                top = kSand;
            } else if (temp > 0.65f && moist < 0.45f) {
                top = kSand;
            } else if (moist > 0.55f) {
                top = kGrassForest;
            } else if (moist < 0.36f) {
                top = kGrassLight;
            } else {
                top = kGrass;
            }
            heights[row + x] = static_cast<int16_t>(h);
            tops[row + x] = top;
        }
        if ((z & 15) == 0) {
            terrainGenProgress_.store(
                0.30f + 0.50f * (static_cast<float>(z + 1) / static_cast<float>(sz)),
                std::memory_order_relaxed
            );
        }
    }

    // Phase 3: install into the world under the state lock.
    terrainGenProgress_.store(0.82f, std::memory_order_relaxed);
    // Shift every column up by the bedrock lift: the vacated bottom layers
    // become the fresh stone base (tops keep their pre-shift materials).
    for (size_t i = 0; i < cols; ++i) {
        heights[i] = static_cast<int16_t>(heights[i] + kBedrockLift);
    }
    std::lock_guard<std::mutex> lk(stateMutex_);
    generateTerrainApply(heights.data(), tops.data(), sx, sy, sz, waterLevel + kBedrockLift);
    terrainGenProgress_.store(1.0f, std::memory_order_relaxed);
    terrainGenerating_.store(false, std::memory_order_relaxed);
}

void Simulation::generateTerrainApply(
    const int16_t* heights, const uint8_t* tops,
    int sx, int sy, int sz, int waterLevel) {
    if (world_.sizeX() != sx || world_.sizeY() != sy || world_.sizeZ() != sz) {
        return; // world dimensions changed mid-generation (reset/load)
    }
    world_.buildTerrain(heights, tops, waterLevel);
    terrainGenProgress_.store(0.90f, std::memory_order_relaxed);
    world_.clearAllDirty();
    {
        std::lock_guard<std::mutex> dlk(dirtyMutex_);
        dirtyHead_ = dirtyTail_ = dirtyRingCount_ = 0;
        dirtyPending_.store(0, std::memory_order_relaxed);
    }

    water_.reset();
    // Register generated lake water as inactive cells so it sits still until
    // the player disturbs it.
    int waterCellCap = std::min(WaterSystem::kCapacity, 60000);
    for (int z = 0; z < sz; ++z) {
        size_t row = static_cast<size_t>(z) * sx;
        for (int x = 0; x < sx; ++x) {
            int h = heights[row + x];
            if (h >= waterLevel) continue;
            for (int y = h + 1; y <= waterLevel; ++y) {
                if (water_.cellCount() >= waterCellCap) break;
                water_.addCell(world_.linearIndex(x, y, z), sx, sy, sz);
            }
            if (water_.cellCount() >= waterCellCap) break;
        }
        if (water_.cellCount() >= waterCellCap) break;
    }
    terrainGenProgress_.store(0.96f, std::memory_order_relaxed);
    waterTickAccum_ = 0.f;
    waterFlowSteps_ = 0;
    waterGraceTimer_ = 0.f;
    waterRecheckAccum_ = 0.f;
    waterMovedThisStep_ = false;
    grassHead_ = grassTail_ = grassCount_ = 0;
    anCount_ = 0;
    viCount_ = 0;
    ptCount_ = 0;
    acCount_ = 0;
    reCount_ = 0;
    spCount_ = 0;
    fallingCount_ = 0;
    cfCount_ = 0;
    clCount_ = 0;
    ffCount_ = 0;
    brCount_ = 0;
    spileCount_ = 0;
    barnCount_ = 0;
    houseCount_ = 0;
    deathSerial_ = 0;
    deathCause_ = 0;
    for (int i = 0; i < kMaxStockpiles; ++i) { spileRock_[i] = 0; spileOre_[i] = 0; }
    for (int i = 0; i < kMaxBarns; ++i) { barnRock_[i] = 0; barnOre_[i] = 0; }
    for (int i = 0; i < kMaxVillagers; ++i) {
        viCarryRock_[i] = 0; viCarryOre_[i] = 0; viHouse_[i] = -1; viDeathCause_[i] = 0;
    }
    barnSitePending_ = false;
    barnReservedWood_ = 0;
    barnSiteX_ = barnSiteZ_ = 0;
    barnBuilderId_ = -1;
    communityAccum_ = 0.f;
    mateWeekTicks_ = 0;
    mateCheckedWeek_ = false;
    feastActive_ = false;
    feastClaimId_ = -1;
    watchId_ = -1;
    fenceNext_ = 0;
    fenceDone_ = false;
    processionT_ = 0.f;
    watchBeaconLit_ = false;
    mateCheckCount_ = 0;
    houseScanCooldown_ = 0;
    birthCount_ = 0;
    eggCount_ = 0;
    nextEggId_ = 1;
    grassRegrowCount_ = 0;
    wallClockSeconds_ = 0.f;
    eggsLaidCount_ = 0;
    eggsHatchedCount_ = 0;
    eggsSpoiledCount_ = 0;
    eggsCollectedCount_ = 0;
    eggsStolenCount_ = 0;
    grassToDirtCount_ = 0;
    grassRegrownCount_ = 0;
    predatorFleeCount_ = 0;
    cowMateAttempts_ = 0;
    cowMateSuccess_ = 0;
    cowBirthsCount_ = 0;
    culledCount_ = 0;
    waterDriedCount_ = 0;
    raining_ = false;
    rainTimer_ = 0.f;
    initWeatherCells();
    shoreDirty_ = true;
    lastShoreRebuildTick_ = 0;
    shoreGrid_.clear();
    prevVisV_.count = nextVisV_.count = 0;
    prevVisA_.count = nextVisA_.count = 0;
    nextVillagerId_ = 0;
    nextAnimalId_ = 0;
    nextResourceId_ = 100;

    spawnAmbience();
    spawnGeneratedRocks();
    decorateGeneratedBiomes();
    scatterGroundFlora();
    ambienceSpawned_ = true;
    captureSnapshot();
    terrainRevision_.fetch_add(1, std::memory_order_relaxed);
}

void Simulation::resetLocked(uint64_t seed, int sx, int sy, int sz, int waterLevel) {
    (void)waterLevel;
    world_.resetDimensions(sx, sy, sz);
    world_.resetFlat(kInitialRockLayers, kStoneDark, kStone);
    if (!grassQueue_) grassQueue_.reset(new int32_t[kGrassQueueCap]);
    grassHead_ = grassTail_ = grassCount_ = 0;
    water_.reset();
    seed_ = seed;
    rng_.importState(seed ^ 0xA5A5A5A5ULL);
    tick_ = 0;
    timeOfDay_ = 0.28f;
    xpValue_ = 0;
    levelValue_ = 1;
    nextVillagerId_ = 0;
    nextAnimalId_ = 0;
    nextResourceId_ = 100;
    ambienceSpawned_ = false;
    aiAccumulator_ = 0.f;
    terrainGenerating_.store(false, std::memory_order_relaxed);
    terrainGenProgress_.store(0.f, std::memory_order_relaxed);
    waterTickAccum_ = 0.f;
    waterFlowSteps_ = 0;
    waterGraceTimer_ = 0.f;
    waterRecheckAccum_ = 0.f;
    waterMovedThisStep_ = false;
    alpha_ = 1.f;
    aiTickCounter_ = 0;
    hudVillagers_ = 0;
    hudAnimals_ = 0;
    hudTrees_ = 0;
    hudFood_ = 0.f;
    hudStoredWood_ = 0;
    hudStoredFood_ = 0;
    hudBarns_ = 0;
    hudStockpiles_ = 0;
    activeEntityCount_ = 0;
    hudDirtyMeshed_.store(0, std::memory_order_relaxed);
    hudUploadMs_.store(0.f, std::memory_order_relaxed);

    anCount_ = 0;
    viCount_ = 0;
    ptCount_ = 0;
    acCount_ = 0;
    reCount_ = 0;
    spCount_ = 0;
    fallingCount_ = 0;
    cfCount_ = 0;
    clCount_ = 0;
    ffCount_ = 0;
    brCount_ = 0;
    spileCount_ = 0;
    barnCount_ = 0;
    houseCount_ = 0;
    deathSerial_ = 0;
    deathCause_ = 0;
    for (int i = 0; i < kMaxStockpiles; ++i) { spileRock_[i] = 0; spileOre_[i] = 0; }
    for (int i = 0; i < kMaxBarns; ++i) { barnRock_[i] = 0; barnOre_[i] = 0; }
    for (int i = 0; i < kMaxVillagers; ++i) {
        viCarryRock_[i] = 0; viCarryOre_[i] = 0; viHouse_[i] = -1; viDeathCause_[i] = 0;
    }
    barnSitePending_ = false;
    barnReservedWood_ = 0;
    barnSiteX_ = barnSiteZ_ = 0;
    barnBuilderId_ = -1;
    communityAccum_ = 0.f;
    mateWeekTicks_ = 0;
    mateCheckedWeek_ = false;
    feastActive_ = false;
    feastClaimId_ = -1;
    watchId_ = -1;
    fenceNext_ = 0;
    fenceDone_ = false;
    processionT_ = 0.f;
    watchBeaconLit_ = false;
    mateCheckCount_ = 0;
    houseScanCooldown_ = 0;
    birthCount_ = 0;
    eggCount_ = 0;
    nextEggId_ = 1;
    grassRegrowCount_ = 0;
    wallClockSeconds_ = 0.f;
    eggsLaidCount_ = 0;
    eggsHatchedCount_ = 0;
    eggsSpoiledCount_ = 0;
    eggsCollectedCount_ = 0;
    eggsStolenCount_ = 0;
    grassToDirtCount_ = 0;
    grassRegrownCount_ = 0;
    predatorFleeCount_ = 0;
    cowMateAttempts_ = 0;
    cowMateSuccess_ = 0;
    cowBirthsCount_ = 0;
    culledCount_ = 0;
    waterDriedCount_ = 0;
    raining_ = false;
    rainTimer_ = 0.f;
    initWeatherCells();
    shoreDirty_ = true;
    lastShoreRebuildTick_ = 0;
    shoreBits_.reset();
    prevVisV_.count = 0;
    nextVisV_.count = 0;
    prevVisA_.count = 0;
    nextVisA_.count = 0;
    {
        std::lock_guard<std::mutex> clk(cmdMutex_);
        cmdHead_ = cmdTail_ = 0;
    }

    predatorGrid_.configure(sx, sz);
    herbivoreGrid_.configure(sx, sz);
    threatGrid_.configure(sx, sz);
    foodGrid_.configure(sx, sz);
    treeGrid_.configure(sx, sz);
    shoreGrid_.configure(sx, sz);
    barnFreeGrid_.configure(sx, sz);
    stockpileFreeGrid_.configure(sx, sz);
    storageFoodGrid_.configure(sx, sz);
    if (!chickenGrid_) chickenGrid_.reset(new SpatialGrid(48.f));
    if (!cowGrid_) cowGrid_.reset(new SpatialGrid(64.f));
    if (!pigGrid_) pigGrid_.reset(new SpatialGrid(56.f));
    if (!duckGrid_) duckGrid_.reset(new SpatialGrid(52.f));
    if (!goatGrid_) goatGrid_.reset(new SpatialGrid(56.f));
    if (!eggGrid_) eggGrid_.reset(new SpatialGrid(48.f));
    chickenGrid_->configure(sx, sz, 48.f);
    cowGrid_->configure(sx, sz, 64.f);
    pigGrid_->configure(sx, sz, 56.f);
    duckGrid_->configure(sx, sz, 52.f);
    goatGrid_->configure(sx, sz, 56.f);
    eggGrid_->configure(sx, sz, 48.f);
    for (int k = 0; k < ANIMAL_KIND_COUNT; ++k) {
        herdCX_[k] = 0.f;
        herdCZ_[k] = 0.f;
        herdCount_[k] = 0;
    }

    {
        std::lock_guard<std::mutex> lk(dirtyMutex_);
        dirtyHead_ = dirtyTail_ = dirtyRingCount_ = 0;
        dirtyPending_.store(0, std::memory_order_relaxed);
    }
    // Renderer full-rebuilds on reset; drop any leftover dirty chunks.
    world_.clearAllDirty();

    spawnAmbience();
    ambienceSpawned_ = true;
    updateDayTint(timeOfDay_);
    captureSnapshot();
    publishFrame();
}

void Simulation::reset(uint64_t seed, int sizeX, int sizeY, int sizeZ, int waterLevel) {
    std::lock_guard<std::mutex> lk(stateMutex_);
    resetLocked(seed, sizeX, sizeY, sizeZ, waterLevel);
    flushDirty();
}

void Simulation::setPaused(bool p) { paused_.store(p, std::memory_order_relaxed); }
void Simulation::setSimSpeed(float s) { simSpeed_.store(s, std::memory_order_relaxed); }
void Simulation::setTickHz(float hz) {
    tickHz_.store(clampf(hz, 5.f, 15.f), std::memory_order_relaxed);
}
void Simulation::setWaterQuality(int q) {
    if (q < 0) q = 0;
    if (q > 2) q = 2;
    waterQuality_.store(q, std::memory_order_relaxed);
}

void Simulation::setActivityActive(bool active) {
    activityActive_.store(active, std::memory_order_relaxed);
}

void Simulation::resetProfile() {
    std::lock_guard<std::mutex> lk(stateMutex_);
    profTickCount_ = 0;
    profTickNsSum_ = 0.0;
    profTickNsMax_ = 0.0;
    profAiNsSum_ = 0.0;
    profWaterNsSum_ = 0.0;
}

void Simulation::setBlockImmediate(int x, int y, int z, int id) {
    if (id < 0 || id > 255) return;
    std::lock_guard<std::mutex> lk(stateMutex_);
    world_.setBlockId(x, y, z, static_cast<uint8_t>(id));
}

void Simulation::enqueueSpawnElement(int element, float x, float z, float groundY,
                                     float spread, int brush) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_SPAWN_ELEMENT;
    c.a = x; c.b = z; c.c = groundY; c.d = spread;
    c.i0 = element; c.i1 = brush; c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueuePlaceObject(int element, float x, float z, float groundY,
                                    int animalKindOrd) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_PLACE_OBJECT;
    c.a = x; c.b = z; c.c = groundY; c.d = 0.f;
    c.i0 = element; c.i1 = animalKindOrd; c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueTerrainTool(int tool, float worldX, float worldZ, int brush) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_TERRAIN_TOOL;
    c.a = worldX; c.b = worldZ; c.c = 0.f; c.d = 0.f;
    c.i0 = tool; c.i1 = brush; c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueInteract(float worldX, float worldZ) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_INTERACT;
    c.a = worldX; c.b = worldZ; c.c = 0.f; c.d = 0.f;
    c.i0 = 0; c.i1 = 0; c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueSkip(bool day) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = day ? CMD_SKIP_DAY : CMD_SKIP_NIGHT;
    c.a = c.b = c.c = c.d = 0.f;
    c.i0 = c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueGenerateTerrain() {
    // Coalesced flag consumed by advance()/drainCommands() outside the state
    // lock so the long noise pass never stalls frame polling.
    generateRequested_.store(true, std::memory_order_release);
}

void Simulation::enqueueGodFood(float worldX, float worldZ) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_GOD_FOOD;
    c.a = worldX; c.b = worldZ; c.c = 0.f; c.d = 0.f;
    c.i0 = c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueCull(float worldX, float worldZ, float radius) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_GOD_CULL;
    c.a = worldX; c.b = worldZ; c.c = radius; c.d = 0.f;
    c.i0 = c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueDryWater(float worldX, float worldZ, float radius) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_GOD_DRY_WATER;
    c.a = worldX; c.b = worldZ; c.c = radius; c.d = 0.f;
    c.i0 = c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueWeather(bool rain, float durationSeconds) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_GOD_WEATHER;
    c.a = c.b = c.c = 0.f;
    c.d = durationSeconds;
    c.i0 = rain ? 1 : 0; c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::enqueueSummonStorm(float worldX, float worldZ) {
    std::lock_guard<std::mutex> lk(cmdMutex_);
    int next = (cmdTail_ + 1) % 512;
    if (next == cmdHead_) return;
    Command& c = cmds_[cmdTail_];
    c.type = CMD_SUMMON_STORM;
    c.a = worldX; c.b = worldZ; c.c = 0.f; c.d = 0.f;
    c.i0 = c.i1 = c.i2 = 0;
    cmdTail_ = next;
}

void Simulation::processCommands() {
    while (true) {
        Command c;
        {
            std::lock_guard<std::mutex> clk(cmdMutex_);
            if (cmdHead_ == cmdTail_) break;
            c = cmds_[cmdHead_];
            cmdHead_ = (cmdHead_ + 1) % 512;
        }
        switch (c.type) {
            case CMD_SPAWN_ELEMENT: {
                int element = c.i0;
                if (element != SAND && element != DIRT && element != WATER_ELEM &&
                    element != GRASS_ELEM && element != ASH_ELEM &&
                    element != SNOW_ELEM && element != MUD_ELEM) break;
                if (ptCount_ >= kMaxParticles) break;
                int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
                float spread = c.d;
                float px = clampf(c.a + (rng_.nextFloat() - 0.5f) * 2.f * spread, 1.f, sx - 2.f);
                float pz = clampf(c.b + (rng_.nextFloat() - 0.5f) * 2.f * spread, 1.f, sz - 2.f);
                float baseY = std::max(c.c + 8.f, static_cast<float>(sy - 7));
                float py = std::min(baseY + rng_.nextFloat() * 2.f, static_cast<float>(sy - 1));
                int brush = c.i1;
                if (brush < 1) brush = 1;
                if (brush > 10) brush = 10;
                int i = ptCount_++;
                ptX_[i] = px; ptY_[i] = py; ptZ_[i] = pz; ptVy_[i] = 0.f;
                ptKind_[i] = element; ptBrush_[i] = brush;
                break;
            }
            case CMD_PLACE_OBJECT: {
                int element = c.i0;
                int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
                int ix = static_cast<int>(std::floor(c.a));
                int iz = static_cast<int>(std::floor(c.b));
                if (ix < 2) ix = 2;
                if (ix > sx - 3) ix = sx - 3;
                if (iz < 2) iz = 2;
                if (iz > sz - 3) iz = sz - 3;
                if (element == SAPLING) {
                    int baseY = std::max(1, world_.surfaceY(ix, iz) + 1);
                    while (baseY < sy - 40 && !world_.isAir(ix, baseY, iz)) ++baseY;
                    if (baseY >= sy - 40) break;
                    int style = rng_.nextInt(4);
                    placeSaplingStage(ix, iz, baseY, style, 0);
                    spreadGrass(ix, iz, 8.f);
                    int headroom = sy - 1 - baseY - 14;
                    int cap = std::max(3, headroom);
                    int trunkH = std::min(treeTrunkHeight(style, 0), cap);
                    if (reCount_ < kMaxResources && spCount_ < kMaxSaplings) {
                        int ri = reCount_++;
                        reId_[ri] = nextResourceId_++;
                        reKind_[ri] = TREE;
                        reX_[ri] = static_cast<float>(ix);
                        reY_[ri] = static_cast<float>(baseY);
                        reZ_[ri] = static_cast<float>(iz);
                        reAmount_[ri] = static_cast<float>(trunkH);
                        reAlive_[ri] = 1;
                        int si = spCount_++;
                        spX_[si] = ix; spZ_[si] = iz; spBaseY_[si] = baseY;
                        spStyle_[si] = style; spStage_[si] = 0;
                        spAge_[si] = 0.f; spAcornTimer_[si] = 0.f;
                        spNode_[si] = ri;
                    }
                    awardXp(20);
                } else if (element == ANIMAL_ELEM) {
                    int kind = c.i1;
                    // Every real kind is placeable (dragons and the farm
                    // additions live past EGG); EGG is snapshot-only and an
                    // out-of-range id falls back to a random fauna kind.
                    if (kind < 0 || kind >= ANIMAL_KIND_COUNT || kind == EGG) {
                        kind = rng_.nextInt(EGG);
                    }
                    if (kind == CHICKEN && livingKindCount(CHICKEN) >= kMaxChickens) break;
                    int id = nextAnimalId_++;
                    int by = std::max(1, world_.surfaceY(ix, iz) + 1);
                    while (by < sy - 12 && !world_.isAir(ix, by, iz)) ++by;
                    spreadGrass(ix, iz, 15.f);
                    scatterMeadowTufts(ix, iz, by, 15.f);
                    addAnimal(id, kind, ix + 0.5f, iz + 0.5f, static_cast<float>(by));
                    awardXp(25);
                } else if (element == HUMAN) {
                    if (livingVillagerCount() >= kMaxHumans) break;
                    int id = nextVillagerId_++;
                    int by = std::max(1, world_.surfaceY(ix, iz) + 1);
                    while (by < sy - 12 && !world_.isAir(ix, by, iz)) ++by;
                    placeHumanCamp(ix, iz, by);
                    addVillager(id, ix + 0.5f, iz + 0.5f, static_cast<float>(by));
                    awardXp(30);
                }
                break;
            }
            case CMD_TERRAIN_TOOL:
                applyTerrainTool(c.i0, c.a, c.b, c.i1);
                break;
            case CMD_INTERACT: {
                float wx = c.a, wz = c.b;
                float bestD = 2.2f * kObjectRangeScale;
                int bestVi = -1;
                for (int i = 0; i < viCount_; ++i) {
                    if (viHealth_[i] <= 0.f) continue;
                    float d = dist2(viX_[i], viZ_[i], wx, wz);
                    if (d < bestD * bestD) {
                        bestD = std::sqrt(d);
                        bestVi = i;
                    }
                }
                if (bestVi >= 0) {
                    viTargetX_[bestVi] += (wx - viX_[bestVi]) * 0.35f;
                    viTargetZ_[bestVi] += (wz - viZ_[bestVi]) * 0.35f;
                    break;
                }
                float bestAD = 2.2f * kObjectRangeScale;
                int bestAn = -1;
                for (int i = 0; i < anCount_; ++i) {
                    if (anHealth_[i] <= 0.f) continue;
                    float d = dist2(anX_[i], anZ_[i], wx, wz);
                    if (d < bestAD * bestAD) {
                        bestAD = std::sqrt(d);
                        bestAn = i;
                    }
                }
                if (bestAn >= 0) {
                    anTargetX_[bestAn] += (wx - anX_[bestAn]) * 0.4f;
                    anTargetZ_[bestAn] += (wz - anZ_[bestAn]) * 0.4f;
                    break;
                }
                int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
                int x = static_cast<int>(wx);
                int z = static_cast<int>(wz);
                if (x < 1) x = 1;
                if (x > sx - 1 - kObjectSize) x = sx - 1 - kObjectSize;
                if (z < 1) z = 1;
                if (z > sz - 1 - kObjectSize) z = sz - 1 - kObjectSize;
                int y = static_cast<int>(world_.walkSurfaceY(x, z));
                if (y >= 0 && y < sy && world_.isAir(x, y, z)) {
                    placeCluster(x, y, z, kBerry);
                    if (reCount_ < kMaxResources) {
                        int ri = reCount_++;
                        reId_[ri] = 90000 + static_cast<int>(tick_);
                        reKind_[ri] = BERRY;
                        reX_[ri] = static_cast<float>(x);
                        reY_[ri] = static_cast<float>(y);
                        reZ_[ri] = static_cast<float>(z);
                        reAmount_[ri] = 1.f;
                        reAlive_[ri] = 1;
                    }
                }
                break;
            }
            case CMD_SKIP_DAY:
                timeOfDay_ = 0.5f;
                updateDayTint(timeOfDay_);
                break;
            case CMD_SKIP_NIGHT:
                timeOfDay_ = 0.f;
                updateDayTint(timeOfDay_);
                break;
            case CMD_GOD_FOOD: {
                // Drop a small ring of berry clusters; foodGrid picks them up
                // on the next spatial rebuild so hungry chickens/cows seek them.
                int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
                static constexpr int kOff[5][2] = {{0, 0}, {7, 0}, {-7, 0}, {0, 7}, {0, -7}};
                for (int k = 0; k < 5; ++k) {
                    int x = static_cast<int>(c.a) + kOff[k][0];
                    int z = static_cast<int>(c.b) + kOff[k][1];
                    x = std::max(1, std::min(sx - 1 - kObjectSize, x));
                    z = std::max(1, std::min(sz - 1 - kObjectSize, z));
                    int y = static_cast<int>(world_.walkSurfaceY(x, z));
                    if (y < 0 || y >= sy - 2 || !world_.isAir(x, y, z)) continue;
                    placeCluster(x, y, z, kBerry);
                    if (reCount_ < kMaxResources) {
                        int ri = reCount_++;
                        reId_[ri] = nextResourceId_++;
                        reKind_[ri] = BERRY;
                        reX_[ri] = static_cast<float>(x);
                        reY_[ri] = static_cast<float>(y);
                        reZ_[ri] = static_cast<float>(z);
                        reAmount_[ri] = 3.f;
                        reAlive_[ri] = 1;
                    }
                }
                break;
            }
            case CMD_GOD_CULL: {
                float rad = std::max(1.f, c.c);
                float r2 = rad * rad;
                for (int i = 0; i < anCount_; ++i) {
                    if (anHealth_[i] <= 0.f) continue;
                    if (dist2(anX_[i], anZ_[i], c.a, c.b) <= r2) {
                        anHealth_[i] = 0.f;
                        ++culledCount_;
                    }
                }
                break;
            }
            case CMD_GOD_DRY_WATER: {
                float rad = std::max(1.f, c.c);
                float r2 = rad * rad;
                int i = 0;
                while (i < water_.cellCount()) {
                    int wx = water_.cellX(i), wy = water_.cellY(i), wz = water_.cellZ(i);
                    if (dist2(static_cast<float>(wx), static_cast<float>(wz), c.a, c.b) > r2) {
                        ++i;
                        continue;
                    }
                    int idx = water_.cellIndex(i);
                    water_.removeIndex(idx);
                    world_.setBlockId(wx, wy, wz, kAir);
                    wakeWaterAround(wx, wy, wz);
                    ++waterDriedCount_;
                    // swap-remove moved another cell into slot i; re-check it.
                }
                shoreDirty_ = true;
                {
                    std::lock_guard<std::mutex> dlk(dirtyMutex_);
                    dirtyPending_.store(dirtyRingCount_, std::memory_order_relaxed);
                }
                break;
            }
            case CMD_GOD_WEATHER: {
                raining_ = c.i0 != 0;
                rainTimer_ = raining_ ? std::max(1.f, c.d) : 0.f;
                break;
            }
            case CMD_SUMMON_STORM: {
                // Park the least-busy weather cell on the summoned spot,
                // start its rain immediately, and bank a wide cloud deck
                // overhead (spawn a small flock when the sky is empty so the
                // tap always reads as weather arriving).
                const float sxw = static_cast<float>(world_.sizeX());
                const float szw = static_cast<float>(world_.sizeZ());
                const float wx = clampf(c.a, 48.f, sxw - 48.f);
                const float wz = clampf(c.b, 48.f, szw - 48.f);
                int cell = 0;
                float best = 3.4e38f;
                for (int k = 0; k < kMaxStormCells; ++k) {
                    float score = wcRainT_[k] * 2.f + wcMoist_[k];
                    if (score < best) { best = score; cell = k; }
                }
                wcX_[cell] = wx;
                wcZ_[cell] = wz;
                wcAng_[cell] = wxRng_.range(0.f, 6.2831855f);
                wcMoist_[cell] = 0.55f;
                wcRainT_[cell] = std::max(wcRainT_[cell], 22.f + wxRng_.range(0.f, 12.f));
                // Yank the nearest clouds onto this bank (halfway there so the
                // grouping reads immediately). Cap the yank so we do not strip
                // the rest of the map of cover.
                int yanked = 0;
                for (int n = 0; n < 10 && clCount_ > 0 && yanked < 8; ++n) {
                    int bestI = -1;
                    float bestD = 3.4e38f;
                    for (int i = 0; i < clCount_; ++i) {
                        float d = dist2(clX_[i], clZ_[i], wx, wz);
                        if (d < bestD && clCell_[i] != cell) { bestD = d; bestI = i; }
                    }
                    if (bestI < 0) break;
                    clCell_[bestI] = static_cast<uint8_t>(cell);
                    clX_[bestI] += (wx - clX_[bestI]) * 0.6f;
                    clZ_[bestI] += (wz - clZ_[bestI]) * 0.6f;
                    ++yanked;
                }
                // Always top the bank up with a wide deck of fresh clouds —
                // the tap is meant to *become* weather, not just grey one puff.
                const float span = std::max(sxw, szw);
                int want = std::min(10, kMaxClouds - clCount_);
                for (int n = 0; n < want; ++n) {
                    int i = clCount_++;
                    float j = wxRng_.range(0.f, 6.2831855f);
                    // Wide ring so rain covers a larger footprint, with a few
                    // tight cores mixed in.
                    float r = (n < 3) ? wxRng_.range(10.f, 36.f)
                                      : wxRng_.range(40.f, 110.f);
                    clX_[i] = wx + std::cos(j) * r;
                    clZ_[i] = wz + std::sin(j) * r;
                    clY_[i] = span * (0.085f + wxRng_.range(0.f, 0.055f));
                    // Varied mass: some fat cauliflower, some thin wisps.
                    clScale_[i] = span * wxRng_.range(0.028f, 0.058f);
                    clSpeed_[i] = wxRng_.range(2.5f, 5.f);
                    clSeed_[i] = wxRng_.range(0.f, 100.f);
                    clCell_[i] = static_cast<uint8_t>(cell);
                    clDark_[i] = 0.25f;
                }
                break;
            }
            default:
                break;
        }
    }
}

void Simulation::advance(float dt) {
    if (generateRequested_.exchange(false, std::memory_order_acq_rel)) {
        generateTerrainInternal();
    }
    std::lock_guard<std::mutex> lk(stateMutex_);
    advanceLocked(dt);
}

void Simulation::advanceLocked(float dt) {
    processCommands();
    float d = clampf(dt, 0.f, 0.05f);
    updateElementPhysics(d);
    if (paused_.load(std::memory_order_relaxed)) {
        alpha_ = 1.f;
        captureSnapshot();
        flushDirty();
        publishFrame();
        return;
    }
    // Wall-clock timer seconds advance with real frame dt, NOT simSpeed, so
    // the 5-minute egg timer and 30-minute cow breeding cooldown stay
    // real-time even at 5x simulation speed.
    wallClockSeconds_ += d;
    float scaled = clampf(d * simSpeed_.load(std::memory_order_relaxed), 0.f, 0.1f);
    float hz = clampf(tickHz_.load(std::memory_order_relaxed), 5.f, 15.f);
    float step = 1.f / hz;
    aiAccumulator_ += scaled;
    float maxBacklog = step * 2.f;
    if (aiAccumulator_ > maxBacklog) aiAccumulator_ = maxBacklog;
    int guard = 0;
    while (aiAccumulator_ >= step && guard < 2) {
        tickOnce(step);
        aiAccumulator_ -= step;
        ++guard;
    }
    alpha_ = clampf(aiAccumulator_ / step, 0.f, 1.f);
    flushDirty();
    publishFrame();
}

void Simulation::updateElementPhysics(float dt) {
    if (dt > 0.f && ptCount_ > 0) {
        int i = 0;
        while (i < ptCount_) {
            const int kind0 = ptKind_[i];
            ptVy_[i] -= kElementGravity * dt;
            // Rain falls at a steady readable pace instead of the heavy
            // element terminal velocity — it must read as weather, not shot.
            const float terminal = kind0 == kVisualRainKind ? -55.f : -140.f;
            if (ptVy_[i] < terminal) ptVy_[i] = terminal;
            ptY_[i] += ptVy_[i] * dt;
            int ix = static_cast<int>(std::floor(ptX_[i]));
            int iz = static_cast<int>(std::floor(ptZ_[i]));
            int sx = world_.sizeX(), sz = world_.sizeZ();
            if (ix < 0 || ix >= sx || iz < 0 || iz >= sz) {
                if (ptY_[i] < 0.f) {
                    --ptCount_;
                    if (i < ptCount_) {
                        ptX_[i] = ptX_[ptCount_]; ptY_[i] = ptY_[ptCount_];
                        ptZ_[i] = ptZ_[ptCount_]; ptVy_[i] = ptVy_[ptCount_];
                        ptKind_[i] = ptKind_[ptCount_]; ptBrush_[i] = ptBrush_[ptCount_];
                    }
                } else {
                    ++i;
                }
                continue;
            }
            int top = world_.surfaceY(ix, iz);
            float groundTop = static_cast<float>(top + 1);
            if (ptY_[i] <= groundTop + 0.5f) {
                int kind = ptKind_[i];
                int brush = ptBrush_[i];
                --ptCount_;
                if (i < ptCount_) {
                    ptX_[i] = ptX_[ptCount_]; ptY_[i] = ptY_[ptCount_];
                    ptZ_[i] = ptZ_[ptCount_]; ptVy_[i] = ptVy_[ptCount_];
                    ptKind_[i] = ptKind_[ptCount_]; ptBrush_[i] = ptBrush_[ptCount_];
                }
                // Rain / lightning streaks are visual-only: they die on
                // impact instead of depositing element blocks.
                if (kind == kVisualRainKind) continue;
                depositElement(kind, ix, iz, top, brush);
            } else {
                ++i;
            }
        }
    }
    if (!paused_.load(std::memory_order_relaxed) && dt > 0.f && acCount_ > 0) {
        updateAcorns(dt);
    }

    // Fixed-rate water flow tick, decoupled from the render/AI rate.
    bool hasWater = water_.cellCount() > 0;
    bool waterBusy = water_.activeCount() > 0 || waterGraceTimer_ > 0.f;
    if (hasWater && waterBusy) {
        WaterQualityInfo q = waterQualityInfo(waterQuality_.load(std::memory_order_relaxed));
        float period = 1.f / q.tickHz;
        waterTickAccum_ += dt;
        if (waterTickAccum_ > period * 2.f) waterTickAccum_ = period;
        if (waterTickAccum_ >= period) {
            waterTickAccum_ -= period;
            if (water_.activeCount() == 0 && waterGraceTimer_ > 0.f) {
                waterRecheckAccum_ += period;
                if (waterRecheckAccum_ >= kWaterRecheckInterval) {
                    waterRecheckAccum_ = 0.f;
                    water_.wakeAll();
                }
            }
            if (water_.activeCount() > 0) {
                waterMovedThisStep_ = false;
                auto t0 = std::chrono::steady_clock::now();
                stepWaterFlow(q.flowBudget);
                auto t1 = std::chrono::steady_clock::now();
                profWaterNsSum_ += std::chrono::duration<double, std::nano>(t1 - t0).count();
                if (waterMovedThisStep_) {
                    waterGraceTimer_ = kWaterSettleGraceSeconds;
                    waterRecheckAccum_ = 0.f;
                }
            }
            waterGraceTimer_ = std::max(0.f, waterGraceTimer_ - period);
        }
    } else {
        waterTickAccum_ = 0.f;
        if (water_.cellCount() == 0) {
            waterGraceTimer_ = 0.f;
            waterRecheckAccum_ = 0.f;
        }
    }
}

void Simulation::depositElement(int kind, int ix, int iz, int top, int brush) {
    int y = std::max(1, top + 1);
    int sy = world_.sizeY();
    if (y >= sy - 1) return;
    int b = std::max(1, std::min(10, brush));
    awardXp(1 + b / 4);
    if (kind == SAND) {
        // Broad, thin splat instead of a tall dune: wide radius, 1-2 layers.
        stampMound(ix, iz, 6.0f + b * 1.15f, 0.10f, kSand);
    } else if (kind == DIRT) {
        // Flat earth pad that spreads over the surrounding terrain.
        stampMound(ix, iz, 6.5f + b * 1.25f, 0.08f, kDirt);
    } else if (kind == GRASS_ELEM) {
        // Flat green pad that seeds the 50% dirt-spread frontier.
        stampMound(ix, iz, 6.0f + b * 1.15f, 0.09f, kGrass);
    } else if (kind == WATER_ELEM) {
        float radius = 2.5f + b * 0.45f;
        int height = std::max(2, static_cast<int>(2 + b * 0.8f));
        stampWater(ix, iz, y, radius, height);
    } else if (kind == ASH_ELEM) {
        // Ember Wastes element: wide ash fan with a glowing magma core.
        stampMound(ix, iz, 6.0f + b * 1.15f, 0.10f, kAsh);
        stampMound(ix, iz, 1.8f + b * 0.32f, 0.12f, kMagma);
    } else if (kind == SNOW_ELEM) {
        // Frozen Reach element: crisp frost drift with an ice heart.
        stampMound(ix, iz, 6.0f + b * 1.15f, 0.10f, kFrost);
        stampMound(ix, iz, 1.9f + b * 0.34f, 0.14f, kIce);
    } else if (kind == MUD_ELEM) {
        // Mire element: wet mud splat topped with a mossy bank.
        stampMound(ix, iz, 6.0f + b * 1.15f, 0.09f, kMud);
        stampMound(ix, iz, 1.8f + b * 0.30f, 0.10f, kMoss);
    }
}

void Simulation::stampMound(int cx, int cz, float radius, float slope, uint8_t type) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    float r = std::max(1.f, radius);
    float r2 = r * r;
    int lim = static_cast<int>(std::ceil(r));
    int minX = std::max(1, cx - lim);
    int maxX = std::min(sx - 2, cx + lim);
    int minZ = std::max(1, cz - lim);
    int maxZ = std::min(sz - 2, cz + lim);
    for (int z = minZ; z <= maxZ; ++z) {
        int dz = z - cz;
        for (int x = minX; x <= maxX; ++x) {
            int dx = x - cx;
            float d2 = static_cast<float>(dx * dx + dz * dz);
            if (d2 > r2) continue;
            float edge = r - std::sqrt(d2);
            if (edge < 0.f) continue;
            int h = 1 + static_cast<int>(edge * slope);
            if (h > 3) h = 3;
            if (h <= 0) continue;
            int y = std::max(1, world_.surfaceY(x, z) + 1);
            for (int dy = 0; dy < h; ++dy) {
                if (y >= sy - 1) break;
                uint8_t cell = world_.getBlockId(x, y, z);
                if (cell == kAir || isLiquid(cell)) {
                    if (isLiquid(cell)) {
                        water_.removeIndex(world_.linearIndex(x, y, z));
                        waterGraceTimer_ = kWaterSettleGraceSeconds;
                        waterRecheckAccum_ = 0.f;
                    }
                    world_.setBlockId(x, y, z, type);
                    if (type == kGrass) enqueueGrassCell(x, y, z);
                    wakeWaterAround(x, y, z);
                    ++y;
                } else {
                    break;
                }
            }
        }
    }
}

void Simulation::stampWater(int cx, int cz, int topY, float radius, int height) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    float r = std::max(1.f, radius);
    float r2 = r * r;
    int lim = static_cast<int>(std::ceil(r));
    int minX = std::max(1, cx - lim);
    int maxX = std::min(sx - 2, cx + lim);
    int minZ = std::max(1, cz - lim);
    int maxZ = std::min(sz - 2, cz + lim);
    int qMax = waterQualityInfo(waterQuality_.load(std::memory_order_relaxed)).maxCells;
    int maxCells = std::min(60000, std::max(qMax, water_.cellCount() + 2048));
    bool placedAny = false;
    for (int z = minZ; z <= maxZ; ++z) {
        int dz = z - cz;
        for (int x = minX; x <= maxX; ++x) {
            int dx = x - cx;
            if (static_cast<float>(dx * dx + dz * dz) > r2) continue;
            int surf = std::max(1, world_.surfaceY(x, z) + 1);
            int y = std::max(surf, topY);
            while (y < sy - 1 && world_.getBlockId(x, y, z) == kWater) ++y;
            int placed = 0;
            while (placed < height && y < sy - 1) {
                if (water_.cellCount() >= maxCells) {
                    if (placedAny) {
                        waterGraceTimer_ = kWaterSettleGraceSeconds;
                        waterRecheckAccum_ = 0.f;
                    }
                    return;
                }
                uint8_t cell = world_.getBlockId(x, y, z);
                if (cell == kAir) {
                    world_.setBlockId(x, y, z, kWater);
                    int idx = world_.linearIndex(x, y, z);
                    water_.addCell(idx, sx, sy, sz);
                    water_.wakeCell(idx);
                    placedAny = true;
                    ++placed;
                    ++y;
                } else if (cell == kWater) {
                    ++y;
                } else {
                    break;
                }
            }
        }
    }
    if (placedAny) {
        waterGraceTimer_ = kWaterSettleGraceSeconds;
        waterRecheckAccum_ = 0.f;
        shoreDirty_ = true;
    }
}

void Simulation::spreadGrass(int cx, int cz, float radius) {
    int sx = world_.sizeX(), sz = world_.sizeZ();
    float r = std::max(1.f, radius);
    float r2 = r * r;
    int lim = static_cast<int>(std::ceil(r));
    int minX = std::max(1, cx - lim);
    int maxX = std::min(sx - 2, cx + lim);
    int minZ = std::max(1, cz - lim);
    int maxZ = std::min(sz - 2, cz + lim);
    for (int z = minZ; z <= maxZ; ++z) {
        int dz = z - cz;
        for (int x = minX; x <= maxX; ++x) {
            int dx = x - cx;
            if (static_cast<float>(dx * dx + dz * dz) > r2) continue;
            int top = world_.surfaceY(x, z);
            if (top < 1 || top >= world_.sizeY() - 1) continue;
            uint8_t b = world_.getBlockId(x, top, z);
            if (b == kDirt || b == kDirtDark || b == kSand || b == kStone || b == kStoneDark) {
                if (world_.setBlockId(x, top, z, kGrass)) enqueueGrassCell(x, top, z);
            }
        }
    }
}

void Simulation::scatterMeadowTufts(int cx, int cz, int baseY, float radius) {
    (void)baseY;
    int sx = world_.sizeX(), sz = world_.sizeZ();
    for (int k = 0; k < 10; ++k) {
        float ang = rng_.nextFloat() * 6.2831855f;
        float dist = rng_.nextFloat() * radius;
        int x = static_cast<int>(cx + std::cos(ang) * dist);
        int z = static_cast<int>(cz + std::sin(ang) * dist);
        if (x < 1 || x >= sx - 1 || z < 1 || z >= sz - 1) continue;
        int y = std::max(1, world_.surfaceY(x, z) + 1);
        if (y >= world_.sizeY() - 1 || !world_.isAir(x, y, z)) continue;
        if (world_.getBlockId(x, y - 1, z) != kGrass) continue;
        // Weighted meadow mix: grass, flowers, clover, the odd fern.
        float r = rng_.nextFloat();
        uint8_t type;
        if (r < 0.28f) type = kTallGrass;
        else if (r < 0.42f) type = kFlower;
        else if (r < 0.50f) type = kFlowerYellow;
        else if (r < 0.56f) type = kFlowerBlue;
        else if (r < 0.66f) type = kClover;
        else if (r < 0.72f) type = kFern;
        else if (r < 0.78f) type = kLavender;
        else if (r < 0.84f) type = kMushroom;
        else if (r < 0.90f) type = kSunflower;
        else type = kTallGrass;
        world_.setBlockId(x, y, z, type);
    }
}

/**
 * One-shot world-gen pass that dusts classic-biome soil with the full
 * ground-flora set (flowers, bushes, ferns, mushrooms, lavender, clover,
 * sunflowers; cattails hug the shoreline). Density scales with map area
 * so large islands stay lush without drowning the mesh budget.
 */
void Simulation::scatterGroundFlora() {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    if (sx < 64 || sz < 64) return;
    // ~1 plant per 550 columns, capped for mesh cost on huge maps.
    int want = std::min(14000, std::max(400, (sx * sz) / 550));
    int placed = 0;
    int attempts = 0;
    int maxAttempts = want * 6;
    while (placed < want && attempts < maxAttempts) {
        ++attempts;
        int x = 6 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sx - 12));
        int z = 6 + static_cast<int>(rng_.nextFloat() * static_cast<float>(sz - 12));
        int top = world_.surfaceY(x, z);
        if (top < 3 || top >= sy - 8) continue;
        uint8_t ground = world_.getBlockId(x, top, z);
        // Only classic grassy soil — biome props handle ash/frost/mire.
        if (!isGrass(ground) && ground != kDirt && ground != kMoss) continue;
        int y = top + 1;
        if (y >= sy - 1 || !world_.isAir(x, y, z)) continue;

        // Shoreline probe for cattails / reeds.
        bool nearWater = false;
        for (int d = 1; d <= 3 && !nearWater; ++d) {
            if (world_.getBlockId(x + d, top, z) == kWater ||
                world_.getBlockId(x - d, top, z) == kWater ||
                world_.getBlockId(x, top, z + d) == kWater ||
                world_.getBlockId(x, top, z - d) == kWater) {
                nearWater = true;
            }
        }

        float r = rng_.nextFloat();
        uint8_t type;
        if (nearWater && r < 0.55f) {
            type = (r < 0.35f) ? kCattail : kReed;
        } else if (r < 0.14f) {
            type = kTallGrass;
        } else if (r < 0.24f) {
            type = kFlower;
        } else if (r < 0.31f) {
            type = kFlowerYellow;
        } else if (r < 0.37f) {
            type = kFlowerBlue;
        } else if (r < 0.46f) {
            type = kClover;
        } else if (r < 0.56f) {
            type = kFern;
        } else if (r < 0.64f) {
            type = kLavender;
        } else if (r < 0.72f) {
            type = kMushroom;
        } else if (r < 0.80f) {
            type = kLeavesBush;
        } else if (r < 0.88f) {
            type = kSunflower;
        } else if (r < 0.94f) {
            type = kFern;
        } else {
            type = kClover;
        }
        world_.setBlockId(x, y, z, type);
        ++placed;
    }
}

void Simulation::placeHumanCamp(int cx, int cz, int baseY) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    const int r = 8;
    int padTop = baseY - 1;
    int innerR2 = (r - 3) * (r - 3);
    for (int dz = -r; dz <= r; ++dz) {
        int z = cz + dz;
        if (z < 1 || z >= sz - 1) continue;
        for (int dx = -r; dx <= r; ++dx) {
            int x = cx + dx;
            if (x < 1 || x >= sx - 1) continue;
            int d2 = dx * dx + dz * dz;
            if (d2 > r * r) continue;
            int surf = world_.surfaceY(x, z);
            if (surf > padTop) {
                for (int y = padTop + 1; y <= surf; ++y) setBlockTracked(x, y, z, kAir);
            } else if (surf < padTop) {
                for (int y = surf + 1; y <= padTop; ++y) setBlockTracked(x, y, z, kDirt);
            }
            setBlockTracked(x, padTop, z, d2 <= innerR2 ? kGrass : kDirt);
        }
    }
    int fx = std::min(std::max(cx + 5, cx - r + 2), cx + r - 2);
    int fz = cz;
    if (world_.inBounds(fx, baseY, fz) && world_.inBounds(fx, baseY + 1, fz)) {
        setBlockTracked(fx, baseY, fz, kCampfire);
        setBlockTracked(fx, baseY + 1, fz, kEmber);
        for (int dx = -2; dx <= 2; ++dx) {
            for (int dz = -2; dz <= 2; ++dz) {
                int d = dx * dx + dz * dz;
                if (d >= 4 && d <= 5) {
                    int x = fx + dx;
                    int z = fz + dz;
                    if (world_.isAir(x, baseY, z)) {
                        setBlockTracked(x, baseY, z, kStoneDark);
                    }
                }
            }
        }
        if (cfCount_ < kMaxCampfires) {
            int ci = cfCount_++;
            cfX_[ci] = static_cast<float>(fx);
            cfY_[ci] = static_cast<float>(baseY);
            cfZ_[ci] = static_cast<float>(fz);
        }
    }
    ensureStockpilesNear(static_cast<float>(cx) + 0.5f, static_cast<float>(cz) + 0.5f);
    // Found the settlement's civic buildings for every age reached so far
    // (idempotent — planCommunityBuildings skips ages that already exist).
    planCommunityBuildings(age_);
    (void)sy;
}

void Simulation::setBlockTracked(int x, int y, int z, uint8_t type) {
    if (!world_.inBounds(x, y, z)) return;
    uint8_t old = world_.getBlockId(x, y, z);
    if (old == type) return;
    if (isLiquid(old)) {
        water_.removeIndex(world_.linearIndex(x, y, z));
    }
    world_.setBlockId(x, y, z, type);
    if (isLiquid(old) || isLiquid(type)) {
        waterGraceTimer_ = kWaterSettleGraceSeconds;
        waterRecheckAccum_ = 0.f;
        shoreDirty_ = true;
    }
    wakeWaterAround(x, y, z);
}

void Simulation::wakeWaterAround(int x, int y, int z) {
    wakeWaterCell(x, y - 1, z);
    wakeWaterCell(x, y + 1, z);
    wakeWaterCell(x - 1, y, z);
    wakeWaterCell(x + 1, y, z);
    wakeWaterCell(x, y, z - 1);
    wakeWaterCell(x, y, z + 1);
}

void Simulation::wakeWaterCell(int x, int y, int z) {
    if (world_.getBlockId(x, y, z) == kWater) {
        water_.wakeCell(world_.linearIndex(x, y, z));
    }
}

void Simulation::moveWater(int x, int y, int z, int nx, int ny, int nz) {
    int oldIdx = world_.linearIndex(x, y, z);
    int newIdx = world_.linearIndex(nx, ny, nz);
    world_.setBlockId(x, y, z, kAir);
    world_.setBlockId(nx, ny, nz, kWater);
    water_.removeIndex(oldIdx);
    water_.addCell(newIdx, world_.sizeX(), world_.sizeY(), world_.sizeZ());
    wakeWaterAround(x, y, z);
    wakeWaterAround(nx, ny, nz);
    waterMovedThisStep_ = true;
    waterGraceTimer_ = kWaterSettleGraceSeconds;
    waterRecheckAccum_ = 0.f;
    shoreDirty_ = true;
}

void Simulation::stepWaterFlow(int budget) {
    ++waterFlowSteps_;
    if (water_.cellCount() == 0) {
        return;
    }
    if (water_.activeCount() == 0) return;
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int count = water_.beginStep();
    const int32_t* snap = water_.snapshot();
    int processed = 0;
    for (int i = 0; i < count; ++i) {
        int idx = snap[i];
        if (processed >= budget) {
            water_.wakeCell(idx);
            continue;
        }
        ++processed;
        int x = idx % sx;
        int rest = idx / sx;
        int z = rest % sz;
        int y = rest / sz;
        if (world_.getBlockId(x, y, z) != kWater) {
            water_.removeIndex(idx);
            continue;
        }
        if (y > 0 && world_.getBlockId(x, y - 1, z) == kAir) {
            moveWater(x, y, z, x, y - 1, z);
            continue;
        }
        bool hasAbove = y + 1 < sy && world_.getBlockId(x, y + 1, z) == kWater;
        int start = rng_.nextInt(4);
        for (int k = 0; k < 4; ++k) {
            int d = (start + k) & 3;
            int nx = x + kWaterDx[d];
            int nz = z + kWaterDz[d];
            if (nx < 1 || nx >= sx - 1 || nz < 1 || nz >= sz - 1) continue;
            if (world_.getBlockId(nx, y, nz) != kAir) continue;
            bool neighborAboveWater = y + 1 < sy && world_.getBlockId(nx, y + 1, nz) == kWater;
            if (hasAbove && neighborAboveWater) continue;
            bool canFallOff = y > 0 && world_.getBlockId(nx, y - 1, nz) == kAir;
            if (hasAbove || canFallOff) {
                moveWater(x, y, z, nx, y, nz);
                break;
            }
            if (y > 0 && !neighborAboveWater &&
                world_.getBlockId(nx, y - 1, nz) == kWater) {
                bool lowerAhead = false;
                int px = nx, pz = nz;
                for (int step = 2; step <= kWaterSlopeLookahead; ++step) {
                    px += kWaterDx[d];
                    pz += kWaterDz[d];
                    if (px < 1 || px >= sx - 1 || pz < 1 || pz >= sz - 1) break;
                    if (world_.getBlockId(px, y, pz) != kAir) break;
                    if (world_.getBlockId(px, y - 1, pz) == kAir) {
                        lowerAhead = true;
                        break;
                    }
                }
                if (lowerAhead) {
                    moveWater(x, y, z, nx, y, nz);
                    break;
                }
            }
        }
    }
}

void Simulation::applyTerrainTool(int tool, float worldX, float worldZ, int brush) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    int cx = static_cast<int>(std::floor(worldX));
    int cz = static_cast<int>(std::floor(worldZ));
    cx = std::max(1, std::min(sx - 2, cx));
    cz = std::max(1, std::min(sz - 2, cz));
    int b = std::max(1, std::min(10, brush));
    float radius = 2.5f + b * 1.1f;
    float r2 = radius * radius;
    int lim = static_cast<int>(std::ceil(radius));
    int minX = std::max(1, cx - lim);
    int maxX = std::min(sx - 2, cx + lim);
    int minZ = std::max(1, cz - lim);
    int maxZ = std::min(sz - 2, cz + lim);
    int peak = 1 + b / 3;

    auto terrainMaterials = [this](int x, int topY, int z, uint8_t& fill, uint8_t& cap) {
        uint8_t base = topY >= 0 ? world_.getBlockId(x, topY, z) : kDirt;
        switch (base) {
            case kGrass:
            case kGrassLight:
            case kGrassForest:
                fill = kDirt; cap = kGrass; break;
            case kSand:
                fill = kSand; cap = kSand; break;
            case kSnow:
                fill = kSnow; cap = kSnow; break;
            case kSandstone:
                fill = kSandstone; cap = kSandstone; break;
            case kBasalt:
            case kMagma:
                fill = kBasalt; cap = base; break;
            case kAsh:
                fill = kAsh; cap = kAsh; break;
            case kIce:
            case kFrost:
                fill = kIce; cap = base; break;
            case kMud:
            case kMoss:
                fill = kMud; cap = base; break;
            case kStockBorder:
            case kStockpile:
                fill = kStoneDark; cap = base; break;
            case kDirt:
            case kDirtDark:
                fill = kDirt; cap = kDirt; break;
            case kStone:
            case kStoneDark:
            case kPath:
            case kPlaza:
                fill = base; cap = base; break;
            default:
                fill = kDirt; cap = kGrass; break;
        }
    };

    if (tool == TOOL_SMOOTH) {
        float sum = 0.f;
        int count = 0;
        for (int z = minZ; z <= maxZ; ++z) {
            int dz = z - cz;
            for (int x = minX; x <= maxX; ++x) {
                int dx = x - cx;
                if (static_cast<float>(dx * dx + dz * dz) > r2) continue;
                int top = world_.terrainTop(x, z);
                if (top < 0) continue;
                sum += static_cast<float>(top);
                ++count;
            }
        }
        if (count == 0) return;
        float avg = sum / count;
        for (int z = minZ; z <= maxZ; ++z) {
            int dz = z - cz;
            for (int x = minX; x <= maxX; ++x) {
                int dx = x - cx;
                if (static_cast<float>(dx * dx + dz * dz) > r2) continue;
                int top = world_.terrainTop(x, z);
                if (top < 0) continue;
                int target = static_cast<int>(std::lround(top + (avg - top) * 0.55f));
                if (target > top) {
                    uint8_t fill, cap;
                    terrainMaterials(x, top, z, fill, cap);
                    for (int y = top + 1; y <= target; ++y) {
                        if (y < 1 || y >= sy - 1) break;
                        uint8_t cell = world_.getBlockId(x, y, z);
                        if (cell != kAir && !isLiquid(cell)) break;
                        setBlockTracked(x, y, z, y == target ? cap : fill);
                    }
                } else if (target < top) {
                    for (int y = top; y >= target + 1; --y) {
                        if (y < 1) break;
                        if (!isTerrain(world_.getBlockId(x, y, z))) continue;
                        setBlockTracked(x, y, z, kAir);
                    }
                }
            }
        }
    } else if (tool == TOOL_RAISE) {
        for (int z = minZ; z <= maxZ; ++z) {
            int dz = z - cz;
            for (int x = minX; x <= maxX; ++x) {
                int dx = x - cx;
                float d2 = static_cast<float>(dx * dx + dz * dz);
                if (d2 > r2) continue;
                int top = world_.terrainTop(x, z);
                if (top < 0) continue;
                float falloff = 1.f - std::sqrt(d2) / radius;
                int add = std::max(1, static_cast<int>(std::lround(falloff * peak)));
                uint8_t fill, cap;
                terrainMaterials(x, top, z, fill, cap);
                for (int i = 1; i <= add; ++i) {
                    int y = top + i;
                    if (y < 1 || y >= sy - 1) break;
                    uint8_t cell = world_.getBlockId(x, y, z);
                    if (cell != kAir && !isLiquid(cell)) continue;
                    setBlockTracked(x, y, z, i == add ? cap : fill);
                }
            }
        }
    } else if (tool == TOOL_LOWER) {
        for (int z = minZ; z <= maxZ; ++z) {
            int dz = z - cz;
            for (int x = minX; x <= maxX; ++x) {
                int dx = x - cx;
                float d2 = static_cast<float>(dx * dx + dz * dz);
                if (d2 > r2) continue;
                int top = world_.terrainTop(x, z);
                if (top < 1) continue;
                float falloff = 1.f - std::sqrt(d2) / radius;
                int sub = std::max(1, static_cast<int>(std::lround(falloff * peak)));
                for (int i = 0; i < sub; ++i) {
                    int y = top - i;
                    if (y < 1) break;
                    if (!isTerrain(world_.getBlockId(x, y, z))) continue;
                    setBlockTracked(x, y, z, kAir);
                }
            }
        }
    } else if (tool == TOOL_REMOVE) {
        int hitTop = std::max(world_.terrainTop(cx, cz), 1);
        int cy = std::min(hitTop + 1, sy - 2);
        float carveR = 2.f + b * 0.75f;
        float cr2 = carveR * carveR;
        int clim = static_cast<int>(std::ceil(carveR));
        int y0 = std::max(1, cy - clim);
        int y1 = std::min(sy - 1, cy + clim);
        int x0 = std::max(1, cx - clim);
        int x1 = std::min(sx - 2, cx + clim);
        int z0 = std::max(1, cz - clim);
        int z1 = std::min(sz - 2, cz + clim);
        for (int y = y0; y <= y1; ++y) {
            int dy = y - cy;
            for (int z = z0; z <= z1; ++z) {
                int dz = z - cz;
                for (int x = x0; x <= x1; ++x) {
                    int dx = x - cx;
                    if (static_cast<float>(dx * dx + dy * dy + dz * dz) > cr2) continue;
                    if (world_.getBlockId(x, y, z) == kAir) continue;
                    setBlockTracked(x, y, z, kAir);
                }
            }
        }
    }
}


int Simulation::terrainChunkCount() {
    std::lock_guard<std::mutex> lk(stateMutex_);
    return world_.allocatedChunks();
}

int Simulation::downloadTerrainChunks(uint8_t* dst, int startOrdinal, int maxChunks) {
    if (!dst || maxChunks <= 0) return 0;
    std::lock_guard<std::mutex> lk(stateMutex_);
    int total = world_.totalChunks();
    int ordinal = 0;
    int written = 0;
    for (int ci = 0; ci < total; ++ci) {
        if (world_.chunkSlot(ci) < 0) continue;
        if (ordinal >= startOrdinal) {
            if (written >= maxChunks) break;
            uint8_t* out = dst + static_cast<size_t>(written) * kDirtyEntryBytes;
            int32_t index = ci;
            uint32_t flags = 0;
            std::memcpy(out, &index, sizeof(int32_t));
            std::memcpy(out + 4, &flags, sizeof(uint32_t));
            const uint8_t* bytes = world_.chunkBytes(ci);
            if (bytes) std::memcpy(out + 8, bytes, kChunkVolume);
            else std::memset(out + 8, 0, kChunkVolume);
            ++written;
        }
        ++ordinal;
    }
    return written;
}

void Simulation::downloadColumnMaps(int16_t* heights, int16_t* tops, int startCol, int count) {
    if (!heights || !tops || count <= 0) return;
    std::lock_guard<std::mutex> lk(stateMutex_);
    world_.copyColumnMaps(startCol, count, heights, tops);
}


void Simulation::enqueueGrassCell(int x, int y, int z) {
    if (!grassQueue_) return;
    if (grassCount_ >= kGrassQueueCap) return;
    int32_t idx = world_.linearIndex(x, y, z);
    grassQueue_[grassTail_] = idx;
    grassTail_ = (grassTail_ + 1) % kGrassQueueCap;
    ++grassCount_;
}

void Simulation::processGrassSpread(int budget) {
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    static constexpr int dx4[4] = {1, -1, 0, 0};
    static constexpr int dz4[4] = {0, 0, 1, -1};
    int processed = 0;
    while (grassCount_ > 0 && processed < budget) {
        int32_t idx = grassQueue_[grassHead_];
        grassHead_ = (grassHead_ + 1) % kGrassQueueCap;
        --grassCount_;
        ++processed;
        int x = idx % sx;
        int rest = idx / sx;
        int z = rest % sz;
        int y = rest / sz;
        if (y < 0 || y >= sy) continue;
        if (world_.getBlockId(x, y, z) != kGrass) continue;
        for (int d = 0; d < 4; ++d) {
            int nx = x + dx4[d];
            int nz = z + dz4[d];
            if (nx < 1 || nx >= sx - 1 || nz < 1 || nz >= sz - 1) continue;
            int ny = world_.surfaceY(nx, nz);
            if (ny < 0 || std::abs(ny - y) > 1) continue;
            uint8_t b = world_.getBlockId(nx, ny, nz);
            if (b != kDirt && b != kDirtDark) continue;
            if (rng_.nextFloat() < 0.5f) {
                setBlockTracked(nx, ny, nz, kGrass);
                enqueueGrassCell(nx, ny, nz);
            }
        }
    }
}

int Simulation::waterBlockCount() {
    std::lock_guard<std::mutex> lk(stateMutex_);
    return world_.waterBlocks();
}

void Simulation::awardXp(int amount) {
    if (amount <= 0) return;
    xpValue_ += amount;
    int lvl = static_cast<int>((1.0 + std::sqrt(1.0 + 8.0 * xpValue_ / 100.0)) / 2.0);
    if (lvl < 1) lvl = 1;
    levelValue_ = lvl;
    (void)seed_;
}

} // namespace sim
