#include "simulation.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace sim {

namespace {
constexpr float kSandColor[3] = {0.88f, 0.76f, 0.52f};
constexpr float kDirtColor[3] = {0.62f, 0.42f, 0.24f};
constexpr float kWaterColor[3] = {0.16f, 0.48f, 0.86f};
constexpr float kGrassColor[3] = {0.40f, 0.70f, 0.29f};
inline void putU32(uint8_t* buf, int off, uint32_t v) {
    std::memcpy(buf + off, &v, 4);
}
inline void putI32(uint8_t* buf, int off, int32_t v) {
    std::memcpy(buf + off, &v, 4);
}
inline void putF32(uint8_t* buf, int off, float v) {
    std::memcpy(buf + off, &v, 4);
}
inline void putI64(uint8_t* buf, int off, int64_t v) {
    std::memcpy(buf + off, &v, 8);
}
} // namespace

void Simulation::updateDayTint(float phase) {
    float sunAngle = (phase - 0.25f) * 2.f * 3.14159265358979f;
    float elevation = std::sin(sunAngle);
    float azimuth = std::cos(sunAngle);
    float daylight = smoothstep(clampf((elevation + 0.12f) / 0.30f, 0.f, 1.f));
    float warm = 1.f - std::fabs(elevation);
    float lightR = lerp(0.55f, 1.f, daylight) * lerp(1.f, 1.12f, warm);
    float lightG = lerp(0.58f, 0.98f, daylight) * lerp(1.f, 0.92f, warm * 0.6f);
    float lightB = lerp(0.72f, 0.92f, daylight) * lerp(1.05f, 0.88f, warm);
    float lx = azimuth * 0.55f;
    float ly = std::max(0.12f, elevation * 0.85f + 0.35f);
    float lz = std::sin(sunAngle * 0.7f) * 0.35f;
    float llen = std::max(0.001f, std::sqrt(lx * lx + ly * ly + lz * lz));
    lightDirX_ = lx / llen;
    lightDirY_ = ly / llen;
    lightDirZ_ = lz / llen;
    lightColorR_ = lightR;
    lightColorG_ = lightG;
    lightColorB_ = lightB;
    ambient_ = 0.35f + 0.55f * daylight;
    dayPhase_ = phase;
    skyTintR_ = lerp(0.08f, 0.72f, daylight) + warm * 0.08f;
    skyTintG_ = lerp(0.10f, 0.78f, daylight);
    skyTintB_ = lerp(0.18f, 0.88f, daylight);
}

float Simulation::nightFactor(float phase) const {
    float elevation = std::sin((phase - 0.25f) * 2.f * 3.14159265358979f);
    return smoothstep(clampf((-elevation + 0.10f) / 0.28f, 0.f, 1.f));
}

void Simulation::captureSnapshot() {
    // Double buffer the visual entity snapshot.
    std::swap(prevVisV_, nextVisV_);
    nextVisV_.count = 0;
    int aliveV = 0;
    for (int i = 0; i < viCount_ && nextVisV_.count < kFrameVillagerCap; ++i) {
        if (viHealth_[i] <= 0.f) continue;
        ++aliveV;
        int o = nextVisV_.count++;
        nextVisV_.id[o] = viId_[i];
        nextVisV_.state[o] = viState_[i];
        nextVisV_.moving[o] = viMoving_[i];
        nextVisV_.x[o] = viX_[i];
        nextVisV_.y[o] = viY_[i];
        nextVisV_.z[o] = viZ_[i];
        nextVisV_.yaw[o] = viYaw_[i];
        nextVisV_.hunger[o] = viHunger_[i];
        nextVisV_.energy[o] = viEnergy_[i];
        nextVisV_.health[o] = viHealth_[i];
        nextVisV_.bobPhase[o] = viBobPhase_[i];
        nextVisV_.thirst[o] = viThirst_[i];
        uint32_t wood = static_cast<uint32_t>(std::min(15, static_cast<int>(viCarryWood_[i])));
        uint32_t food = static_cast<uint32_t>(std::min(15,
            static_cast<int>(viCarryApple_[i]) + static_cast<int>(viCarryMeat_[i])));
        uint32_t rock = static_cast<uint32_t>(std::min(15, static_cast<int>(viCarryRock_[i])));
        uint32_t ore = static_cast<uint32_t>(std::min(15, static_cast<int>(viCarryOre_[i])));
        nextVisV_.carry[o] = wood | (food << 4) | (rock << 8) | (ore << 12);
    }

    std::swap(prevVisA_, nextVisA_);
    nextVisA_.count = 0;
    int aliveA = 0;
    for (int i = 0; i < anCount_ && nextVisA_.count < kFrameAnimalCap; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        ++aliveA;
        const AnimalKindInfo& info = animalKindInfo(anKind_[i]);
        float growth = 1.f;
        if (info.isFarm) {
            float m = info.maturitySeconds;
            growth = m <= 0.f ? 1.f : (0.45f + 0.55f * clampf(anAge_[i] / m, 0.f, 1.f));
        }
        int o = nextVisA_.count++;
        nextVisA_.id[o] = anId_[i];
        nextVisA_.kind[o] = anKind_[i];
        nextVisA_.state[o] = anState_[i];
        nextVisA_.moving[o] = anMoving_[i];
        nextVisA_.x[o] = anX_[i];
        nextVisA_.y[o] = anY_[i];
        nextVisA_.z[o] = anZ_[i];
        nextVisA_.yaw[o] = anYaw_[i];
        nextVisA_.health[o] = anHealth_[i];
        nextVisA_.hunger[o] = anHunger_[i];
        nextVisA_.hopPhase[o] = anHopPhase_[i];
        nextVisA_.growth[o] = growth;
    }

    // Persistent eggs render as small EGG-kind snapshots.
    for (int i = 0; i < eggCount_ && nextVisA_.count < kFrameAnimalCap; ++i) {
        int o = nextVisA_.count++;
        nextVisA_.id[o] = 1000000 + eggId_[i];
        nextVisA_.kind[o] = EGG;
        nextVisA_.state[o] = REST;
        nextVisA_.moving[o] = 0;
        nextVisA_.x[o] = eggX_[i];
        nextVisA_.y[o] = eggY_[i];
        nextVisA_.z[o] = eggZ_[i];
        nextVisA_.yaw[o] = 0.f;
        nextVisA_.health[o] = 1.f;
        nextVisA_.hunger[o] = eggFertile_[i] ? 1.f : 0.f;
        nextVisA_.hopPhase[o] = 0.f;
        nextVisA_.growth[o] = 0.82f;
    }

    int trees = 0;
    float food = 0.f;
    for (int i = 0; i < reCount_; ++i) {
        if (!reAlive_[i]) continue;
        if (reKind_[i] == TREE) ++trees;
        else if (reKind_[i] == BERRY || reKind_[i] == CROP) food += reAmount_[i];
    }
    hudVillagers_ = aliveV;
    hudAnimals_ = aliveA;
    hudTrees_ = trees;
    hudFood_ = food;
    hudStoredWood_ = totalStoredWood();
    hudStoredFood_ = totalStoredFood();
    hudBarns_ = barnCount_;
    hudStockpiles_ = spileCount_;
    activeEntityCount_ = aliveV + aliveA + eggCount_;

    // Ecology telemetry counters.
    for (int k = 0; k < TEL_SLOT_COUNT; ++k) telScratch_[k] = 0;
    for (int i = 0; i < anCount_; ++i) {
        if (anHealth_[i] <= 0.f) continue;
        int kd = anKind_[i];
        bool juvenile = anStage_[i] == STAGE_JUVENILE;
        if (kd == CHICKEN) {
            ++telScratch_[TEL_CHICKENS];
            if (juvenile) ++telScratch_[TEL_CHICKS];
            else if (anSex_[i] == ANIMAL_SEX_FEMALE) ++telScratch_[TEL_CHICKEN_FEMALES];
        } else if (kd == COW) {
            ++telScratch_[TEL_COWS];
            if (juvenile) ++telScratch_[TEL_CALVES];
            else if (anSex_[i] == ANIMAL_SEX_FEMALE) ++telScratch_[TEL_COW_FEMALES];
        }
    }
    telScratch_[TEL_EGGS] = eggCount_;
    telScratch_[TEL_GRASS_TO_DIRT] = grassToDirtCount_;
    telScratch_[TEL_PREDATOR_FLEES] = predatorFleeCount_;
    telScratch_[TEL_EGGS_LAID] = eggsLaidCount_;
    telScratch_[TEL_EGGS_HATCHED] = eggsHatchedCount_;
    telScratch_[TEL_EGGS_SPOILED] = eggsSpoiledCount_;
    telScratch_[TEL_EGGS_COLLECTED] = eggsCollectedCount_;
    telScratch_[TEL_EGGS_STOLEN] = eggsStolenCount_;
    telScratch_[TEL_COW_MATE_ATTEMPTS] = cowMateAttempts_;
    telScratch_[TEL_COW_MATE_SUCCESS] = cowMateSuccess_;
    telScratch_[TEL_COW_BIRTHS] = cowBirthsCount_;
    telScratch_[TEL_GRASS_REGROWN] = grassRegrownCount_;
    telScratch_[TEL_CULLED] = culledCount_;
    telScratch_[TEL_WATER_DRIED] = waterDriedCount_;
    telScratch_[TEL_RAIN_ACTIVE] =
        (raining_ || wcRainT_[0] > 0.f || wcRainT_[1] > 0.f || wcRainT_[2] > 0.f) ? 1 : 0;
    {
        float storm = wcStorm_[0];
        if (wcStorm_[1] > storm) storm = wcStorm_[1];
        if (wcStorm_[2] > storm) storm = wcStorm_[2];
        telScratch_[TEL_STORM] = static_cast<int>(storm * 100.f);
    }
    telScratch_[TEL_AGE] = age_;
    telScratch_[TEL_COMMUNITY] = communityTotal();
    telScratch_[TEL_COMMUNITY_DONE] = communityCompleted();
}

void Simulation::publishFrame() {
    int write = 1 - frameActive_;
    uint8_t* buf = frameBuf_[write].get();
    std::memset(buf, 0, kFrameBytes);

    putU32(buf, 0, kFrameMagic);
    putI32(buf, 4, kFrameVersion);
    putI64(buf, 8, static_cast<int64_t>(tick_));
    putF32(buf, 16, timeOfDay_);
    putF32(buf, 20, paused_.load(std::memory_order_relaxed)
                          ? 0.f
                          : simSpeed_.load(std::memory_order_relaxed));
    putF32(buf, 24, lightDirX_);
    putF32(buf, 28, lightDirY_);
    putF32(buf, 32, lightDirZ_);
    putF32(buf, 36, lightColorR_);
    putF32(buf, 40, lightColorG_);
    putF32(buf, 44, lightColorB_);
    putF32(buf, 48, ambient_);
    putF32(buf, 52, dayPhase_);
    putF32(buf, 56, skyTintR_);
    putF32(buf, 60, skyTintG_);
    putF32(buf, 64, skyTintB_);
    putI32(buf, 68, hudVillagers_);
    putI32(buf, 72, hudAnimals_);

    // --- Interpolated villagers -----------------------------------------
    int vWritten = 0;
    for (int i = 0; i < nextVisV_.count; ++i) {
        int id = nextVisV_.id[i];
        int prevIdMatch = -1;
        if (i < prevVisV_.count && prevVisV_.id[i] == id) prevIdMatch = i;
        float x, y, z, yaw, bob;
        if (prevIdMatch >= 0) {
            float a = alpha_;
            x = lerp(prevVisV_.x[i], nextVisV_.x[i], a);
            y = lerp(prevVisV_.y[i], nextVisV_.y[i], a);
            z = lerp(prevVisV_.z[i], nextVisV_.z[i], a);
            yaw = lerpAngle(prevVisV_.yaw[i], nextVisV_.yaw[i], a);
            bob = lerp(prevVisV_.bobPhase[i], nextVisV_.bobPhase[i], a);
        } else {
            x = nextVisV_.x[i]; y = nextVisV_.y[i]; z = nextVisV_.z[i];
            yaw = nextVisV_.yaw[i]; bob = nextVisV_.bobPhase[i];
        }
        int o = kFrameVillagersOffset + vWritten * kVillagerStride * 4;
        putI32(buf, o + 0, id);
        putI32(buf, o + 4, nextVisV_.state[i]);
        putF32(buf, o + 8, x);
        putF32(buf, o + 12, y);
        putF32(buf, o + 16, z);
        putF32(buf, o + 20, yaw);
        putF32(buf, o + 24, nextVisV_.hunger[i]);
        putF32(buf, o + 28, nextVisV_.energy[i]);
        putF32(buf, o + 32, nextVisV_.health[i]);
        putI32(buf, o + 36, nextVisV_.moving[i] ? 1 : 0);
        putF32(buf, o + 40, bob);
        putF32(buf, o + 44, nextVisV_.thirst[i]);
        if (vWritten < kFrameVillagerCap) {
            putI32(buf, kFrameCarryOffset + vWritten * 4,
                   static_cast<int32_t>(nextVisV_.carry[i]));
        }
        ++vWritten;
    }
    putI32(buf, 68, vWritten);
    putI32(buf, kFrameDeathSerialOffset, deathSerial_);
    putI32(buf, kFrameDeathCauseOffset, deathCause_);

    // --- Falling trees (animated felling) --------------------------------
    int fWritten = 0;
    for (int i = 0; i < fallingCount_ && fWritten < kFrameFallingCap; ++i) {
        const FallingTree& ft = falling_[i];
        int o = kFrameFallingOffset + fWritten * kFallingStride * 4;
        putF32(buf, o + 0, ft.x);
        putF32(buf, o + 4, ft.y);
        putF32(buf, o + 8, ft.z);
        putF32(buf, o + 12, ft.yaw);
        putF32(buf, o + 16, clampf(ft.timer / std::max(0.01f, ft.duration), 0.f, 1.f));
        putF32(buf, o + 20, ft.trunkH);
        putF32(buf, o + 24, static_cast<float>(ft.style));
        putF32(buf, o + 28, ft.canopyR);
        ++fWritten;
    }
    putI32(buf, kFrameFallingCountOffset, fWritten);

    // --- Interpolated animals -------------------------------------------
    int aWritten = 0;
    for (int i = 0; i < nextVisA_.count; ++i) {
        int id = nextVisA_.id[i];
        int prevIdMatch = -1;
        if (i < prevVisA_.count && prevVisA_.id[i] == id) prevIdMatch = i;
        float x, y, z, yaw, hop;
        if (prevIdMatch >= 0) {
            float a = alpha_;
            x = lerp(prevVisA_.x[i], nextVisA_.x[i], a);
            y = lerp(prevVisA_.y[i], nextVisA_.y[i], a);
            z = lerp(prevVisA_.z[i], nextVisA_.z[i], a);
            yaw = lerpAngle(prevVisA_.yaw[i], nextVisA_.yaw[i], a);
            hop = lerp(prevVisA_.hopPhase[i], nextVisA_.hopPhase[i], a);
        } else {
            x = nextVisA_.x[i]; y = nextVisA_.y[i]; z = nextVisA_.z[i];
            yaw = nextVisA_.yaw[i]; hop = nextVisA_.hopPhase[i];
        }
        int o = kFrameAnimalsOffset + aWritten * kAnimalStride * 4;
        putI32(buf, o + 0, id);
        putI32(buf, o + 4, nextVisA_.kind[i]);
        putI32(buf, o + 8, nextVisA_.state[i]);
        putF32(buf, o + 12, x);
        putF32(buf, o + 16, y);
        putF32(buf, o + 20, z);
        putF32(buf, o + 24, yaw);
        putF32(buf, o + 28, nextVisA_.health[i]);
        putF32(buf, o + 32, nextVisA_.hunger[i]);
        putI32(buf, o + 36, nextVisA_.moving[i] ? 1 : 0);
        putF32(buf, o + 40, hop);
        putF32(buf, o + 44, nextVisA_.growth[i]);
        ++aWritten;
    }
    putI32(buf, 72, aWritten);

    // --- Particles -------------------------------------------------------
    int pCount = 0;
    auto emitParticle = [&](float x, float y, float z, float r, float g, float b,
                            float a, float size, float flavor = 0.f) {
        if (pCount >= kFrameParticleCap) return;
        int o = kFrameParticlesOffset + pCount * kParticleStride * 4;
        putF32(buf, o + 0, x);
        putF32(buf, o + 4, y);
        putF32(buf, o + 8, z);
        putF32(buf, o + 12, r);
        putF32(buf, o + 16, g);
        putF32(buf, o + 20, b);
        putF32(buf, o + 24, a);
        putF32(buf, o + 28, size);
        putF32(buf, o + 32, flavor);
        ++pCount;
    };
    for (int i = 0; i < ptCount_; ++i) {
        if (ptKind_[i] == kVisualRainKind) {
            // Weather visuals carry their flavor + a velocity-scaled streak
            // length so the renderer can draw falling drops and bolts that
            // bridge the gap between simulation ticks.
            const bool bolt = ptBrush_[i] == 2;
            const float fall = std::fabs(ptVy_[i]);
            if (bolt) {
                emitParticle(ptX_[i], ptY_[i], ptZ_[i], 1.f, 0.97f, 0.72f, 0.95f,
                             clampf(fall * 0.10f, 2.5f, 6.f), 2.f);
            } else {
                emitParticle(ptX_[i], ptY_[i], ptZ_[i], 0.62f, 0.78f, 0.97f, 0.85f,
                             clampf(fall * 0.10f, 1.5f, 4.5f), 1.f);
            }
            continue;
        }
        const float* col = ptKind_[i] == SAND ? kSandColor
                            : ptKind_[i] == DIRT ? kDirtColor
                            : ptKind_[i] == GRASS_ELEM ? kGrassColor : kWaterColor;
        float grain = ptKind_[i] == SAND ? 1.6f + ptBrush_[i] * 0.55f
                      : ptKind_[i] == DIRT ? 1.8f + ptBrush_[i] * 0.62f
                      : ptKind_[i] == GRASS_ELEM ? 1.8f + ptBrush_[i] * 0.62f
                                           : 2.2f + ptBrush_[i] * 0.75f;
        emitParticle(ptX_[i], ptY_[i], ptZ_[i], col[0], col[1], col[2], 1.f, grain);
    }
    for (int i = 0; i < acCount_; ++i) {
        emitParticle(acX_[i], acY_[i] + 0.85f, acZ_[i], 0.56f, 0.36f, 0.16f, 1.f, 1.75f);
    }
    if (cfCount_ > 0) {
        auto now = std::chrono::steady_clock::now().time_since_epoch();
        float nowSec = static_cast<float>(std::chrono::duration<double>(now).count());
        for (int ci = 0; ci < cfCount_; ++ci) {
            for (int k = 0; k < 4; ++k) {
                float t = std::fmod(nowSec + k * 0.37f, 1.f);
                float rise = t * 10.8f;
                float flicker = 0.7f + 0.3f * std::sin(t * 20.f + k);
                float x = cfX_[ci] + 0.5f + std::sin(t * 6.f + k) * 0.96f;
                float y = cfY_[ci] + 1.1f + rise;
                float z = cfZ_[ci] + 0.5f + std::cos(t * 5.f + k) * 0.96f;
                emitParticle(x, y, z, 1.f, 0.55f + 0.25f * flicker, 0.2f,
                             (1.f - t) * 0.85f, 0.96f + 0.84f * (1.f - t));
            }
        }
    }
    float nf = nightFactor(timeOfDay_);
    if (nf > 0.15f) {
        for (int i = 0; i < ffCount_; ++i) {
            float twinkle = 0.5f + 0.5f * std::sin(ffPhase_[i] * 3.f);
            emitParticle(ffX_[i], ffY_[i], ffZ_[i], 0.85f, 0.95f, 0.55f,
                         nf * twinkle * 0.9f, 0.72f + 0.48f * twinkle);
        }
    }
    putI32(buf, 76, pCount);

    // --- Clouds ----------------------------------------------------------
    int cWritten = 0;
    for (int i = 0; i < clCount_ && cWritten < kFrameCloudCap; ++i) {
        int o = kFrameCloudsOffset + cWritten * kCloudStride * 4;
        putF32(buf, o + 0, clX_[i]);
        putF32(buf, o + 4, clY_[i]);
        putF32(buf, o + 8, clZ_[i]);
        putF32(buf, o + 12, clScale_[i]);
        putF32(buf, o + 16, clSpeed_[i]);
        putF32(buf, o + 20, clSeed_[i]);
        putF32(buf, o + 24, clDark_[i]);
        ++cWritten;
    }
    putI32(buf, 80, cWritten);

    // --- Birds -----------------------------------------------------------
    int bWritten = 0;
    for (int i = 0; i < brCount_ && bWritten < kFrameBirdCap; ++i) {
        int o = kFrameBirdsOffset + bWritten * kBirdStride * 4;
        putF32(buf, o + 0, brX_[i]);
        putF32(buf, o + 4, brY_[i]);
        putF32(buf, o + 8, brZ_[i]);
        putF32(buf, o + 12, brYaw_[i]);
        putF32(buf, o + 16, brFlap_[i]);
        putF32(buf, o + 20, static_cast<float>(brState_[i]));
        putF32(buf, o + 24, static_cast<float>(brFlock_[i]));
        ++bWritten;
    }
    putI32(buf, kFrameBirdCountOffset, bWritten);

    // --- Campfires -------------------------------------------------------
    int cfWritten = 0;
    for (int i = 0; i < cfCount_ && cfWritten < kFrameCampfireCap; ++i) {
        int o = kFrameCampfiresOffset + cfWritten * kCampfireStride * 4;
        putF32(buf, o + 0, cfX_[i]);
        putF32(buf, o + 4, cfY_[i]);
        putF32(buf, o + 8, cfZ_[i]);
        ++cfWritten;
    }
    putI32(buf, 84, cfWritten);
    putI32(buf, 88, hudTrees_);
    putF32(buf, 92, hudFood_);
    putI32(buf, 96, xpValue_);
    putI32(buf, 100, levelValue_);
    putI32(buf, 104, water_.cellCount());
    putI32(buf, 108, water_.activeCount());
    putI32(buf, 112, waterFlowSteps_);
    putF32(buf, 116, waterGraceTimer_);
    putI32(buf, 120, profTickCount_);
    float tickAvg = profTickCount_ > 0
        ? static_cast<float>(profTickNsSum_ / 1e6 / profTickCount_) : 0.f;
    float aiAvg = profTickCount_ > 0
        ? static_cast<float>(profAiNsSum_ / 1e6 / profTickCount_) : 0.f;
    float waterAvg = profTickCount_ > 0
        ? static_cast<float>(profWaterNsSum_ / 1e6 / profTickCount_) : 0.f;
    putF32(buf, 124, tickAvg);
    putF32(buf, 128, static_cast<float>(profTickNsMax_ / 1e6));
    putF32(buf, 132, aiAvg);
    putF32(buf, 136, waterAvg);
    putI32(buf, 140, hudDirtyMeshed_.load(std::memory_order_relaxed));
    putI32(buf, 144, world_.dirtyChunkCount() + dirtyPending_.load(std::memory_order_relaxed));
    putI32(buf, 148, activeEntityCount_);
    putF32(buf, 152, hudUploadMs_.load(std::memory_order_relaxed));
    putI32(buf, 156, terrainRevision_.load(std::memory_order_relaxed));
    // Persistent resource economy + human debug telemetry.
    putI32(buf, 160, hudStoredWood_);
    putI32(buf, 164, hudStoredFood_);
    putI32(buf, 168, hudBarns_);
    putI32(buf, 172, birthCount_);
    putI32(buf, 176, mateCheckCount_);
    putI32(buf, 180, hudStockpiles_);
    for (int k = 0; k < TEL_SLOT_COUNT; ++k) {
        putI32(buf, kFrameTelemetryOffset + k * 4, telScratch_[k]);
    }

    std::lock_guard<std::mutex> lk(frameMutex_);
    frameActive_ = write;
}

int Simulation::pollFrame(uint8_t* dst, int bytes) {
    if (!dst || bytes < kFrameBytes) return 0;
    std::lock_guard<std::mutex> lk(frameMutex_);
    std::memcpy(dst, frameBuf_[frameActive_].get(), kFrameBytes);
    return 1;
}

void Simulation::flushDirty() {
    if (world_.dirtyChunkCount() <= 0) {
        std::lock_guard<std::mutex> lk(dirtyMutex_);
        dirtyPending_.store(dirtyRingCount_, std::memory_order_relaxed);
        return;
    }
    std::lock_guard<std::mutex> lk(dirtyMutex_);
    int total = world_.totalChunks();
    for (int ci = 0; ci < total; ++ci) {
        if (dirtyRingCount_ >= kDirtyRingCap) break;
        uint8_t flags = world_.dirtyFlags(ci);
        if (flags == 0) continue;
        const uint8_t* bytes = world_.chunkBytes(ci);
        if (bytes) {
            DirtyRingEntry& e = dirtyRing_[dirtyTail_];
            e.index = ci;
            e.flags = flags;
            std::memcpy(e.data, bytes, kChunkVolume);
            dirtyTail_ = (dirtyTail_ + 1) % kDirtyRingCap;
            ++dirtyRingCount_;
        }
        world_.clearDirty(ci);
    }
    dirtyPending_.store(dirtyRingCount_, std::memory_order_relaxed);
}

int Simulation::pollDirty(uint8_t* dst, int maxEntries) {
    if (!dst || maxEntries <= 0) return 0;
    std::lock_guard<std::mutex> lk(dirtyMutex_);
    int count = std::min(maxEntries, dirtyRingCount_);
    int32_t c = count;
    std::memcpy(dst, &c, sizeof(int32_t));
    for (int i = 0; i < count; ++i) {
        DirtyRingEntry& e = dirtyRing_[dirtyHead_];
        uint8_t* out = dst + 4 + i * kDirtyEntryBytes;
        std::memcpy(out, &e.index, sizeof(int32_t));
        std::memcpy(out + 4, &e.flags, sizeof(uint32_t));
        std::memcpy(out + 8, e.data, kChunkVolume);
        dirtyHead_ = (dirtyHead_ + 1) % kDirtyRingCap;
        --dirtyRingCount_;
    }
    dirtyPending_.store(dirtyRingCount_, std::memory_order_relaxed);
    return count;
}

void Simulation::reportMeshStats(int dirtyMeshed, float uploadMs) {
    hudDirtyMeshed_.store(dirtyMeshed, std::memory_order_relaxed);
    hudUploadMs_.store(uploadMs, std::memory_order_relaxed);
}

void Simulation::drainCommands() {
    if (generateRequested_.exchange(false, std::memory_order_acq_rel)) {
        generateTerrainInternal();
    }
    std::lock_guard<std::mutex> lk(stateMutex_);
    processCommands();
    captureSnapshot();
    flushDirty();
    publishFrame();
}

void Simulation::uploadChunks(const uint8_t* packed, int count) {
    std::lock_guard<std::mutex> lk(stateMutex_);
    world_.uploadChunks(packed, count);
    {
        std::lock_guard<std::mutex> dlk(dirtyMutex_);
        dirtyHead_ = dirtyTail_ = dirtyRingCount_ = 0;
        dirtyPending_.store(0, std::memory_order_relaxed);
    }
}

// ---------------------------------------------------------------------------
// Save / load (native ecosystem payload, version 1)
// ---------------------------------------------------------------------------
std::vector<uint8_t> Simulation::exportState() {
    std::lock_guard<std::mutex> lk(stateMutex_);
    std::vector<uint8_t> out;
    out.reserve(1 << 16);
    int32_t version = 4;
    writeVal(out, version);
    writeVal(out, seed_);
    writeVal(out, timeOfDay_);
    writeVal(out, tick_);
    writeVal(out, xpValue_);
    writeVal(out, levelValue_);
    writeVal(out, nextVillagerId_);
    writeVal(out, nextAnimalId_);
    writeVal(out, nextResourceId_);
    uint8_t amb = ambienceSpawned_ ? 1 : 0;
    writeVal(out, amb);
    writeVal(out, rng_.exportState());
    writeVal(out, waterFlowSteps_);
    writeVal(out, waterGraceTimer_);
    writeVal(out, waterRecheckAccum_);
    writeVal(out, waterTickAccum_);
    writeVal(out, alpha_);
    writeVal(out, aiAccumulator_);
    writeVal(out, aiTickCounter_);
    int32_t pendingSnapshot = dirtyPending_.load(std::memory_order_relaxed);
    writeVal(out, pendingSnapshot);
    writeVal(out, mateWeekTicks_);
    uint8_t mcw = mateCheckedWeek_ ? 1 : 0;
    writeVal(out, mcw);
    writeVal(out, mateCheckCount_);
    writeVal(out, birthCount_);
    uint8_t bsp = barnSitePending_ ? 1 : 0;
    writeVal(out, bsp);
    writeVal(out, barnReservedWood_);
    writeVal(out, barnSiteX_);
    writeVal(out, barnSiteZ_);
    writeVal(out, barnBuilderId_);
    // --- v3: ecology timers, counters, weather ---
    writeVal(out, wallClockSeconds_);
    writeVal(out, nextEggId_);
    writeVal(out, eggsLaidCount_);
    writeVal(out, eggsHatchedCount_);
    writeVal(out, eggsSpoiledCount_);
    writeVal(out, eggsCollectedCount_);
    writeVal(out, eggsStolenCount_);
    writeVal(out, grassToDirtCount_);
    writeVal(out, grassRegrownCount_);
    writeVal(out, predatorFleeCount_);
    writeVal(out, cowMateAttempts_);
    writeVal(out, cowMateSuccess_);
    writeVal(out, cowBirthsCount_);
    writeVal(out, culledCount_);
    writeVal(out, waterDriedCount_);
    uint8_t rain = raining_ ? 1 : 0;
    writeVal(out, rain);
    writeVal(out, rainTimer_);

    int32_t n = ptCount_;
    writeVal(out, n);
    for (int i = 0; i < ptCount_; ++i) {
        writeVal(out, ptX_[i]); writeVal(out, ptY_[i]); writeVal(out, ptZ_[i]);
        writeVal(out, ptVy_[i]);
        int32_t k = ptKind_[i], b = ptBrush_[i];
        writeVal(out, k); writeVal(out, b);
    }

    n = viCount_;
    writeVal(out, n);
    for (int i = 0; i < viCount_; ++i) {
        writeVal(out, viId_[i]);
        uint8_t sx = viSex_[i];
        writeVal(out, sx);
        int32_t st = viState_[i];
        writeVal(out, st);
        uint8_t mv = viMoving_[i];
        writeVal(out, mv);
        writeVal(out, viX_[i]); writeVal(out, viY_[i]); writeVal(out, viZ_[i]);
        writeVal(out, viYaw_[i]); writeVal(out, viHunger_[i]); writeVal(out, viThirst_[i]);
        writeVal(out, viEnergy_[i]); writeVal(out, viHealth_[i]); writeVal(out, viBobPhase_[i]);
        writeVal(out, viTargetX_[i]); writeVal(out, viTargetZ_[i]);
        writeVal(out, viTargetId_[i]);
        writeVal(out, viStateTimer_[i]); writeVal(out, viGatherTimer_[i]);
        writeVal(out, viBuildTimer_[i]);
        writeVal(out, viHomeX_[i]); writeVal(out, viHomeZ_[i]);
        writeVal(out, viCarryWood_[i]); writeVal(out, viCarryApple_[i]);
        writeVal(out, viCarryMeat_[i]);
        writeVal(out, viMateCd_[i]);
        writeVal(out, viRng_[i]);
    }

    n = anCount_;
    writeVal(out, n);
    for (int i = 0; i < anCount_; ++i) {
        writeVal(out, anId_[i]);
        int32_t kd = anKind_[i], st = anState_[i];
        writeVal(out, kd); writeVal(out, st);
        uint8_t mv = anMoving_[i];
        writeVal(out, mv);
        uint8_t br = anBirthReq_[i];
        writeVal(out, br);
        writeVal(out, anX_[i]); writeVal(out, anY_[i]); writeVal(out, anZ_[i]);
        writeVal(out, anYaw_[i]); writeVal(out, anHealth_[i]); writeVal(out, anHunger_[i]);
        writeVal(out, anHopPhase_[i]); writeVal(out, anAge_[i]);
        writeVal(out, anGestation_[i]); writeVal(out, anBreedCd_[i]);
        writeVal(out, anHomeX_[i]); writeVal(out, anHomeZ_[i]);
        writeVal(out, anTargetX_[i]); writeVal(out, anTargetZ_[i]);
        writeVal(out, anStateTimer_[i]); writeVal(out, anPackX_[i]); writeVal(out, anPackZ_[i]);
        writeVal(out, anRng_[i]);
        uint8_t sx = anSex_[i];
        uint8_t stg = anStage_[i];
        writeVal(out, sx);
        writeVal(out, stg);
        writeVal(out, anThirst_[i]);
        writeVal(out, anGrowth_[i]);
        writeVal(out, anTargetId_[i]);
        writeVal(out, anNextEggTime_[i]);
        writeVal(out, anNextMateTime_[i]);
    }

    n = eggCount_;
    writeVal(out, n);
    for (int i = 0; i < eggCount_; ++i) {
        writeVal(out, eggId_[i]);
        writeVal(out, eggX_[i]); writeVal(out, eggY_[i]); writeVal(out, eggZ_[i]);
        writeVal(out, eggAge_[i]); writeVal(out, eggSpoil_[i]);
        uint8_t f = eggFertile_[i];
        writeVal(out, f);
    }

    n = grassRegrowCount_;
    writeVal(out, n);
    for (int i = 0; i < grassRegrowCount_; ++i) {
        writeVal(out, grX_[i]); writeVal(out, grY_[i]); writeVal(out, grZ_[i]);
        writeVal(out, grTimer_[i]);
    }

    n = reCount_;
    writeVal(out, n);
    for (int i = 0; i < reCount_; ++i) {
        writeVal(out, reId_[i]);
        int32_t k = reKind_[i];
        writeVal(out, k);
        writeVal(out, reX_[i]); writeVal(out, reY_[i]); writeVal(out, reZ_[i]);
        writeVal(out, reAmount_[i]);
        uint8_t a = reAlive_[i];
        writeVal(out, a);
    }

    n = spCount_;
    writeVal(out, n);
    for (int i = 0; i < spCount_; ++i) {
        writeVal(out, spX_[i]); writeVal(out, spZ_[i]); writeVal(out, spBaseY_[i]);
        writeVal(out, spStyle_[i]); writeVal(out, spStage_[i]);
        writeVal(out, spAge_[i]); writeVal(out, spAcornTimer_[i]); writeVal(out, spNode_[i]);
    }

    n = acCount_;
    writeVal(out, n);
    for (int i = 0; i < acCount_; ++i) {
        writeVal(out, acX_[i]); writeVal(out, acY_[i]); writeVal(out, acZ_[i]);
        writeVal(out, acVx_[i]); writeVal(out, acVy_[i]); writeVal(out, acVz_[i]);
        uint8_t l = acLanded_[i];
        writeVal(out, l);
        writeVal(out, acLife_[i]);
    }

    n = cfCount_;
    writeVal(out, n);
    for (int i = 0; i < cfCount_; ++i) {
        writeVal(out, cfX_[i]); writeVal(out, cfY_[i]); writeVal(out, cfZ_[i]);
    }

    n = clCount_;
    writeVal(out, n);
    for (int i = 0; i < clCount_; ++i) {
        writeVal(out, clX_[i]); writeVal(out, clZ_[i]); writeVal(out, clY_[i]);
        writeVal(out, clScale_[i]); writeVal(out, clSpeed_[i]); writeVal(out, clSeed_[i]);
    }

    n = ffCount_;
    writeVal(out, n);
    for (int i = 0; i < ffCount_; ++i) {
        writeVal(out, ffX_[i]); writeVal(out, ffY_[i]); writeVal(out, ffZ_[i]);
        writeVal(out, ffPhase_[i]); writeVal(out, ffSpeed_[i]);
    }

    n = spileCount_;
    writeVal(out, n);
    for (int i = 0; i < spileCount_; ++i) {
        writeVal(out, spileX_[i]); writeVal(out, spileZ_[i]);
        writeVal(out, spileWood_[i]); writeVal(out, spileFood_[i]);
    }

    n = barnCount_;
    writeVal(out, n);
    for (int i = 0; i < barnCount_; ++i) {
        writeVal(out, barnX_[i]); writeVal(out, barnY_[i]); writeVal(out, barnZ_[i]);
        writeVal(out, barnWood_[i]); writeVal(out, barnFood_[i]);
    }

    n = water_.cellCount();
    writeVal(out, n);
    for (int i = 0; i < water_.cellCount(); ++i) {
        int32_t idx = water_.cellIndex(i);
        uint8_t act = 0;
        // active pill is not directly exposed; enqueue state is rebuilt via grace.
        writeVal(out, idx);
        writeVal(out, act);
    }
    // --- v4: houses, rock/ore storage, and per-villager extras ---
    n = houseCount_;
    writeVal(out, n);
    for (int i = 0; i < houseCount_; ++i) {
        writeVal(out, houseX_[i]); writeVal(out, houseY_[i]); writeVal(out, houseZ_[i]);
        writeVal(out, housePhase_[i]);
        writeVal(out, houseWood_[i]); writeVal(out, houseRock_[i]);
        writeVal(out, houseOre_[i]); writeVal(out, houseFood_[i]);
    }
    n = viCount_;
    writeVal(out, n);
    for (int i = 0; i < viCount_; ++i) {
        writeVal(out, viCarryRock_[i]); writeVal(out, viCarryOre_[i]);
        writeVal(out, viHouse_[i]);
    }
    n = spileCount_;
    writeVal(out, n);
    for (int i = 0; i < spileCount_; ++i) {
        writeVal(out, spileRock_[i]); writeVal(out, spileOre_[i]);
    }
    n = barnCount_;
    writeVal(out, n);
    for (int i = 0; i < barnCount_; ++i) {
        writeVal(out, barnRock_[i]); writeVal(out, barnOre_[i]);
    }
    // --- trailing: birds (absent on older v4 blobs → import leaves 0) ---
    n = brCount_;
    writeVal(out, n);
    for (int i = 0; i < brCount_; ++i) {
        writeVal(out, brX_[i]); writeVal(out, brY_[i]); writeVal(out, brZ_[i]);
        writeVal(out, brVx_[i]); writeVal(out, brVy_[i]); writeVal(out, brVz_[i]);
        writeVal(out, brYaw_[i]); writeVal(out, brFlap_[i]); writeVal(out, brTimer_[i]);
        uint8_t st = brState_[i];
        writeVal(out, st);
        int8_t fl = brFlock_[i];
        writeVal(out, fl);
    }
    for (int f = 0; f < kBirdFlockCount; ++f) {
        writeVal(out, flockAnchorX_[f]);
        writeVal(out, flockAnchorY_[f]);
        writeVal(out, flockAnchorZ_[f]);
    }
    writeVal(out, brRng_.exportState());
    // --- trailing: settlement age + per-house model level (absent on older
    // blobs → importState infers the age from what the village already has)
    writeVal(out, static_cast<int32_t>(age_));
    for (int i = 0; i < houseCount_; ++i) {
        writeVal(out, static_cast<int32_t>(houseLevel_[i]));
    }
    // Trailing community-building styles (one per house; absent on older
    // blobs → import defaults every slot to COMM_NONE).
    for (int i = 0; i < houseCount_; ++i) {
        writeVal(out, static_cast<int32_t>(houseStyle_[i]));
    }
    return out;
}

void Simulation::importState(const uint8_t* data, size_t len) {
    std::lock_guard<std::mutex> lk(stateMutex_);
    const uint8_t* p = data;
    const uint8_t* end = data + len;
    int32_t version = 0;
    if (!readVal(p, end, version)) return;
    const bool legacyV1 = (version == 1);
    if (version != 1 && version != 2 && version != 3 && version != 4) return;

    readVal(p, end, seed_);
    readVal(p, end, timeOfDay_);
    readVal(p, end, tick_);
    readVal(p, end, xpValue_);
    readVal(p, end, levelValue_);
    readVal(p, end, nextVillagerId_);
    readVal(p, end, nextAnimalId_);
    readVal(p, end, nextResourceId_);
    uint8_t amb = 0;
    readVal(p, end, amb);
    ambienceSpawned_ = amb != 0;
    uint64_t rngState = 0;
    readVal(p, end, rngState);
    rng_.importState(rngState);
    readVal(p, end, waterFlowSteps_);
    readVal(p, end, waterGraceTimer_);
    readVal(p, end, waterRecheckAccum_);
    readVal(p, end, waterTickAccum_);
    readVal(p, end, alpha_);
    readVal(p, end, aiAccumulator_);
    readVal(p, end, aiTickCounter_);
    int32_t pendingPlaceholder = 0;
    readVal(p, end, pendingPlaceholder);
    mateWeekTicks_ = 0;
    mateCheckedWeek_ = false;
    mateCheckCount_ = 0;
    houseScanCooldown_ = 0;
    birthCount_ = 0;
    barnSitePending_ = false;
    barnReservedWood_ = 0;
    barnSiteX_ = barnSiteZ_ = 0;
    barnBuilderId_ = -1;
    wallClockSeconds_ = 0.f;
    nextEggId_ = 1;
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
    if (!legacyV1) {
        readVal(p, end, mateWeekTicks_);
        uint8_t mcw = 0;
        readVal(p, end, mcw);
        mateCheckedWeek_ = mcw != 0;
        readVal(p, end, mateCheckCount_);
        readVal(p, end, birthCount_);
        uint8_t bsp = 0;
        readVal(p, end, bsp);
        barnSitePending_ = bsp != 0;
        readVal(p, end, barnReservedWood_);
        readVal(p, end, barnSiteX_);
        readVal(p, end, barnSiteZ_);
        readVal(p, end, barnBuilderId_);
    }
    if (version >= 3) {
        readVal(p, end, wallClockSeconds_);
        readVal(p, end, nextEggId_);
        readVal(p, end, eggsLaidCount_);
        readVal(p, end, eggsHatchedCount_);
        readVal(p, end, eggsSpoiledCount_);
        readVal(p, end, eggsCollectedCount_);
        readVal(p, end, eggsStolenCount_);
        readVal(p, end, grassToDirtCount_);
        readVal(p, end, grassRegrownCount_);
        readVal(p, end, predatorFleeCount_);
        readVal(p, end, cowMateAttempts_);
        readVal(p, end, cowMateSuccess_);
        readVal(p, end, cowBirthsCount_);
        readVal(p, end, culledCount_);
        readVal(p, end, waterDriedCount_);
        uint8_t rain = 0;
        readVal(p, end, rain);
        raining_ = rain != 0;
        readVal(p, end, rainTimer_);
    }

    anCount_ = 0;
    viCount_ = 0;
    ptCount_ = 0;
    acCount_ = 0;
    reCount_ = 0;
    spCount_ = 0;
    eggCount_ = 0;
    grassRegrowCount_ = 0;
    cfCount_ = 0;
    clCount_ = 0;
    ffCount_ = 0;
    brCount_ = 0;
    spileCount_ = 0;
    barnCount_ = 0;
    houseCount_ = 0;
    fallingCount_ = 0;
    deathSerial_ = 0;
    deathCause_ = 0;
    for (int i = 0; i < kMaxStockpiles; ++i) { spileRock_[i] = 0; spileOre_[i] = 0; }
    for (int i = 0; i < kMaxBarns; ++i) { barnRock_[i] = 0; barnOre_[i] = 0; }
    for (int i = 0; i < kMaxVillagers; ++i) {
        viCarryRock_[i] = 0; viCarryOre_[i] = 0; viHouse_[i] = -1; viDeathCause_[i] = 0;
    }
    water_.reset();
    shoreDirty_ = true;
    lastShoreRebuildTick_ = 0;
    shoreGrid_.clear();
    prevVisV_.count = nextVisV_.count = 0;
    prevVisA_.count = nextVisA_.count = 0;

    int32_t n = 0;
    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxParticles) n = kMaxParticles;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, ptX_[i]); readVal(p, end, ptY_[i]); readVal(p, end, ptZ_[i]);
        readVal(p, end, ptVy_[i]);
        int32_t k = 0, b = 0;
        readVal(p, end, k); readVal(p, end, b);
        ptKind_[i] = k; ptBrush_[i] = b;
        ptCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxVillagers) n = kMaxVillagers;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, viId_[i]);
        if (legacyV1) {
            int32_t st = 0;
            readVal(p, end, st);
            // Legacy states: 0 WANDER,1 GATHER_FOOD,2 CHOP_WOOD,3 BUILD,4 REST,5 FLEE
            viState_[i] = st == 5 ? H_FLEE : st == 1 ? H_EAT : st == 2 ? H_GATHER_WOOD : H_ROAM;
            uint8_t mv = 0;
            readVal(p, end, mv);
            viMoving_[i] = mv;
            readVal(p, end, viX_[i]); readVal(p, end, viY_[i]); readVal(p, end, viZ_[i]);
            readVal(p, end, viYaw_[i]); readVal(p, end, viHunger_[i]); readVal(p, end, viEnergy_[i]);
            viHunger_[i] = clampf((1.f - viHunger_[i]) * 100.f, 0.f, 100.f);
            readVal(p, end, viHealth_[i]); readVal(p, end, viBobPhase_[i]);
            readVal(p, end, viTargetX_[i]); readVal(p, end, viTargetZ_[i]);
            readVal(p, end, viStateTimer_[i]); readVal(p, end, viGatherTimer_[i]);
            readVal(p, end, viHomeX_[i]); readVal(p, end, viHomeZ_[i]);
            float legacyPrefWood = 0.f;
            readVal(p, end, legacyPrefWood);
            readVal(p, end, viRng_[i]);
            int32_t legacyHarvest = 0;
            readVal(p, end, legacyHarvest);
            int32_t legacyHarvestKind = 0;
            readVal(p, end, legacyHarvestKind);
            int32_t legacyHutX = 0, legacyHutZ = 0;
            readVal(p, end, legacyHutX); readVal(p, end, legacyHutZ);
            viSex_[i] = (viId_[i] & 1) ? SEX_FEMALE : SEX_MALE;
            viThirst_[i] = 75.f;
            viTargetId_[i] = -1;
            viBuildTimer_[i] = 0.f;
            viCarryWood_[i] = 0;
            viCarryApple_[i] = 0;
            viCarryMeat_[i] = 0;
            viMateCd_[i] = 0;
        } else {
            uint8_t sx = 0;
            readVal(p, end, sx);
            viSex_[i] = sx;
            int32_t st = 0;
            readVal(p, end, st);
            viState_[i] = st;
            uint8_t mv = 0;
            readVal(p, end, mv);
            viMoving_[i] = mv;
            readVal(p, end, viX_[i]); readVal(p, end, viY_[i]); readVal(p, end, viZ_[i]);
            readVal(p, end, viYaw_[i]); readVal(p, end, viHunger_[i]);
            readVal(p, end, viThirst_[i]);
            readVal(p, end, viEnergy_[i]); readVal(p, end, viHealth_[i]);
            readVal(p, end, viBobPhase_[i]);
            readVal(p, end, viTargetX_[i]); readVal(p, end, viTargetZ_[i]);
            readVal(p, end, viTargetId_[i]);
            readVal(p, end, viStateTimer_[i]); readVal(p, end, viGatherTimer_[i]);
            readVal(p, end, viBuildTimer_[i]);
            readVal(p, end, viHomeX_[i]); readVal(p, end, viHomeZ_[i]);
            readVal(p, end, viCarryWood_[i]); readVal(p, end, viCarryApple_[i]);
            readVal(p, end, viCarryMeat_[i]);
            readVal(p, end, viMateCd_[i]);
            readVal(p, end, viRng_[i]);
        }
        viCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxAnimals) n = kMaxAnimals;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, anId_[i]);
        int32_t kd = 0, st = 0;
        readVal(p, end, kd); readVal(p, end, st);
        anKind_[i] = kd; anState_[i] = st;
        uint8_t mv = 0, br = 0;
        readVal(p, end, mv); readVal(p, end, br);
        anMoving_[i] = mv; anBirthReq_[i] = br;
        readVal(p, end, anX_[i]); readVal(p, end, anY_[i]); readVal(p, end, anZ_[i]);
        readVal(p, end, anYaw_[i]); readVal(p, end, anHealth_[i]); readVal(p, end, anHunger_[i]);
        readVal(p, end, anHopPhase_[i]); readVal(p, end, anAge_[i]);
        readVal(p, end, anGestation_[i]); readVal(p, end, anBreedCd_[i]);
        readVal(p, end, anHomeX_[i]); readVal(p, end, anHomeZ_[i]);
        readVal(p, end, anTargetX_[i]); readVal(p, end, anTargetZ_[i]);
        readVal(p, end, anStateTimer_[i]); readVal(p, end, anPackX_[i]); readVal(p, end, anPackZ_[i]);
        readVal(p, end, anRng_[i]);
        if (version >= 3) {
            uint8_t sx = 0, stg = 0;
            readVal(p, end, sx); readVal(p, end, stg);
            anSex_[i] = sx;
            anStage_[i] = stg;
            readVal(p, end, anThirst_[i]);
            readVal(p, end, anGrowth_[i]);
            readVal(p, end, anTargetId_[i]);
            readVal(p, end, anNextEggTime_[i]);
            readVal(p, end, anNextMateTime_[i]);
        } else {
            // Legacy v1/v2 hunger was a 0..1 deficit; convert to 0..100 satiety.
            anHunger_[i] = clampf((1.f - anHunger_[i]) * 100.f, 0.f, 100.f);
            anThirst_[i] = 75.f;
            anSex_[i] = (anId_[i] & 1) ? ANIMAL_SEX_FEMALE : ANIMAL_SEX_MALE;
            const AnimalKindInfo& ai = animalKindInfo(anKind_[i]);
            float mat = ai.maturitySeconds;
            anGrowth_[i] = (!ai.isFarm || mat <= 0.f) ? 1.f
                : clampf(anAge_[i] / mat, 0.f, 1.f);
            anStage_[i] = anGrowth_[i] >= 0.999f ? STAGE_ADULT : STAGE_JUVENILE;
            anTargetId_[i] = -1;
            anNextEggTime_[i] = wallClockSeconds_ + kChickenEggIntervalSeconds;
            anNextMateTime_[i] = wallClockSeconds_;
        }
        anCount_ = i + 1;
    }

    if (version >= 3) {
        if (!readVal(p, end, n)) return;
        if (n < 0) n = 0;
        if (n > kMaxEggs) n = kMaxEggs;
        for (int i = 0; i < n; ++i) {
            readVal(p, end, eggId_[i]);
            readVal(p, end, eggX_[i]); readVal(p, end, eggY_[i]); readVal(p, end, eggZ_[i]);
            readVal(p, end, eggAge_[i]); readVal(p, end, eggSpoil_[i]);
            uint8_t f = 0;
            readVal(p, end, f);
            eggFertile_[i] = f;
            eggCount_ = i + 1;
        }
        if (!readVal(p, end, n)) return;
        if (n < 0) n = 0;
        if (n > kMaxGrassRegrow) n = kMaxGrassRegrow;
        for (int i = 0; i < n; ++i) {
            readVal(p, end, grX_[i]); readVal(p, end, grY_[i]); readVal(p, end, grZ_[i]);
            readVal(p, end, grTimer_[i]);
            grassRegrowCount_ = i + 1;
        }
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxResources) n = kMaxResources;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, reId_[i]);
        int32_t k = 0;
        readVal(p, end, k);
        reKind_[i] = k;
        readVal(p, end, reX_[i]); readVal(p, end, reY_[i]); readVal(p, end, reZ_[i]);
        readVal(p, end, reAmount_[i]);
        uint8_t a = 0;
        readVal(p, end, a);
        reAlive_[i] = a;
        reCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxSaplings) n = kMaxSaplings;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, spX_[i]); readVal(p, end, spZ_[i]); readVal(p, end, spBaseY_[i]);
        readVal(p, end, spStyle_[i]); readVal(p, end, spStage_[i]);
        readVal(p, end, spAge_[i]); readVal(p, end, spAcornTimer_[i]); readVal(p, end, spNode_[i]);
        spCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxAcorns) n = kMaxAcorns;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, acX_[i]); readVal(p, end, acY_[i]); readVal(p, end, acZ_[i]);
        readVal(p, end, acVx_[i]); readVal(p, end, acVy_[i]); readVal(p, end, acVz_[i]);
        uint8_t l = 0;
        readVal(p, end, l);
        acLanded_[i] = l;
        readVal(p, end, acLife_[i]);
        acCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxCampfires) n = kMaxCampfires;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, cfX_[i]); readVal(p, end, cfY_[i]); readVal(p, end, cfZ_[i]);
        cfCount_ = i + 1;
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxClouds) n = kMaxClouds;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, clX_[i]); readVal(p, end, clZ_[i]); readVal(p, end, clY_[i]);
        readVal(p, end, clScale_[i]); readVal(p, end, clSpeed_[i]); readVal(p, end, clSeed_[i]);
        clCount_ = i + 1;
    }
    // Weather-cell state is derived, not saved: anchors, moisture and cloud
    // bank assignments restart fresh (rain/thirst effects rebuild in ticks).
    initWeatherCells();

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    if (n > kMaxFireflies) n = kMaxFireflies;
    for (int i = 0; i < n; ++i) {
        readVal(p, end, ffX_[i]); readVal(p, end, ffY_[i]); readVal(p, end, ffZ_[i]);
        readVal(p, end, ffPhase_[i]); readVal(p, end, ffSpeed_[i]);
        ffCount_ = i + 1;
    }

    if (!legacyV1) {
        if (!readVal(p, end, n)) return;
        if (n < 0) n = 0;
        if (n > kMaxStockpiles) n = kMaxStockpiles;
        for (int i = 0; i < n; ++i) {
            readVal(p, end, spileX_[i]); readVal(p, end, spileZ_[i]);
            readVal(p, end, spileWood_[i]); readVal(p, end, spileFood_[i]);
            spileCount_ = i + 1;
        }
        if (!readVal(p, end, n)) return;
        if (n < 0) n = 0;
        if (n > kMaxBarns) n = kMaxBarns;
        for (int i = 0; i < n; ++i) {
            readVal(p, end, barnX_[i]); readVal(p, end, barnY_[i]); readVal(p, end, barnZ_[i]);
            readVal(p, end, barnWood_[i]); readVal(p, end, barnFood_[i]);
            barnCount_ = i + 1;
        }
    }

    if (!readVal(p, end, n)) return;
    if (n < 0) n = 0;
    int sx = world_.sizeX(), sy = world_.sizeY(), sz = world_.sizeZ();
    for (int i = 0; i < n; ++i) {
        int32_t idx = 0;
        uint8_t act = 0;
        if (!readVal(p, end, idx)) break;
        readVal(p, end, act);
        water_.addCell(idx, sx, sy, sz);
        if (act) water_.wakeCell(idx);
    }
    if (water_.cellCount() > 0 && waterGraceTimer_ > 0.f) water_.wakeAll();
    (void)sy;

    if (version >= 4) {
        if (readVal(p, end, n)) {
            if (n < 0) n = 0;
            if (n > kMaxHouses) n = kMaxHouses;
            for (int i = 0; i < n; ++i) {
                readVal(p, end, houseX_[i]); readVal(p, end, houseY_[i]);
                readVal(p, end, houseZ_[i]);
                readVal(p, end, housePhase_[i]);
                readVal(p, end, houseWood_[i]); readVal(p, end, houseRock_[i]);
                readVal(p, end, houseOre_[i]); readVal(p, end, houseFood_[i]);
                houseResidents_[i] = 0;
                houseCount_ = i + 1;
            }
        }
        if (readVal(p, end, n)) {
            if (n < 0) n = 0;
            if (n > kMaxVillagers) n = kMaxVillagers;
            for (int i = 0; i < n; ++i) {
                uint8_t cr = 0, co = 0;
                int32_t hh = -1;
                readVal(p, end, cr); readVal(p, end, co); readVal(p, end, hh);
                if (i < viCount_) {
                    viCarryRock_[i] = cr;
                    viCarryOre_[i] = co;
                    viHouse_[i] = hh;
                }
            }
        }
        if (readVal(p, end, n)) {
            if (n < 0) n = 0;
            if (n > kMaxStockpiles) n = kMaxStockpiles;
            for (int i = 0; i < n; ++i) {
                readVal(p, end, spileRock_[i]); readVal(p, end, spileOre_[i]);
            }
        }
        if (readVal(p, end, n)) {
            if (n < 0) n = 0;
            if (n > kMaxBarns) n = kMaxBarns;
            for (int i = 0; i < n; ++i) {
                readVal(p, end, barnRock_[i]); readVal(p, end, barnOre_[i]);
            }
        }
    }

    // Trailing birds: optional on older saves (read fails → count stays 0).
    brCount_ = 0;
    if (readVal(p, end, n)) {
        if (n < 0) n = 0;
        if (n > kMaxBirds) n = kMaxBirds;
        for (int i = 0; i < n; ++i) {
            readVal(p, end, brX_[i]); readVal(p, end, brY_[i]); readVal(p, end, brZ_[i]);
            readVal(p, end, brVx_[i]); readVal(p, end, brVy_[i]); readVal(p, end, brVz_[i]);
            readVal(p, end, brYaw_[i]); readVal(p, end, brFlap_[i]); readVal(p, end, brTimer_[i]);
            uint8_t st = 0;
            readVal(p, end, st);
            brState_[i] = st;
            int8_t fl = 0;
            readVal(p, end, fl);
            brFlock_[i] = fl;
            brCount_ = i + 1;
        }
        for (int f = 0; f < kBirdFlockCount; ++f) {
            if (!readVal(p, end, flockAnchorX_[f])) break;
            readVal(p, end, flockAnchorY_[f]);
            readVal(p, end, flockAnchorZ_[f]);
        }
        uint64_t brng = 0;
        if (readVal(p, end, brng)) brRng_.importState(brng);
    }

    // Trailing settlement age: optional like the birds section. Older blobs
    // have no age at all — infer it from what the village already achieved
    // (any house → 2, banked ore → 3, a barn → 4) and mark the pre-age
    // houses as level 2, which is the model they were actually built with.
    age_ = 1;
    int32_t agev = 0;
    if (readVal(p, end, agev)) {
        age_ = agev < 1 ? 1 : (agev > kAgeCount ? kAgeCount : agev);
        for (int i = 0; i < houseCount_; ++i) {
            int32_t lv = 1;
            if (!readVal(p, end, lv)) break;
            houseLevel_[i] = lv < 1 ? 1 : (lv > kAgeCount ? kAgeCount : lv);
        }
    } else {
        if (houseCount_ > 0) age_ = 2;
        if (age_ < 3 && totalStoredOre() > 0) age_ = 3;
        if (age_ < 4 && barnCount_ > 0) age_ = 4;
        // Ages V/VI infer the same way the live triggers fire — only when
        // the saved counters genuinely meet the milestone (never invent a
        // civic age the settlement can't justify).
        if (age_ < 5 && livingVillagerCount() >= 12) age_ = 5;
        if (age_ < 6 && barnCount_ >= 1 && spileCount_ >= 8 &&
            livingVillagerCount() >= 16) {
            age_ = 6;
        }
        for (int i = 0; i < houseCount_; ++i) houseLevel_[i] = 2;
    }

    // Trailing community-building styles: optional, and absent on every blob
    // written before the feature existed (those worlds get their missing
    // civic buildings backfilled fully staged after the maps rebuild).
    bool stylesRestored = true;
    for (int i = 0; i < houseCount_; ++i) houseStyle_[i] = COMM_NONE;
    for (int i = 0; i < houseCount_; ++i) {
        int32_t st = 0;
        if (!readVal(p, end, st)) {
            stylesRestored = false;
            break;
        }
        houseStyle_[i] = (st < 0 || st > kAgeCount)
                             ? static_cast<uint8_t>(COMM_NONE)
                             : static_cast<uint8_t>(st);
    }

    world_.rebuildMapsFromChunks();
    if (legacyV1) {
        if (viCount_ > 0 && spileCount_ == 0) {
            ensureStockpilesNear(viHomeX_[0], viHomeZ_[0]);
        }
    } else {
        for (int i = 0; i < spileCount_; ++i) refreshStockpileVisual(i);
    }
    // Post-load fixups: stockyard fences for saves written before the fence
    // existed (idempotent), and house models caught up to the age.
    for (int i = 0; i < spileCount_; ++i) ensureStockpileFence(i);
    applyAgeUpgrades();
    if (!stylesRestored) {
        // Save predates community buildings: found every missing age's civic
        // structure already fully staged — the settlement earned it history.
        const int before = houseCount_;
        planCommunityBuildings(age_);
        for (int i = before; i < houseCount_; ++i) {
            if (houseStyle_[i] == COMM_NONE) continue;
            for (int ph = 0; ph < 5; ++ph) {
                buildCommunityPhase(i);
                housePhase_[i] = ph + 1;
            }
            completeHouse(i);
        }
    }
    updateDayTint(timeOfDay_);
    captureSnapshot();
    flushDirty();
    publishFrame();
}

} // namespace sim
