# ARCore_scan project definition and engineering handover

**Baseline, 8 December 2026.** Version 0.1.6 is a locally built Android recorder and Windows reconstruction application. A real 1,010-frame phone scan has run through the Windows pipeline and produced a textured GLB. The new APK has passed host-side tests. Installing it and checking the live overlays, FPS and export flow on the target phone is the next acceptance test. Linux has historical builds through desktop 0.1.2 and is outside the current release scope.

## What the project delivers

A person can record a room or object without a network connection, see which surfaces have saved depth coverage, take the original scan off the phone, and reconstruct it repeatedly on a Windows PC. The two applications communicate through a versioned directory or ZIP. The PC can use different depth sources, filtering and mesh settings on the same recording. No cloud account is required for capture or reconstruction.

| Stage | What the user can do | What persists |
|---|---|---|
| Record on Android | Select an ARCore rear camera profile and target FPS, start, pause, resume and stop. Watch saved FPS, frame counts, depth availability and queue drops. | Tracked RGB frames, available depth products, individual timestamps, calibration and poses in app-specific storage. |
| Inspect coverage | See saved surfaces shaded blue in the normal camera view. Green requires two saved viewpoints at least 10 cm apart with confident raw depth. The dedicated coverage view adds amber where more frames would help. | The live coverage map belongs to the current session. The underlying recorded frames remain available for desktop processing. |
| Transfer | Export a named ZIP to a chosen folder or document provider, or use **Send to…** to choose an Android app. Watch files written and bytes verified. | The original scan stays on the phone. The export receipt includes the ZIP size, SHA-256 and verification result. |
| Reconstruct on Windows | Import a directory or ZIP, inspect the frame timeline and camera path, choose settings and build a colored point cloud or textured surface. Orbit and zoom the result. | Export a PLY cloud or mesh, an STL mesh, an OBJ with material and texture sidecars, or a GLB with embedded textures. |

## Android recorder

- **Capture and durability.** The app requires Android 8 or later, a Depth-capable ARCore device and Google Play Services for AR. While tracking, it acquires the CPU camera image, raw depth, raw confidence and dense depth independently from one ARCore frame. RGB and pose can be committed while depth warms up. The four-frame writer queue keeps disk I/O off the render thread. A frame enters the manifest only after its payload files have been written and synced. An interrupted scan can recover committed frames.
- **Camera settings.** The settings screen lists the camera ID, CPU RGB dimensions, preview dimensions and frame rates that ARCore offers. It can select the largest available rear RGB profile. The target recording rates are 3, 5, 10, 15 and 30 FPS. The live FPS display uses frames committed to storage over the past two seconds. A device's separate 12 MP RAW video mode does not establish an equivalent synchronized ARCore profile. The recorder preserves CPU YUV camera samples. ARCore supplies the depth resolution independently.
- **Preview.** Camera and coverage views project committed observations into the current camera view. The map tracks up to 60,000 surface patches of 12 cm at depths of 0.2–5 m. Areas without a usable current depth can stay clear. Raw depth, dense depth and confidence can also be inspected. An OpenGL ES 3D preview supports orbit and zoom for up to 30,000 confidence-filtered points. Green shows evidence of repeated capture. The final mesh and its textures are computed on the PC.
- **Storage and export.** Originals live under `Android/data/io.arcorescan/files/scans/`. The user chooses a scan name prefix, a suggested ZIP filename and an optional default export folder. Uninstalling the app can remove local originals. After closing the ZIP, the recorder reopens the destination and checks its byte count and SHA-256. A recipient can compare the Windows file hash with the phone receipt to locate transfer damage.
- **Updates.** A manual GitHub check finds compatible APK release assets. Public releases can be checked anonymously. For restricted access the app can use a read-only token held in memory. It checks size, digest, package identity, version code and signer before asking Android to confirm installation. Upgrade continuity depends on keeping the signing identity.

## Scan format and geometry

`metadata.json` describes the scan and its completion state. Each committed line in `frames.jsonl` identifies the payloads in one numbered frame directory. The reader accepts v1 recordings and the current v2 contract. In v2, absent depth or confidence has explicit null fields. A tracked RGB-only frame remains inspectable. Reconstruction uses frames containing the chosen depth and integrates each distinct source timestamp once.

| Payload | Meaning |
|---|---|
| `rgb.yuv`, `rgb.jpg` | Original CPU YUV samples packed as planar I420 and a quality-95 JPEG derivative in sensor image orientation. |
| `raw.bin`, `dense.bin` | Unsigned little-endian 16-bit optical-axis depth in millimetres. Zero indicates unavailable depth. |
| `confidence.bin` | 8-bit confidence for raw depth. ARCore supplies no per-pixel confidence for dense depth. |
| Frame record | Source timestamps in nanoseconds, tracking, camera-to-world pose, intrinsics, image dimensions, display rotation and mapping from normalized texture coordinates to CPU image pixels. |

ARCore uses metres, world Y up and a camera looking along negative Z. The image camera convention uses X right, Y down and Z forward. Reshape the recorded 16 pose values as a column-major matrix, then compute `T_world_cv = T_world_arcore @ diag(1, -1, -1, 1)`. Open3D TSDF integration takes the inverse. Unproject depth with texture intrinsics scaled to the depth dimensions. Sample color with the recorded texture-to-image mapping. Display rotation affects the phone UI. Applying it again in reconstruction would misalign color and geometry. See the [scan contract](docs/SCAN_FORMAT.md) and [v2 frame schema](desktop/arcore_scan/frame-v2.schema.json).

## Windows reconstruction

1. **Import and inspect.** The reader validates frame records and payload sizes, handles interrupted manifests and checks ZIP paths and unpacked size limits. Use the timeline to inspect RGB, depth and confidence beside the recorded camera trajectory.
2. **Build geometry.** The Windows GUI defaults to a dense TSDF surface when dense depth is available. The command line also supports a raw point-cloud workflow. Controls include depth source, raw confidence, distance range, voxel size, TSDF truncation, outlier filtering and optional local ICP pose refinement. The trajectory overlay shows the original recorded poses. Local ICP can adjust nearby frames with sufficient overlap. Global loop closure remains future work.
3. **Clean a room.** The Windows dense-mesh preset compares a sample against up to six nearby separated viewpoints. Where enough independent depth evidence exists it rejects contradictions and seeks agreement across views or local confident raw support. After fusion it removes small disconnected components. Turn off **Clean room surfaces** when isolated fine details are more important than suppressing fragments. Compare results with identical range and voxel settings.
4. **Texture and view.** The app projects camera photos onto visible, depth-consistent triangles and retains fused vertex colors on the rest. Standard textures allow up to 48 views and a 4096-pixel atlas. Detailed textures allow 96 views and an 8192-pixel atlas. Windows uses OpenGL for navigation with a software fallback. Open3D fusion runs on the CPU. Model export runs in the background with progress appropriate to the format. GLB is the simplest single-file textured handoff.
5. **NAS.** Android can export through an installed Storage Access Framework provider. The optional desktop SMB command uploads a file using encryption, writes to a partial destination and renames it on completion. Direct Android SMB, interrupted upload resume and a physical NAS acceptance test remain open.

## Implementation history

| Version | Changes that matter to an existing scan or installation |
|---|---|
| 0.1.0 | First offline capture, shared scan format, desktop inspection and reconstruction, synthetic tests and Android/Windows/Linux packages. A phone test reported 61 missing attempts and zero saved frames. |
| 0.1.1 | Acquired streams independently, preserved partial RGB/pose frames and individual timestamps, added per-stream diagnostics and v2 import. Complete frames from an earlier truncated ZIP were recovered using CRC checks. The damaged copy alone could not establish where truncation occurred. |
| 0.1.2 | Added persistent Android camera, FPS, naming and folder settings, plus closed-ZIP verification. Desktop gained a filled, orbitable mesh viewer and a dense surface default. |
| 0.1.3 | Added photo texture projection, textured GLB/OBJ export and Android scan coverage guidance. Windows and Android builds were attached to the GitHub release. |
| 0.1.4–0.1.5 | Added saved coverage to the regular camera view, Android sharing, accelerated viewers, higher ARCore profile selection, detailed photo textures, conflicting-depth filtering and a manual updater with anonymous checks for public releases. |
| 0.1.6 | Added committed capture FPS, file and byte progress for Android export and sharing, background Windows export with progress, and multiview filtering and fragment removal for room meshes. |

## What has been verified

| Evidence for 0.1.6 | Observed result |
|---|---|
| Android build | Debug APK, version code 7. All 17 JVM tests passed and Android lint found no issues. The certificate matches 0.1.5. Physical installation, FPS display, overlay alignment, app sharing and update installation are pending on the target phone. |
| Large export | On the host JVM, the compiled Android archive writer processed all 5,052 files from the December 6 room scan and verified all 2,153,125,473 output bytes. A physical phone document provider remains a separate test. |
| Windows build | All 24 desktop tests passed. The frozen x64 executable passed its software and GPU self-tests. The GPU test reported AMD Radeon Graphics. The Windows GUI export path was also exercised. |
| Real scan input | The December 6 sofa-room ZIP was readable. It contained 1,010 tracked RGB/pose frames, 1,010 dense timestamps and 843 distinct raw timestamps over 163.3 seconds. Actual throughput was 6.18 saved FPS with a 10 FPS target. RGB was 1920 × 1080 and depth was 160 × 90. |
| Reconstruction comparison | At 0.2–3.5 m, 2.5 cm voxels, 7.5 cm TSDF truncation and ICP off, enabling room cleanup reduced disconnected components from 12,907 to 120. The cleaned GLB reopened with 384,589 triangles, including 226,517 with photo textures. |

The window explains a visible limit in this particular scan. In one upper-glass region, none of 1,380 depth pixels had nonzero raw depth with confidence at least 128. Dense depth there had a median of 8.71 m. Its estimates mostly placed the surface beyond the window. Higher-resolution color can improve texture detail only on geometry that has been recovered.

Across 367,134 sampled confident raw measurements from the same recording, the share whose first mesh intersection agreed within 10 cm rose from 75.8% to 81.0%. This measures consistency with the captured data. Absolute scale, surface completeness and accuracy against a measured room still need an independent reference. The room archive and reconstructed user models are kept outside the source repository.

## How to resume development

The local 0.1.6 Windows ZIP includes this handover, the scan contract and the development log. On GitHub, the implementation links below open the published 0.1.4 source. The 0.1.6 saved-FPS implementation is in `android/app/src/main/java/io/arcorescan/SavedFrameRate.kt` in the local 0.1.6 checkout.

| Work area | Start here |
|---|---|
| Android acquisition, camera settings and saved FPS | [MainActivity.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/MainActivity.kt), [FrameImages.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/FrameImages.kt), [RecorderSettings.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/RecorderSettings.kt) |
| Android storage, transfer and updates | [ScanWriter.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/ScanWriter.kt), [ScanArchive.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/ScanArchive.kt), [ScanExport.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/ScanExport.kt), [ReleaseUpdate.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/ReleaseUpdate.kt) |
| Android live preview | [CoverageMap.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/CoverageMap.kt), [ScanPreview.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/ScanPreview.kt), [CloudRenderer.kt](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/main/java/io/arcorescan/CloudRenderer.kt) |
| Desktop import and geometry | [scan.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/scan.py), [geometry.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/geometry.py), [reconstruct.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/reconstruct.py), [depth_consistency.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/depth_consistency.py) |
| Desktop UI, textures, acceleration and transfer | [gui.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/gui.py), [photo_texture.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/photo_texture.py), [gpu_view.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/gpu_view.py), [surface_view.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/surface_view.py), [cli.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/cli.py), [nas.py](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/desktop/arcore_scan/nas.py) |
| Tests, packaging and history | [Android tests](https://github.com/siddagivers/ARCore_scan/tree/6fc89b88f694e5db1e6a8727fe30a5a127641660/android/app/src/test), [desktop tests](https://github.com/siddagivers/ARCore_scan/tree/6fc89b88f694e5db1e6a8727fe30a5a127641660/tests), [packaging scripts](https://github.com/siddagivers/ARCore_scan/tree/6fc89b88f694e5db1e6a8727fe30a5a127641660/packaging), [CI workflow](https://github.com/siddagivers/ARCore_scan/blob/6fc89b88f694e5db1e6a8727fe30a5a127641660/.github/workflows/ci.yml), [development log](DEVELOPMENT_STATUS.md), [official sample references](THIRD_PARTY_NOTICES.md) |

Android builds use JDK 17, Android SDK 35, Gradle 8.13 and ARCore 1.57.0. To reproduce the 0.1.6 checks on Windows, run the following from the root of the local 0.1.6 checkout with a Python 3.11 or 3.12 64-bit virtual environment active and the Android SDK configured. Open3D is pinned to 0.19.0 after an empty-mesh regression in 0.20.0. The [README](README.md) includes setup, CLI examples and the dependency lock workflow.

```powershell
Push-Location android
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
Pop-Location
python -m pip install -e ".[test,nas,package]"
python -m pytest -q
python packaging/build_desktop.py
.\dist\ARCoreScan\ARCoreScan.exe --self-test
.\dist\ARCoreScan\ARCoreScan.exe --self-test-gpu
python packaging/archive_desktop.py
```

The current local deliverables are `ARCoreScan-0.1.6-debug.apk` and `ARCoreScan-0.1.6-windows-x64.zip`. Extract the entire Windows ZIP and run `ARCoreScan.exe`. As of 8 December 2026, the GitHub repository was public, the newest published Windows/Android pair was 0.1.3, and 0.1.4 source had been pushed. The 0.1.6 builds are local pending a decision on the requested private distribution. The updater can only offer versions with published, compatible APK assets.

## Prioritized next steps

| Order | Work | Acceptance evidence |
|---|---|---|
| 1 | Install the same-signer APK over the previous version on the target phone. Record a short textured scene at the selected target, revisit it, rotate, pause, resume and stop. Export locally and use **Send to…**. | Existing scans remain accessible. Coverage stays on the same surfaces as the phone moves. Saved FPS responds to pauses and stalls and agrees with commit timing during a steady interval. The file counter reaches its total and the Windows SHA-256 matches the phone receipt. |
| 2 | Measure reconstruction on a known scene with a matte wall, a measured distance, a sharp color boundary and a thin or glass feature. Record sideways overlap. Compare cleanup on/off with identical fusion settings. | Record physical versus reconstructed distances, RGB/depth edge offsets and missing areas. Review retained thin features alongside removed fragments before changing defaults. |
| 3 | Profile sustained capture on the target phone. Measure acquisition, pixel copies, JPEG encoding, file syncing, queue occupancy and thermal behavior at available camera profiles. | Identify which stage limits saved FPS. Compare saved frames, depth availability and queue drops over equal-duration runs before changing the writer or increasing the target. |
| 4 | Improve texture continuity and room alignment using the measured baseline. Evaluate exposure and seams between photos, then global pose or loop refinement. Evaluate separately calibrated high-resolution stills only if the device exposes a usable path. | Compare color seams, mapped triangle coverage, loop alignment, processing time and output size on the same scans. Preserve v1/v2 import and the existing synthetic geometry tests. |
| 5 | Confirm release visibility and signing, then publish the desired Android and Windows assets. Exercise the updater and a real NAS transfer including an interrupted copy. | Install the published update over the preceding APK, verify the downloaded hashes, and reopen the transferred scan. Keep user scans and signing credentials out of release assets. |
