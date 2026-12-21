#include <jni.h>
#include "simulation.h"

using sim::Simulation;

namespace {
inline Simulation* simFrom(jlong handle) {
    return reinterpret_cast<Simulation*>(static_cast<intptr_t>(handle));
}
} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeCreate(
    JNIEnv*, jclass, jlong seed, jint sizeX, jint sizeY, jint sizeZ,
    jboolean startWorker) {
    auto* sim = new Simulation(static_cast<uint64_t>(seed), sizeX, sizeY, sizeZ,
                               startWorker == JNI_TRUE);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(sim));
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete simFrom(handle);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeReset(
    JNIEnv*, jclass, jlong handle, jlong seed, jint sizeX, jint sizeY, jint sizeZ,
    jint waterLevel) {
    if (auto* s = simFrom(handle)) {
        s->reset(static_cast<uint64_t>(seed), sizeX, sizeY, sizeZ, waterLevel);
    }
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetActivityActive(
    JNIEnv*, jclass, jlong handle, jboolean active) {
    if (auto* s = simFrom(handle)) s->setActivityActive(active == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetPaused(
    JNIEnv*, jclass, jlong handle, jboolean paused) {
    if (auto* s = simFrom(handle)) s->setPaused(paused == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetSimSpeed(
    JNIEnv*, jclass, jlong handle, jfloat speed) {
    if (auto* s = simFrom(handle)) s->setSimSpeed(speed);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetTickHz(
    JNIEnv*, jclass, jlong handle, jfloat hz) {
    if (auto* s = simFrom(handle)) s->setTickHz(hz);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetWaterQuality(
    JNIEnv*, jclass, jlong handle, jint quality) {
    if (auto* s = simFrom(handle)) s->setWaterQuality(quality);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeAdvance(
    JNIEnv*, jclass, jlong handle, jfloat dt) {
    if (auto* s = simFrom(handle)) s->advance(dt);
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativePollFrame(
    JNIEnv* env, jclass, jlong handle, jobject directBuffer) {
    auto* s = simFrom(handle);
    if (!s || !directBuffer) return 0;
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    jlong cap = env->GetDirectBufferCapacity(directBuffer);
    if (!ptr || cap < sim::kFrameBytes) return 0;
    return s->pollFrame(ptr, static_cast<int>(cap));
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativePollDirty(
    JNIEnv* env, jclass, jlong handle, jobject directBuffer, jint maxEntries) {
    auto* s = simFrom(handle);
    if (!s || !directBuffer || maxEntries <= 0) return 0;
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    jlong cap = env->GetDirectBufferCapacity(directBuffer);
    if (!ptr || cap < 4 + static_cast<jlong>(maxEntries) * sim::kDirtyEntryBytes) return 0;
    return s->pollDirty(ptr, maxEntries);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSetBlock(
    JNIEnv*, jclass, jlong handle, jint x, jint y, jint z, jint id) {
    if (auto* s = simFrom(handle)) s->setBlockImmediate(x, y, z, id);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSpawnElement(
    JNIEnv*, jclass, jlong handle, jint element, jfloat x, jfloat z,
    jfloat groundY, jfloat spread, jint brush) {
    if (auto* s = simFrom(handle)) {
        s->enqueueSpawnElement(element, x, z, groundY, spread, brush);
    }
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativePlaceObject(
    JNIEnv*, jclass, jlong handle, jint element, jfloat x, jfloat z,
    jfloat groundY, jint animalKindOrd) {
    if (auto* s = simFrom(handle)) {
        s->enqueuePlaceObject(element, x, z, groundY, animalKindOrd);
    }
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeTerrainTool(
    JNIEnv*, jclass, jlong handle, jint tool, jfloat worldX, jfloat worldZ, jint brush) {
    if (auto* s = simFrom(handle)) s->enqueueTerrainTool(tool, worldX, worldZ, brush);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeInteract(
    JNIEnv*, jclass, jlong handle, jfloat worldX, jfloat worldZ) {
    if (auto* s = simFrom(handle)) s->enqueueInteract(worldX, worldZ);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSkipDay(JNIEnv*, jclass, jlong handle) {
    if (auto* s = simFrom(handle)) s->enqueueSkip(true);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSkipNight(JNIEnv*, jclass, jlong handle) {
    if (auto* s = simFrom(handle)) s->enqueueSkip(false);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeGodFood(
    JNIEnv*, jclass, jlong handle, jfloat worldX, jfloat worldZ) {
    if (auto* s = simFrom(handle)) s->enqueueGodFood(worldX, worldZ);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeCull(
    JNIEnv*, jclass, jlong handle, jfloat worldX, jfloat worldZ, jfloat radius) {
    if (auto* s = simFrom(handle)) s->enqueueCull(worldX, worldZ, radius);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeDryWater(
    JNIEnv*, jclass, jlong handle, jfloat worldX, jfloat worldZ, jfloat radius) {
    if (auto* s = simFrom(handle)) s->enqueueDryWater(worldX, worldZ, radius);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeWeather(
    JNIEnv*, jclass, jlong handle, jboolean rain, jfloat duration) {
    if (auto* s = simFrom(handle)) s->enqueueWeather(rain == JNI_TRUE, duration);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeSummonStorm(
    JNIEnv*, jclass, jlong handle, jfloat worldX, jfloat worldZ) {
    if (auto* s = simFrom(handle)) s->enqueueSummonStorm(worldX, worldZ);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeGenerateTerrain(JNIEnv*, jclass, jlong handle) {
    if (auto* s = simFrom(handle)) s->enqueueGenerateTerrain();
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeTerrainRevision(JNIEnv*, jclass, jlong handle) {
    auto* s = simFrom(handle);
    return s ? s->terrainRevision() : 0;
}

JNIEXPORT jfloat JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeTerrainProgress(JNIEnv*, jclass, jlong handle) {
    auto* s = simFrom(handle);
    if (!s || !s->terrainGenerating()) return -1.f;
    return s->terrainGenProgress();
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeWaterBlockCount(JNIEnv*, jclass, jlong handle) {
    auto* s = simFrom(handle);
    return s ? s->waterBlockCount() : 0;
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeTerrainChunkCount(JNIEnv*, jclass, jlong handle) {
    auto* s = simFrom(handle);
    return s ? s->terrainChunkCount() : 0;
}

JNIEXPORT jint JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeDownloadTerrainChunks(
    JNIEnv* env, jclass, jlong handle, jobject directBuffer, jint startOrdinal, jint maxChunks) {
    auto* s = simFrom(handle);
    if (!s || !directBuffer || maxChunks <= 0) return 0;
    auto* ptr = static_cast<uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    jlong cap = env->GetDirectBufferCapacity(directBuffer);
    if (!ptr || cap < static_cast<jlong>(maxChunks) * sim::kDirtyEntryBytes) return 0;
    return s->downloadTerrainChunks(ptr, startOrdinal, maxChunks);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeDownloadColumnMaps(
    JNIEnv* env, jclass, jlong handle, jobject heightBuffer, jobject topBuffer,
    jint startCol, jint count) {
    auto* s = simFrom(handle);
    if (!s || !heightBuffer || !topBuffer || count <= 0) return;
    auto* hPtr = static_cast<int16_t*>(env->GetDirectBufferAddress(heightBuffer));
    auto* tPtr = static_cast<int16_t*>(env->GetDirectBufferAddress(topBuffer));
    jlong hCap = env->GetDirectBufferCapacity(heightBuffer);
    jlong tCap = env->GetDirectBufferCapacity(topBuffer);
    if (!hPtr || !tPtr || hCap < static_cast<jlong>(count) * 2 ||
        tCap < static_cast<jlong>(count) * 2) return;
    s->downloadColumnMaps(hPtr, tPtr, startCol, count);
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeResetProfile(JNIEnv*, jclass, jlong handle) {
    if (auto* s = simFrom(handle)) s->resetProfile();
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeDrain(JNIEnv*, jclass, jlong handle) {
    if (auto* s = simFrom(handle)) s->drainCommands();
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeUploadChunks(
    JNIEnv* env, jclass, jlong handle, jobject directBuffer, jint count) {
    auto* s = simFrom(handle);
    if (!s || !directBuffer || count < 0) return;
    auto* ptr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    jlong cap = env->GetDirectBufferCapacity(directBuffer);
    if (!ptr || cap < static_cast<jlong>(count) * sim::kDirtyEntryBytes) return;
    s->uploadChunks(ptr, count);
}

JNIEXPORT jbyteArray JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeExportState(JNIEnv* env, jclass, jlong handle) {
    auto* s = simFrom(handle);
    if (!s) return env->NewByteArray(0);
    std::vector<uint8_t> blob = s->exportState();
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(blob.size()));
    if (arr && !blob.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(blob.size()),
                                reinterpret_cast<const jbyte*>(blob.data()));
    }
    return arr;
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeImportState(
    JNIEnv* env, jclass, jlong handle, jbyteArray blob) {
    auto* s = simFrom(handle);
    if (!s || !blob) return;
    jsize len = env->GetArrayLength(blob);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    if (len > 0) {
        env->GetByteArrayRegion(blob, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    }
    s->importState(buf.data(), buf.size());
}

JNIEXPORT void JNICALL
Java_com_simoria_nativebridge_NativeSim_nativeReportMeshStats(
    JNIEnv*, jclass, jlong handle, jint dirtyMeshed, jfloat uploadMs) {
    if (auto* s = simFrom(handle)) s->reportMeshStats(dirtyMeshed, uploadMs);
}

} // extern "C"
