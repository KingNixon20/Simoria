#pragma once

#include "sim_types.h"
#include "voxel_world.h"
#include "water.h"
#include "spatial_grid.h"
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <mutex>
#include <thread>
#include <vector>
#include <memory>

namespace sim {

constexpr int kMaxAnimals = 140;
constexpr int kMaxVillagers = 128;
constexpr int kMaxChickens = 20;
constexpr int kMaxHumans = 30;
constexpr int kMaxParticles = 700;
constexpr int kMaxAcorns = 160;
constexpr int kMaxResources = 768;
constexpr int kMaxSaplings = 256;
constexpr int kMaxCampfires = 64;
constexpr int kMaxClouds = 32;
constexpr int kMaxFireflies = 64;
constexpr int kMaxBirds = 48;
constexpr int kBirdFlockCount = 4;
// --- Weather cells (cloud grouping → rain → storm) ------------------------
constexpr int kMaxStormCells = 3;
// Clouds within this radius of a cell anchor count toward its rain mass.
constexpr float kStormCloudRadius = 110.f;
// Footprint of the rain the cell sheds on the ground (wider in storms).
constexpr float kStormRainRadius = 75.f;
// Concurrent visual rain/lightning drops (element particles are capped at
// kMaxParticles; this keeps weather from starving sculpt pours).
constexpr int kMaxRainParticles = 180;
// Visual-only particle kind: falls, flashes, vanishes — never deposits.
constexpr int kVisualRainKind = 99;
// Must match SceneRenderer.ATMOS_HEIGHT_FRAC — birds may only fly inside
// the top-half atmosphere dome (ellipsoid centred on the tray floor).
constexpr float kAtmosHeightFrac = 0.26f;

// Bird AI states (frame "state" float).
enum BirdState : uint8_t {
    BIRD_FLY = 0,
    BIRD_LAND = 1,
    BIRD_SIT = 2,
    BIRD_TAKEOFF = 3,
};

constexpr float kElementGravity = 110.f;
constexpr float kAcornGravity = 78.f;
constexpr float kAcornRestSeconds = 12.f;
// A resting acorn only germinates when this clear ring (voxels) holds no
// living tree trunk and no house/barn footprint: one mature canopy (17.5)
// of breathing room, so sprouts never start inside a crown or a wall.
constexpr float kAcornClearRadius = 18.f;
// Clearance is re-scanned at this rate while an acorn rests — the ring walk
// is too costly to run for every resting acorn on every frame.
constexpr float kAcornClearHz = 4.f;
constexpr float kWaterSettleGraceSeconds = 45.f;
constexpr float kWaterRecheckInterval = 0.5f;
constexpr int kWaterSlopeLookahead = 14;
// 24 in-game hours = 1440 in-game minutes; at 1x normal speed one in-game
// minute elapses per real second (full day = 24 real minutes).
constexpr float kDayLengthSeconds = 1440.f;
constexpr float kObjectRangeScale = 2.f * 6.f; // RESOLUTION * OBJECT_SCALE
constexpr int kObjectSize = 12;                 // 2 * 6
constexpr int kInitialRockLayers = 2;

constexpr int kAiStaggerCohorts = 2; // id % k == tick % k
constexpr float kAiStaggerDt = static_cast<float>(kAiStaggerCohorts); // each entity updates every k ticks

// --- Chicken / cow ecosystem tuning ----------------------------------------
constexpr int kMaxEggs = 128;
constexpr int kMaxGrassRegrow = 1024;
// Wall-clock timers (advanced by unscaled real frame dt, independent of
// simSpeed): egg laying every 5 minutes, cow breeding cooldown 30 minutes.
constexpr float kChickenEggIntervalSeconds = 300.f;
constexpr float kCowMateCooldownSeconds = 1800.f;
constexpr float kChickenEggSpoilSeconds = 600.f; // sim seconds until spoil
constexpr float kChickenIncubationSeconds = 120.f; // sim seconds to hatch
constexpr float kCowGestationSeconds = 22.f; // sim seconds
constexpr float kChickenHungerDecayPerSec = 0.35f;
constexpr float kChickenThirstDecayPerSec = 0.50f;
constexpr float kCowHungerDecayPerSec = 0.18f;
constexpr float kCowThirstDecayPerSec = 0.22f;
// Pigs: hungrier omnivores with a shorter breeding cycle than cows.
constexpr float kPigHungerDecayPerSec = 0.26f;
constexpr float kPigThirstDecayPerSec = 0.24f;
constexpr float kPigGestationSeconds = 14.f;
constexpr float kPigMateCooldownSeconds = 900.f; // 15 wall-clock minutes
constexpr float kPigRootBonus = 32.f;            // truffle find while rooting
// Ducks: nibble often at shallow ponds; goats: hardy browsers, drink rarely.
constexpr float kDuckHungerDecayPerSec = 0.30f;
constexpr float kDuckThirstDecayPerSec = 0.28f;
constexpr float kGoatHungerDecayPerSec = 0.24f;
constexpr float kGoatThirstDecayPerSec = 0.18f;
constexpr float kAnimalDrinkRatePerSec = 18.f;
constexpr float kRainThirstRestorePerSec = 4.f;
constexpr float kGrassRegrowSeconds = 45.f;
constexpr float kGrassRegrowNearWaterSeconds = 20.f;

// --- Human survival / persistent economy tuning -----------------------------
constexpr int kMaxStockpiles = 32;
constexpr int kMaxBarns = 8;
// Houses host dwellings AND community buildings (one civic per age) — 6 ages
// need room for 6 civic structures plus the dwellings the population grows.
constexpr int kMaxHouses = 12;
// Settlement ages (one house model per age). Ages advance when humans make
// a discovery: 1 Dawn (start) → 2 first house → 3 first ore → 4 first barn
// → 5 population 12 → 6 a barn, 8 stockpiles, population 16.
// Append entries here (and a model row in buildHousePhase) to add more.
constexpr int kAgeCount = 6;
constexpr int kHouseFoodCapacity = 40;
constexpr int kHouseHalf = 4;        // house footprint ±4 => 9x9
// Community buildings get a grander footprint than dwellings (±6 => 13x13)
// so the civic structure reads at a glance without dwarfing the diorama.
constexpr int kCommunityHalf = 6;
constexpr int kHouseWallHeight = 5;  // wall height above foundation
constexpr int kMaxFallingTrees = 12;
constexpr float kTreeFallDuration = 1.5f;
constexpr int kMaxRockNodes = 96; // generated rock/ore outcrops
constexpr int kCarryCapacity = 8;      // total wood + apples + meat per human
constexpr int kStockpileCapacity = 16; // total units per ground stockpile
constexpr int kBarnCapacity = 120;     // total units per barn
constexpr int kBarnWoodCost = 24;      // wood reserved to construct a barn
constexpr int kWoodReserveTarget = 32; // village wood stock target
constexpr float kThirstCritical = 35.f;
constexpr float kThirstSatisfied = 92.f;
constexpr float kHungerCritical = 35.f;
constexpr float kHungerSatisfied = 92.f;
// Slow survival drain: a human now lasts several in-game hours on a full
// stomach/water skin before starving or dehydrating.
constexpr float kHumanHungerDecayPerSec = 0.22f;
constexpr float kHumanThirstDecayPerSec = 0.30f;
constexpr float kHumanStarveDamagePerSec = 0.012f;
constexpr float kHumanDehydrateDamagePerSec = 0.015f;
constexpr float kBarnBuildSeconds = 4.f;
constexpr float kHumanDrinkRatePerSec = 55.f;
constexpr float kHumanEatAppleRestore = 42.f;
constexpr float kHumanEatMeatRestore = 58.f;
constexpr int kHumanMeatPerKill = 2;
constexpr int kMateCooldownTicks = 8400; // ~1 in-game week (7 days * 120 s * 10 Hz)

enum CommandType : int {
    CMD_SPAWN_ELEMENT = 0,
    CMD_PLACE_OBJECT = 1,
    CMD_TERRAIN_TOOL = 2,
    CMD_INTERACT = 3,
    CMD_SKIP_DAY = 4,
    CMD_SKIP_NIGHT = 5,
    CMD_GENERATE_TERRAIN = 6,
    CMD_GOD_FOOD = 7,
    CMD_GOD_CULL = 8,
    CMD_GOD_DRY_WATER = 9,
    CMD_GOD_WEATHER = 10,
    CMD_SUMMON_STORM = 11,
};

struct Command {
    int type;
    float a, b, c, d;
    int i0, i1, i2;
};

struct VisualVillagers {
    int count = 0;
    int id[kMaxVillagers];
    int state[kMaxVillagers];
    uint8_t moving[kMaxVillagers];
    float x[kMaxVillagers], y[kMaxVillagers], z[kMaxVillagers];
    float yaw[kMaxVillagers], hunger[kMaxVillagers], energy[kMaxVillagers];
    float health[kMaxVillagers], bobPhase[kMaxVillagers], thirst[kMaxVillagers];
    uint32_t carry[kMaxVillagers]; // packed carried items (wood/food/rock/ore nibbles)
};

struct VisualAnimals {
    int count = 0;
    int id[kMaxAnimals];
    int kind[kMaxAnimals];
    int state[kMaxAnimals];
    uint8_t moving[kMaxAnimals];
    float x[kMaxAnimals], y[kMaxAnimals], z[kMaxAnimals];
    float yaw[kMaxAnimals], health[kMaxAnimals], hunger[kMaxAnimals];
    float hopPhase[kMaxAnimals], growth[kMaxAnimals];
};

struct DirtyRingEntry {
    int32_t index;
    uint32_t flags;
    uint8_t data[kChunkVolume];
};

class Simulation {
public:
    Simulation(uint64_t seed, int sizeX, int sizeY, int sizeZ, bool startWorker);
    ~Simulation();

    Simulation(const Simulation&) = delete;
    Simulation& operator=(const Simulation&) = delete;

    // --- Lifecycle / config -------------------------------------------------
    void reset(uint64_t seed, int sizeX, int sizeY, int sizeZ, int waterLevel);
    void setPaused(bool p);
    bool paused() const { return paused_.load(std::memory_order_relaxed); }
    void setSimSpeed(float s);
    float simSpeed() const { return simSpeed_.load(std::memory_order_relaxed); }
    void setTickHz(float hz);
    void setWaterQuality(int q);
    void setActivityActive(bool active);
    int waterQuality() const { return waterQuality_.load(std::memory_order_relaxed); }

    // --- Driving ------------------------------------------------------------
    void advance(float dt);
    void resetProfile();

    // --- Command ingress ----------------------------------------------------
    void setBlockImmediate(int x, int y, int z, int id);
    void enqueueSpawnElement(int element, float x, float z, float groundY, float spread, int brush);
    void enqueuePlaceObject(int element, float x, float z, float groundY, int animalKindOrd);
    void enqueueTerrainTool(int tool, float worldX, float worldZ, int brush);
    void enqueueInteract(float worldX, float worldZ);
    void enqueueSkip(bool day);
    void enqueueGenerateTerrain();
    // God-hand hooks: food drop, cull radius, dry water radius, weather.
    void enqueueGodFood(float worldX, float worldZ);
    void enqueueCull(float worldX, float worldZ, float radius);
    void enqueueDryWater(float worldX, float worldZ, float radius);
    void enqueueWeather(bool rain, float durationSeconds = 120.f);
    // God-hand: yank a cloud bank to (worldX, worldZ) and start a rainstorm.
    void enqueueSummonStorm(float worldX, float worldZ);
    /** Disable weather-cell rain/storm (clouds keep drifting; sky clears). */
    void setWeatherEnabled(bool enabled) { weatherEnabled_ = enabled; }
    void setBlockTrackedCmd(int x, int y, int z, int id) { setBlockImmediate(x, y, z, id); }

    // --- Render-thread handoff ---------------------------------------------
    int pollFrame(uint8_t* dst, int bytes);
    int pollDirty(uint8_t* dst, int maxEntries);
    void reportMeshStats(int dirtyMeshed, float uploadMs);

    void drainCommands();

    // --- Save / load --------------------------------------------------------
    std::vector<uint8_t> exportState();
    void importState(const uint8_t* data, size_t len);
    void uploadChunks(const uint8_t* packed, int count);

    // --- Terrain generator / full-world resync ------------------------------
    int terrainRevision() const { return terrainRevision_.load(std::memory_order_relaxed); }
    bool terrainGenerating() const { return terrainGenerating_.load(std::memory_order_relaxed); }
    float terrainGenProgress() const { return terrainGenProgress_.load(std::memory_order_relaxed); }
    int waterBlockCount();
    int terrainChunkCount();
    int houseTotal() const { return houseCount_; }
    int houseStage(int i) const {
        return (i >= 0 && i < houseCount_) ? housePhase_[i] : -1;
    }
    /** Community style of house [i] (0 = dwelling, 1..4 = civic building). */
    int houseStyleAt(int i) const {
        return (i >= 0 && i < houseCount_) ? houseStyle_[i] : 0;
    }
    /** Foundation centre of house [i] (-1 when out of range). */
    int houseXAt(int i) const { return (i >= 0 && i < houseCount_) ? houseX_[i] : -1; }
    int houseYAt(int i) const { return (i >= 0 && i < houseCount_) ? houseY_[i] : -1; }
    int houseZAt(int i) const { return (i >= 0 && i < houseCount_) ? houseZ_[i] : -1; }
    /** Community buildings founded so far (one per age at most). */
    int communityTotal() const;
    /** Community buildings whose five construction stages are all stamped. */
    int communityCompleted() const;
    int houseFoodStored(int i) const {
        return (i >= 0 && i < houseCount_) ? houseFood_[i] : 0;
    }
    /** Current settlement age (1..kAgeCount) — advanced by discoveries. */
    int settlementAge() const { return age_; }
    /** Age whose house model house [i] was last built / upgraded with. */
    int houseLevelAt(int i) const {
        return (i >= 0 && i < houseCount_) ? houseLevel_[i] : 0;
    }
    int downloadTerrainChunks(uint8_t* dst, int startOrdinal, int maxChunks);
    void downloadColumnMaps(int16_t* heights, int16_t* tops, int startCol, int count);

    // --- Diagnostics --------------------------------------------------------
    uint64_t currentTick() const { return tick_; }
    int waterCellCount() const { return water_.cellCount(); }
    int activeWaterCount() const { return water_.activeCount(); }

private:
    void resetLocked(uint64_t seed, int sx, int sy, int sz, int waterLevel);
    void generateTerrainInternal();
    void generateTerrainApply(
        const int16_t* heights, const uint8_t* tops,
        int sx, int sy, int sz, int waterLevel);
    void startWorker();
    void workerLoop();
    void processCommands();

    void advanceLocked(float dt);
    void tickOnce(float dt);
    void updateElementPhysics(float dt);
    void depositElement(int kind, int ix, int iz, int top, int brush);
    void stampMound(int cx, int cz, float radius, float slope, uint8_t type);
    void stampWater(int cx, int cz, int topY, float radius, int height);
    void spreadGrass(int cx, int cz, float radius);
    void scatterMeadowTufts(int cx, int cz, int baseY, float radius);
    void scatterGroundFlora();
    void placeHumanCamp(int cx, int cz, int baseY);
    void setBlockTracked(int x, int y, int z, uint8_t type);
    void applyTerrainTool(int tool, float worldX, float worldZ, int brush);

    void wakeWaterAround(int x, int y, int z);
    void wakeWaterCell(int x, int y, int z);
    void enqueueGrassCell(int x, int y, int z);
    void processGrassSpread(int budget);
    void stepWaterFlow(int budget);
    void moveWater(int x, int y, int z, int nx, int ny, int nz);

    // Entities
    int addAnimal(int id, int kind, float x, float z, float y);
    int addVillager(int id, float x, float z, float y);
    int livingKindCount(int kind) const;
    int livingVillagerCount() const;
    void removeAnimalAt(int idx);
    void removeVillagerAt(int idx);
    void updateAnimal(int i, float dt, float centerX, float centerZ, float worldBounds,
                      float herdCX, float herdCZ, int herdCount);
    void updateChickenAI(int i, float dt, float centerX, float centerZ, float worldBounds);
    void updateCowAI(int i, float dt, float centerX, float centerZ, float worldBounds);
    void updatePigAI(int i, float dt, float centerX, float centerZ, float worldBounds);
    void updateDuckAI(int i, float dt, float centerX, float centerZ, float worldBounds);
    void updateGoatAI(int i, float dt, float centerX, float centerZ, float worldBounds);
    void updateVillager(int i, float dt, float centerX, float centerZ, float worldBounds);
    void moveVillagerBehavior(int i, float dt, float centerX, float centerZ, float worldBounds);
    void moveAnimalMovement(int i, float dt, float centerX, float centerZ, float worldBounds);
    void rebuildSpatialGrids();
    void farmMatchmaking();
    void processBirths();
    void processDeadEntities();

    // Chickens / cows / persistent eggs / grass regrowth
    int spawnEgg(float x, float y, float z, bool fertile);
    void removeEggAt(int idx);
    void updateEggs(float dt);
    void processGrassRegrowth(float dt);
    bool isWaterColumn(int ix, int iz) const;
    bool isWalkableLand(float x, float z) const;
    bool isNearWaterTile(int ix, int iy, int iz) const;
    bool findNearbyGrassTile(float x, float z, int maxRadius, int& gx, int& gz) const;
    void convertGrassToDirt(int gx, int gy, int gz);
    void registerGrassRegrow(int gx, int gy, int gz);
    void addSeparation(float x, float z, float radius, int selfIdx,
                       const SpatialGrid& grid, float& tx, float& tz) const;
    void applyFleeStep(float& tx, float& tz, float x, float z,
                       float threatX, float threatZ, float dist);
    int findChickenFlockTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                               float homeRange, float& tx, float& tz, Rng& rng) const;
    int findCowHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                          float homeRange, float& tx, float& tz, Rng& rng) const;
    int findCowMatePartner(int selfIdx, float x, float z, float& px, float& pz) const;
    int findPigHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                          float homeRange, float& tx, float& tz, Rng& rng) const;
    int findPigMatePartner(int selfIdx, float x, float z, float& px, float& pz) const;
    // Duck flock target: drifts toward the pond when [preferWater] is set,
    // otherwise loafs on open grass near the flock/home.
    int findDuckHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                           float homeRange, bool preferWater, float& tx, float& tz,
                           Rng& rng) const;
    // Goat herd target: biased to the highest ground it can find — kids and
    // adults climb toward rocky overlooks instead of flat pasture.
    int findGoatHerdTarget(int selfIdx, float x, float z, float homeX, float homeZ,
                           float homeRange, float& tx, float& tz, Rng& rng) const;

    // Trees / flora
    int treeTrunkHeight(int style, int stage) const;
    float treeCanopyRadius(int style, int stage) const;
    void placeSaplingStage(int x, int z, int baseY, int style, int stage);
    void fillWoodSquare(int x, int z, int y, int half, uint8_t type);
    void placeLeafCluster(int cx, int cy, int cz, float radius, uint8_t idA, uint8_t idB, int seedSalt);
    void fillBoxIfAir(int x, int y, int z, int sx, int sy, int sz, uint8_t type);
    void clearCluster(int x, int y, int z, uint8_t type);
    void placeCluster(int x, int y, int z, uint8_t type);
    void dropAcorns(int saplingIdx);
    void updateAcorns(float dt);
    int acornGroundY(int x, int z, int fromY) const;
    bool tryGerminateAcorn(int ix, int iz, int groundTop, bool checkClearance);
    bool acornAreaClear(int ix, int iz) const;
    int harvestResource(int resIdx, int kind, float fromX, float fromZ);
    void startTreeFall(int resIdx, float fromX, float fromZ, float fromY);
    void updateFallingTrees(float dt);
    void dropLogsFromFallingTree(int idx);
    void placeCampfireCluster(int fx, int baseY, int fz);
    void spawnAmbience();
    void spawnBirds();
    void updateBirds(float dt);
    // Weather cells: cloud banks group on slow-drifting anchors, clustered
    // mass builds moisture, moisture sheds rain, heavy rain escalates to a
    // storm (dark clouds, lightning streaks, mood dimming).
    void initWeatherCells();
    void updateWeather(float dt);
    bool rainAt(float x, float z) const;
    int rainParticleCount() const;
    void addRainDrop(float x, float y, float z, float vy, int flavor);
    // True when (x,y,z) sits inside the top-half atmosphere dome the
    // renderer draws (SceneRenderer ATMOS_HEIGHT_FRAC / border footprint).
    bool inAtmosphere(float x, float y, float z) const;
    float atmosphereCeilingY(float x, float z) const;
    void spawnGeneratedRocks();
    void decorateGeneratedBiomes();
    int findNearestRockNode(float x, float z, int kind) const;
    void buildHousePhase(int hIdx);
    void advanceHousePhases(int hIdx);
    void completeHouse(int hIdx);
    bool selectHouseSite(int& bx, int& bz);
    // Shared flat-site ring scan; a0 is the starting angle so dwelling plans
    // can keep drawing it from rng_ while community plans stay deterministic.
    // halfProbe is the footprint half-extent the flatness pass walks.
    bool selectSiteRing(int& bx, int& bz, float a0, int halfProbe);
    bool planNewHouse();
    // Community buildings: one civic structure per settlement age, staged by
    // a self-driven clock (no villager hauling) so dwelling AI is untouched.
    bool planCommunityBuildings(int throughAge);
    void advanceCommunityBuildings(float dt);
    void buildCommunityPhase(int hIdx);
    void stampDiningHall(int bx, int baseY, int bz, int phase);
    void stampMarketHall(int bx, int baseY, int bz, int phase);
    void stampTownhouse(int bx, int baseY, int bz, int phase);
    void stampCastle(int bx, int baseY, int bz, int phase);
    void stampGuildHall(int bx, int baseY, int bz, int phase);
    void stampCityHall(int bx, int baseY, int bz, int phase);
    // Settlement age progression (one house model per age).
    void discoverAge(int age);
    void applyAgeUpgrades();
    void rebuildHouseModel(int hIdx, int newLevel);
    static int houseModelMaxY(int level);
    bool findMaterialStorage(float x, float z, int kind, bool& isBarn, int& idx,
                             float& tx, float& tz);
    bool findHouseFood(float x, float z, int& idx, float& tx, float& tz);
    void removeMaterialFromStorage(bool isBarn, int idx, int kind, int amount);
    void handleHumanDeath(int idx);
    void recordHumanDeath(int cause, float x, float z);
    void awardXp(int amount);

    // Human survival / persistent economy helpers
    void rebuildShoreGrid();
    bool hasAdjacentWater(float x, float z, int shoreY) const;
    void villageCenter(float& cx, float& cz) const;
    int createStockpile(int cx, int cz);
    void ensureStockpilesNear(float cx, float cz);
    void refreshStockpileVisual(int idx);
    void ensureStockpileFence(int idx);
    int totalStoredWood() const;
    int totalStoredFood() const;
    int totalStoredRock() const;
    int totalStoredOre() const;
    int totalStorageCapacity() const;
    int totalFreeStorage() const;
    bool storageNearlyFull() const;
    void storageAdd(bool isBarn, int idx, int wood, int food, int rock = 0, int ore = 0);
    bool storageFree(bool isBarn, int idx) const;
    bool storageTakeFood(bool isBarn, int idx);
    void removeWoodFromStorage(int amount);
    void addWoodToStorage(int amount);
    // [preferStockpile] routes surplus loads to the fenced ground yards
    // first; construction supply keeps the barn-first default.
    bool findFreeStorage(float x, float z, bool preferStockpile, bool& isBarn,
                         int& idx, float& tx, float& tz);
    bool findFoodStorage(float x, float z, bool& isBarn, int& idx,
                         float& tx, float& tz);
    bool selectBarnSite(int& bx, int& bz);
    void finishBarnConstruction(int bx, int bz);
    void refundBarnReservation();
    int findEligiblePartner(int viIdx) const;
    void tryWeeklyMate(int viIdx);
    int spawnChild(int parentIdx);

    // Snapshot / frame / day tint
    void updateDayTint(float phase);
    float nightFactor(float phase) const;
    void captureSnapshot();
    void publishFrame();
    void flushDirty();
    int addParticleVisual(float x, float y, float z,
                          float r, float g, float b, float a, float size);

    template <typename T>
    void writeVal(std::vector<uint8_t>& out, const T& v) const {
        const uint8_t* p = reinterpret_cast<const uint8_t*>(&v);
        out.insert(out.end(), p, p + sizeof(T));
    }
    template <typename T>
    bool readVal(const uint8_t*& p, const uint8_t* end, T& v) const {
        if (static_cast<size_t>(end - p) < sizeof(T)) return false;
        std::memcpy(&v, p, sizeof(T));
        p += sizeof(T);
        return true;
    }

    // --- Config / threading -------------------------------------------------
    std::mutex stateMutex_;
    std::mutex cmdMutex_;
    std::atomic<bool> paused_{false};
    std::atomic<float> simSpeed_{1.f};
    std::atomic<float> tickHz_{8.f};
    std::atomic<int> waterQuality_{1};
    std::atomic<int> terrainRevision_{1};
    std::atomic<bool> stopWorker_{false};
    std::atomic<bool> activityActive_{true};
    std::thread worker_;
    bool async_ = false;

    // --- Core state ---------------------------------------------------------
    VoxelWorld world_;
    WaterSystem water_;
    uint64_t seed_ = 0;
    Rng rng_;
    uint64_t tick_ = 0;
    float timeOfDay_ = 0.28f;
    int xpValue_ = 0;
    int levelValue_ = 1;
    int nextVillagerId_ = 0;
    int nextAnimalId_ = 0;
    int nextResourceId_ = 100;
    bool ambienceSpawned_ = false;
    float aiAccumulator_ = 0.f;
    float waterTickAccum_ = 0.f;
    int waterFlowSteps_ = 0;
    float waterGraceTimer_ = 0.f;
    float waterRecheckAccum_ = 0.f;
    bool waterMovedThisStep_ = false;
    float alpha_ = 1.f;
    uint32_t aiTickCounter_ = 0;

    // Day tint
    float lightDirX_ = 0.f, lightDirY_ = 1.f, lightDirZ_ = 0.f;
    float lightColorR_ = 1.f, lightColorG_ = 1.f, lightColorB_ = 1.f;
    float ambient_ = 0.65f;
    float dayPhase_ = 0.28f;
    float skyTintR_ = 0.5f, skyTintG_ = 0.7f, skyTintB_ = 0.9f;

    // HUD scalar cache
    int hudVillagers_ = 0, hudAnimals_ = 0, hudTrees_ = 0;
    float hudFood_ = 0.f;
    int hudStoredWood_ = 0, hudStoredFood_ = 0, hudBarns_ = 0, hudStockpiles_ = 0;
    int activeEntityCount_ = 0;
    static constexpr int kGrassQueueCap = 16384;
    std::unique_ptr<int32_t[]> grassQueue_;
    int grassHead_ = 0;
    int grassTail_ = 0;
    int grassCount_ = 0;

    uint32_t terrainGenCounter_ = 0;
    std::atomic<bool> generateRequested_{false};
    std::atomic<bool> terrainGenerating_{false};
    std::atomic<float> terrainGenProgress_{0.f};

    std::atomic<int> hudDirtyMeshed_{0};
    std::atomic<float> hudUploadMs_{0.f};

    // Command queue
    Command cmds_[512];
    int cmdHead_ = 0, cmdTail_ = 0;

    // --- Entities (SoA) -----------------------------------------------------
    int anCount_ = 0;
    int anId_[kMaxAnimals];
    int anKind_[kMaxAnimals];
    int anState_[kMaxAnimals];
    uint8_t anMoving_[kMaxAnimals];
    uint8_t anBirthReq_[kMaxAnimals];
    float anX_[kMaxAnimals], anY_[kMaxAnimals], anZ_[kMaxAnimals];
    float anYaw_[kMaxAnimals], anHealth_[kMaxAnimals], anHunger_[kMaxAnimals];
    float anHopPhase_[kMaxAnimals], anAge_[kMaxAnimals], anGestation_[kMaxAnimals];
    float anBreedCd_[kMaxAnimals], anHomeX_[kMaxAnimals], anHomeZ_[kMaxAnimals];
    float anTargetX_[kMaxAnimals], anTargetZ_[kMaxAnimals], anStateTimer_[kMaxAnimals];
    float anPackX_[kMaxAnimals], anPackZ_[kMaxAnimals];
    uint8_t anSex_[kMaxAnimals];   // AnimalSex
    uint8_t anStage_[kMaxAnimals]; // AnimalStage
    float anThirst_[kMaxAnimals];  // 0..100 fullness (100 = quenched)
    int anTargetId_[kMaxAnimals]; // generic target entity handle (-1 none)
    float anGrowth_[kMaxAnimals];  // 0..1 juvenile growth progress
    float anNextEggTime_[kMaxAnimals];  // wall-clock seconds
    float anNextMateTime_[kMaxAnimals]; // wall-clock seconds
    uint64_t anRng_[kMaxAnimals];

    int viCount_ = 0;
    int viId_[kMaxVillagers];
    int viState_[kMaxVillagers];
    uint8_t viSex_[kMaxVillagers]; // HumanSex
    uint8_t viMoving_[kMaxVillagers];
    uint8_t viCarryWood_[kMaxVillagers];
    uint8_t viCarryApple_[kMaxVillagers];
    uint8_t viCarryMeat_[kMaxVillagers];
    uint8_t viCarryRock_[kMaxVillagers];
    uint8_t viCarryOre_[kMaxVillagers];
    int viHouse_[kMaxVillagers];      // completed house index, -1 none
    uint8_t viDeathCause_[kMaxVillagers]; // 0 old/other, 1 starved, 2 thirst, 3 predator
    float viX_[kMaxVillagers], viY_[kMaxVillagers], viZ_[kMaxVillagers];
    float viYaw_[kMaxVillagers], viHunger_[kMaxVillagers], viThirst_[kMaxVillagers];
    float viEnergy_[kMaxVillagers];
    float viHealth_[kMaxVillagers], viBobPhase_[kMaxVillagers];
    float viTargetX_[kMaxVillagers], viTargetZ_[kMaxVillagers];
    int viTargetId_[kMaxVillagers];
    float viStateTimer_[kMaxVillagers], viGatherTimer_[kMaxVillagers];
    float viBuildTimer_[kMaxVillagers];
    float viHomeX_[kMaxVillagers], viHomeZ_[kMaxVillagers];
    int32_t viMateCd_[kMaxVillagers];
    uint64_t viRng_[kMaxVillagers];

    // Persistent ground stockpiles (small capacity, near settlement center).
    int spileCount_ = 0;
    int spileX_[kMaxStockpiles], spileZ_[kMaxStockpiles];
    int spileWood_[kMaxStockpiles], spileFood_[kMaxStockpiles];
    int spileRock_[kMaxStockpiles], spileOre_[kMaxStockpiles];

    // Built barns (large persistent storage).
    int barnCount_ = 0;
    int barnX_[kMaxBarns], barnY_[kMaxBarns], barnZ_[kMaxBarns];
    int barnWood_[kMaxBarns], barnFood_[kMaxBarns];
    int barnRock_[kMaxBarns], barnOre_[kMaxBarns];

    // Falling tree animation state (tilted tree rendered as an entity until
    // it lands, then it is replaced by a pile of dropped logs).
    struct FallingTree {
        float x = 0.f, y = 0.f, z = 0.f;
        float yaw = 0.f;        // fall direction (radians)
        float timer = 0.f;
        float duration = kTreeFallDuration;
        float trunkH = 0.f;
        float canopyR = 0.f;
        int style = 3;
    };
    FallingTree falling_[kMaxFallingTrees];
    int fallingCount_ = 0;

    // Human houses (5-phase construction, food storage, residents).
    int houseCount_ = 0;
    int houseX_[kMaxHouses], houseY_[kMaxHouses], houseZ_[kMaxHouses];
    int housePhase_[kMaxHouses];   // 0..4 under construction, 5 complete
    int houseWood_[kMaxHouses];    // delivered totals toward construction
    int houseRock_[kMaxHouses];
    int houseOre_[kMaxHouses];
    int houseFood_[kMaxHouses];    // stored food
    int houseResidents_[kMaxHouses];
    // Age the house was started at — decides which model it was built with
    // until the next age-up rebuilds it (see applyAgeUpgrades).
    int houseLevel_[kMaxHouses];
    // Community building kind per house slot (COMM_NONE for dwellings).
    uint8_t houseStyle_[kMaxHouses];
    // Sim-seconds banked toward the next community construction stage.
    float communityAccum_ = 0.f;
    // Current settlement age (1..kAgeCount), advanced by discoveries.
    int age_ = 1;
    // Ticks until the next full house-site ring scan (rate-limits
    // selectHouseSite when flat 9×9 sites keep being rejected).
    int houseScanCooldown_ = 0;

    // Death event broadcast (latest human death for HUD notification).
    int deathSerial_ = 0;
    int deathCause_ = 0;
    float deathX_ = 0.f, deathZ_ = 0.f;

    // Barn construction reservation/site state.
    bool barnSitePending_ = false;
    int barnReservedWood_ = 0;
    int barnSiteX_ = 0, barnSiteZ_ = 0;
    int barnBuilderId_ = -1;

    // Weekly mating + event counters.
    uint32_t mateWeekTicks_ = 0;
    bool mateCheckedWeek_ = false;
    int mateCheckCount_ = 0;
    int birthCount_ = 0;

    // Shoreline tile cache (rebuilt lazily from water cells).
    bool shoreDirty_ = true;
    uint64_t lastShoreRebuildTick_ = 0;
    std::unique_ptr<uint8_t[]> shoreBits_;

    // Persistent egg entities.
    int eggCount_ = 0;
    int eggId_[kMaxEggs];
    float eggX_[kMaxEggs], eggY_[kMaxEggs], eggZ_[kMaxEggs];
    float eggAge_[kMaxEggs];    // sim seconds since laid
    float eggSpoil_[kMaxEggs];  // sim seconds remaining before spoil
    uint8_t eggFertile_[kMaxEggs];
    int nextEggId_ = 1;

    // Dirt tiles queued to regrow into grass (fixed pool).
    int grassRegrowCount_ = 0;
    int grX_[kMaxGrassRegrow], grY_[kMaxGrassRegrow], grZ_[kMaxGrassRegrow];
    float grTimer_[kMaxGrassRegrow];

    // Wall-clock timer clock (unscaled by simSpeed) and event counters.
    float wallClockSeconds_ = 0.f;
    int eggsLaidCount_ = 0;
    int eggsHatchedCount_ = 0;
    int eggsSpoiledCount_ = 0;
    int eggsCollectedCount_ = 0;
    int eggsStolenCount_ = 0;
    int grassToDirtCount_ = 0;
    int grassRegrownCount_ = 0;
    int predatorFleeCount_ = 0;
    int cowMateAttempts_ = 0;
    int cowMateSuccess_ = 0;
    int cowBirthsCount_ = 0;
    int culledCount_ = 0;
    int waterDriedCount_ = 0;
    bool raining_ = false;
    float rainTimer_ = 0.f;
    // Age IV village life: weekly feast claim + nightly watch duty.
    bool feastActive_ = false;  // feast called; awaiting a claimant
    int feastClaimId_ = -1;     // villager id running the feast (-1 none)
    int watchId_ = -1;          // villager id on night watch (-1 none)
    int fenceNext_ = 0;         // next perimeter post slot (Age V fencing)
    bool fenceDone_ = false;    // the whole perimeter ring is posted
    // Age VI festival: seconds left in the village-wide civic procession,
    // plus a one-time watch beacon the first night watchman lights.
    float processionT_ = 0.f;
    bool watchBeaconLit_ = false;
    // Weather-cell state (cloud grouping / rain / storm), one anchor per cell.
    float wcX_[kMaxStormCells], wcZ_[kMaxStormCells];
    float wcAng_[kMaxStormCells];   // wandering heading (radians)
    float wcMoist_[kMaxStormCells]; // 0..1 moisture before rain starts
    float wcRainT_[kMaxStormCells]; // seconds of rain remaining
    float wcDryT_[kMaxStormCells];  // dry-break seconds before moisture rebuilds
    float wcStorm_[kMaxStormCells]; // 0..1 storm intensity while raining
    uint8_t clCell_[kMaxClouds];    // weather cell each cloud banks with
    float clDark_[kMaxClouds];      // 0..1 per-cloud storm shading
    // Decaying 0..1 white-flash punched through ambient/sky/light the tick
    // a lightning streak tears loose (see updateWeather step 6).
    float lightningFlash_ = 0.f;
    Rng wxRng_{7};                  // weather-only RNG; never touches rng_
    bool weatherEnabled_ = true;
    int telScratch_[TEL_SLOT_COUNT];

    // Water particles / acorns
    int ptCount_ = 0;
    float ptX_[kMaxParticles], ptY_[kMaxParticles], ptZ_[kMaxParticles], ptVy_[kMaxParticles];
    int ptKind_[kMaxParticles], ptBrush_[kMaxParticles];

    int acCount_ = 0;
    float acX_[kMaxAcorns], acY_[kMaxAcorns], acZ_[kMaxAcorns];
    float acVx_[kMaxAcorns], acVy_[kMaxAcorns], acVz_[kMaxAcorns];
    float acLife_[kMaxAcorns];
    uint8_t acLanded_[kMaxAcorns];

    // Resources
    int reCount_ = 0;
    int reId_[kMaxResources];
    int reKind_[kMaxResources];
    float reX_[kMaxResources], reY_[kMaxResources], reZ_[kMaxResources];
    float reAmount_[kMaxResources];
    uint8_t reAlive_[kMaxResources];

    // Saplings
    int spCount_ = 0;
    int spX_[kMaxSaplings], spZ_[kMaxSaplings], spBaseY_[kMaxSaplings];
    int spStyle_[kMaxSaplings], spStage_[kMaxSaplings];
    float spAge_[kMaxSaplings], spAcornTimer_[kMaxSaplings];
    int spNode_[kMaxSaplings];

    // Campfires / clouds / fireflies
    int cfCount_ = 0;
    float cfX_[kMaxCampfires], cfY_[kMaxCampfires], cfZ_[kMaxCampfires];

    int clCount_ = 0;
    float clX_[kMaxClouds], clZ_[kMaxClouds], clY_[kMaxClouds];
    float clScale_[kMaxClouds], clSpeed_[kMaxClouds], clSeed_[kMaxClouds];

    int ffCount_ = 0;
    float ffX_[kMaxFireflies], ffY_[kMaxFireflies], ffZ_[kMaxFireflies];
    float ffPhase_[kMaxFireflies], ffSpeed_[kMaxFireflies];

    // Flocking birds (fly only inside the atmosphere dome; occasional land).
    int brCount_ = 0;
    float brX_[kMaxBirds], brY_[kMaxBirds], brZ_[kMaxBirds];
    float brVx_[kMaxBirds], brVy_[kMaxBirds], brVz_[kMaxBirds];
    float brYaw_[kMaxBirds], brFlap_[kMaxBirds], brTimer_[kMaxBirds];
    uint8_t brState_[kMaxBirds];
    int8_t brFlock_[kMaxBirds];
    // Bird-only RNG: never advances rng_, so chicken/egg/etc. streams stay
    // identical to pre-bird builds when spawnAmbience runs.
    Rng brRng_{1};
    // Slowly drifting anchor each flock orbits / steers toward.
    float flockAnchorX_[kBirdFlockCount], flockAnchorZ_[kBirdFlockCount];
    float flockAnchorY_[kBirdFlockCount];

    // Spatial grids
    SpatialGrid predatorGrid_;
    SpatialGrid herbivoreGrid_;
    SpatialGrid threatGrid_;
    SpatialGrid foodGrid_;
    SpatialGrid treeGrid_;
    SpatialGrid shoreGrid_;
    SpatialGrid barnFreeGrid_;
    SpatialGrid stockpileFreeGrid_;
    SpatialGrid storageFoodGrid_;
    // Allocated once on the heap to keep Simulation small enough for stack
    // allocation in host tests / callers.
    std::unique_ptr<SpatialGrid> chickenGrid_;
    std::unique_ptr<SpatialGrid> cowGrid_;
    std::unique_ptr<SpatialGrid> pigGrid_;
    std::unique_ptr<SpatialGrid> duckGrid_;
    std::unique_ptr<SpatialGrid> goatGrid_;
    std::unique_ptr<SpatialGrid> eggGrid_;
    float herdCX_[ANIMAL_KIND_COUNT];
    float herdCZ_[ANIMAL_KIND_COUNT];
    int herdCount_[ANIMAL_KIND_COUNT];

    // Visual interpolation double buffers
    VisualVillagers prevVisV_;
    VisualVillagers nextVisV_;
    VisualAnimals prevVisA_;
    VisualAnimals nextVisA_;

    // --- Dirty chunk handoff ------------------------------------------------
    std::mutex dirtyMutex_;
    DirtyRingEntry dirtyRing_[kDirtyRingCap];
    int dirtyHead_ = 0;
    int dirtyTail_ = 0;
    int dirtyRingCount_ = 0;
    std::atomic<int> dirtyPending_{0};

    // --- Frame double buffer ------------------------------------------------
    std::mutex frameMutex_;
    std::unique_ptr<uint8_t[]> frameBuf_[2];
    int frameActive_ = 0;

    // --- Profiling ----------------------------------------------------------
    int profTickCount_ = 0;
    double profTickNsSum_ = 0.0;
    double profTickNsMax_ = 0.0;
    double profAiNsSum_ = 0.0;
    double profWaterNsSum_ = 0.0;
};

} // namespace sim
