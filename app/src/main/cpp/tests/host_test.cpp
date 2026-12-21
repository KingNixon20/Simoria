#include "simulation.h"
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <vector>
#include <memory>

using namespace sim;

namespace {
struct FrameView {
    uint8_t buf[kFrameBytes];
    void reload(Simulation& s) {
        int ok = s.pollFrame(buf, kFrameBytes);
        if (!ok) std::fprintf(stderr, "pollFrame failed\n");
    }
    template <typename T>
    T get(int off) const { T v; std::memcpy(&v, buf + off, sizeof(T)); return v; }
};

int failures = 0;
void check(bool cond, const char* msg) {
    if (!cond) {
        std::fprintf(stderr, "FAIL: %s\n", msg);
        ++failures;
    }
}
} // namespace

int main() {
    // 1) Core sim, dirty handoff, frame snapshot.
    Simulation sim(1234ULL, 512, 96, 512, false);
    sim.enqueuePlaceObject(HUMAN, 200.f, 200.f, 2.f, 0);
    sim.enqueuePlaceObject(ANIMAL_ELEM, 220.f, 200.f, 2.f, 1);
    sim.enqueuePlaceObject(SAPLING, 180.f, 200.f, 2.f, -1);
    sim.enqueueSpawnElement(WATER_ELEM, 250.f, 250.f, 10.f, 1.f, 5);
    sim.drainCommands();
    FrameView f;
    f.reload(sim);
    check(f.get<int32_t>(68) == 1, "one villager after drain");
    check(f.get<int32_t>(72) == 1, "one animal after drain");
    check(f.get<int32_t>(88) == 1, "one tree after drain");

    std::vector<uint8_t> dirty(4 + 16 * kDirtyEntryBytes);
    int dirtyCount = sim.pollDirty(dirty.data(), 16);
    check(dirtyCount > 0, "dirty chunks available");

    sim.setWaterQuality(2); // HIGH
    for (int i = 0; i < 200; ++i) sim.advance(0.05f);
    f.reload(sim);
    check(f.get<int32_t>(104) > 0, "water placed by pour");
    check(f.get<float>(116) > 0.f, "water grace active after pour");
    int steps10 = f.get<int32_t>(112);
    check(steps10 > 0, "water flow steps > 0");
    for (int i = 0; i < 200; ++i) sim.advance(0.05f);
    f.reload(sim);
    check(f.get<float>(116) > 0.f, "grace still active at ~10s");
    check(f.get<int32_t>(112) > steps10, "water flow rechecks");
    for (int i = 0; i < 1400; ++i) sim.advance(0.05f);
    f.reload(sim);
    check(f.get<float>(116) == 0.f, "water settled grace 0");
    check(f.get<int32_t>(108) == 0, "no active water once settled");
    int settledSteps = f.get<int32_t>(112);
    for (int i = 0; i < 100; ++i) sim.advance(0.05f);
    f.reload(sim);
    check(f.get<int32_t>(112) == settledSteps, "flow loop idles after settle");

    // Inspect remaining active entity/particle counts and profiler fields.
    std::printf("frame: tick=%lld villagers=%d animals=%d trees=%d xp=%d "
                "waterCells=%d active=%d steps=%d tickAvg=%.3fms activeEnt=%d\n",
                (long long)f.get<int64_t>(8), f.get<int32_t>(68), f.get<int32_t>(72),
                f.get<int32_t>(88), f.get<int32_t>(96), f.get<int32_t>(104),
                f.get<int32_t>(108), f.get<int32_t>(112), f.get<float>(124),
                f.get<int32_t>(148));
    check(f.get<float>(124) >= 0.f && f.get<float>(128) >= 0.f, "tick timing exposed");
    check(f.get<int32_t>(148) >= 1, "active entity count");

    // 2) Native state export / import round trip.
    std::vector<uint8_t> blob = sim.exportState();
    check(blob.size() > 64, "export blob non-empty");
    Simulation sim2(999ULL, 512, 96, 512, false);
    sim2.importState(blob.data(), blob.size());
    FrameView f2;
    f2.reload(sim2);
    check(f2.get<int64_t>(8) == f.get<int64_t>(8), "tick round trip");
    check(f2.get<int32_t>(68) == f.get<int32_t>(68), "villagers round trip");
    check(f2.get<int32_t>(72) == f.get<int32_t>(72), "animals round trip");
    check(f2.get<int32_t>(96) == f.get<int32_t>(96), "xp round trip");
    check(f2.get<int32_t>(104) == f.get<int32_t>(104), "water cells round trip");

    // 3) Sapling growth + acorn germination into new oak trees.
    Simulation treeSim(777ULL, 512, 96, 512, false);
    for (int z = 150; z <= 320; ++z) {
        for (int x = 150; x <= 320; ++x) treeSim.setBlockImmediate(x, 1, z, kDirt);
    }
    int planted = 0;
    for (int z = 180; z <= 290; z += 29) {
        for (int x = 180; x <= 290; x += 29) {
            treeSim.enqueuePlaceObject(SAPLING, static_cast<float>(x),
                                       static_cast<float>(z), 2.f, -1);
            ++planted;
        }
    }
    treeSim.drainCommands();
    FrameView tf;
    tf.reload(treeSim);
    check(tf.get<int32_t>(88) == planted, "planted tree count");
    for (int i = 0; i < 3500; ++i) treeSim.advance(0.05f);
    tf.reload(treeSim);
    std::printf("trees: planted=%d after175s=%d\n", planted, tf.get<int32_t>(88));
    check(tf.get<int32_t>(88) > planted, "acorns germinate new trees");

    // 3b) Birds spawn in flocks and stay inside the atmosphere dome.
    {
        Simulation birdSim(909ULL, 512, 96, 512, false);
        birdSim.drainCommands();
        FrameView bf;
        bf.reload(birdSim);
        int birds = bf.get<int32_t>(kFrameBirdCountOffset);
        std::printf("birds: initial=%d\n", birds);
        check(birds >= 3, "birds spawn in groups");
        for (int i = 0; i < 400; ++i) birdSim.advance(0.05f); // 20s of flight
        bf.reload(birdSim);
        birds = bf.get<int32_t>(kFrameBirdCountOffset);
        check(birds >= 3, "birds persist after flight");
        const float span = 512.f;
        const float rx = (512.f - 1.f) * 0.5f;
        const float ry = span * kAtmosHeightFrac;
        const float rz = rx;
        const float cx = (512.f - 1.f) * 0.5f;
        const float cz = cx;
        int outside = 0;
        int flockMask = 0;
        int landed = 0;
        for (int i = 0; i < birds; ++i) {
            int o = kFrameBirdsOffset + i * kBirdStride * 4;
            float x = bf.get<float>(o + 0);
            float y = bf.get<float>(o + 4);
            float z = bf.get<float>(o + 8);
            float state = bf.get<float>(o + 20);
            float flock = bf.get<float>(o + 24);
            const float nx = (x - cx) / rx;
            const float ny = y / ry;
            const float nz = (z - cz) / rz;
            // Small epsilon for float edge cases at the dome wall.
            if (nx * nx + ny * ny + nz * nz > 1.02f) ++outside;
            if (state == 2.f) ++landed; // BIRD_SIT
            int fi = static_cast<int>(flock);
            if (fi >= 0 && fi < 4) flockMask |= 1 << fi;
        }
        int flockGroups = 0;
        for (int b = 0; b < 4; ++b) if (flockMask & (1 << b)) ++flockGroups;
        std::printf("birds: after20s=%d outside=%d flocks=%d landed=%d\n",
                    birds, outside, flockGroups, landed);
        check(outside == 0, "birds stay inside the atmosphere");
        check(flockGroups >= 2, "birds fly in multiple flocks");
        // Save round-trip keeps the flock.
        std::vector<uint8_t> bblob = birdSim.exportState();
        Simulation birdSim2(1ULL, 512, 96, 512, false);
        birdSim2.importState(bblob.data(), bblob.size());
        FrameView bf2;
        bf2.reload(birdSim2);
        check(bf2.get<int32_t>(kFrameBirdCountOffset) == birds,
              "birds round trip");
    }

    // 4) Async worker thread runs without deadlocks.
    {
        Simulation asyncSim(42ULL, 512, 96, 512, true);
        asyncSim.enqueuePlaceObject(HUMAN, 200.f, 200.f, 2.f, 0);
        for (int i = 0; i < 30; ++i) {
            FrameView af;
            af.reload(asyncSim);
            struct timespec ts{0, 5000000};
            nanosleep(&ts, nullptr);
        }
        FrameView af;
        af.reload(asyncSim);
        check(af.get<int64_t>(8) >= 0, "async worker tick");
    }


    // 5) Sand splat is broad and flat (not a tall mound).
    {
        Simulation splat(31ULL, 512, 96, 512, false);
        splat.enqueueSpawnElement(SAND, 200.f, 200.f, 2.f, 0.f, 4);
        splat.drainCommands();
        for (int i = 0; i < 200; ++i) splat.advance(0.05f);
        FrameView sf;
        sf.reload(splat);
        std::vector<int16_t> hs(512 * 512), ts(512 * 512);
        splat.downloadColumnMaps(hs.data(), ts.data(), 0, 512 * 512);
        int hCenter = hs[200 * 512 + 200];
        int hEdge = hs[200 * 512 + 208];
        int hOutside = hs[200 * 512 + 220];
        std::printf("splat: center=%d edge8=%d outside20=%d\n", hCenter, hEdge, hOutside);
        check(hEdge >= 2, "splat spreads broadly (dist 8 raised)");
        check(hCenter <= 4, "splat stays mostly flat (center <= +2 layers)");
        check(hOutside == 1, "splat does not touch far terrain");
    }

    // 6) Auto terrain generator builds a full varied island and reports a revision.
    {
        Simulation gen(55ULL, 512, 96, 512, false);
        FrameView gf;
        gf.reload(gen);
        int revBefore = gf.get<int32_t>(156);
        gen.enqueueGenerateTerrain();
        gen.drainCommands();
        for (int i = 0; i < 2; ++i) gen.advance(0.05f);
        gf.reload(gen);
        int revAfter = gf.get<int32_t>(156);
        check(revAfter != revBefore, "terrain revision bumps after generation");
        std::vector<int16_t> hs(512 * 512), ts(512 * 512);
        gen.downloadColumnMaps(hs.data(), ts.data(), 0, 512 * 512);
        int hmin = 999, hmax = 0;
        int grass = 0, varied = 0;
        for (int z = 0; z < 512; z += 4) {
            for (int x = 0; x < 512; x += 4) {
                int h = hs[z * 512 + x];
                if (h < hmin) hmin = h;
                if (h > hmax) hmax = h;
                if (ts[z * 512 + x] == kGrass || ts[z * 512 + x] == kGrassForest ||
                    ts[z * 512 + x] == kGrassLight) grass++;
                if (h > 4) varied++;
            }
        }
        std::printf("generated terrain: hmin=%d hmax=%d grassSamples=%d hills=%d chunks=%d\n",
                    hmin, hmax, grass, varied, gen.terrainChunkCount());
        check(hmax > hmin + 4, "generated terrain has varied elevation");
        check(varied > 0, "generated terrain has hills");
        check(grass > 0, "generated terrain has grass biomes");
        check(hmax >= 12, "generated terrain has taller hills/mountains");
        check(gen.waterBlockCount() > 0, "generated lakes/streams contain water");
        check(gen.waterCellCount() > 0, "generated water cells registered for sim");

        // Round-trip chunk download works (used by Kotlin mirror resync).
        int total = gen.terrainChunkCount();
        check(total > 0, "generated terrain allocated chunks");
        int first = gen.downloadTerrainChunks(reinterpret_cast<uint8_t*>(dirty.data()), 0, 1);
        check(first == 1, "chunk download returns a record");
    }


    // 7) Grass element deposits and spreads to bordering dirt.
    {
        Simulation grassSim(88ULL, 512, 96, 512, false);
        for (int z = 170; z <= 230; ++z) {
            for (int x = 170; x <= 230; ++x) {
                grassSim.setBlockImmediate(x, 1, z, kDirt);
            }
        }
        grassSim.enqueueSpawnElement(GRASS_ELEM, 200.f, 200.f, 2.f, 0.f, 4);
        grassSim.drainCommands();
        for (int i = 0; i < 240; ++i) grassSim.advance(0.05f);
        std::vector<int16_t> hs(512 * 512), ts(512 * 512);
        grassSim.downloadColumnMaps(hs.data(), ts.data(), 0, 512 * 512);
        // Count grass blocks in a 64x64 patch around the landing spot.
        int grassBlocks = 0;
        for (int z = 168; z <= 232; ++z) {
            for (int x = 168; x <= 232; ++x) {
                int surface = hs[z * 512 + x];
                // chunk data not directly exposed; reuse exporter? check via revision
                (void)surface;
            }
        }
        // Download chunks and count grass ids to confirm deposit + spread.
        int totalChunks = grassSim.terrainChunkCount();
        std::vector<uint8_t> rec(8 + kChunkVolume);
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (grassSim.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                if (rec[i] == kGrass) ++grassBlocks;
            }
        }
        std::printf("grass blocks after spread: %d\n", grassBlocks);
        check(grassBlocks > 450, "grass deposits and spreads across dirt");
    }

    // 8) Autonomous human survival AI + persistent resource economy.
    {
        Simulation econ(9001ULL, 512, 96, 512, false);
        econ.enqueuePlaceObject(HUMAN, 200.f, 200.f, 2.f, -1);
        econ.enqueuePlaceObject(HUMAN, 220.f, 220.f, 2.f, -1);
        for (int i = 0; i < 6; ++i) {
            econ.enqueuePlaceObject(SAPLING, 160.f + (i % 3) * 18.f,
                                    170.f + (i / 3) * 18.f, 2.f, -1);
        }
        econ.enqueueSpawnElement(WATER_ELEM, 260.f, 190.f, 10.f, 1.f, 5);
        // Interact far from the humans so it creates berry clusters (not nudge).
        for (int i = 0; i < 6; ++i) econ.enqueueInteract(360.f + i * 6.f, 360.f);
        econ.drainCommands();
        FrameView ef;
        for (int i = 0; i < 8000; ++i) econ.advance(0.05f);
        ef.reload(econ);
        int humans = ef.get<int32_t>(68);
        int storedWood = ef.get<int32_t>(160);
        int barns = ef.get<int32_t>(168);
        int mateChecks = ef.get<int32_t>(176);
        int stockpiles = ef.get<int32_t>(180);
        int age = ef.get<int32_t>(kFrameTelemetryOffset + TEL_AGE * 4);
        std::printf("economy: humans=%d storedWood=%d barns=%d stockpiles=%d mateChecks=%d age=%d\n",
                    humans, storedWood, barns, stockpiles, mateChecks, age);
        check(humans >= 2, "humans survive needs loop");
        check(storedWood > 0, "wood persisted in storage");
        check(barns >= 1, "barn constructed from saved wood");
        check(barns < 1 || age >= 4, "first barn discovered the final age");
        check(stockpiles >= 3, "ground stockpiles created near camp");
        check(mateChecks >= 1, "weekly mating check ran");
        std::vector<uint8_t> eblob = econ.exportState();
        Simulation econ2(7ULL, 512, 96, 512, false);
        econ2.importState(eblob.data(), eblob.size());
        FrameView ef2;
        ef2.reload(econ2);
        check(ef2.get<int32_t>(68) == humans, "humans round trip");
        check(ef2.get<int32_t>(160) == storedWood, "stored wood round trip");
        check(ef2.get<int32_t>(168) == barns, "barns round trip");
    }

    // 9) Autonomous chicken AI: egg laying, hatching, spoiling, growth/persistence.
    //    Weather cells are off here: this test measures plain dry-world
    //    ecology over 3000 s, and passing showers shift the chickens' thirst
    //    rhythm (and with it their deterministic egg-laying walks).
    {
        auto eco = std::make_unique<Simulation>(42ULL, 256, 64, 256, false);
        eco->setTickHz(10.f);
        eco->setWeatherEnabled(false);
        for (int z = 60; z <= 200; ++z)
            for (int x = 60; x <= 200; ++x) eco->setBlockImmediate(x, 1, z, kGrass);
        eco->enqueuePlaceObject(ANIMAL_ELEM, 120.f, 120.f, 2.f, CHICKEN);
        eco->enqueuePlaceObject(ANIMAL_ELEM, 124.f, 120.f, 2.f, CHICKEN);
        eco->enqueueSpawnElement(WATER_ELEM, 150.f, 100.f, 2.f, 1.f, 4);
        eco->drainCommands();
        for (int i = 0; i < 60; ++i) eco->advance(0.05f);
        auto cf = std::make_unique<FrameView>();
        // 300,000 raw-timer ms: three 5-minute wall-clock egg windows.
        for (int i = 0; i < 60000; ++i) eco->advance(0.05f);
        cf->reload(*eco);
        int chickens = cf->get<int32_t>(kFrameTelemetryOffset + TEL_CHICKENS * 4);
        int chicks = cf->get<int32_t>(kFrameTelemetryOffset + TEL_CHICKS * 4);
        int laid = cf->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS_LAID * 4);
        int hatched = cf->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS_HATCHED * 4);
        int spoiled = cf->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS_SPOILED * 4);
        std::printf("chickens: total=%d chicks=%d laid=%d hatched=%d spoiled=%d\n",
                    chickens, chicks, laid, hatched, spoiled);
        check(chickens >= 1, "chicken population survives with grass+water");
        check(laid >= 1, "adult hen laid eggs on 5-minute timer");
        check(hatched >= 1, "fertile egg hatched into a chick");
        check(spoiled >= 1, "uncollected egg spoiled");
        // v3 save/load preserves egg/lifecycle state and telemetry counters.
        std::vector<uint8_t> eblob = eco->exportState();
        auto eco2 = std::make_unique<Simulation>(9ULL, 256, 64, 256, false);
        eco2->importState(eblob.data(), eblob.size());
        auto cf2 = std::make_unique<FrameView>();
        cf2->reload(*eco2);
        check(cf2->get<int32_t>(kFrameTelemetryOffset + TEL_CHICKENS * 4) == chickens,
              "chicken count round trip");
        check(cf2->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS_LAID * 4) == laid,
              "egg laying counter round trip");
        check(cf2->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS * 4) ==
              cf->get<int32_t>(kFrameTelemetryOffset + TEL_EGGS * 4),
              "live egg count round trip");
    }

    // 10) Cow AI: grazing grass->dirt, regrowth, mating/gestation -> calf.
    {
        auto cows = std::make_unique<Simulation>(99ULL, 256, 64, 256, false);
        for (int z = 40; z <= 220; ++z)
            for (int x = 40; x <= 220; ++x) cows->setBlockImmediate(x, 1, z, kGrass);
        cows->enqueuePlaceObject(ANIMAL_ELEM, 120.f, 120.f, 2.f, COW);
        cows->enqueuePlaceObject(ANIMAL_ELEM, 126.f, 120.f, 2.f, COW);
        cows->drainCommands();
        auto cf = std::make_unique<FrameView>();
        for (int i = 0; i < 3000; ++i) cows->advance(0.05f);
        cf->reload(*cows);
        int calves = cf->get<int32_t>(kFrameTelemetryOffset + TEL_CALVES * 4);
        int attempts = cf->get<int32_t>(kFrameTelemetryOffset + TEL_COW_MATE_ATTEMPTS * 4);
        int births = cf->get<int32_t>(kFrameTelemetryOffset + TEL_COW_BIRTHS * 4);
        int g2d = cf->get<int32_t>(kFrameTelemetryOffset + TEL_GRASS_TO_DIRT * 4);
        int regrown = cf->get<int32_t>(kFrameTelemetryOffset + TEL_GRASS_REGROWN * 4);
        std::printf("cows: calves=%d mateAttempts=%d births=%d g2d=%d regrown=%d\n",
                    calves, attempts, births, g2d, regrown);
        check(attempts >= 1, "eligible cow pair attempted mating");
        check(births >= 1 && calves >= 1, "cow gestation produced a calf");
        check(g2d >= 1, "cow grazing converted grass to dirt");
        check(regrown >= 1, "grazed dirt regrew into grass");
    }

    // 10b) Pig AI: rooting grass->dirt, herd movement, mating -> piglet.
    {
        auto pigs = std::make_unique<Simulation>(55ULL, 256, 64, 256, false);
        for (int z = 40; z <= 220; ++z)
            for (int x = 40; x <= 220; ++x) pigs->setBlockImmediate(x, 1, z, kGrass);
        // Also seed some bare dirt so rooting has a truffle chance.
        for (int z = 100; z <= 140; ++z)
            for (int x = 100; x <= 140; ++x) pigs->setBlockImmediate(x, 1, z, kDirt);
        pigs->enqueuePlaceObject(ANIMAL_ELEM, 120.f, 120.f, 2.f, PIG);
        pigs->enqueuePlaceObject(ANIMAL_ELEM, 125.f, 120.f, 2.f, PIG);
        pigs->drainCommands();
        auto pf = std::make_unique<FrameView>();
        // Sample mid-run: originals are still alive and a piglet should exist.
        for (int i = 0; i < 900; ++i) pigs->advance(0.05f);
        pf->reload(*pigs);
        int animalsMid = pf->get<int32_t>(72);
        int g2d = pf->get<int32_t>(kFrameTelemetryOffset + TEL_GRASS_TO_DIRT * 4);
        int regrown = pf->get<int32_t>(kFrameTelemetryOffset + TEL_GRASS_REGROWN * 4);
        for (int i = 0; i < 1600; ++i) pigs->advance(0.05f);
        pf->reload(*pigs);
        int animalsEnd = pf->get<int32_t>(72);
        std::printf("pigs: mid=%d end=%d g2d=%d regrown=%d\n",
                    animalsMid, animalsEnd, g2d, regrown);
        check(animalsMid >= 3, "pig gestation produced a piglet");
        check(animalsEnd >= 2, "pigs survive past early lifespan");
        check(g2d >= 1, "pig rooting converted grass to dirt");
        check(regrown >= 1, "rooted dirt regrew into grass");
    }

    // 10c) Black dragons (low-poly + micro-voxel) place and survive.
    {
        auto drags = std::make_unique<Simulation>(88ULL, 256, 64, 256, false);
        for (int z = 80; z <= 180; ++z)
            for (int x = 80; x <= 180; ++x) drags->setBlockImmediate(x, 1, z, kGrass);
        drags->enqueuePlaceObject(ANIMAL_ELEM, 120.f, 120.f, 2.f, DRAGON);
        drags->enqueuePlaceObject(ANIMAL_ELEM, 130.f, 120.f, 2.f, DRAGON_VOXEL);
        drags->drainCommands();
        auto df = std::make_unique<FrameView>();
        for (int i = 0; i < 200; ++i) drags->advance(0.05f);
        df->reload(*drags);
        int animals = df->get<int32_t>(72);
        std::printf("dragons: animals=%d\n", animals);
        check(animals >= 2, "both dragon variants spawned");
    }

    // 11) Predator flee reaction + god-hand weather/cull hooks.
    {
        auto god = std::make_unique<Simulation>(7ULL, 256, 64, 256, false);
        for (int z = 80; z <= 180; ++z)
            for (int x = 80; x <= 180; ++x) god->setBlockImmediate(x, 1, z, kGrass);
        god->enqueuePlaceObject(ANIMAL_ELEM, 120.f, 120.f, 2.f, CHICKEN);
        god->enqueuePlaceObject(ANIMAL_ELEM, 124.f, 120.f, 2.f, COW);
        god->enqueuePlaceObject(ANIMAL_ELEM, 130.f, 120.f, 2.f, WOLF);
        god->enqueueWeather(true, 60.f);
        god->enqueueGodFood(140.f, 140.f);
        god->drainCommands();
        auto gf = std::make_unique<FrameView>();
        for (int i = 0; i < 40; ++i) god->advance(0.05f);
        gf->reload(*god);
        int flees = gf->get<int32_t>(kFrameTelemetryOffset + TEL_PREDATOR_FLEES * 4);
        int rain = gf->get<int32_t>(kFrameTelemetryOffset + TEL_RAIN_ACTIVE * 4);
        check(flees >= 1, "chicken/cow flee from nearby predator");
        check(rain == 1, "weather hook activates rain");
        god->enqueueCull(120.f, 120.f, 100.f);
        for (int i = 0; i < 5; ++i) god->advance(0.05f);
        gf->reload(*god);
        check(gf->get<int32_t>(kFrameTelemetryOffset + TEL_CULLED * 4) >= 1,
              "god-hand cull removes an animal");
    }

    // 11b) Summon-storm god hand: a raincloud bank forms over the spot,
    //      sheds flavored rain streaks, and escalates to storm intensity
    //      with dark clouds.
    {
        auto stormSim = std::make_unique<Simulation>(99ULL, 256, 64, 256, false);
        for (int z = 60; z <= 200; ++z)
            for (int x = 60; x <= 200; ++x) stormSim->setBlockImmediate(x, 1, z, kGrass);
        stormSim->enqueueSummonStorm(128.f, 128.f);
        stormSim->drainCommands();
        auto sf = std::make_unique<FrameView>();
        for (int i = 0; i < 140; ++i) stormSim->advance(0.05f); // 7 sim seconds
        sf->reload(*stormSim);
        int rain = sf->get<int32_t>(kFrameTelemetryOffset + TEL_RAIN_ACTIVE * 4);
        int storm = sf->get<int32_t>(kFrameTelemetryOffset + TEL_STORM * 4);
        int pCount = sf->get<int32_t>(76);
        int rainStreaks = 0;
        for (int i = 0; i < pCount; ++i) {
            float flavor = sf->get<float>(
                kFrameParticlesOffset + i * kParticleStride * 4 + 32);
            if (flavor > 0.5f && flavor < 1.5f) ++rainStreaks;
        }
        int clouds = sf->get<int32_t>(80);
        float maxDark = 0.f;
        for (int i = 0; i < clouds; ++i) {
            float d = sf->get<float>(
                kFrameCloudsOffset + i * kCloudStride * 4 + 24);
            if (d > maxDark) maxDark = d;
        }
        std::printf("storm: rain=%d storm=%d particles=%d rainStreaks=%d "
                    "clouds=%d maxDark=%.2f\n",
                    rain, storm, pCount, rainStreaks, clouds, maxDark);
        check(rain == 1, "summoned storm starts rain");
        check(storm >= 10, "summoned storm escalates intensity");
        check(rainStreaks > 0, "rain publishes flavored streak particles");
        check(maxDark > 0.05f, "banked clouds darken under the storm");
    }

    // 12) Population caps: max 30 humans and 20 chickens.
    {
        auto caps = std::make_unique<Simulation>(31ULL, 256, 64, 256, false);
        for (int i = 0; i < 36; ++i) {
            caps->enqueuePlaceObject(HUMAN, 60.f + (i % 6) * 7.f, 60.f + (i / 6) * 7.f, 2.f, -1);
            caps->enqueuePlaceObject(ANIMAL_ELEM, 170.f + (i % 6) * 5.f, 120.f + (i / 6) * 5.f, 2.f, CHICKEN);
        }
        caps->drainCommands();
        auto cf = std::make_unique<FrameView>();
        cf->reload(*caps);
        int humans = cf->get<int32_t>(68);
        int animals = cf->get<int32_t>(72);
        std::printf("caps: humans=%d chickens=%d\n", humans, animals);
        check(humans == kMaxHumans, "human population capped at 30");
        check(animals == kMaxChickens, "chicken population capped at 20");
    }

    // 9) Human thirst/hunger drain is slow enough for multi-minute survival.
    {
        Simulation humanSim(4242ULL, 256, 96, 256, false);
        humanSim.enqueuePlaceObject(HUMAN, 128.f, 128.f, 2.f, -1);
        humanSim.drainCommands();
        FrameView hf;
        hf.reload(humanSim);
        check(hf.get<int32_t>(68) == 1, "human spawned for survival test");
        for (int i = 0; i < 4000; ++i) humanSim.advance(0.05f); // 200 sim seconds
        hf.reload(humanSim);
        check(hf.get<int32_t>(68) == 1, "human still alive at 200s without water");
        // Villager 0 record starts at VILLAGERS_OFFSET (192). Hunger @ +24, thirst @ +44.
        float hunger = hf.get<float>(kFrameVillagersOffset + 24);
        float thirst = hf.get<float>(kFrameVillagersOffset + 44);
        float health = hf.get<float>(kFrameVillagersOffset + 32);
        std::printf("human survival at 200s: hunger=%.1f thirst=%.1f health=%.2f\n",
                    hunger, thirst, health);
        check(thirst > 5.f, "thirst drains slowly (still positive at 200s)");
        check(hunger > 20.f, "hunger drains slowly (still well fed at 200s)");
        check(health > 0.95f, "no health loss while thirst/hunger remain");
    }

    // 10) Biomes: taller mountains, 3 new biome terrains, fauna and elements.
    {
        Simulation bio(55ULL, 512, 128, 512, false);
        bio.enqueueGenerateTerrain();
        bio.drainCommands();
        for (int i = 0; i < 2; ++i) bio.advance(0.05f);
        std::vector<int16_t> hs(512 * 512), ts(512 * 512);
        bio.downloadColumnMaps(hs.data(), ts.data(), 0, 512 * 512);
        int hmax = 0;
        for (int i = 0; i < 512 * 512; ++i) if (hs[i] > hmax) hmax = hs[i];

        long counts[54] = {0};
        int totalChunks = bio.terrainChunkCount();
        std::vector<uint8_t> rec(8 + kChunkVolume);
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (bio.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                uint8_t b = rec[i];
                if (b < 54) ++counts[b];
            }
        }
        long emberBlocks = counts[kAsh] + counts[kBasalt] + counts[kMagma];
        long frozenBlocks = counts[kFrost] + counts[kIce];
        long mireBlocks = counts[kMud] + counts[kMoss];
        int regional = (emberBlocks > 0 ? 1 : 0) + (frozenBlocks > 0 ? 1 : 0) +
                       (mireBlocks > 0 ? 1 : 0);
        long classicBlocks = counts[kGrass] + counts[kGrassLight] + counts[kGrassForest] +
                             counts[kSand] + counts[kSnow] + counts[kDirt] + counts[kDirtDark];
        std::printf("biomes: hmax=%d regional=%d ember=%ld frozen=%ld mire=%ld "
                    "classic=%ld reed=%ld\n",
                    hmax, regional, emberBlocks, frozenBlocks, mireBlocks,
                    classicBlocks, counts[kReed]);
        check(hmax >= 95, "mountains are taller in the taller world");
        // Every world carries the classic biome plus at most two regional
        // biomes (the third is switched off per seed) — fewer types per map.
        check(regional >= 1 && regional <= 2,
              "map carries classic + at most two regional biomes");
        check(classicBlocks > 0, "classic biome present on the map");
        // Present regional biomes must be big contiguous territories, not
        // speckles: 40k blocks ≈ 10k columns ≈ 4% of this test map.
        if (emberBlocks > 0) {
            check(emberBlocks > 40000, "Ember regions are large when present");
        }
        if (frozenBlocks > 0) {
            check(frozenBlocks > 40000, "Frozen regions are large when present");
        }
        if (mireBlocks > 0) {
            check(mireBlocks > 40000, "Mire regions are large when present");
        }

        FrameView bf;
        bf.reload(bio);
        int nAnimals = bf.get<int32_t>(72);
        int kindCounts[ANIMAL_KIND_COUNT] = {0};
        for (int i = 0; i < nAnimals && i < kFrameAnimalCap; ++i) {
            int kd = bf.get<int32_t>(kFrameAnimalsOffset + i * kAnimalStride * 4 + 4);
            if (kd >= 0 && kd < ANIMAL_KIND_COUNT) ++kindCounts[kd];
        }
        std::printf("biome fauna: n=%d lizard=%d hare=%d frog=%d\n", nAnimals,
                    kindCounts[EMBER_LIZARD], kindCounts[SNOW_HARE],
                    kindCounts[MARSH_FROG]);
        // Fauna checks follow presence: a biome that is switched off for
        // this seed never spawns its animal.
        if (emberBlocks > 0) {
            check(kindCounts[EMBER_LIZARD] > 0, "Ember Wastes spawns fauna");
        }
        if (frozenBlocks > 0) {
            check(kindCounts[SNOW_HARE] > 0, "Frozen Reach spawns fauna");
        }
        if (mireBlocks > 0) {
            check(kindCounts[MARSH_FROG] > 0, "Mire spawns fauna");
        }

        // Bedrock: the bottom five layers of every column are stone
        // (generation's kBedrockLift shift + buildTerrain's bedrock rule).
        const int chunksPerLayer = ((512 + 31) / 32) * ((512 + 31) / 32);
        long badBedrock = 0;
        for (int ord = 0; ord < totalChunks && ord < chunksPerLayer; ++ord) {
            if (bio.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                int ly = (i - 8) >> (kChunkXShift + kChunkZShift);
                if (ly >= 5) break;
                uint8_t b = rec[i];
                if (b != kStone && b != kStoneDark) ++badBedrock;
            }
        }
        std::printf("bedrock: badCells=%ld\n", badBedrock);
        check(badBedrock == 0, "bottom 5 layers of every column are stone");
    }

    // 11) New biome elements deposit their terrain blocks.
    {
        Simulation elem(1212ULL, 512, 96, 512, false);
        elem.enqueueSpawnElement(ASH_ELEM, 120.f, 120.f, 2.f, 0.f, 5);
        elem.enqueueSpawnElement(SNOW_ELEM, 260.f, 260.f, 2.f, 0.f, 5);
        elem.enqueueSpawnElement(MUD_ELEM, 400.f, 400.f, 2.f, 0.f, 5);
        elem.drainCommands();
        for (int i = 0; i < 200; ++i) elem.advance(0.05f);
        long counts[54] = {0};
        std::vector<uint8_t> rec(8 + kChunkVolume);
        int totalChunks = elem.terrainChunkCount();
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (elem.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                uint8_t b = rec[i];
                if (b < 54) ++counts[b];
            }
        }
        std::printf("element deposits: ash=%ld magma=%ld frost=%ld ice=%ld mud=%ld moss=%ld\n",
                    counts[kAsh], counts[kMagma], counts[kFrost], counts[kIce],
                    counts[kMud], counts[kMoss]);
        check(counts[kAsh] > 0 && counts[kMagma] > 0, "ASH element deposits ash + magma");
        check(counts[kFrost] > 0 && counts[kIce] > 0, "SNOW element deposits frost + ice");
        check(counts[kMud] > 0 && counts[kMoss] > 0, "MUD element deposits mud + moss");
    }


    // 13) Storage areas are outlined with a bright yellow border.
    {
        Simulation stock(3131ULL, 256, 96, 256, false);
        stock.enqueuePlaceObject(HUMAN, 128.f, 128.f, 2.f, -1);
        stock.drainCommands();
        for (int i = 0; i < 20; ++i) stock.advance(0.05f);

        long stockPad = 0, border = 0, fence = 0;
        std::vector<uint8_t> rec(8 + kChunkVolume);
        int totalChunks = stock.terrainChunkCount();
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (stock.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                if (rec[i] == kStockpile) ++stockPad;
                else if (rec[i] == kStockBorder) ++border;
                else if (rec[i] == kFence) ++fence;
            }
        }
        std::printf("storage outline: pad=%ld border=%ld fence=%ld\n",
                    stockPad, border, fence);
        check(stockPad > 0, "stockpile pad created near human camp");
        check(border > 0, "storage area outlined with yellow border");
        check(fence > 0, "storage area ringed with a wooden fence");
        check(fence < 200, "fence is a ring, not a wall");
    }

    // 13b) Generated worlds are dusted with ground flora (flowers, bushes,
    // ferns, mushrooms, lavender, clover, cattails, sunflowers).
    {
        auto flora = std::make_unique<Simulation>(77ULL, 512, 96, 512, false);
        flora->enqueueGenerateTerrain();
        flora->drainCommands();
        for (int i = 0; i < 2; ++i) flora->advance(0.05f);
        std::vector<uint8_t> rec(8 + kChunkVolume);
        long tallGrass = 0, flower = 0, flowerY = 0, flowerB = 0;
        long bush = 0, fern = 0, mushroom = 0, lavender = 0;
        long clover = 0, cattail = 0, sunflower = 0, reed = 0;
        int totalChunks = flora->terrainChunkCount();
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (flora->downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int i = 8; i < 8 + kChunkVolume; ++i) {
                switch (rec[i]) {
                    case kTallGrass: ++tallGrass; break;
                    case kFlower: ++flower; break;
                    case kFlowerYellow: ++flowerY; break;
                    case kFlowerBlue: ++flowerB; break;
                    case kLeavesBush: ++bush; break;
                    case kFern: ++fern; break;
                    case kMushroom: ++mushroom; break;
                    case kLavender: ++lavender; break;
                    case kClover: ++clover; break;
                    case kCattail: ++cattail; break;
                    case kSunflower: ++sunflower; break;
                    case kReed: ++reed; break;
                    default: break;
                }
            }
        }
        std::printf("flora: grass=%ld flower=%ld/%ld/%ld bush=%ld fern=%ld "
                    "mush=%ld lav=%ld clover=%ld cat=%ld sun=%ld reed=%ld\n",
                    tallGrass, flower, flowerY, flowerB, bush, fern,
                    mushroom, lavender, clover, cattail, sunflower, reed);
        long total = tallGrass + flower + flowerY + flowerB + bush + fern +
                     mushroom + lavender + clover + cattail + sunflower + reed;
        check(total >= 50, "generated world has ground flora");
        check(tallGrass + flower + clover + fern >= 20, "meadow plants present");
        check(bush + sunflower + mushroom + lavender >= 5, "feature plants present");
    }

    // 14) Chopping a tree makes it fall over and drop many logs at once.
    {
        Simulation fell(4242ULL, 256, 96, 256, false);
        for (int z = 90; z <= 170; ++z) {
            for (int x = 90; x <= 170; ++x) fell.setBlockImmediate(x, 1, z, kDirt);
        }
        // Plant one sapling and let it grow to a mature tree.
        fell.enqueuePlaceObject(SAPLING, 130.f, 130.f, 2.f, -1);
        fell.drainCommands();
        for (int i = 0; i < 1200; ++i) fell.advance(0.05f); // ~60s growth

        // Place a human nearby so it starts chopping the mature tree.
        fell.enqueuePlaceObject(HUMAN, 138.f, 138.f, 2.f, -1);
        fell.drainCommands();

        bool sawFalling = false;
        long logs = 0;
        for (int i = 0; i < 2400; ++i) { // up to 120s to chop + fall + drop
            fell.advance(0.05f);
            FrameView ff;
            ff.reload(fell);
            if (ff.get<int32_t>(184) > 0) sawFalling = true;

            if ((i % 20) == 0) {
                std::vector<uint8_t> rec(8 + kChunkVolume);
                logs = 0;
                int totalChunks = fell.terrainChunkCount();
                for (int ord = 0; ord < totalChunks; ++ord) {
                    if (fell.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
                    for (int j = 8; j < 8 + kChunkVolume; ++j) {
                        if (rec[j] == kLog) ++logs;
                    }
                }
                if (logs > 0 && sawFalling) break;
            }
        }
        std::printf("tree fall: fallingAnim=%d logs=%ld\n", sawFalling ? 1 : 0, logs);
        check(sawFalling, "felling tree plays a fall animation");
        check(logs >= 10, "fallen tree drops many logs along the drop spot");
    }

    // 15) Humans build a larger detailed house (9x9 foundation + tall roof).
    {
        Simulation houseSim(7777ULL, 512, 96, 512, false);
        // Generated terrain scatters rock/ore outcrops the builders can mine.
        houseSim.enqueueGenerateTerrain();
        houseSim.drainCommands();
        for (int i = 0; i < 2; ++i) houseSim.advance(0.05f);
        for (int i = 0; i < 5; ++i) {
            houseSim.enqueuePlaceObject(HUMAN, 240.f + (i * 18.f), 240.f, 2.f, -1);
        }
        for (int i = 0; i < 12; ++i) {
            houseSim.enqueuePlaceObject(SAPLING, 180.f + (i % 4) * 20.f,
                                        190.f + (i / 4) * 20.f, 2.f, -1);
        }
        houseSim.enqueueSpawnElement(WATER_ELEM, 300.f, 290.f, 10.f, 1.f, 6);
        houseSim.enqueueInteract(430.f, 430.f); // create berry clusters far away
        houseSim.drainCommands();
        for (int i = 0; i < 24000; ++i) {
            houseSim.advance(0.05f);
            if ((i % 4000) == 0) {
                FrameView hf;
                hf.reload(houseSim);
                std::printf("  house build t=%ds villagers=%d houses=%d phase=%d\n",
                            i / 20, hf.get<int32_t>(68), houseSim.houseTotal(),
                            houseSim.houseStage(0));
            }
        }

        int houses = houseSim.houseTotal();
        long keepStone = 0, hutWall = 0, hutRoof = 0, keepRoof = 0;
        long woodDark = 0, ember = 0;
        std::vector<uint8_t> rec(8 + kChunkVolume);
        int totalChunks = houseSim.terrainChunkCount();
        for (int ord = 0; ord < totalChunks; ++ord) {
            if (houseSim.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
            for (int j = 8; j < 8 + kChunkVolume; ++j) {
                uint8_t b = rec[j];
                if (b == kKeepStone) ++keepStone;
                else if (b == kHutWall) ++hutWall;
                else if (b == kHutRoof) ++hutRoof;
                else if (b == kKeepRoof) ++keepRoof;
                else if (b == kWoodDark) ++woodDark;
                else if (b == kEmber) ++ember;
            }
        }
        // The house model follows the settlement age, so assert on structure
        // (foundation / roof mass / lit detail) rather than one age's palette.
        // Index 0 may be the Age-I dining hall (community buildings are
        // founded first), so the age-model check looks at the first dwelling.
        int age = houseSim.settlementAge();
        int dwIdx = -1;
        for (int i = 0; i < houses; ++i) {
            if (houseSim.houseStyleAt(i) == 0) { dwIdx = i; break; }
        }
        int level0 = dwIdx >= 0 ? houseSim.houseLevelAt(dwIdx) : -1;
        std::printf("house: count=%d age=%d level=%d community=%d/%d keep=%ld "
                    "wall=%ld roof=%ld/%ld wood=%ld ember=%ld\n",
                    houses, age, level0, houseSim.communityTotal(),
                    houseSim.communityCompleted(), keepStone, hutWall,
                    hutRoof, keepRoof, woodDark, ember);
        check(houses >= 1, "humans planned and built a house");
        check(age >= 2, "first completed house discovered age 2");
        check(dwIdx >= 0, "settlement still grows ordinary dwellings");
        check(level0 == age, "dwelling sits on the current age's model");
        check(houseSim.communityTotal() >= 2,
              "ages founded their civic community buildings");
        check(houseSim.communityCompleted() >= 1,
              "community building finished all five staged models");
        check(keepStone > 40, "house foundation is large (9x9 keep-stone pad)");
        check(hutRoof + keepRoof > 80, "house has a large stepped roof");
        check(ember > 0, "house detail includes glowing lantern/chimney blocks");

        // Age + house level survive a save/load round trip …
        std::vector<uint8_t> hblob = houseSim.exportState();
        auto reloaded = std::make_unique<Simulation>(11ULL, 512, 96, 512, false);
        reloaded->importState(hblob.data(), hblob.size());
        check(reloaded->settlementAge() == age, "age survives a save round trip");
        check(reloaded->houseLevelAt(dwIdx) == level0,
              "house level survives a save round trip");
        check(reloaded->communityTotal() == houseSim.communityTotal(),
              "community buildings survive a save round trip");

        // … and a blob written before the age existed (age + level + style
        // tails stripped) still infers the age from what the village has and
        // backfills the civic buildings it never recorded.
        hblob.resize(hblob.size() - static_cast<size_t>(4 + 8 * houses));
        auto legacy = std::make_unique<Simulation>(12ULL, 512, 96, 512, false);
        legacy->importState(hblob.data(), hblob.size());
        check(legacy->settlementAge() >= 2, "legacy save infers the age from its houses");
        check(legacy->houseLevelAt(0) >= 2, "legacy houses read as built structures");
        check(legacy->communityTotal() >= 1,
              "legacy save backfills its missing community buildings");
        check(legacy->communityCompleted() == legacy->communityTotal(),
              "backfilled community buildings arrive fully staged");
    }

    // 16) Community buildings: one civic structure per age, each rising
    // through five distinct staged models on its own construction clock.
    {
        Simulation comm(31337ULL, 256, 64, 256, false);
        for (int z = 40; z <= 216; ++z)
            for (int x = 40; x <= 216; ++x) comm.setBlockImmediate(x, 1, z, kGrass);
        comm.enqueuePlaceObject(HUMAN, 128.f, 128.f, 2.f, -1);
        comm.drainCommands();
        FrameView cf;
        cf.reload(comm);
        auto blockCount = [&](uint8_t id) {
            long n = 0;
            std::vector<uint8_t> rec(8 + kChunkVolume);
            int totalChunks = comm.terrainChunkCount();
            for (int ord = 0; ord < totalChunks; ++ord) {
                if (comm.downloadTerrainChunks(rec.data(), ord, 1) != 1) break;
                for (int j = 8; j < 8 + kChunkVolume; ++j) {
                    if (rec[j] == id) ++n;
                }
            }
            return n;
        };
        int started = cf.get<int32_t>(kFrameTelemetryOffset + TEL_COMMUNITY * 4);
        int done = cf.get<int32_t>(kFrameTelemetryOffset + TEL_COMMUNITY_DONE * 4);
        long keep0 = blockCount(kKeepStone);
        long wall0 = blockCount(kHutWall);
        std::printf("community: founded=%d done=%d keep0=%ld wall0=%ld\n",
                    started, done, keep0, wall0);
        check(started == 1, "first human founds the Age-I community building");
        check(done == 0, "new community building starts unstaged");
        check(keep0 == 0 && wall0 == 0, "no stage model stamped before the clock");

        // ~14s: the foundation stage lands (one stage per 12 sim seconds).
        for (int i = 0; i < 280; ++i) comm.advance(0.05f);
        cf.reload(comm);
        done = cf.get<int32_t>(kFrameTelemetryOffset + TEL_COMMUNITY_DONE * 4);
        long keep1 = blockCount(kKeepStone);
        long floor1 = blockCount(kWoodDark);
        long wall1 = blockCount(kHutWall);
        std::printf("community: t=14s stage=%d keep=%ld floor=%ld wall=%ld\n",
                    comm.houseStage(0), keep1, floor1, wall1);
        check(comm.houseStage(0) >= 1, "foundation stage stamped after first clock");
        check(done == 0, "still building after the foundation");
        check(floor1 > 100, "foundation pad lays the full plank hall floor");
        check(keep1 >= 5, "foundation step cut from keep stone");
        check(wall1 == 0, "wall stage has not run yet");

        // ~70s: all five stages stamped → the finished dining hall.
        for (int i = 0; i < 1120; ++i) comm.advance(0.05f);
        cf.reload(comm);
        done = cf.get<int32_t>(kFrameTelemetryOffset + TEL_COMMUNITY_DONE * 4);
        long wall2 = blockCount(kHutWall);
        long ember = blockCount(kEmber);
        long platters = blockCount(kStockFood);
        std::printf("community: t=70s stage=%d done=%d wall=%ld ember=%ld food=%ld\n",
                    comm.houseStage(0), done, wall2, ember, platters);
        check(done == 1, "dining hall completed all five staged models");
        check(wall2 > 40, "finished hall has plank walls + gables");
        check(ember > 0, "finished hall detail includes chimney glow");
        check(platters > 0, "trestle tables carry platters inside the hall");
        check(comm.communityTotal() == 1 && comm.communityCompleted() == 1,
              "telemetry counts match the finished community building");
    }

    if (failures == 0) {
        std::printf("ALL HOST TESTS PASSED\n");
        return 0;
    }
    std::fprintf(stderr, "%d FAILURES\n", failures);
    return 1;
}
