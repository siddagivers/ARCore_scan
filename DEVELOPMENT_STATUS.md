# Development status

Updated: 2026-12-04. MVP under active implementation. No physical device testing
has been performed. Do not equate synthetic success with validated phone capture.

## Implemented

- Kotlin ARCore session lifecycle, Depth capability check, live OES camera preview,
  recording/pause/stop, 3/5/10 FPS selection, tracking and missing-frame counters.
- Original CPU YUV samples, JPEG derivative, raw+dense uint16 depth, confidence,
  source timestamps, pose, intrinsics, texture-to-CPU alignment, display rotation.
- Stride-aware copying, immediate image cleanup, bounded asynchronous disk queue,
  synced incremental manifest, interrupted-session recovery, local scan selection
  and streaming Storage Access Framework ZIP export (USB or NAS document provider).
- Shared v1 schema and documented camera basis conversion.
- Python PySide6 GUI, CPU orbit/pan/zoom point/mesh-vertex preview with trajectory,
  frame timeline, RGB/raw/dense/confidence views, validation, cancellable worker.
- Open3D CPU point merging, confidence/range filtering, voxel downsampling,
  statistical outlier removal, TSDF mesh fusion, PLY/STL/OBJ/GLB export.
- Safe ZIP/ZIP64 import, synthetic plane generator and geometry/pipeline tests.
- Optional desktop SMB encrypted transfer helper; live NAS not tested.
- Phone raw/dense/confidence views in sensor orientation and capped 30,000-point
  monochrome world preview with orbit/zoom, updated from committed captures.
- Optional local point-to-point ICP refinement with overlap/error/jump gates.
  Disabled by default; no loop closure. Trajectory displays original poses.
- Generated Gradle wrapper, pinned direct dependencies and cross-platform uv.lock.

## Verified locally on Windows

- JDK 17.0.17, Android SDK 35, Gradle 8.13, AGP 8.9.2, Kotlin 2.1.20,
  ARCore 1.57.0: assembleDebug, testDebugUnitTest and lintDebug pass.
- Two JVM tests pass (padded 16-bit samples, interleaved chroma with buffer offset).
- Android lint: no issues found. Debug APK built; no device connected via ADB.
- Python 3.12.16 / Open3D 0.19.0: 15 pytest cases pass. Tests cover matrix basis,
  column-major layout, crop mapping, plane projection, validation, archive safety,
  interrupted scans, duplicate depth exclusion, cancellation, ICP and all exports.
- PySide6 offscreen GUI smoke passes, including image/frame loading and 3D rendering.
- Source desktop self-test passes (TSDF, PLY/STL/OBJ/GLB, Qt window rendering).
- Frozen Windows x64 package built and its executable --self-test passes,
  exercising TSDF, all mesh export formats, schema loading and Qt rendering.
- Open3D 0.20.0 was tested and reproduced upstream empty-TSDF regression #7592;
  it was replaced with 0.19.0. Python 3.13 is deliberately not supported.

## In progress

- Source published to private siddagivers/ARCore_scan, initial commit 076c3f2.
- First CI run reached desktop dependency installation. Android CI setup failed
  because setup-android's default requested obsolete SDK package `tools`;
  workflow now explicitly requests platform-tools, SDK 35 and build-tools 35.
- Windows/Linux CI both passed the 15 source tests. Linux frozen package exposed
  a platform-specific Open3D ML initialization dependency on scikit-learn; the
  packager now retains sklearn/matplotlib dependencies instead of excluding them.
  The subsequent Linux frozen check found SciPy's moved array_api_compat modules
  missing from PyInstaller's import graph; explicit collection was added.
- GitHub Android and Windows jobs pass at b833c34, including Windows frozen
  self-test. Linux source tests pass; Linux frozen-package recheck is pending.

## Not implemented yet

- Android direct SMB client, Keystore credential UI, resumable/checksummed transfer.
  Current Android export can use any installed SAF NAS provider; no network needed
  for capture or reconstruction.
- Multi-scan alignment, global pose refinement, loop closure, textured mesh baking,
  advanced reconstruction, motion keyframes, IMU, checksum manifests.
- Rich scan library (rename/delete/thumbnails), configurable storage root,
  performance telemetry, progress for import/export, signed release packages.
- Linux runtime verification and physical Xiaomi 15 Ultra tests.
- Phone 3D preview color, trajectory overlay, pan controls and live preview while
  not recording; depth preview currently displays unrotated sensor orientation.

## Next device acceptance test

1. Install debug APK on an ARCore Depth-capable phone with Play Services for AR.
2. Record a textured wall with movement; pause/resume; rotate the screen; stop.
3. Export ZIP. Validate on desktop, inspect every source's timestamps/calibration.
4. Confirm color crop and orientation against recognizable features, reconstructed
   scale against a measured distance, world Y up and correct trajectory direction.
5. Test tracking loss, queue overload, low storage, process kill recovery and large
   export. Verify that raw depth timestamps distinguish reprojections.
6. Only then mark Android capture and real end-to-end reconstruction validated.
