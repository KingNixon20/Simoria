#pragma once

#include <cstdint>
#include <cstddef>

namespace sim {

// ---------------------------------------------------------------------------
// World / chunk layout (mirrors TerrainWorld in the renderer bridge)
// ---------------------------------------------------------------------------
constexpr int kDefaultSize = 2112;
constexpr int kDefaultHeight = 96;

constexpr int kChunkXShift = 5;
constexpr int kChunkYShift = 3;
constexpr int kChunkZShift = 5;
constexpr int kChunkX = 1 << kChunkXShift; // 32
constexpr int kChunkY = 1 << kChunkYShift; // 8
constexpr int kChunkZ = 1 << kChunkZShift; // 32
constexpr int kChunkVolume = kChunkX * kChunkY * kChunkZ; // 8192

// ---------------------------------------------------------------------------
// Block ids (must match BlockType.kt ordinals / ids)
// ---------------------------------------------------------------------------
constexpr uint8_t kAir = 0;
constexpr uint8_t kBedrock = 1;
constexpr uint8_t kStone = 2;
constexpr uint8_t kStoneDark = 3;
constexpr uint8_t kDirt = 4;
constexpr uint8_t kDirtDark = 5;
constexpr uint8_t kGrass = 6;
constexpr uint8_t kGrassLight = 7;
constexpr uint8_t kSand = 8;
constexpr uint8_t kSnow = 9;
constexpr uint8_t kWater = 10;
constexpr uint8_t kWood = 11;
constexpr uint8_t kWoodDark = 12;
constexpr uint8_t kLeavesPine = 13;
constexpr uint8_t kLeavesOlive = 14;
constexpr uint8_t kLeavesAmber = 15;
constexpr uint8_t kBerry = 16;
constexpr uint8_t kCrop = 17;
constexpr uint8_t kRock = 18;
constexpr uint8_t kCampfire = 19;
constexpr uint8_t kEmber = 20;
constexpr uint8_t kHutWall = 21;
constexpr uint8_t kHutRoof = 22;
constexpr uint8_t kTallGrass = 23;
constexpr uint8_t kFlower = 24;
constexpr uint8_t kGrassForest = 25;
constexpr uint8_t kSandstone = 26;
constexpr uint8_t kCactus = 27;
constexpr uint8_t kFlowerYellow = 28;
constexpr uint8_t kFlowerBlue = 29;
constexpr uint8_t kPath = 30;
constexpr uint8_t kPlaza = 31;
constexpr uint8_t kKeepStone = 32;
constexpr uint8_t kKeepRoof = 33;
constexpr uint8_t kLeavesBush = 34;
constexpr uint8_t kLeavesOak = 35;
constexpr uint8_t kLeavesOakLight = 36;
constexpr uint8_t kLeavesOliveLight = 37;
constexpr uint8_t kLeavesAmberLight = 38;
constexpr uint8_t kStockpile = 39;
constexpr uint8_t kBarnWall = 40;
constexpr uint8_t kBarnRoof = 41;
constexpr uint8_t kStockWood = 42;
constexpr uint8_t kStockFood = 43;

inline bool isLiquid(uint8_t id) { return id == kWater; }
inline bool isAir(uint8_t id) { return id == kAir; }

inline bool isFoliage(uint8_t id) {
    switch (id) {
        case kLeavesPine:
        case kLeavesOlive:
        case kLeavesAmber:
        case kBerry:
        case kTallGrass:
        case kFlower:
        case kFlowerYellow:
        case kFlowerBlue:
        case kLeavesBush:
        case kLeavesOak:
        case kLeavesOakLight:
        case kLeavesOliveLight:
        case kLeavesAmberLight:
            return true;
        default:
            return false;
    }
}

inline bool isTerrain(uint8_t id) {
    switch (id) {
        case kBedrock:
        case kStone:
        case kStoneDark:
        case kDirt:
        case kDirtDark:
        case kGrass:
        case kGrassLight:
        case kSand:
        case kSnow:
        case kGrassForest:
        case kSandstone:
        case kPath:
        case kPlaza:
            return true;
        default:
            return false;
    }
}

inline bool isSoil(uint8_t id) {
    return id == kDirt || id == kDirtDark || id == kGrass ||
           id == kGrassLight || id == kGrassForest;
}

inline bool isSolid(uint8_t id) { return id != kAir && id != kWater; }

// ---------------------------------------------------------------------------
// Gameplay enums (ordinals match Kotlin enums)
// ---------------------------------------------------------------------------
enum AnimalKind : int {
    DEER = 0, SHEEP = 1, WOLF = 2, FOX = 3, RABBIT = 4,
    CAMEL = 5, CHICKEN = 6, COW = 7, PIG = 8,
    ANIMAL_KIND_COUNT = 9
};

enum AnimalState : int { GRAZE = 0, WANDER_A = 1, FLEE = 2, HUNT = 3, REST = 4 };
enum HumanSex : int { SEX_MALE = 0, SEX_FEMALE = 1 };
// Priority-ordered survival states (ordinals mirrored by Kotlin VillagerState).
enum HumanState : int {
    H_DRINK = 0,
    H_EAT = 1,
    H_DEPOSIT = 2,
    H_BUILD_BARN = 3,
    H_GATHER_WOOD = 4,
    H_MATE = 5,
    H_ROAM = 6,
    H_FLEE = 7
};
enum ResourceKind : int { BERRY = 0, CROP = 1, TREE = 2, WOOD = 3, ROCK = 4 };
enum CreateElement : int { SAND = 0, DIRT = 1, WATER_ELEM = 2, SAPLING = 3, ANIMAL_ELEM = 4, HUMAN = 5, GRASS_ELEM = 6 };
enum TerrainTool : int { TOOL_SMOOTH = 0, TOOL_RAISE = 1, TOOL_LOWER = 2, TOOL_REMOVE = 3 };

struct AnimalKindInfo {
    bool isFarm;
    bool isHerbivore;
    float maturitySeconds;
    float lifespanSeconds;
    float gestationSeconds;
    float breedCooldownSeconds;
    float farmRange;
};

inline const AnimalKindInfo& animalKindInfo(int k) {
    static const AnimalKindInfo kTable[ANIMAL_KIND_COUNT] = {
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},   // DEER
        {true,  true,  25.f, 130.f, 10.f, 20.f, 120.f}, // SHEEP
        {false, false, 0.f,  0.f,  0.f,  0.f,  0.f},   // WOLF
        {false, false, 0.f,  0.f,  0.f,  0.f,  0.f},   // FOX
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},   // RABBIT
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},   // CAMEL
        {true,  true,  20.f, 90.f,  6.f,  14.f, 70.f},  // CHICKEN
        {true,  true,  30.f, 160.f, 12.f, 26.f, 150.f}, // COW
        {true,  true,  22.f, 110.f, 9.f,  18.f, 100.f}, // PIG
    };
    if (k < 0 || k >= ANIMAL_KIND_COUNT) return kTable[DEER];
    return kTable[k];
}

struct WaterQualityInfo {
    float tickHz;
    int flowBudget;
    int maxCells;
};

inline WaterQualityInfo waterQualityInfo(int q) {
    switch (q) {
        case 0: return {15.f, 350, 4000};
        case 2: return {30.f, 1600, 16000};
        default: return {20.f, 800, 9000};
    }
}

// ---------------------------------------------------------------------------
// Math helpers
// ---------------------------------------------------------------------------
inline float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
inline float lerp(float a, float b, float t) { return a + (b - a) * clampf(t, 0.f, 1.f); }
inline float smoothstep(float t) {
    float u = clampf(t, 0.f, 1.f);
    return u * u * (3.f - 2.f * u);
}
inline float lerpAngle(float a, float b, float t) {
    float d = b - a;
    while (d > 180.f) d -= 360.f;
    while (d < -180.f) d += 360.f;
    return a + d * clampf(t, 0.f, 1.f);
}
inline float dist2(float x0, float z0, float x1, float z1) {
    float dx = x1 - x0, dz = z1 - z0;
    return dx * dx + dz * dz;
}

// Kotlin RngLite compatible xorshift.
struct Rng {
    uint64_t state;
    explicit Rng(uint64_t seed = 0) {
        state = seed == 0 ? 0x9E3779B97F4A7C15ULL : seed;
    }
    void importState(uint64_t v) {
        state = v == 0 ? 0x9E3779B97F4A7C15ULL : v;
    }
    uint64_t exportState() const { return state; }
    float nextFloat() {
        uint64_t x = state;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        state = x;
        return static_cast<float>((x >> 40) & 0xFFFFFFULL) / 16777216.f;
    }
    int nextInt(int bound) {
        if (bound <= 0) return 0;
        int v = static_cast<int>(nextFloat() * bound);
        if (v < 0) v = 0;
        if (v >= bound) v = bound - 1;
        return v;
    }
    float range(float lo, float hi) { return lo + (hi - lo) * nextFloat(); }
};

// ---------------------------------------------------------------------------
// Fixed frame packet layout shared with Kotlin NativeSim
// ---------------------------------------------------------------------------
constexpr uint32_t kFrameMagic = 0x534D4632u; // "SMF2"
constexpr int kFrameVersion = 1;
constexpr int kFrameHeaderBytes = 192;
constexpr int kFrameVillagerCap = 128;
constexpr int kFrameAnimalCap = 256;
constexpr int kFrameParticleCap = 1400;
constexpr int kFrameCloudCap = 16;
constexpr int kFrameCampfireCap = 64;

constexpr int kVillagerStride = 12; // floats
constexpr int kAnimalStride = 12;   // floats
constexpr int kParticleStride = 8;  // floats
constexpr int kCloudStride = 6;     // floats
constexpr int kCampfireStride = 3;  // floats

constexpr int kFrameVillagersOffset = kFrameHeaderBytes;
constexpr int kFrameAnimalsOffset =
    kFrameVillagersOffset + kFrameVillagerCap * kVillagerStride * 4;
constexpr int kFrameParticlesOffset =
    kFrameAnimalsOffset + kFrameAnimalCap * kAnimalStride * 4;
constexpr int kFrameCloudsOffset =
    kFrameParticlesOffset + kFrameParticleCap * kParticleStride * 4;
constexpr int kFrameCampfiresOffset =
    kFrameCloudsOffset + kFrameCloudCap * kCloudStride * 4;
constexpr int kFrameBytes =
    ((kFrameCampfiresOffset + kFrameCampfireCap * kCampfireStride * 4 + 255) / 256) * 256;

// Dirty chunk handoff entry: int32 chunkIndex, uint32 flags, 8192 bytes data.
constexpr int kDirtyEntryBytes = 8 + kChunkVolume;
constexpr int kDirtyRingCap = 64;

} // namespace sim
