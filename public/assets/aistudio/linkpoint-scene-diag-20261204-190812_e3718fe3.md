# Linkpoint 3D In-Sight Self-Diagnostic Report

- **Timestamp (UTC):** `2026-12-04T19:08:12.551Z`
- **Region:** `Pailistia` · **Water Height:** `20.00 m`
- **Camera Mode:** `Orbit` · **FOV:** `60.00°` · **Draw Distance:** `128.00 m`
- **Camera Eye:** `(238.98, 23.04, 1685.33)` → **LookAt:** `(246.09, 23.04, 1682.97)`
- **Counts:** Drawn=215, In-Sight Captured=363, Total Region Objects=5292 · Avatars=6, Attachments=1103, Particles=483, Lights=255
- **Environment Layers:** Sky=true, Clouds=true, Stars=true, Terrain=true, Water=true
- **Active Layer Filters:** SelfAv=true, HideSelfMouselook=true, SelfAtt=true, OtherAv=true, OtherAtt=true, Meshes=true, Sculpts=true, Prims=true, Particles=true, Terrain=true, Water=true, Sky=true, HiddenIDs=0, Isolated=none

## Compiled Filament Shaders (.filamat)
- `beacon`: Mobile Cache (.filamat) (26596 bytes, 0 ms)
- `clouds`: Asset (.filamat) (24953 bytes, 0 ms)
- `flat`: Asset (.filamat) (18586 bytes, 0 ms)
- `particle`: Mobile Cache (.filamat) (26961 bytes, 0 ms)
- `particle_add`: Mobile Cache (.filamat) (26908 bytes, 16 ms)
- `prim`: Asset (.filamat) (26857 bytes, 1 ms)
- `prim_blend`: Mobile Cache (.filamat) (34542 bytes, 1 ms)
- `prim_lit`: Asset (.filamat) (80777 bytes, 5 ms)
- `prim_lit_mask`: Asset (.filamat) (90819 bytes, 1 ms)
- `prim_lit_skinned`: Mobile Cache (.filamat) (86032 bytes, 1 ms)
- `sky`: Asset (.filamat) (26068 bytes, 1 ms)
- `stars`: Asset (.filamat) (24282 bytes, 0 ms)
- `terrain`: Asset (.filamat) (28131 bytes, 0 ms)
- `underwater`: Asset (.filamat) (19173 bytes, 9 ms)
- `water`: Asset (.filamat) (33157 bytes, 0 ms)

## Auto-Labeled Diagnostic Breakdown (All 363 In-Sight Objects)
- [INFO] `UNRESOLVED_NAME` (Unnamed in Cache): **357**
- [INFO] `PENDING_ASSET` (Pending Asset/Texture): **226**
- [SUSPECT] `LARGE_WORLD_SCALE` (Oversized Scale (>=15m)): **164**
- [SUSPECT] `SCREEN_FILL_DOMINANT` (Dominates Viewport (>=40%)): **160**
- [SUSPECT] `CAMERA_INSIDE_BOUNDS` (Camera Inside Bounds): **152**
- [SUSPECT] `SCULPT_PRIM` (Sculpted Prim): **150**
- [INFO] `PROCEDURAL_PRIM` (Procedural Prim): **123**
- [INFO] `SELF_PART` (Self Avatar/Attachment): **108**
- [INFO] `STATIC_ATTACHMENT` (Rigid Attachment): **98**
- [INFO] `MESH_ASSET` (LLMesh Asset): **84**
- [SUSPECT] `PARTICLE_EMITTER` (Particle Emitter): **44**
- [SUSPECT] `ZERO_ALPHA_NOT_HIDDEN` (Zero-Alpha Face Not Hidden): **43**
- [INFO] `CULLED_OR_FILTERED` (Culled / Filtered): **19**
- [INFO] `RIGGED_ATTACHMENT` (Rigged Attachment): **13**
- [SUSPECT] `UNLIT_ALPHA_BLEND` (prim_blend Alpha Shader): **9**
- [INFO] `OTHER_AVATAR_PART` (Other Avatar/Attachment): **9**
- [INFO] `CPU_SKINNED` (CPU Skinned): **9**
- [SUSPECT] `MESH_ANOMALY` (Geometry Anomaly): **4**
- [INFO] `GPU_SKINNED` (GPU Skinned): **4**
- [INFO] `INVISIBLE_TEX_UUID` (Invisible Texture UUID): **4**
- [SUSPECT] `UNLIT_WHITE_UNTEXTURED` (Unlit White/Untextured Face): **1**

## Top Viewport-Blocker & Anomaly Suspects (25)
1. **Sculpt Prim #29769** (`localId=29769`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`10.92m`, scale=`(20.95, 8.20, 9.57)`, score=`2270` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, MESH_ANOMALY, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
2. **Sculpt Prim #12716** (`localId=12716`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.29m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
3. **Sculpt Prim #12717** (`localId=12717`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.29m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
4. **Sculpt Prim #19062** (`localId=19062`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.38m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
5. **Sculpt Prim #12291** (`localId=12291`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.46m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
6. **Sculpt Prim #12292** (`localId=12292`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.46m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
7. **Sculpt Prim #11450** (`localId=11450`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.50m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
8. **Sculpt Prim #11451** (`localId=11451`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`118.50m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
9. **Sculpt Prim #19026** (`localId=19026`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.69m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
10. **Sculpt Prim #18998** (`localId=18998`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
11. **Sculpt Prim #19005** (`localId=19005`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
12. **Sculpt Prim #19008** (`localId=19008`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
13. **Sculpt Prim #19009** (`localId=19009`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
14. **Sculpt Prim #19011** (`localId=19011`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
15. **Sculpt Prim #19012** (`localId=19012`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
16. **Sculpt Prim #19013** (`localId=19013`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
17. **Sculpt Prim #19014** (`localId=19014`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
18. **Sculpt Prim #19015** (`localId=19015`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
19. **Sculpt Prim #19018** (`localId=19018`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
20. **Sculpt Prim #19019** (`localId=19019`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
21. **Sculpt Prim #19020** (`localId=19020`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
22. **Sculpt Prim #19022** (`localId=19022`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
23. **Sculpt Prim #19023** (`localId=19023`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
24. **Sculpt Prim #19024** (`localId=19024`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`
25. **Sculpt Prim #19025** (`localId=19025`, `Sculpt Prim`, `DRAWN`) · fill=`100.00%`, dist=`119.73m`, scale=`(512.00, 512.00, 512.00)`, score=`2030` · Labels: `[CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME]`

## Detailed In-Sight Scene Inventory (Top 150 of 363)

### Sculpt Prim #29769
- **IDs:** localId=`29769` · fullId=`0bffdc09-e383-7ddd-9a4a-de40e6e8385d` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, MESH_ANOMALY, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2270)
- **Attachment:** Point=`—` · Owner=`—` (`localId=29771`)
- **Transform & Coverage:** pos=`(249.78, 21.54, 1684.80)` · scale=`(20.95, 8.20, 9.57)` · radius=`12.05m` · dist=`10.92m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7996af91-32a8-d7ff-89fe-3127e71ce3c2` · lod=`—` · skinning=`Static` · **MeshAnomalies:** `Reversed Normals / Winding`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`90ec84ea-4c39-1585-5d96-5a7433f17bc4` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12716
- **IDs:** localId=`12716` · fullId=`85a9c44e-8d8b-12dd-9eb7-42fd916b463f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12718`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1682.85)` · scale=`(512.00, 512.00, 512.00)` · radius=`390.21m` · dist=`118.29m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e920f390-02ca-92da-c094-2ba64d1a416d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`ea2d3ae2-fef1-2596-e078-e0d0658dc23b` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12717
- **IDs:** localId=`12717` · fullId=`de7879aa-89d1-e20b-b65e-e087709339f8` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12718`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1682.85)` · scale=`(512.00, 512.00, 512.00)` · radius=`405.99m` · dist=`118.29m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`88a54276-d697-d225-3a57-3e61f369b736` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b9a74759-9e20-31ee-a0c4-83e4a9dda443` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19062
- **IDs:** localId=`19062` · fullId=`c1160504-ce8a-c6fc-f2e9-25f00f0c1d01` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1680.12)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`118.38m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`dcea3f47-243a-9fab-73d1-87ebf504ee24` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`196d702c-6506-97a4-2ad3-74702fa25bb3` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12291
- **IDs:** localId=`12291` · fullId=`6c0a8567-c526-88b6-26a7-f1b674530941` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12293`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1691.68)` · scale=`(512.00, 512.00, 512.00)` · radius=`439.95m` · dist=`118.46m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5c3ea450-73f7-37b9-112e-e757ef3295f5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`59f3c2fe-4379-2b26-96ef-27eb8203800a` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12292
- **IDs:** localId=`12292` · fullId=`fba19f15-6b7d-52c4-f81c-51e0b49cfbb2` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12293`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1691.68)` · scale=`(512.00, 512.00, 512.00)` · radius=`384.84m` · dist=`118.46m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5fc8f3d3-b630-0a20-7ba0-c92475542dc0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0082ab9e-4f3d-0044-ed5f-dccfdfd99823` (pending) pbrAlpha=none bom=false

### Sculpt Prim #11450
- **IDs:** localId=`11450` · fullId=`9278a3ad-de5c-1964-dd99-a5d29cc7c436` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=11452`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1678.21)` · scale=`(512.00, 512.00, 512.00)` · radius=`438.25m` · dist=`118.50m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1ef5e788-581c-cd20-c7bc-90aab53c07fc` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`f5f56cc1-2509-7147-4c1f-06c0d11c45f6` (pending) pbrAlpha=none bom=false

### Sculpt Prim #11451
- **IDs:** localId=`11451` · fullId=`f663fcc7-9dd7-80f6-2336-7c8207d21665` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=11452`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1678.21)` · scale=`(512.00, 512.00, 512.00)` · radius=`372.08m` · dist=`118.50m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`3c759b4e-6a6b-f118-0613-05b33311a26b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0082ab9e-4f3d-0044-ed5f-dccfdfd99823` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19026
- **IDs:** localId=`19026` · fullId=`c2439a8d-319d-4357-e8aa-67ff33cfa25f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.64, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`415.95m` · dist=`119.69m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`54418cf0-b2c6-8060-9675-76450cc896a6` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`d92b18c0-aae6-4c7d-47e7-f0ca4ae9e6fd` (pending) pbrAlpha=none bom=false

### Sculpt Prim #18998
- **IDs:** localId=`18998` · fullId=`c99fad66-32ce-6632-889a-e29eca3978df` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`233.80m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`08f22258-493a-d2b7-63a8-54a35dcd1346` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`2b236646-51d7-7967-253f-ca2ddf302d50` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19005
- **IDs:** localId=`19005` · fullId=`e13a7233-8220-f766-4f4e-1e4b437ff43d` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`303.59m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`a1b3d259-718c-a904-1bf8-bcdeefcbdd4f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`2e0a52b1-b87e-7db3-51b2-1de46f7e4b39` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19008
- **IDs:** localId=`19008` · fullId=`6417165f-7475-96fe-fe75-168dc116c660` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`431.58m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`fcbb693f-e49c-07b0-70e5-737140fe517d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`a7a43b69-07da-e005-062b-77b8023b4a32` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19009
- **IDs:** localId=`19009` · fullId=`997a6a5c-e1c1-f15f-fbdb-e0cdb16b644d` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`396.96m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`08ff3b0c-be70-a185-ae72-507fe171ffad` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19011
- **IDs:** localId=`19011` · fullId=`a5a3ed8f-fc4d-9083-36f0-2c97ec17bd76` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`404.85m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7118fb3c-0947-adf2-61ae-90ffc55e04de` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`26f2ba8a-1959-761b-142c-d00c03e992e4` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19012
- **IDs:** localId=`19012` · fullId=`b56a34d1-1bde-2098-4721-64194b9d9878` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`327.78m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e41f3d90-2417-10b7-3c27-c36666e26640` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19013
- **IDs:** localId=`19013` · fullId=`676b5a7e-a369-382e-9790-1533cbbfdafd` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`332.90m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d9ce2f39-5f18-b5fc-d4b4-5152399c8539` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,0.50,a=1.000)` fb=true glow=0.00 tex=`f5f56cc1-2509-7147-4c1f-06c0d11c45f6` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19014
- **IDs:** localId=`19014` · fullId=`2e11edc3-272c-d735-8c5c-d9c5301fc503` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`787b6b41-2a20-b75f-bcb2-ca29f18fa246` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.00,0.50,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19015
- **IDs:** localId=`19015` · fullId=`14ff4f04-1fb0-379e-5199-4f3812c2f220` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`349.82m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c4c93ad3-433a-7ed9-6e3b-b49bfce7f6ba` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19018
- **IDs:** localId=`19018` · fullId=`e1eb436a-cff8-9ea9-3021-346ce1ec6baa` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`337.87m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`2aeec210-4006-00b7-94ec-81b1f6897c70` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19019
- **IDs:** localId=`19019` · fullId=`376f4f9c-61bb-2d05-c8dd-0ee8c107798c` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`367.59m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`213ae78d-4f8e-fc58-dfed-94e3a4d6dcf6` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,0.00,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19020
- **IDs:** localId=`19020` · fullId=`61db3b4f-b35e-fdd0-11a6-a882346f257b` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`389.95m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f9ea2102-51da-88d0-899a-6b7b9333e43f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,1.00,1.00,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19022
- **IDs:** localId=`19022` · fullId=`f26421ba-2971-cc46-9d9f-76375d942c14` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`359.78m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`4b245ab4-de97-e223-26d0-5c5d9c66ad3d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,1.00,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19023
- **IDs:** localId=`19023` · fullId=`e9417df0-9955-9ecf-11fe-f829605ce1ad` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`417.44m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`35b77325-0ca3-4fe4-1043-5cbb9577309f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`a7a43b69-07da-e005-062b-77b8023b4a32` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19024
- **IDs:** localId=`19024` · fullId=`d659f725-95d8-9c63-fc92-ac24338caee4` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`401.09m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5570d6f1-c335-5108-3379-e0107a457d8f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`dfb4becd-a62e-545d-474d-052bcab8db85` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19025
- **IDs:** localId=`19025` · fullId=`6525e14f-b304-94c9-3701-5082a87f6101` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`438.82m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`ec1e1831-ab0c-e2d0-01db-d81065bd1c3e` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`1363a320-9524-c297-d10d-47f23cf1b1da` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19027
- **IDs:** localId=`19027` · fullId=`9c0afdd6-fed4-9849-03c2-cfeda6f9c36e` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`375.21m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e3d456d2-5cb4-badc-3a51-f0d0d2c87feb` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19028
- **IDs:** localId=`19028` · fullId=`a8ad7252-f8a7-eda9-8439-8b4ec9ae1db5` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`270.08m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`214197c2-c8ff-a58b-05d3-79c49e34415d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.00,0.00,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19029
- **IDs:** localId=`19029` · fullId=`79ad33eb-65da-4cac-95f9-6cd0810adb28` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`260.73m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e24bf7d8-2b92-d3e0-3546-6b3aeabee5dd` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19033
- **IDs:** localId=`19033` · fullId=`1bb2e0d2-e891-c49c-70d5-b761a7a66df8` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`bb688a35-06de-303d-9d85-034a82d62013` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`25d91ec3-e0ee-a842-a43b-8aa42c47363d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19034
- **IDs:** localId=`19034` · fullId=`3a03ca9d-c325-b90f-9e11-a3c7d32badac` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`442.25m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b7f6d631-014f-f8e5-2ad3-af36e11d87fb` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19035
- **IDs:** localId=`19035` · fullId=`82c90889-8b41-c095-8c19-681b5893ea8f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`342.36m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`24000ebd-6481-02f7-21d4-c63ae2924148` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19038
- **IDs:** localId=`19038` · fullId=`4328eb6c-8476-15e4-a3c2-60e1cbab288c` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`332.78m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`2e5db10b-710d-6845-9856-33950ef300b0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19039
- **IDs:** localId=`19039` · fullId=`c2cbf180-1a56-9747-a1c2-47ffd3c769af` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`422.80m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`caff7e72-3a03-0643-2c35-4136872d49df` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`a7a43b69-07da-e005-062b-77b8023b4a32` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19040
- **IDs:** localId=`19040` · fullId=`284efc0a-b48c-3756-37a8-5cd604492f86` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`240.81m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`46d047bf-9f64-dd65-4256-80d3dc5d69d8` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,0.50,a=1.000)` fb=true glow=0.00 tex=`f5f56cc1-2509-7147-4c1f-06c0d11c45f6` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19041
- **IDs:** localId=`19041` · fullId=`146b792b-a752-236e-2019-7a096d7c9327` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`237.86m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5fb6cef3-f34e-1be0-352b-a9e69213a8a9` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,1.00,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19042
- **IDs:** localId=`19042` · fullId=`cded9b4b-c0bc-d6fb-5c15-65f22117f31f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`37ef2515-0f3f-2436-56ed-7e30572ac599` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`7dc73481-58e3-7fc4-2adc-462d1649a546` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19043
- **IDs:** localId=`19043` · fullId=`4d5f9c68-4b6e-7790-b4e8-90ca2300dfe9` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`441.09m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`cc42984f-ad0f-8ce5-3a29-6c815dbefb4c` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19044
- **IDs:** localId=`19044` · fullId=`8bacee77-7d6c-c146-fa67-c0f017c35d52` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`427.76m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c70e1d65-7292-17d0-0cc2-38a66f18c29b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19045
- **IDs:** localId=`19045` · fullId=`f91f3d5b-a20e-9e75-b520-6c1c52de41cc` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`423.08m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`aab94b39-dbb0-fbab-33b3-8b600ac4e7c4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`a7a43b69-07da-e005-062b-77b8023b4a32` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19046
- **IDs:** localId=`19046` · fullId=`465d9155-614f-b8f9-34d4-dcd0caeb4e12` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`431.97m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`bcd74421-a6b8-56a6-e320-542c34b8ed1b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c54b5ccc-1804-a7cb-e618-a9e949b1a369` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19047
- **IDs:** localId=`19047` · fullId=`f57e64fd-bb4b-bc1b-43f8-361d3b0104d9` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`427.76m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`775d3d9e-4f6e-79cb-034d-6ba4812764a4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19048
- **IDs:** localId=`19048` · fullId=`d4bd894a-e66e-4b38-a23a-e363dcc8f9a0` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`223.23m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5d33d999-ec68-adda-e125-9d1d12bc9808` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19049
- **IDs:** localId=`19049` · fullId=`a154df8a-84d1-2f76-dbdc-e84391f3c637` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`425.64m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`40835563-f553-e1ef-15f4-c30561afbc06` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19051
- **IDs:** localId=`19051` · fullId=`b4b637eb-4691-c44a-fc97-32d17e0a68ae` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`425.67m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`3dd7b127-5c7f-0a3b-c828-a0d6f6df69aa` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c54b5ccc-1804-a7cb-e618-a9e949b1a369` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19052
- **IDs:** localId=`19052` · fullId=`bcd6af01-1f2a-7218-78e9-631b44a4b115` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`417.17m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b1ec340e-5c65-ae17-85b0-51fa468f8e31` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c54b5ccc-1804-a7cb-e618-a9e949b1a369` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19054
- **IDs:** localId=`19054` · fullId=`cd8d4535-9eb8-f5ff-b4a6-39d5ee361068` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b35db6c1-c097-274d-99bf-aec18b401066` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,0.50,a=1.000)` fb=true glow=0.00 tex=`f5f56cc1-2509-7147-4c1f-06c0d11c45f6` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19056
- **IDs:** localId=`19056` · fullId=`01ba8b2b-03bd-b1b1-8fa8-655ac026d666` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`405.16m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`74b4078f-faa8-37e1-7b12-90dc0ce45036` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19057
- **IDs:** localId=`19057` · fullId=`309e2161-801e-b058-e0f1-103858936f52` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`400.25m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`be3627f6-da13-2f01-8b32-9d1787a7aae4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`81882253-fcf4-708a-5434-a085ec206332` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19058
- **IDs:** localId=`19058` · fullId=`def696a5-5fc9-ebd4-e92f-2a28b9c1fe32` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`408.17m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`56b6e7f7-9bd2-77c5-7761-cc48efda62b6` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.50,0.00,a=1.000)` fb=true glow=0.20 tex=`2f94566e-acea-dd1a-be5e-666352dcc202` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19059
- **IDs:** localId=`19059` · fullId=`116d3f6c-0599-87d7-2d2d-5d89393a763a` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`365.50m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`65d7482f-6018-c9e0-9aa1-2e9fde5751df` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`1040b07e-8ec4-5a3d-04a0-c3ab4de220fc` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19063
- **IDs:** localId=`19063` · fullId=`cbf13b1d-d723-087f-ad2a-62c8ffb1b34e` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`441.67m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`0fd939fc-729d-dba1-5d76-bd2c663c9f5d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`43843540-3a83-405c-4559-191cc6891465` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19064
- **IDs:** localId=`19064` · fullId=`f9988bea-b325-93a3-8541-d129c3ac9245` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d9bfcd8b-9715-95d0-0d68-1296c1ce1e96` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c54b5ccc-1804-a7cb-e618-a9e949b1a369` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19066
- **IDs:** localId=`19066` · fullId=`d3264e4a-c8d0-8a41-02b2-d12212c5898d` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c19ac499-de0d-e1d2-8385-5094f1333a47` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,1.00,0.50,a=1.000)` fb=true glow=0.20 tex=`97dd62ca-02c4-1e66-cdb5-af8cadc2e63f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19067
- **IDs:** localId=`19067` · fullId=`7179b9ca-fa07-a547-5b1d-e388226026d6` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`409.43m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`34dc0cca-9227-a77d-b2f3-c30a10721efb` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`7dc73481-58e3-7fc4-2adc-462d1649a546` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19068
- **IDs:** localId=`19068` · fullId=`68824784-0e99-b1fc-591d-ef2b7e2ec2e8` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`414.51m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c502461f-eb88-d0d6-96fe-c80d834fc2d4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`7dc73481-58e3-7fc4-2adc-462d1649a546` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19069
- **IDs:** localId=`19069` · fullId=`34579ad7-d6e3-5969-afa4-50dc7201195e` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`430.15m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5f374186-4bb6-7191-e2c9-2e0cdd4b01d0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19070
- **IDs:** localId=`19070` · fullId=`e4742fb7-1545-e39f-26e1-fef1dd1d347a` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`366.32m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7485c6a5-d4dd-82e4-ee03-8b63332ca25b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19071
- **IDs:** localId=`19071` · fullId=`303bf84f-07c7-11ad-b1a9-e8ed79877cb0` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`17a4d0b6-4027-38b8-ed82-a0086d29f033` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`7dc73481-58e3-7fc4-2adc-462d1649a546` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19072
- **IDs:** localId=`19072` · fullId=`f000c265-0a8c-0148-6027-b1920c181bd5` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`337.93m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`3eeee2fd-e2a9-c2ba-c7c9-d1b77e847159` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19073
- **IDs:** localId=`19073` · fullId=`747853a0-8e1d-0e52-88ba-a6e757d89dfe` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`294.98m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e83346c8-96c3-3f60-d132-41460774876f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`26f2ba8a-1959-761b-142c-d00c03e992e4` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19074
- **IDs:** localId=`19074` · fullId=`521d69cf-3f38-2e7e-20f2-319c8e8e6796` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`301.61m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e223bd2a-4b81-b154-7796-c52d332f8b1f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19076
- **IDs:** localId=`19076` · fullId=`e1e1ff8e-9a3b-1a6d-4724-a3b01f69f31a` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d5f57c70-1320-772e-cc0e-5da3b6bbce5d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c54b5ccc-1804-a7cb-e618-a9e949b1a369` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19078
- **IDs:** localId=`19078` · fullId=`c63507e0-1967-91d0-0a90-cfc9a8a00e0f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`426.60m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`cabea203-23a4-ecc4-7d99-5fca0a66da6b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19032
- **IDs:** localId=`19032` · fullId=`f3126823-e79a-825d-4092-cfdf2ccb1521` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1662.64)` · scale=`(512.00, 512.00, 512.00)` · radius=`302.23m` · dist=`120.42m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5ebc20bb-3b78-2081-144a-3065687f3b9b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`c8dc4eed-a90a-a760-b9aa-ba993f79557c` (pending) pbrAlpha=none bom=false

### Sculpt Prim #18999
- **IDs:** localId=`18999` · fullId=`89724736-0e4b-21a9-f22e-1df1eeb93796` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`397.74m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`43289151-f334-70b4-150e-9fa3c74b459d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`d67f1551-1b99-3543-4a63-685c15823269` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19000
- **IDs:** localId=`19000` · fullId=`e317a182-361d-cfa5-7888-b1fa8f96315d` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`385.07m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d19076f4-85b8-5e19-f28b-92ade3572502` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`d8823730-a5ce-34f9-c7f0-f890e453bab4` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19001
- **IDs:** localId=`19001` · fullId=`b218f8ff-95a4-faf4-45a6-5fbe4cd4b691` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`a3dbb76b-a76c-4cd5-5d37-6300642956c8` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`3b20ddf9-0a2e-8e03-2fc5-c42e474714a0` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19002
- **IDs:** localId=`19002` · fullId=`048736e5-132a-d17f-cc1f-9d52a4274037` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`393.06m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`66e4d216-9d11-8ae0-ff84-370f2590181c` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`170e7d85-3930-0e13-c88f-338a582fc6e1` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19003
- **IDs:** localId=`19003` · fullId=`0166b857-6f58-53f4-244e-0cbdc9377f13` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`312.96m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`0ae13958-a537-847d-bb23-1f4f65cc332b` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`54e49dab-aada-d366-8f4d-9c33b38e3941` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19004
- **IDs:** localId=`19004` · fullId=`30cf5081-cfae-0441-5220-7e56b2604ecb` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1661.82)` · scale=`(512.00, 512.00, 512.00)` · radius=`372.19m` · dist=`120.57m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d429e05f-6a36-7eab-e4ab-ce60389ae0f8` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.05 tex=`7d8373da-acca-4c16-cdc4-4004f96f9297` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12376
- **IDs:** localId=`12376` · fullId=`d13a5b4a-0532-d6f7-617a-498159d6fa34` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12378`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1715.52)` · scale=`(512.00, 512.00, 512.00)` · radius=`441.09m` · dist=`122.08m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`efe70bf9-38b2-4e36-5eb6-599c983fb846` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`59f3c2fe-4379-2b26-96ef-27eb8203800a` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12377
- **IDs:** localId=`12377` · fullId=`9d3fc497-385c-7182-aef9-538bb54407f7` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12378`)
- **Transform & Coverage:** pos=`(153.42, 104.73, 1715.52)` · scale=`(512.00, 512.00, 512.00)` · radius=`404.18m` · dist=`122.08m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`fad80105-1a28-227b-49c7-012bcd7ea0a4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`ad4a7b4e-4058-6060-ce9c-c63f2874bbd1` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12591
- **IDs:** localId=`12591` · fullId=`0401e91e-135f-349b-435f-efa56c246277` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12592`)
- **Transform & Coverage:** pos=`(131.00, 104.71, 1680.91)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`135.46m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`703fa4ca-50ac-545e-480b-c818c85d661e` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`cc671488-aa5e-e66b-f28a-1a8034150912` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12590
- **IDs:** localId=`12590` · fullId=`f65b0271-6b04-d274-ec0d-3ea2e57f4caf` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12592`)
- **Transform & Coverage:** pos=`(130.96, 104.71, 1680.87)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`135.49m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5c5a7515-b568-9e95-da10-667260aa3bf1` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b9a74759-9e20-31ee-a0c4-83e4a9dda443` (pending) pbrAlpha=none bom=false

### Sculpt Prim #8644
- **IDs:** localId=`8644` · fullId=`e3e29b2c-5f35-97a8-abe4-7a46b69603df` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=8646`)
- **Transform & Coverage:** pos=`(167.20, 96.62, 1835.76)` · scale=`(768.00, 768.00, 256.00)` · radius=`557.94m` · dist=`182.19m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`33e40da0-8a60-ba60-dd76-ed2c2a2c41bc` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(0.98,0.45,0.39,a=0.761)` fb=true glow=0.06 tex=`d2a2aced-69f4-7e57-a360-2cc47c6f8a11` (pending) pbrAlpha=none bom=false

### Sculpt Prim #8645
- **IDs:** localId=`8645` · fullId=`9cd1a8c6-b990-f967-bfa4-95c725c02dd8` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=8646`)
- **Transform & Coverage:** pos=`(167.20, 96.62, 1835.76)` · scale=`(768.00, 768.00, 256.00)` · radius=`557.94m` · dist=`182.19m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`33e40da0-8a60-ba60-dd76-ed2c2a2c41bc` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=0.302)` fb=true glow=0.20 tex=`307d5051-2dea-2502-5d8d-a797f24a461b` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12786
- **IDs:** localId=`12786` · fullId=`e65ac3d5-d1fa-7387-42a6-f61bc14570e0` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f24ebc71-2318-3637-bf88-8b99876b48c5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`be59035f-c8c6-3829-d5c0-4604d52eafd1` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12787
- **IDs:** localId=`12787` · fullId=`c712b5b7-eddb-ddb1-9c8b-c1080ebf2edb` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`88b89836-24e3-dc00-1f42-2644a7abfee5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.25 tex=`2f45d3b4-d304-7d20-53d0-07ae969f991f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12788
- **IDs:** localId=`12788` · fullId=`9d6c789e-d437-2e79-ec7d-d3dd532c7fd6` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7eaa39ca-f96d-eea5-afd9-369c8186d901` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.00 tex=`ec6d1e96-b786-b8e9-4a1c-0382f45bde92` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12789
- **IDs:** localId=`12789` · fullId=`7ad4cc8f-5076-609b-89cd-c627ba6dedde` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12790
- **IDs:** localId=`12790` · fullId=`b1719872-4cb6-6b13-bebb-4dd7186eef34` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12791
- **IDs:** localId=`12791` · fullId=`53fce698-14b6-2585-6269-7b9a93458c3a` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12792
- **IDs:** localId=`12792` · fullId=`250330bd-9e45-b843-950e-0c2ad38b0aca` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6885e079-3066-e9a8-c785-094b4c5fdbc5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.25 tex=`25e43efe-7122-2b1e-4484-e55320559092` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12793
- **IDs:** localId=`12793` · fullId=`8837e271-1615-7446-ef15-6cbc77e85e9d` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c2969837-26e9-0290-a86a-8ea672badc06` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`1e3969f4-da36-5272-44fb-4e6f4b481e8a` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12794
- **IDs:** localId=`12794` · fullId=`412131ca-33fd-89d1-87ad-4e9231fc4b90` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`ac0bb271-2833-032a-8873-a6b192f4006d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`d709e7b0-3058-910c-3a21-142fa6f1da02` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12795
- **IDs:** localId=`12795` · fullId=`9b3c2c7a-08d2-6ead-6aa9-3951151a4af7` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d1568021-ddda-7d1e-ce27-c94ea8e110c0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`dcd9d304-48c0-e5c6-f983-929d6390115d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12796
- **IDs:** localId=`12796` · fullId=`689eae93-772b-69df-b381-7a87d0ef6147` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5ca23945-8ee7-2c67-db6d-592eb652e690` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`6e5b4f98-b92f-4e75-ab4b-7e9d0be829c7` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12797
- **IDs:** localId=`12797` · fullId=`0f46b42e-a9d0-b7a1-faa3-a1c1746bb24a` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f568956c-f517-d5e9-e78b-fb2f0e8909f0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`cb4c9eaa-5c72-4d6a-83e8-1b41eee1d631` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12798
- **IDs:** localId=`12798` · fullId=`6b8b1b92-787a-7181-478b-8b70caddda73` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`05ca3411-3f38-5df6-d960-5cf3d203f751` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`c67acd29-50d1-3e1b-35e3-f735979c9231` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12799
- **IDs:** localId=`12799` · fullId=`27b3428b-747c-75b6-5ef8-9bea988f83ae` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c0c6f86a-080a-a8dd-c6a7-21f2b81c3852` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12800
- **IDs:** localId=`12800` · fullId=`b54bb689-f025-5678-f172-1d5f4f75ef15` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b3cc1736-2980-166c-04c5-e789f3aff514` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12801
- **IDs:** localId=`12801` · fullId=`02c3be19-acff-b3d0-1395-f6d374db7da6` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`8835be1f-360c-a46c-ed6e-aa9b57399abf` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12802
- **IDs:** localId=`12802` · fullId=`c335aeea-23d2-49c4-ff3d-0457cd732d73` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`425308f7-522b-b124-4e27-0a4e516456fb` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12803
- **IDs:** localId=`12803` · fullId=`91c87284-5f34-642c-4f5e-1cdca8d2d299` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f50c1862-6b22-23eb-69ff-0639b4de4b34` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12804
- **IDs:** localId=`12804` · fullId=`752b6cd6-34f3-e0ae-93ca-504ead8741fa` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`3145cfd3-1f91-b50f-8df6-5a382b56f263` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12805
- **IDs:** localId=`12805` · fullId=`27b6fa9e-df71-9d23-de70-d25e090e6b3e` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`406661c0-7180-ab72-10df-9890235adffd` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12806
- **IDs:** localId=`12806` · fullId=`1ffd3634-cdab-9123-a2a7-8723c7560db4` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`bfae9be7-9c6f-e5eb-12ae-068ac9126f86` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12807
- **IDs:** localId=`12807` · fullId=`83820108-16f3-4030-be70-5fe99f43e800` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6a2091c2-c28b-f78a-a380-6c1fa54be194` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #12808
- **IDs:** localId=`12808` · fullId=`5b9b564c-f3f3-8632-c9a1-ca1b32321db2` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=12809`)
- **Transform & Coverage:** pos=`(128.00, 119.50, 1822.72)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`201.23m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e2915edd-400d-6680-58fd-4901b937880d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13768
- **IDs:** localId=`13768` · fullId=`8637cbd0-41bb-0ed1-c45f-3dc947dc8c55` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f24ebc71-2318-3637-bf88-8b99876b48c5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`be59035f-c8c6-3829-d5c0-4604d52eafd1` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13769
- **IDs:** localId=`13769` · fullId=`9dc0a26d-7c05-f3f5-3f53-38f8eeef3a10` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`086e85fa-1d93-541d-8462-0a0dc7097814` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.25 tex=`2f45d3b4-d304-7d20-53d0-07ae969f991f` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13770
- **IDs:** localId=`13770` · fullId=`e2863399-3b3f-945a-0da0-ab2a8b3c5405` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7eaa39ca-f96d-eea5-afd9-369c8186d901` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.20 tex=`ec6d1e96-b786-b8e9-4a1c-0382f45bde92` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13771
- **IDs:** localId=`13771` · fullId=`321d30e7-31f6-e33b-68e8-5cbe4e964309` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13772
- **IDs:** localId=`13772` · fullId=`be75c226-8dec-b548-6bd7-5a6ef0e7b9f1` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13773
- **IDs:** localId=`13773` · fullId=`240c02e1-94c1-c844-e6a9-7d9f5c94e1ae` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`1a913e24-af83-e99a-09e1-905c5ba75e6a` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`c2ff02c7-fb3d-b8b2-3d26-c3a7a5840d3d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13774
- **IDs:** localId=`13774` · fullId=`e2e4f499-4573-b12f-56e3-e7a91c13c387` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6885e079-3066-e9a8-c785-094b4c5fdbc5` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.25 tex=`25e43efe-7122-2b1e-4484-e55320559092` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13775
- **IDs:** localId=`13775` · fullId=`e7accca6-9887-ff29-3530-a84dad8e3757` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c2969837-26e9-0290-a86a-8ea672badc06` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`1e3969f4-da36-5272-44fb-4e6f4b481e8a` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13776
- **IDs:** localId=`13776` · fullId=`c57a2de7-153e-f740-de9d-ddc05357f0cc` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`ac0bb271-2833-032a-8873-a6b192f4006d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`d709e7b0-3058-910c-3a21-142fa6f1da02` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13777
- **IDs:** localId=`13777` · fullId=`5d7e6f60-a523-570c-bd8b-a2f22592b99c` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d1568021-ddda-7d1e-ce27-c94ea8e110c0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`dcd9d304-48c0-e5c6-f983-929d6390115d` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13778
- **IDs:** localId=`13778` · fullId=`ec6bc577-5a26-5274-35a3-71f748a00442` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`5ca23945-8ee7-2c67-db6d-592eb652e690` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`6e5b4f98-b92f-4e75-ab4b-7e9d0be829c7` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13779
- **IDs:** localId=`13779` · fullId=`ef52c5b1-ff12-c8eb-8e68-79098914e38d` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f568956c-f517-d5e9-e78b-fb2f0e8909f0` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`cb4c9eaa-5c72-4d6a-83e8-1b41eee1d631` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13780
- **IDs:** localId=`13780` · fullId=`25ac733c-bae3-a3f0-1a86-1142cf94dfdf` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`05ca3411-3f38-5df6-d960-5cf3d203f751` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`c67acd29-50d1-3e1b-35e3-f735979c9231` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13781
- **IDs:** localId=`13781` · fullId=`0ac9383c-66d0-ce51-192c-5fafadfb7f21` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c0c6f86a-080a-a8dd-c6a7-21f2b81c3852` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13782
- **IDs:** localId=`13782` · fullId=`0e502c91-2495-63e4-319f-8bda5f67d1c9` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b3cc1736-2980-166c-04c5-e789f3aff514` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13783
- **IDs:** localId=`13783` · fullId=`f33c9661-d089-45ae-5a8a-eedd5f86536a` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`8835be1f-360c-a46c-ed6e-aa9b57399abf` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13784
- **IDs:** localId=`13784` · fullId=`acd22dc0-6ece-65a7-436e-0c12ac24465c` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`425308f7-522b-b124-4e27-0a4e516456fb` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13785
- **IDs:** localId=`13785` · fullId=`6dce38c7-8ce6-db4a-893a-20226dd48799` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f50c1862-6b22-23eb-69ff-0639b4de4b34` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13786
- **IDs:** localId=`13786` · fullId=`2a746f16-a905-e61a-933a-4d883a9dd0ab` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`3145cfd3-1f91-b50f-8df6-5a382b56f263` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13787
- **IDs:** localId=`13787` · fullId=`b818910e-2d25-90a5-fc77-eae11acb9cc9` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`406661c0-7180-ab72-10df-9890235adffd` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13788
- **IDs:** localId=`13788` · fullId=`dfa1cf34-1355-421b-5714-311e7ff1f246` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`bfae9be7-9c6f-e5eb-12ae-068ac9126f86` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13789
- **IDs:** localId=`13789` · fullId=`b1e4cfe3-af4b-04f3-c998-6242f299e32b` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6a2091c2-c28b-f78a-a380-6c1fa54be194` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #13790
- **IDs:** localId=`13790` · fullId=`d942540b-755e-ace2-edcb-17d40f394946` · State=`PENDING_SCULPT` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, PENDING_ASSET, UNRESOLVED_NAME` (suspectScore=2030)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13791`)
- **Transform & Coverage:** pos=`(128.00, 128.00, 145.00)` · scale=`(2048.00, 2048.00, 2048.00)` · radius=`1773.62m` · dist=`1547.89m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e2915edd-400d-6680-58fd-4901b937880d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=true glow=0.15 tex=`9f0d4330-4391-470e-aba5-a73ca4d78593` (pending) pbrAlpha=none bom=false

### Sculpt Prim #19006
- **IDs:** localId=`19006` · fullId=`cde1017f-c2da-2f3a-e540-6746daad67ed` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`373.29m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`cf4017c1-91fe-8371-92d6-559f8f117543` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.00,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19007
- **IDs:** localId=`19007` · fullId=`f0384662-c1a6-411b-8fc1-01510f66957a` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`233.90m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`c84a8bb0-5bba-cb24-746f-455e2999cab3` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,1.00,0.50,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19010
- **IDs:** localId=`19010` · fullId=`4beb4804-434e-1208-1683-e203b7430bb5` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`325.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e16f5e7b-8cdd-c69f-748e-56286d217b96` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,1.00,0.50,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19016
- **IDs:** localId=`19016` · fullId=`8cc5cd24-fe61-5d96-f60a-bbc79bb64183` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`359.59m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6cce6d45-659c-8da9-24c6-1c90bedea066` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.00,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19017
- **IDs:** localId=`19017` · fullId=`e9e3485d-2ea4-6547-9ff7-8ae72ee9c971` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`314.69m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`737235de-ff1a-0b88-e1e4-742415ab199d` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.00,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19021
- **IDs:** localId=`19021` · fullId=`1fb35069-97b0-f64f-35a8-336bc86710ee` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`102e3bb7-cb37-bb45-e5a0-526a49fbdebf` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,1.00,0.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19030
- **IDs:** localId=`19030` · fullId=`d4f762b5-7548-94b4-0a23-2810ddf5d7f2` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`443.40m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`f93d759b-225d-eb19-6962-f7f23afa3a8f` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19031
- **IDs:** localId=`19031` · fullId=`b69199f0-3418-bed6-5380-ed50d9c464c1` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`372.87m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`72cdd818-07f5-c9b8-46e1-d656d36444cd` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.00,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19036
- **IDs:** localId=`19036` · fullId=`976a3908-7afd-a0b7-1208-6ae653e44820` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`336.20m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`6e91dea0-8561-6d7d-3337-cb1f7f93a800` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.00,0.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19037
- **IDs:** localId=`19037` · fullId=`1b59491d-df21-8c6d-5fb7-253ee2f972e5` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`215.38m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`9a147181-c9e8-efd7-f5ca-087956673158` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.00,0.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19050
- **IDs:** localId=`19050` · fullId=`04190e25-d3ff-910a-9130-1c3d157904a1` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`413.84m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`b1d08ace-4c97-3392-8b76-f36d2fdbb4e6` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(1.00,0.50,0.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19053
- **IDs:** localId=`19053` · fullId=`9e7b3c5d-c2c8-9146-3657-ace0184f45ed` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`410.63m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`96ef492c-bfd8-402d-8247-9e1fbd50aded` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19055
- **IDs:** localId=`19055` · fullId=`d305c901-80bf-f505-4a94-263fc7b09410` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`418.00m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`d7fb1a54-edc2-fc95-339c-5e8d378f47d4` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19060
- **IDs:** localId=`19060` · fullId=`4b36d3c6-e2d3-0411-9409-b2f4b63ef572` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`316.54m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`e348b675-4826-9260-b7c8-16a4a573d291` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19061
- **IDs:** localId=`19061` · fullId=`c211fa3e-22d6-dabe-bc2d-bca90cdc6bd4` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`393.98m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`880ba376-37d5-2c1e-c44a-7c8445aef677` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.50,0.50,1.00,a=1.000)` fb=true glow=0.20 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19065
- **IDs:** localId=`19065` · fullId=`bab49e34-0721-2522-2938-4673eaa9287f` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`248.47m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`94d52b17-ed60-a6f6-3fe7-59ee24bae3b2` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19075
- **IDs:** localId=`19075` · fullId=`2772cbb5-5cde-d8e3-a74a-63e3b460e6c1` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`347.19m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`ee28b51e-a713-88ee-eaed-f6d7a22071a3` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Sculpt Prim #19077
- **IDs:** localId=`19077` · fullId=`bf8468b4-f344-89c9-15ee-2dfdf91ef2af` · State=`DRAWN` · Category=`Sculpt Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, SCULPT_PRIM, UNRESOLVED_NAME` (suspectScore=1995)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1666.66)` · scale=`(512.00, 512.00, 512.00)` · radius=`420.47m` · dist=`119.73m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Sculpt` · assetId=`7ca4034b-7226-16e0-385e-e4ae318d7de9` · lod=`—` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`prim` hidden=false rgba=`(0.00,0.50,1.00,a=1.000)` fb=true glow=0.10 tex=`none` (none) pbrAlpha=none bom=false

### Prim #29076 (c=16/p=1)
- **IDs:** localId=`29076` · fullId=`2eea84ca-ff23-c190-e883-690799eb7c13` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PENDING_ASSET, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1980)
- **Transform & Coverage:** pos=`(251.33, 32.39, 1679.83)` · scale=`(64.00, 10.25, 0.66)` · radius=`32.42m` · dist=`16.45m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (6):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false
  - Face 1: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false
  - Face 2: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false
  - Face 3: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false
  - Face 4: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false
  - Face 5: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b069f78e-c6a3-7048-fda6-71f829587e5a` (pending) pbrAlpha=none bom=false

### Mesh Obj #6654
- **IDs:** localId=`6654` · fullId=`ec856581-1337-1c39-b8ec-dd6f304dc899` · State=`PENDING_MESH` · Category=`World Mesh`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PENDING_ASSET, MESH_ASSET, UNRESOLVED_NAME` (suspectScore=1980)
- **Transform & Coverage:** pos=`(226.50, 21.88, 1701.32)` · scale=`(10.02, 42.02, 10.02)` · radius=`22.17m` · dist=`20.31m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`LLMesh` · assetId=`54489904-6117-7369-d41b-13e3cd1b5769` · lod=`high_lod` · skinning=`Static`
- **Faces (1):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=0.600)` fb=false glow=0.00 tex=`8599c798-1e15-dc96-c62c-634db92b3a29` (pending) pbrAlpha=none bom=false

### Prim #18997 (c=16/p=32)
- **IDs:** localId=`18997` · fullId=`f205f687-1b56-80ce-a70c-56dceeab6312` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PENDING_ASSET, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1980)
- **Attachment:** Point=`—` · Owner=`—` (`localId=19079`)
- **Transform & Coverage:** pos=`(153.42, 104.69, 1664.72)` · scale=`(768.00, 768.00, 768.00)` · radius=`543.28m` · dist=`120.04m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (4):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0b1ec528-8328-ad28-eeca-f99a88ec8b65` (pending) pbrAlpha=none bom=false
  - Face 1: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0b1ec528-8328-ad28-eeca-f99a88ec8b65` (pending) pbrAlpha=none bom=false
  - Face 2: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0b1ec528-8328-ad28-eeca-f99a88ec8b65` (pending) pbrAlpha=none bom=false
  - Face 3: shader=`prim_lit` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`0b1ec528-8328-ad28-eeca-f99a88ec8b65` (pending) pbrAlpha=none bom=false

### Prim #13298 (c=16/p=1)
- **IDs:** localId=`13298` · fullId=`0ba1bf3f-4124-78e0-4fd7-c9be051cd642` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1945)
- **Attachment:** Point=`—` · Owner=`—` (`localId=13441`)
- **Transform & Coverage:** pos=`(233.49, 20.69, 1684.93)` · scale=`(20.68, 28.75, 0.25)` · radius=`8.86m` · dist=`5.98m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (7):**
  - Face 0: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 2: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 3: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 5: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 6: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 7: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false
  - Face 8: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b7094627-e2cd-9391-a19f-cad3b85f5fba` (loaded_fully_transparent) pbrAlpha=none bom=false

### Prim #21135 (c=16/p=1)
- **IDs:** localId=`21135` · fullId=`24437106-c63e-b093-376f-934a79748812` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1945)
- **Transform & Coverage:** pos=`(238.74, 18.25, 1679.98)` · scale=`(21.50, 15.03, 0.01)` · radius=`13.12m` · dist=`7.19m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (6):**
  - Face 0: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`c4c8381d-1b90-7883-814c-874e784420af` (pending) pbrAlpha=none bom=false
  - Face 1: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 2: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 3: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 4: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 5: shader=`hidden` hidden=true rgba=`(0.02,0.02,0.02,a=0.000)` fb=false glow=0.00 tex=`ea0430c2-4b67-f928-5efe-11ae9c334944` (pending) pbrAlpha=none bom=false

### Prim #29820 (c=16/p=1)
- **IDs:** localId=`29820` · fullId=`c174897f-8d39-c5ef-47bd-12c112294ced` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1945)
- **Transform & Coverage:** pos=`(224.00, 25.88, 1676.50)` · scale=`(64.00, 51.75, 6.00)` · radius=`41.27m` · dist=`17.61m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (6):**
  - Face 0: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 1: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 2: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 3: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 4: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false
  - Face 5: shader=`prim_lit` hidden=false rgba=`(0.00,0.00,0.00,a=1.000)` fb=false glow=0.00 tex=`none` (none) pbrAlpha=none bom=false

### Prim #19838 (c=16/p=1)
- **IDs:** localId=`19838` · fullId=`c54cf5dc-cc9b-ea0d-c798-225ef85f95dc` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1945)
- **Transform & Coverage:** pos=`(224.00, 1.79, 1689.25)` · scale=`(64.00, 6.00, 32.00)` · radius=`35.91m` · dist=`26.30m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (6):**
  - Face 0: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 1: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 2: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 3: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 4: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 5: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false

### Prim #25027 (c=16/p=1)
- **IDs:** localId=`25027` · fullId=`ca201cc0-80c1-c58c-c802-203e7818a3c8` · State=`DRAWN` · Category=`World Prim`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, LARGE_WORLD_SCALE, PROCEDURAL_PRIM, UNRESOLVED_NAME` (suspectScore=1945)
- **Transform & Coverage:** pos=`(256.00, 40.28, 1712.00)` · scale=`(16.57, 64.00, 64.00)` · radius=`46.02m` · dist=`36.03m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`Prim` · assetId=`—` · lod=`—` · skinning=`Static`
- **Faces (6):**
  - Face 0: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 1: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 2: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 3: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 4: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false
  - Face 5: shader=`hidden` hidden=true rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`8dcd4a48-2d37-4909-9f78-f7a9eb4ef903` (invisible_uuid) pbrAlpha=none bom=false

### Mesh Obj #21133
- **IDs:** localId=`21133` · fullId=`bdb0bf1c-6b16-7c26-3303-4773f1bc06d6` · State=`PENDING_MESH` · Category=`World Mesh`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, PENDING_ASSET, MESH_ASSET, UNRESOLVED_NAME` (suspectScore=1800)
- **Attachment:** Point=`—` · Owner=`—` (`localId=21135`)
- **Transform & Coverage:** pos=`(242.50, 22.00, 1680.02)` · scale=`(14.00, 7.52, 0.20)` · radius=`7.95m` · dist=`6.46m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`LLMesh` · assetId=`daddbe7c-bef8-0d6a-93fa-c3ff032172af` · lod=`high_lod` · skinning=`Static`
- **Faces (4):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(0.43,0.43,0.43,a=1.000)` fb=false glow=0.00 tex=`80897933-ed52-7c6f-3e4e-0ecf15cb091e` (pending) pbrAlpha=none bom=false
  - Face 1: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false
  - Face 2: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false
  - Face 3: shader=`not_drawn` hidden=false rgba=`(0.50,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false

### Mesh Obj #21132
- **IDs:** localId=`21132` · fullId=`f1928638-eb85-ee2e-d56d-a3c8c1b5cfa4` · State=`PENDING_MESH` · Category=`World Mesh`
- **Labels:** `CAMERA_INSIDE_BOUNDS, SCREEN_FILL_DOMINANT, PENDING_ASSET, MESH_ASSET, UNRESOLVED_NAME` (suspectScore=1800)
- **Attachment:** Point=`—` · Owner=`—` (`localId=21135`)
- **Transform & Coverage:** pos=`(234.99, 22.00, 1680.02)` · scale=`(14.00, 7.52, 0.20)` · radius=`7.95m` · dist=`6.72m` · screenFill=`100.00%` · inFrustum=true · cameraInside=true
- **Geometry:** kind=`LLMesh` · assetId=`daddbe7c-bef8-0d6a-93fa-c3ff032172af` · lod=`high_lod` · skinning=`Static`
- **Faces (4):**
  - Face 0: shader=`not_drawn` hidden=false rgba=`(0.43,0.43,0.43,a=1.000)` fb=false glow=0.00 tex=`80897933-ed52-7c6f-3e4e-0ecf15cb091e` (pending) pbrAlpha=none bom=false
  - Face 1: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false
  - Face 2: shader=`not_drawn` hidden=false rgba=`(1.00,1.00,1.00,a=1.000)` fb=false glow=0.00 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false
  - Face 3: shader=`not_drawn` hidden=false rgba=`(0.50,1.00,1.00,a=1.000)` fb=true glow=0.10 tex=`b8b5697b-aa40-33df-61cc-841614d5cdb2` (pending) pbrAlpha=none bom=false

