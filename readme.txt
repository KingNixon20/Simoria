Simoria rendering stack — systems and cost
==========================================

Backend
-------
OpenGL ES 3.0, single GLSurfaceView thread. One renderer: SceneRenderer.kt
(3694 lines). UI is Jetpack Compose on top (not GL). Two modes share the
same 3D path: AR (camera feed + ARCore pose) and free (NON-AR orbit camera
+ raymarched room). No Vulkan, no MSAA, no GPU timer queries — all
instrumentation is CPU wall-clock (SceneRenderer.kt:210-247, logged every
~2 s from finishProfileFrame:929).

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

   Cost: Steady-state draw is cheap (few dozen batches, frustum +
   AABB-distance culled at :1981-2008). The expensive moments are
   edit-driven rebuilds — greedy meshing a 48³ chunk is the top CPU stage
   the profiler calls mesh= — and initial streaming (12 s budget). Vertex
   load is the largest GPU geometry item: fine megas are full resolution,
   LOD megas are step-decimated with skirt seams.

2. Entities — one merged voxel-box mesh
   CPU: rebuild every 1–2 frames · GPU: 1 draw, moderate tris

   - Build: Full re-emit every rebuild (no incremental): buildEntityMesh:169
     resets a BoxBatch and re-adds every villager/animal/particle/bird/
     campfire/falling tree.
   - Cadence: HIGH every frame, BAL every 2, LOW every 4
     (PerfPreset.kt:31-33); clouds at half that rate (SceneRenderer.kt:2992).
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
   multi-hundred-KB upload. The per-rebuild ArrayList<Bird> (:2965) is a
   small GC churn point. GPU side is fine: one draw call, boxes baked in
   world space (no per-entity matrices).

3. Shadow map — depth-only FBO
   GPU: second geometry pass when dirty · well throttled

   - Resolution: 512² (LOW) / 1024² (BAL/HIGH) depth24
     (PerfPreset.kt:13).
   - Content: All opaque megas + entity mesh; water excluded
     (SceneRenderer.kt:2224-2231).
   - Throttle: Skip entirely if sun + island pose unchanged (:2187); dirty
     refreshes rate-limited to 100 ms (:136,2195-2198) — comment says this
     drops the second pass from ~30+/s to ≤10/s.
   - Lookup: 3×3 PCF in the scene fragment shader (Shaders.kt:166-167) —
     9 texture taps on every lit terrain/entity fragment.

   Cost: When it runs, it is a full extra rasterization of the map
   (~33 draws). The 100 ms gate makes it ~10 passes/s max, not 60. The
   PCF in the main pass is always paid though — that is baked into every
   terrain fragment.

4. Room background — fullscreen analytic raymarch
   GPU: highest per-pixel cost in free mode

   - Shader: skyProgram (Shaders.kt:364-381): ray vs room box, then ~15
     analytic testBox calls (sofa, lamp, plant, shelves, window…) +
     procedural floor/rug/wall shading (:448-736).
   - When: Free mode every frame (drawRoomBackground:1364); AR mode draws
     camera feed instead.
   - Blur path: OFF = direct fullscreen; LOW/HIGH = raymarch into ½ or
     ¼-res FBO → 2 separable Gaussian passes → composite (:1373-1396) =
     4 fullscreen draws but at reduced res.

   Cost: The single most expensive fragment shader — runs on every
   background pixel before terrain covers it, with a long dependent chain
   of box intersections. Without Room Blur it is full-resolution. With
   blur ON it is cheaper overall (low-res raymarch + cheap taps) despite
   more draw calls. This is the main GPU bottleneck in NON-AR mode.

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
   CPU: half-rate rebuild · GPU: blended overdraw

   - 16 clouds × ~80–140 boxes from an 11×6×5 lattice
     (VoxelEntityRenderer.kt:844-891), one draw, depth-write off,
     alpha 0.96 (SceneRenderer.kt:1691-1698).
   - Rebuilt every other frame while unpaused.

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

No GPU timers exist, so this is structural ranking from code + what the
CPU profiler can see — not measured ms on device. Pull a
"logcat -s SceneRenderer" PROFILE line to confirm on hardware.

  Rank  System                        Why
  ----  ----------------------------  ----------------------------------------
  1     Room raymarch (free mode)     Fullscreen, ~15 analytic box hits +
                                      lighting per pixel, every frame. Biggest
                                      GPU fill item; only mitigated by Room
                                      Blur (¼-res) or renderScale on LOW.
  2     Terrain main pass             Largest vertex/triangle load (up to 32
                                      fine megas) + 3×3 PCF shadow taps +
                                      fog/AO per fragment. Always on.
  3     Entity mesh rebuild (CPU)     Full re-emit of thousands of boxes +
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
  8     Clouds / sunbeams / misc      Cloud lattice rebuild half-rate; beams
                                      rebuild every frame but tiny.

Steadiest hidden tax: the scene shader's 9-tap PCF on every lit fragment
— always on, no quality toggle below HIGH/BAL.

Biggest structural wins if you optimize next:
  (a) cut room-shader cost (cheaper box set, or default blur/low-res
      raymarch),
  (b) amortize entity rebuilds further or emit only dirty entities,
  (c) make PCF taps preset-dependent (1 tap on LOW),
  (d) add GL_TIME_ELAPSED queries so the PROFILE line stops guessing at
      GPU cost.
