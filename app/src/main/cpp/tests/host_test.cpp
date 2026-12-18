#include "simulation.h"
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <vector>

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

        // Round-trip chunk download works (used by Kotlin mirror resync).
        int total = gen.terrainChunkCount();
        check(total > 0, "generated terrain allocated chunks");
        int first = gen.downloadTerrainChunks(reinterpret_cast<uint8_t*>(dirty.data()), 0, 1);
        check(first == 1, "chunk download returns a record");
    }

    if (failures == 0) {
        std::printf("ALL HOST TESTS PASSED\n");
        return 0;
    }
    std::fprintf(stderr, "%d FAILURES\n", failures);
    return 1;
}
