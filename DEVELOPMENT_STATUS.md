# Development status

## Android 0.1.8 — live quality hints, on-phone stitch preview, camera off

1. **Scan-quality hints during recording.** The guidance banner now appends live
   warnings: light level (mean luma of the camera frame — ARCore does not expose
   shutter time, so brightness is the practical proxy; below Y≈70 the exposure is
   almost certainly longer than 1/200 s and depth will suffer), rolling raw-depth
   confidence percentage, green coverage percentage with a "revisit red areas"
   prompt, and a decaying "move slower" streak when tracking/queue drops spike.
2. **On-phone stitching.** The 3D preview became a true stitch preview: every
   accumulated voxel now carries the RGB sampled from its captured YUV frame and
   renders in real colour (interleaved GL point cloud, drag to orbit, pinch to
   zoom), so the room visibly assembles on the phone while/after scanning.
3. **Camera off button.** A Camera: On/Off toggle pauses the ARCore session and
   GL rendering completely (battery/heat) when not recording. Export/share and
   the stop-flush now auto-pause the camera while the ZIP is written and verify,
   then resume it automatically; a manually switched-off camera stays off across
   activity resumes.

Debug APK assembles; JVM tests and lint pass.

## Desktop 0.1.8 — texture seam fixes (measured on a real 681-frame scan)

Bad stitching had four independent causes, all fixed:

1. **Bleeding across every triangle edge.** UV corners sat exactly on the
   projected triangle outline, so bilinear sampling read photo pixels just
   outside the surface (neighbouring furniture, occluders) into the triangle.
   UV triangles are now eroded towards their centroid by ~1.5 atlas texels.
2. **Occluder ghosting.** A face was trusted if its centroid matched the
   measured depth, even when its corners landed on a different object in the
   photo. All three corners must now agree with depth (missing depth passes).
3. **Cross-exposure steps.** The per-photo global-mean matching was not enough.
   `level_seams()` now solves one global least-squares system per channel over
   all photo tiles (Laplacian graph of colour differences across every
   cross-tile mesh edge; MAD-rejected outliers; gains clamped 0.5-2.0) so both
   sides of every seam agree, not just each photo vs. the first frame.
4. A sign error in the initial per-tile gain fit (A chased B while B chased A)
   was removed by the global solve.

Measured coplanar cross-tile seam discontinuity (the seams the eye reads):
edges >30/765 dropped 57.4% -> 25.6%, >60 dropped 30.0% -> 12.9%, p95 jump
173 -> 125, against a 17.3%/88 noise floor for same-photo pairs. Side-view
renders show crisp door grain and a continuous wall. 22/22 tests pass.

## Android 0.1.7 — minimap orientation fix

The corner coverage minimap plotted world +Z upwards, which mirrored the map
(a true top-down view of the right-handed ARCore world needs +Z down the
screen when +X is right). The mirrored plot made the white heading pin appear
rotated/reversed relative to the direction the phone was actually pointing.
Voxels, the camera dot and the heading line now all use the corrected
top-down projection, verified against the right-handed screen convention
(right × down = view direction). Debug APK assembles; JVM tests and lint pass.

## Desktop 0.1.7 — photo color harmonization

Textured reconstructions showed hard color patches where adjacent triangles
were sourced from different photos: each phone/ARCore frame carries its own
exposure and white balance, so neighbouring atlas tiles clashed at the seams.
Every photo is now colour-harmonised against the first selected view (per-channel
mean matching, gains clamped to 0.6–1.6 so dark frames are not amplified) before
it is packed into the texture atlas. Combined with the 0.1.6 Taubin smoothing
option this removes most of the visible patchwork. All 22 desktop tests pass.

## Desktop 0.1.6 — surface smoothing option

The reconstruction options gain **Smooth mesh surface**: an optional Taubin
smoothing pass after TSDF mesh extraction. Taubin filtering removes the
voxel-grid staircasing and sensor noise that make scans look bumpy, without the
shrinkage of plain Laplacian smoothing, so sharp edges and overall scale are
preserved. The option is off by default, only available when a mesh is being
built, and covered by an end-to-end test that checks topology and scale are
unchanged. All 22 desktop tests pass.

## Single branch, desktop 0.1.5 and Android 0.1.6

The previously separate `main` and `windows-android/0.1.x` lineages were merged
into one `main` branch (the feature branches were deleted; their commits remain
reachable through the merge). The unified tree keeps the richer 0.1.4 codebase
and adds the fixes and features below.

**Desktop 0.1.5** fixes two reported issues. The viewport rendered the surface
at a 960 px cap and then smoothly upscaled it, which blurred the model on any
maximised or large window; it now renders at native resolution (2048 px cap) and
only smooths when genuinely resampling. STL/OBJ/GLB export could appear to do
nothing when the result was a point cloud, because the reason was only written to
the log pane; export now shows explicit dialogs (a mesh-required warning, a
success confirmation with the full path and byte count, and a failure popup).
A user confirmed on Windows that the textured preview improved and an STL file
was produced. All 22 desktop tests and the frozen self-test pass; CI is green.

**Android 0.1.6** restores the corner coverage minimap (top-down patch plot with
a white position/heading marker) and the per-point camera veil (translucent
coverage tint reprojected onto the live view, strided to about 4,000 dots) into
the merged CoverageMap preview, alongside the tile-grid HUD. A Veil on/off toggle
was added to the options row. The debug APK assembles, all JVM tests and lint
pass, and CI is green. Physical on-device alignment of the veil and minimap is
still pending.

## Windows and Android 0.1.4

The regular Android camera now shades saved surfaces blue and well-covered
surfaces green as you revisit them during the same scan. Scan coverage also
shades areas needing frames amber. Both use depth from the current viewpoint,
reject tiles across depth discontinuities, and update the world map only after
the writer commits frames. The 3D point preview uses OpenGL ES. Settings
exposes the highest ARCore RGB profile, targets up to 30 FPS, and a manual
private GitHub update check. **Send to…** opens the Android Share menu with a
verified scan ZIP. The APK has version code 5 and the same signer as 0.1.3.
Android assembled successfully, all 15 JVM tests passed, and lint reported
zero issues. No Android device was connected. Physical camera alignment,
sustained capture rate, sharing to another app and installation from the
updater still need on-device verification.

The Windows preview keeps geometry and textures on the graphics card. Native
rendering of a textured synthetic mesh and point cloud was checked on AMD
Radeon Graphics. The software renderer remains available when OpenGL fails.
All 22 desktop tests passed. Detailed textures can use up to 96 viewpoints
and an 8192-pixel atlas. Dense fusion can suppress foreground depth that
several independent views contradict. The recovered room GLB was rebuilt
and reopened locally with 582,359 triangles, 202,116 of them photo-textured.
The previous build photo-textured 166,932 of 583,095 triangles using the
same distance and voxel settings. These counts measure texture coverage.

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

## Implemented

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

## Verified locally on Windows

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
  performance telemetry, progress for import/export, signed release packages.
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
