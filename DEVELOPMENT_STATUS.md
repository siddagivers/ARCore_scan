# Development status

The [project definition and engineering handover](PROJECT_DEFINITION.md) describes the two applications, data contract, engineering entry points and ordered acceptance tests.

## Windows and Android 0.1.6 · 8 December 2026

Android reports saved frames per second over a two-second window alongside the selected target. Both ZIP export and **Send to…** show a progress bar with the number of files written out of the scan total, then the bytes verified out of the closed ZIP size. Debug APK version code 7 assembled, all 17 JVM tests passed, lint found no issues and the certificate matches 0.1.5. A host JVM run of the Android exporter processed 5,052 real scan files and verified 2,153,125,473 bytes. No physical phone was connected for 0.1.6.

Windows room cleanup checks dense measurements against several nearby views or confident raw depth, then filters small disconnected mesh components. The user can disable cleanup for fine detail. Windows model export runs in a background worker with progress. All 24 desktop tests passed. The frozen x64 executable passed both its software and GPU self-tests, including rendering on AMD Radeon Graphics.

The December 6 sofa-room ZIP contained 1,010 tracked frames with 1920 × 1080 RGB and 160 × 90 depth. At a 10 FPS target the timestamps gave 6.18 saved FPS. With the same fusion settings, cleanup reduced disconnected components from 12,907 to 120. The cleaned GLB reopened with 384,589 triangles, of which 226,517 had photo textures. One sampled window region had zero confident raw returns and a median dense estimate of 8.71 m. Physical scale and live phone overlay alignment remain open. The handover gives the comparison settings and metric definitions.

The Android APK and Windows package are built locally. The repository was public on 8 December. The published Windows/Android pair was still 0.1.3. Release of the new builds awaits the private versus public distribution decision.

## Windows and Android 0.1.5

The regular Android camera now shades saved surfaces blue and well-covered
surfaces green as you revisit them during the same scan. Scan coverage also
shades areas needing frames amber. Both use depth from the current viewpoint,
reject tiles across depth discontinuities, and update the world map only after
the writer commits frames. The 3D point preview uses OpenGL ES. Settings
exposes the highest ARCore RGB profile, targets up to 30 FPS, and a manual
GitHub update check. Public releases are checked anonymously. **Send to…** opens the Android Share menu with a
verified scan ZIP. The APK has version code 6 and the same signer as 0.1.3.
Android assembled successfully, all 15 JVM tests passed, and lint reported
zero issues. No Android device was connected. Physical camera alignment,
sustained capture rate, sharing to another app and installation from the
updater still need on-device verification.

An offline replay fed the recovered scan's committed depth, confidence and
poses through the compiled Android coverage map. On frame 210, before adding
that frame, 1,064 of 1,536 camera tiles qualified as covered, 39 as saved and
433 stayed clear. The replay used recorded image calibration. Display rotation
and overlay placement on a live phone still need verification.

The Windows preview keeps geometry and textures on the graphics card. Native
rendering of a textured synthetic mesh and point cloud was checked on AMD
Radeon Graphics. The software renderer remains available when OpenGL fails.
All 22 desktop tests passed. Detailed textures can use up to 96 viewpoints
and an 8192-pixel atlas. Dense fusion can suppress foreground depth that
several independent views contradict. The recovered room GLB was rebuilt
and reopened locally with 582,359 triangles, 202,116 of them photo-textured.
The previous build photo-textured 166,932 of 583,095 triangles using the
same distance and voxel settings. These counts measure texture coverage.

The local Windows x64 ZIP passed archive verification. The frozen executable
passed both the software and native GPU self-tests. The Android APK and
Windows ZIP are available in the workspace outputs. On December 6, GitHub
reported that siddagivers/ARCore_scan is public. The 0.1.4 source branch and
tag are on GitHub. Version 0.1.5 is tagged locally. GitHub rejected a draft
targeting that local commit. Publication of 0.1.5 is awaiting the visibility
decision.

## Windows and Android 0.1.3

The Windows app bakes camera photos into a UV atlas, checks reprojections
against recorded depth and mesh visibility, previews the textured mesh and
exports it as GLB or OBJ with materials. The remaining triangles keep their
fused colors. The 20 desktop tests include texture orientation, occlusion,
rendering and textured GLB/OBJ export. A real recovered scan was reprocessed
locally and its textured GLB reopened with its image material and geometry.

The Android recorder adds a screen-aligned live coverage overlay using the
current pose and depth, with evidence accumulated from committed captures.
The debug APK built, 11 JVM tests passed and Android lint found no issues.
The signing certificate matches 0.1.2. On-phone visual alignment, room
coverage and performance still need a physical test of 0.1.3.
The release branch publishes Windows and Android only.
The [verification run](https://github.com/siddagivers/ARCore_scan/actions/runs/47530363626)
passed the Windows tests, frozen executable self-test, Android build, JVM tests
and lint. The [private release](https://github.com/siddagivers/ARCore_scan/releases/tag/windows-android-v0.1.3)
contains the Windows x64 ZIP and same-signer Android debug APK.

Updated 2026-12-05. A user tested 0.1.0 on a phone and reported zero saved
frames after 61 missing attempts while tracking, with an empty write queue.
The old counter combined unavailable images and timestamp rejections, so the
specific cause on this device cannot be recovered from the screenshot.

Recorder 0.1.1 associates images acquired from the same ARCore frame, preserves
individual timestamps, and saves RGB/pose when depth or confidence is unavailable.
The UI reports committed raw/dense image counts, per-source waits, queue drops
and tracking loss. Desktop 0.1.1 imports both scan versions. Automated regression
coverage includes depth warm-up, independently arriving streams and distinct
timestamps. A subsequent user-supplied phone archive contained recorded
RGB, poses, raw/dense depth and confidence. Its metadata reported a complete
recording, but the supplied ZIP ended mid-payload and lacked the central
directory. A locally recovered copy using only CRC-verified, complete frames
passed desktop validation and dense point-cloud reconstruction. No real scan
payload is included in the repository.

Android 0.1.2 adds a persistent rear camera/RGB resolution profile, saved frame
rate, scan prefix and optional default export folder. On export it compares the
closed destination with the byte count and SHA-256 of the entire outgoing ZIP.
The last export receipt is accessible in Settings. Desktop 0.1.1 reads the
same v2 scan format. Physical testing of the new settings and provider
readback remains pending.

Desktop 0.1.2 defaults to a dense TSDF surface model on supported scans. The
offline CPU viewport renders the nearest triangle at each pixel with interpolated
vertex color. The sparse point-cloud mode and camera path overlay are available
separately. The 19 desktop tests include filled triangle interiors, occlusion,
back-side viewing and switching between a mesh and a point cloud. A dense mesh
from the recovered phone scan was exported to GLB, reopened and rendered locally.
The [desktop 0.1.2 verification run](https://github.com/siddagivers/ARCore_scan/actions/runs/47504395354)
passed the desktop tests and frozen application self-tests on Windows and Ubuntu
22.04. Each frozen executable displayed a synthetic mesh and a point cloud
offscreen. The [desktop release](https://github.com/siddagivers/ARCore_scan/releases/tag/v0.1.2)
provides the platform downloads.

A synthetic v2 ZIP containing an RGB-only frame, two dense frames and a raw
frame with confidence was imported on Windows. The desktop produced a
19,320-triangle mesh with median world Z of −2.0 m for the two-metre test
plane and exported it to PLY, STL, OBJ and GLB. An offscreen GUI check also
confirmed that a missing depth image is labeled and a subsequent dense frame
is displayed.

## Baseline implementation through 0.1.2

- Kotlin ARCore session lifecycle, Depth capability check, live OES camera preview,
  recording/pause/stop, 3/5/10 FPS selection, tracking and missing-frame counters.
- Original CPU YUV samples, JPEG derivative, raw+dense uint16 depth, confidence,
  source timestamps, pose, intrinsics, texture-to-CPU alignment, display rotation.
- Stride-aware copying, immediate image cleanup, bounded asynchronous disk queue,
  synced incremental manifest, interrupted-session recovery, local scan selection
  and streaming Storage Access Framework ZIP export (USB or NAS document provider).
- Shared v1/v2 schemas and documented camera basis conversion.
- Python PySide6 GUI, CPU orbit/pan/zoom point-cloud and solid mesh preview with trajectory,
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

## Earlier local Windows verification through 0.1.2

- JDK 17.0.17, Android SDK 35, Gradle 8.13, AGP 8.9.2, Kotlin 2.1.20,
  ARCore 1.57.0: assembleDebug, testDebugUnitTest and lintDebug pass.
- Nine JVM tests pass, covering stride handling, independent image acquisition,
  ZIP integrity, truncated and changed copies, provider close failure and naming.
- Android lint: no issues found. Debug APK built; no device connected via ADB.
- The 0.1.2 debug APK was verified against the signing certificate used by 0.1.1
  and 0.1.0.
- Python 3.12.16 / Open3D 0.19.0: 18 pytest cases pass. Tests cover matrix basis,
  column-major layout, crop mapping, plane projection, validation, archive safety,
  interrupted scans, partial frames, duplicate depth exclusion, cancellation, ICP
  and all exports.
- PySide6 offscreen GUI smoke passes, including image/frame loading and 3D rendering.
- Source desktop self-test passes (TSDF, PLY/STL/OBJ/GLB, Qt window rendering).
- The prior 0.1.0 frozen Windows x64 package passed its local executable self-test,
  exercising TSDF, all mesh export formats, schema loading and Qt rendering.
- Open3D 0.20.0 was tested and reproduced upstream empty-TSDF regression #7592;
  it was replaced with 0.19.0. Python 3.13 is deliberately not supported.

## GitHub verification of 0.1.1

The [verification run for 1514651](https://github.com/siddagivers/ARCore_scan/actions/runs/47493592464)
passed the Android debug build, JVM tests and lint. Windows and Ubuntu 22.04
passed the desktop tests and frozen executable self-tests and packaged the
desktop downloads. The [private release](https://github.com/siddagivers/ARCore_scan/releases/tag/v0.1.1)
uses the locally built Android APK so installations from the previous release
can update in place.

## GitHub verification of 0.1.0

- Source published to private siddagivers/ARCore_scan, initial commit 076c3f2.
- Android compilation, two JVM tests and lint pass in GitHub CI.
- Windows and Ubuntu 22.04 each pass all 15 source tests and frozen-package
  self-tests. Linux package collection retains Open3D's initialization dependencies
  and explicitly includes SciPy's relocated array_api_compat modules.
- Runtime/source commit: f736a63. Verification run:
  https://github.com/siddagivers/ARCore_scan/actions/runs/47430155546
- CI artifacts and private prerelease downloads provide development packages.
  GUI automation is offscreen; no manual Linux desktop or phone test is claimed.

## Not implemented yet

- Android direct SMB client, Keystore credential UI, resumable/checksummed transfer.
  Current Android export can use any installed SAF NAS provider; no network needed
  for capture or reconstruction.
- Multi-scan alignment, global pose refinement, loop closure, texture seam optimization,
  advanced reconstruction, motion keyframes, IMU, checksum manifests.
- Rich scan library (rename/delete/thumbnails), configurable storage root,
  per-stage capture performance measurements, fine-grained import progress and
  production-signed release packages.
- Manual Debian 13 GUI verification and physical Xiaomi 15 Ultra tests.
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

## Windows x64 build validated on the Debian host (Wine) — 2026-12-08

The Windows reconstruction app was built and exercised on this Linux host using a portable
Windows x64 Python 3.12 runtime under Wine (no Windows machine required for the build).

- Test suite under Wine: 18/19 pass. The single failure is the GUI smoke test only, because
  Wine cannot load the PySide6 `QtWidgets` native DLL; it is a host limitation, not a code defect.
- `packaging/build_desktop.py` produced `dist/ARCoreScan/ARCoreScan.exe` (PE32+ x86-64) with
  PySide6, numpy and open3d bundled.
- `ARCoreScan.exe --self-test` printed `PACKAGED SELF TEST PASSED`.
- `packaging/archive_desktop.py` produced `ARCoreScan-0.1.2-windows-x64.zip` (onedir bundle).

A final sanity run on a real Windows 10 machine (or the `windows-latest` CI job) remains the
proper acceptance check; the CI workflow performs the same steps automatically on push.
