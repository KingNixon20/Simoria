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
constexpr uint8_t kOre = 44;
constexpr uint8_t kGrave = 45;
// Three new biome palettes: Ember Wastes, Frozen Reach, Mire.
constexpr uint8_t kBasalt = 46;
constexpr uint8_t kAsh = 47;
constexpr uint8_t kMagma = 48;
constexpr uint8_t kIce = 49;
constexpr uint8_t kFrost = 50;
constexpr uint8_t kMud = 51;
constexpr uint8_t kMoss = 52;
constexpr uint8_t kReed = 53;
constexpr uint8_t kStockBorder = 54; // bright yellow storage-area outline
constexpr uint8_t kLog = 55;         // dropped log item from a felled tree
constexpr uint8_t kFence = 56;       // stockyard fence post / rail around a pad
// Ground flora with dedicated multi-box 3D models in the mesh builder.
constexpr uint8_t kFern = 57;
constexpr uint8_t kMushroom = 58;
constexpr uint8_t kLavender = 59;
constexpr uint8_t kClover = 60;
constexpr uint8_t kCattail = 61;
constexpr uint8_t kSunflower = 62;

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
        case kReed:
        case kFern:
        case kMushroom:
        case kLavender:
        case kClover:
        case kCattail:
        case kSunflower:
            return true;
        default:
            return false;
    }
}

/** Ground-flora cells meshed as multi-box models, not cube faces. */
inline bool isPlant(uint8_t id) {
    switch (id) {
        case kTallGrass:
        case kFlower:
        case kFlowerYellow:
        case kFlowerBlue:
        case kLeavesBush:
        case kReed:
        case kFern:
        case kMushroom:
        case kLavender:
        case kClover:
        case kCattail:
        case kSunflower:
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
        case kBasalt:
        case kAsh:
        case kMagma:
        case kIce:
        case kFrost:
        case kMud:
        case kMoss:
        case kStockBorder:
            return true;
        default:
            return false;
    }
}

inline bool isSoil(uint8_t id) {
    return id == kDirt || id == kDirtDark || id == kGrass ||
           id == kGrassLight || id == kGrassForest ||
           id == kAsh || id == kMud || id == kMoss;
}

inline bool isGrass(uint8_t id) {
    return id == kGrass || id == kGrassLight || id == kGrassForest;
}

inline bool isSolid(uint8_t id) { return id != kAir && id != kWater; }

// ---------------------------------------------------------------------------
// Gameplay enums (ordinals match Kotlin enums)
// ---------------------------------------------------------------------------
enum AnimalKind : int {
    DEER = 0, SHEEP = 1, WOLF = 2, FOX = 3, RABBIT = 4,
    CAMEL = 5, CHICKEN = 6, COW = 7, PIG = 8,
    EMBER_LIZARD = 9, // Ember Wastes fauna
    SNOW_HARE = 10,   // Frozen Reach fauna
    MARSH_FROG = 11,  // Mire fauna
    EGG = 12, // snapshot-only render kind for persistent egg entities
    DRAGON = 13,      // low-poly black dragon
    DRAGON_VOXEL = 14, // micro-voxel black dragon
    DUCK = 15,        // pond farm bird (swims, dabbles, ducklings)
    GOAT = 16,        // sure-footed hill browser (climbs to high ground)
    ANIMAL_KIND_COUNT = 17
};

enum AnimalState : int { GRAZE = 0, WANDER_A = 1, FLEE = 2, HUNT = 3, REST = 4,
                         DRINK = 5, ALERTED = 6, PANIC = 7, DOZE = 8, MATE = 9 };
enum AnimalSex : int { ANIMAL_SEX_MALE = 0, ANIMAL_SEX_FEMALE = 1 };
enum AnimalStage : int { STAGE_JUVENILE = 0, STAGE_ADULT = 1 };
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
    H_FLEE = 7,
    H_GATHER_ROCK = 8,
    H_GATHER_ORE = 9,
    H_BUILD_HOUSE = 10,
    // Age II unlock: stand by a worn-pasture regrow plot and coax it back.
    H_TEND_FIELD = 11,
    // Age II unlock: provision an under-filled house pantry from the yards
    // or a berry bush (two-leg errand: fetch, then deliver).
    H_STOCK_PANTRY = 12,
    // Age V unlock: mine stone by day and stamp the settlement's
    // perimeter fence, one lap at a time.
    H_FENCE = 13
};
enum ResourceKind : int { BERRY = 0, CROP = 1, TREE = 2, WOOD = 3, ROCK = 4, ORE = 5 };
enum CreateElement : int {
    SAND = 0, DIRT = 1, WATER_ELEM = 2, SAPLING = 3, ANIMAL_ELEM = 4,
    HUMAN = 5, GRASS_ELEM = 6,
    ASH_ELEM = 7,   // Ember Wastes element
    SNOW_ELEM = 8,  // Frozen Reach element
    MUD_ELEM = 9    // Mire element
};
enum TerrainTool : int { TOOL_SMOOTH = 0, TOOL_RAISE = 1, TOOL_LOWER = 2, TOOL_REMOVE = 3 };
// Community buildings: one civic structure per settlement age. Stored in the
// house arrays with a non-zero style so the staged-construction pipeline and
// site selection are shared with dwellings (ordinals = age that founded it).
enum CommunityStyle : int {
    COMM_NONE = 0,         // ordinary dwelling
    COMM_DINING_HALL = 1,  // Age I  — timber great hall with trestle tables
    COMM_MARKET_HALL = 2,  // Age II — stone arcade market with stall goods
    COMM_TOWNHOUSE = 3,    // Age III — brick multistory townhouse
    COMM_CASTLE = 4,       // Age IV — walled castle with keep
    COMM_GUILD_HALL = 5,   // Age V  — guild hall with charter dais
    COMM_CITY_HALL = 6     // Age VI — city hall on a plaza with clock tower
};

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
        // Chickens take 8 in-game days (8 * 120 s) to mature; laying is on a
        // wall-clock 5 min timer handled by the dedicated chicken AI.
        {true,  true,  960.f, 3600.f, 0.f, 0.f, 70.f},    // CHICKEN
        // Cows take 3 in-game days to mature; mating cool-down is wall-clock
        // 30 min handled by the dedicated cow AI.
        {true,  true,  360.f, 5400.f, 22.f, 1800.f, 150.f}, // COW
        // Pigs: fast breeders (gestation handled by the dedicated pig AI on
        // a 15 min wall-clock cool-down) but still live a full life span.
        {true,  true,  48.f,  2400.f, 18.f, 600.f, 110.f}, // PIG
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},    // EMBER_LIZARD
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},    // SNOW_HARE
        {false, true,  0.f,  0.f,  0.f,  0.f,  0.f},    // MARSH_FROG
        {false, true,  0.f,  0.f,   0.f,  0.f,  0.f},   // EGG (visual only)
        // Dragons: apex predators, no breeding — same AI bucket as wolves.
        {false, false, 0.f,  0.f,  0.f,  0.f,  0.f},    // DRAGON
        {false, false, 0.f,  0.f,  0.f,  0.f,  0.f},    // DRAGON_VOXEL
        // Ducks: fast-ish to mature, mate on the generic farm clock (their
        // dedicated AI only ticks gestation); pond range keeps them near water.
        {true,  true,  150.f, 3000.f, 14.f, 420.f, 95.f},  // DUCK
        // Goats: hardy browsers that live long and climb to high ground.
        {true,  true,  200.f, 3600.f, 16.f, 480.f, 110.f}, // GOAT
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
// Particles trimmed 1400→1300 to make room for the bird section, then
// 1300→1200 when the particle stride grew a visual-flavor word (weather
// rain/lightning) — the fixed extras/falling tail at 64768+ must not move.
constexpr int kFrameParticleCap = 1200;
constexpr int kFrameCloudCap = 32;
// Campfires trimmed 64→48 so the cloud cap can grow 16→32 without moving
// the fixed extras/falling tail at 64768+.
constexpr int kFrameCampfireCap = 48;
constexpr int kFrameBirdCap = 48;

constexpr int kVillagerStride = 12; // floats
constexpr int kAnimalStride = 12;   // floats
// x,y,z,r,g,b,a,size,flavor — flavor 0 = ordinary element/ember particle,
// 1 = raindrop, 2 = lightning streak (visual-only kinds, see kVisualRainKind).
constexpr int kParticleStride = 9;  // floats
// x,y,z,scale,speed,seed,dark — dark0..1 storm shading for grouped clouds.
constexpr int kCloudStride = 7;     // floats
constexpr int kCampfireStride = 3;  // floats
// x,y,z,yaw,flapPhase,state,flockId
constexpr int kBirdStride = 7; // floats

constexpr int kFrameVillagersOffset = kFrameHeaderBytes;
constexpr int kFrameAnimalsOffset =
    kFrameVillagersOffset + kFrameVillagerCap * kVillagerStride * 4;
constexpr int kFrameParticlesOffset =
    kFrameAnimalsOffset + kFrameAnimalCap * kAnimalStride * 4;
constexpr int kFrameBirdsOffset =
    kFrameParticlesOffset + kFrameParticleCap * kParticleStride * 4;
constexpr int kFrameCloudsOffset =
    kFrameBirdsOffset + kFrameBirdCap * kBirdStride * 4;
constexpr int kFrameCampfiresOffset =
    kFrameCloudsOffset + kFrameCloudCap * kCloudStride * 4;
// Telemetry block appended after the campfire records (still inside the
// existing 64 KiB frame packet, no layout shifts for existing fields).
constexpr int kFrameTelemetryOffset =
    kFrameCampfiresOffset + kFrameCampfireCap * kCampfireStride * 4;
// Free header slot for the live bird count (184 is falling-tree count).
constexpr int kFrameBirdCountOffset = 188;
enum TelemetrySlot : int {
    TEL_CHICKENS = 0,        // adult + juvenile chickens
    TEL_CHICKS = 1,          // juvenile chickens
    TEL_EGGS = 2,            // live persistent eggs
    TEL_COWS = 3,            // adult + juvenile cows
    TEL_CALVES = 4,          // juvenile cows
    TEL_GRASS_TO_DIRT = 5,   // cumulative cow grazing conversions
    TEL_PREDATOR_FLEES = 6,  // cumulative chicken+cow flee reactions
    TEL_EGGS_LAID = 7,       // cumulative eggs laid
    TEL_EGGS_HATCHED = 8,    // cumulative eggs hatched into chicks
    TEL_EGGS_SPOILED = 9,    // cumulative eggs spoiled uncollected
    TEL_EGGS_COLLECTED = 10, // cumulative eggs collected by humans
    TEL_EGGS_STOLEN = 11,    // cumulative eggs eaten by predators
    TEL_COW_MATE_ATTEMPTS = 12,
    TEL_COW_MATE_SUCCESS = 13,
    TEL_COW_BIRTHS = 14,     // cumulative calves born
    TEL_GRASS_REGROWN = 15,  // cumulative dirt tiles regrown to grass
    TEL_CULLED = 16,         // god-hand culls
    TEL_WATER_DRIED = 17,    // god-hand dried water blocks
    TEL_RAIN_ACTIVE = 18,    // weather hook: 1 while raining
    TEL_CHICKEN_FEMALES = 19,// adult laying hens
    TEL_COW_FEMALES = 20,    // adult cows
    TEL_AGE = 21,            // settlement age (1..kAgeCount) for the HUD
    TEL_COMMUNITY = 22,      // community buildings founded (style > 0)
    TEL_COMMUNITY_DONE = 23, // community buildings fully staged (phase 5)
    TEL_STORM = 24,          // storm intensity0..100 (weather cells)
    TEL_SLOT_COUNT = 26
};
// Extended per-frame section (after telemetry): packed villager carry info
// (128 ints) and the latest human death event. Fills the 64 KiB frame packet.
constexpr int kFrameExtrasOffset = 64768;
// Guards every stride/cap bump above: the mid-packet sections (particles,
// birds, clouds, campfires, telemetry) must never grow into the extras tail.
static_assert(kFrameTelemetryOffset + TEL_SLOT_COUNT * 4 <= kFrameExtrasOffset,
              "frame sections overflow the extras tail");
constexpr int kFrameCarryOffset = kFrameExtrasOffset;
constexpr int kFrameDeathSerialOffset = kFrameExtrasOffset + 512;
constexpr int kFrameDeathCauseOffset = kFrameDeathSerialOffset + 4;
// Falling-tree animation records occupy the remaining tail of the packet.
constexpr int kFrameFallingCountOffset = 184; // free header slot
constexpr int kFrameFallingOffset = kFrameDeathCauseOffset + 4; // 65288
constexpr int kFallingStride = 8; // floats: x,y,z,yaw,progress,trunkH,style,canopyR
constexpr int kFrameFallingCap = 7; // 7 * 32 = 224 bytes -> 65512
constexpr int kFrameBytes = kFrameExtrasOffset + 768; // 65536

// Dirty chunk handoff entry: int32 chunkIndex, uint32 flags, 8192 bytes data.
constexpr int kDirtyEntryBytes = 8 + kChunkVolume;
constexpr int kDirtyRingCap = 64;

} // namespace sim
