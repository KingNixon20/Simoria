Simoria rendering stack — systems and cost
==========================================

Backend
-------
OpenGL ES 3.0, single GLSurfaceView thread. One renderer: SceneRenderer.kt
(3694 lines). UI is Jetpack Compose on top (not GL). Two modes share the
same 3D path: AR (camera feed + ARCore pose) and free (NON-AR orbit camera
+ raymarched room). No Vulkan, no MSAA. Instrumentation is CPU wall-clock
(SceneRenderer.kt:240+, logged every ~2 s from finishProfileFrame:1014)
plus GL_EXT_disjoint_timer_query GPU timings on the same line (gpu=,
room=, shadow=, scene=, water= — gpuN=0 when the extension is missing).

Frame order (free mode, drawFreeFrame:852):

  render-scale FBO → room background (raymarch ± blur) → sim update + snapshot
  → matrices/frustum → terrain mesh rebuild → entity mesh rebuild
  → shadow map (throttled) → drawSceneMeshes → blit upscale → HUD

Every subsystem and its cost
----------------------------

1. Terrain — greedy-meshed mega-chunks + LOD
   CPU: rebuild spikes · GPU: main fill+vertex load

   - Build: Greedy rectangle merge per plane (VoxelMeshBuilder.kt:779-874),
     10 floats/vert, per-corner AO.
   - Structure: 48-block fine chunks → 8×8 = 384-block megas → 32 megas for
     the 2976×1536 map; plus a coarse whole-map LOD mesh per mega (lodStep
     4/4/2).
   - Draw: 1 glDrawElements per visible mega (≤32 opaque) + ≤32 water +
     ≤33 shadow.
   - Rebuild budget: 8 chunks/frame and 4 ms wall-clock
     (SceneRenderer.kt:102,114); initial stream 12 ms/frame capped at 12 s
     (:117,125); mega combine 2/frame; LOD 1 per 100 ms after stream (:128).
   - Fine window: Only 2 megas within radius 1100 get full-res meshes
     (:105-108); everything else draws coarse LOD.
   - Queue: fine-chunk rebuilds drain a coalescing index queue — a chunk
     already pending is not enqueued twice, so rapid sculpting that
     re-hits the same chunk/mega collapses into one VoxelMeshBuilder run.
     The dirty flags stay authoritative and refill the queue when it runs
     dry, so a missed enqueue can never strand an edit.
   - Allocations: opaque/water/LOD meshes copy into recycled vertex/index
     arrays (VoxelMeshBuilder.recycle, pool of 12) instead of allocating
     a few hundred KB per rebuild; face colour/attribute rows and the
     per-slice map are shared scratch. Dry chunks skip the water pass
     entirely (regionHasLiquid) even though every opaque edit marks the
     water bucket.

   Cost: Steady-state draw is cheap (few dozen batches, frustum +
   AABB-distance culled at :1981-2008). The expensive moments are
   edit-driven rebuilds — greedy meshing a 48³ chunk is the top CPU stage
   the profiler calls mesh= — and initial streaming (12 s budget). Vertex
   load is the largest GPU geometry item: fine megas are full resolution,
   LOD megas are step-decimated with skirt seams.

2. Entities — one merged voxel-box mesh
   CPU: rebuild every 1–2 frames · GPU: 1 draw, moderate tris

   - Build: full re-emit of the dynamic bucket every rebuild:
     buildEntityMesh:183 resets a BoxBatch and re-adds every villager/
     animal/particle/bird/falling tree. The static bucket (campfires /
     idle props) is cached in its own BoxBatch and only re-derived when
     its dirty flag or visible set changes; otherwise it is memcpy'd into
     the same batch, so the upload stays one glBufferSubData.
   - Cadence: HIGH every frame, BAL every 2, LOW every 4
     (PerfPreset.kt:37-39); clouds share that cadence but are capped at
     10 Hz (SceneRenderer CLOUD_REBUILD_MIN_INTERVAL_NS).
   - Upload: Shared direct scratch + glBufferSubData into a reused VBO
     (GLMesh.kt:44-87) — no GL alloc in steady state.
   - Draw: 1 draw opaque + 1 in shadow pass (:1687, :2231).

   Tessellation (each box = 12 tris): detailed villager ~29 boxes
   (+ up to 10 carried), animal ~25–35, particle 1, bird 6–10, cloud
   ~80–140 (11×6×5 lattice of ellipsoid tests). Caps: 128 villagers,
   256 animals, 1300 particles, 48 birds, 16 clouds. Worst case is
   thousands of boxes re-emitted on the GL thread.

   Cost: This is the hottest recurring CPU path after terrain edits —
   profiler stage entity=. It is amortized (not every frame on BAL/LOW),
   but when it fires it does full list walks, distance culls, and a
   multi-hundred-KB upload. Birds come from a persistent scratch list
   (SceneRenderer birdScratch), so the rebuild allocates no list. GPU side
   is fine: one draw call, boxes baked in world space (no per-entity
   matrices).

3. Shadow map — depth-only FBO
   GPU: second geometry pass when dirty · well throttled

   - Resolution: 512² (LOW) / 1024² (BAL/HIGH) depth24
     (PerfPreset.kt:13).
   - Content: All opaque megas + entity mesh; water excluded
     (SceneRenderer.kt:2224-2231).
   - Throttle: Skip entirely if sun + island pose unchanged (:2187); dirty
     refreshes rate-limited to 100 ms (:136,2195-2198) — comment says this
     drops the second pass from ~30+/s to ≤10/s.
   - Lookup: preset-sized PCF in the scene fragment shader
     (Shaders.kt:172-191, PerfPreset.shadowTaps) — 1 tap on LOW, 4 (2×2)
     on BAL, 9 (3×3) on HIGH, all on the same ±0.85 texel footprint.

   Cost: When it runs, it is a full extra rasterization of the map
   (~33 draws). The 100 ms gate makes it ~10 passes/s max, not 60. The
   PCF in the main pass is always paid, but its tap count now follows the
   preset (1 / 4 / 9), so the cheapest tier drops 8 of the original 9
   lookups on every lit terrain fragment.

4. Room background — fullscreen analytic raymarch
   GPU: highest per-pixel cost in free mode

   - Shader: skyProgram (Shaders.kt:364+): ray vs room box, then ~20
     analytic testBox calls (sofa, lamp, plant, shelves, window…) +
     procedural floor/rug/wall shading. The furniture sits behind three
     cluster AABB pre-tests (sofa / lamp / plant, Shaders.kt:699+) and
     every box shares one per-pixel inverse ray, so a background pixel
     that misses all three pays 3 tests instead of 20.
   - When: Free mode every frame (drawRoomBackground:1607); AR mode draws
     camera feed instead.
   - Resolution: the raymarch always runs at ½ or ¼ resolution on LOW/BAL
     (effectiveRoomBlur — RoomBlur.OFF is only honoured on HIGH), through
     a reused FBO → 2 separable Gaussian passes → composite = 4 fullscreen
     draws but at reduced res. Only HIGH/OFF pays full-screen raymarch.

   Cost: The single most expensive fragment shader — runs on every
   background pixel before terrain covers it, with a long dependent chain
   of box intersections. On LOW/BAL it only ever runs against the ½/¼-res
   FBO, which is what keeps it off the top of the frame; only HIGH/OFF
   still pays full-screen raymarch (cluster pre-tests cut its box work).
   This is the main GPU bottleneck in NON-AR mode.

5. Atmosphere dome — analytic volume
   GPU: moderate fill, drawn first

   - Top-half ellipsoid mesh (48×24 segs), drawn before opaque terrain,
     no depth writes (SceneRenderer.kt:1649,1795).
   - Fragment: analytic ray–ellipsoid chord + 7-step integration loop
     (Shaders.kt:971-976).
   - Covers a large screen area (whole dome silhouette).

   Cost: Fullscreen-ish overdraw with a fixed 7-iteration loop —
   noticeable on weak GPUs but bounded; intentionally ordered early so
   terrain replaces it inside the silhouette.

6. Water pass — separate transparent shader
   GPU: overdraw + second batch sweep

   - Own program, ~14 uniforms re-uploaded per frame, polygon offset,
     alpha blend (drawWaterPass:2012-2059).
   - Reuses the mega-batch loop (≤32 draws); samples a downscaled
     water-field texture (WaterFieldCache).
   - Mesh rebuilds throttled by WaterQuality tier (16/frame steady, 48
     during initial stream, every N frames).

   Cost: Second full sweep of transparent geometry over terrain —
   fill-rate heavy on water-dense maps; CPU rebuilds are budgeted and
   usually quiet.

7. Sun beams — additive quads
   CPU: rebuild every frame · GPU: cheap

   - 8 camera-facing billboards, CPU vertex buffer rewritten every frame
     (drawSunBeams:1885-1941), glBufferSubData, additive blend,
     depth-tested, skipped at night (:1849).
   - Tiny geometry (32 verts) — the per-frame CPU rebuild is wasteful but
     small; fill is minor.

8. Clouds — merged puff mesh
   CPU: cadence-capped rebuild · GPU: blended overdraw

   - 16 clouds × ~40–90 boxes from a 7×5×13 lattice
     (VoxelEntityRenderer addCloud), one draw, depth-write off,
     alpha 0.96 (SceneRenderer drawSceneMeshes step 3).
   - Rebuilt on the entity cadence but never faster than 10 Hz while
     unpaused (CLOUD_REBUILD_MIN_INTERVAL_NS) — clouds drift on the sim
     tick, so a per-frame lattice rebuild bought nothing.

   Cost: Moderate CPU (lattice tests) and soft blended overdraw over the
   sky/dome.

9. Table + reticle + debug — negligible

   - Antique table: 1–2 draws with triplanar wood texture (:1671-1676);
     reticle 1 draw; chunk-bound lines debug-only.

10. Render-scale FBO — LOW preset only

   - renderScale 0.75 on LOW → render into smaller FBO,
     glBlitFramebuffer LINEAR upscale (beginRenderTarget:1153,
     :1223-1229). BAL/HIGH render 1:1 (no scale cost, no upscale).

11. AR camera path — AR mode only

   - ar.updateFrame + external-OES fullscreen blit (profAr= stage).
     Outside app control (ARCore).

12. Compose HUD — UI thread

   - PerfCounters tracks recomposition count/gap; recomposition spikes
     show up as frame hitches (uiRecomp in the profile line).

What costs the most (ranked)
----------------------------

GPU timings now exist on the PROFILE line (gpu= / room= / shadow= /
scene= / water=, gpuN=0 without the extension), so this ranking is the
structural expectation to check them against. Pull a PROFILE line with
"adb logcat -s SimoriaAR | grep PROFILE" to confirm on hardware.

  Rank  System                        Why
  ----  ----------------------------  ----------------------------------------
  1     Room raymarch (free mode)     Fullscreen, ~20 analytic box hits +
                                      lighting per pixel, every frame. Biggest
                                      GPU fill item; LOW/BAL now run it at
                                      ½/¼ res, only HIGH/OFF is full-screen.
  2     Terrain main pass             Largest vertex/triangle load (up to 32
                                      fine megas) + preset PCF shadow taps
                                      (1/4/9) + fog/AO per fragment. Always on.
  3     Entity mesh rebuild (CPU)     Full re-emit of the dynamic bucket +
                                      VBO upload, every 1–2 frames. Dominates
                                      entity= stage; spikes when
                                      populations/particles peak.
  4     Terrain chunk rebuilds (CPU)  Greedy meshing is the mesh= stage;
                                      capped at 4 ms/frame but that is a third
                                      of a 60 fps budget during edits/streams.
  5     Shadow second pass (GPU)      Real but throttled to ≤10 Hz; cost is
                                      re-rasterizing megas+entities at
                                      512–1024².
  6     Atmosphere dome               7-step loop over large silhouette;
                                      always paid in the pre-opaque pass.
  7     Water pass                    Second transparent batch sweep +
                                      overdraw; scales with water coverage.
  8     Clouds / sunbeams / misc      Cloud lattice rebuild capped at 10 Hz;
                                      beams rebuild every frame but tiny.

Steadiest hidden tax: the scene shader's PCF on every lit fragment —
always on, but its tap count is now preset-sized (1 / 4 / 9).

Optimizations landed in this pass:
  (a) room shader: three cluster AABB pre-tests + one shared inverse ray
      per pixel, and LOW/BAL always take the ½/¼-res raymarch path
      instead of full screen (effectiveRoomBlur);
  (b) entity rebuild: persistent bird scratch, per-bucket dirt with a
      cached static (campfire) bucket folded into the single GLMesh, and
      the cloud lattice capped at 10 Hz;
  (c) PCF taps are preset-dependent (1 on LOW, 4 on BAL, 9 on HIGH) —
      same footprint, so shadow alignment is unchanged;
  (d) GL_EXT_disjoint_timer_query timings on the PROFILE line (gpu=,
      room=, shadow=, scene=, water=), read a frame later and only when
      available, so unsupported devices never stall (gpuN=0);
  (e) terrain edits: fine-chunk rebuilds drain a coalescing queue (one
      pending entry per chunk/mega, dedup before VoxelMeshBuilder), dry
      chunks skip the water mesh pass, and chunk/LOD meshes recycle their
      vertex/index arrays instead of allocating on every mesh=.
