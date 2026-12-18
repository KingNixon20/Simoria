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
constexpr int kMaxParticles = 700;
constexpr int kMaxAcorns = 160;
constexpr int kMaxResources = 768;
constexpr int kMaxSaplings = 256;
constexpr int kMaxCampfires = 64;
constexpr int kMaxClouds = 16;
constexpr int kMaxFireflies = 64;

constexpr float kElementGravity = 110.f;
constexpr float kAcornGravity = 78.f;
constexpr float kAcornRestSeconds = 12.f;
constexpr float kWaterSettleGraceSeconds = 45.f;
constexpr float kWaterRecheckInterval = 0.5f;
constexpr int kWaterSlopeLookahead = 14;
constexpr float kDayLengthSeconds = 120.f;
constexpr float kObjectRangeScale = 2.f * 6.f; // RESOLUTION * OBJECT_SCALE
constexpr int kObjectSize = 12;                 // 2 * 6
constexpr int kInitialRockLayers = 2;

constexpr float kAiStaggerDt = 2.f; // 2 cohorts -> each entity updates every 2 ticks

enum CommandType : int {
    CMD_SPAWN_ELEMENT = 0,
    CMD_PLACE_OBJECT = 1,
    CMD_TERRAIN_TOOL = 2,
    CMD_INTERACT = 3,
    CMD_SKIP_DAY = 4,
    CMD_SKIP_NIGHT = 5,
    CMD_GENERATE_TERRAIN = 6,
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
    float health[kMaxVillagers], bobPhase[kMaxVillagers];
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
    int terrainChunkCount();
    int downloadTerrainChunks(uint8_t* dst, int startOrdinal, int maxChunks);
    void downloadColumnMaps(int16_t* heights, int16_t* tops, int startCol, int count);

    // --- Diagnostics --------------------------------------------------------
    uint64_t currentTick() const { return tick_; }
    int waterCellCount() const { return water_.cellCount(); }
    int activeWaterCount() const { return water_.activeCount(); }

private:
    void resetLocked(uint64_t seed, int sx, int sy, int sz, int waterLevel);
    void ensureGenBuffers(int sx, int sz);
    void generateTerrainInternal();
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
    void placeHumanCamp(int cx, int cz, int baseY);
    void setBlockTracked(int x, int y, int z, uint8_t type);
    void applyTerrainTool(int tool, float worldX, float worldZ, int brush);

    void wakeWaterAround(int x, int y, int z);
    void wakeWaterCell(int x, int y, int z);
    void stepWaterFlow(int budget);
    void moveWater(int x, int y, int z, int nx, int ny, int nz);

    // Entities
    int addAnimal(int id, int kind, float x, float z, float y);
    int addVillager(int id, float x, float z, float y);
    void removeAnimalAt(int idx);
    void removeVillagerAt(int idx);
    void updateAnimal(int i, float dt, float centerX, float centerZ, float worldBounds,
                      float herdCX, float herdCZ, int herdCount);
    void updateVillager(int i, float dt, float centerX, float centerZ, float worldBounds);
    void moveVillagerBehavior(int i, float dt, float centerX, float centerZ, float worldBounds);
    void moveAnimalMovement(int i, float dt, float centerX, float centerZ, float worldBounds);
    void rebuildSpatialGrids();
    void farmMatchmaking();
    void processBirths();
    void processDeadEntities();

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
    bool tryGerminateAcorn(int ix, int iz, int groundTop);
    void harvestResource(int resIdx, int kind, float fromX, float fromZ);
    void placeHutBlock(int x, int z);
    void placeCampfireCluster(int fx, int baseY, int fz);
    void spawnAmbience();
    void awardXp(int amount);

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
    std::atomic<float> tickHz_{10.f};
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
    int activeEntityCount_ = 0;
    std::unique_ptr<int16_t[]> genHeights_;
    std::unique_ptr<uint8_t[]> genTop_;
    int genCols_ = 0;
    uint32_t terrainGenCounter_ = 0;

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
    uint64_t anRng_[kMaxAnimals];

    int viCount_ = 0;
    int viId_[kMaxVillagers];
    int viState_[kMaxVillagers];
    uint8_t viMoving_[kMaxVillagers];
    float viX_[kMaxVillagers], viY_[kMaxVillagers], viZ_[kMaxVillagers];
    float viYaw_[kMaxVillagers], viHunger_[kMaxVillagers], viEnergy_[kMaxVillagers];
    float viHealth_[kMaxVillagers], viBobPhase_[kMaxVillagers];
    float viTargetX_[kMaxVillagers], viTargetZ_[kMaxVillagers];
    float viStateTimer_[kMaxVillagers], viGatherTimer_[kMaxVillagers];
    float viHomeX_[kMaxVillagers], viHomeZ_[kMaxVillagers];
    float viPreferredWood_[kMaxVillagers];
    uint64_t viRng_[kMaxVillagers];
    int viHarvestReq_[kMaxVillagers];
    int viHarvestKind_[kMaxVillagers];
    int viHutReqX_[kMaxVillagers];
    int viHutReqZ_[kMaxVillagers];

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

    // Spatial grids
    SpatialGrid predatorGrid_;
    SpatialGrid herbivoreGrid_;
    SpatialGrid threatGrid_;
    SpatialGrid foodGrid_;
    SpatialGrid treeGrid_;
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
