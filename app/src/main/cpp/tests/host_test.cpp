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
        std::printf("economy: humans=%d storedWood=%d barns=%d stockpiles=%d mateChecks=%d\n",
                    humans, storedWood, barns, stockpiles, mateChecks);
        check(humans >= 2, "humans survive needs loop");
        check(storedWood > 0, "wood persisted in storage");
        check(barns >= 1, "barn constructed from saved wood");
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
    {
        auto eco = std::make_unique<Simulation>(42ULL, 256, 64, 256, false);
        eco->setTickHz(10.f);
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

    if (failures == 0) {
        std::printf("ALL HOST TESTS PASSED\n");
        return 0;
    }
    std::fprintf(stderr, "%d FAILURES\n", failures);
    return 1;
}
