# ARCore_scan

This single `main` branch contains the full Windows and Android feature set
(currently desktop 0.1.8 and Android 0.1.7; the earlier `windows-android/0.1.x`
branches were merged in and removed). Windows can import recordings from Android
0.1.1 through 0.1.7. The desktop also reads 0.1.0 scans. On the phone, **Saved**
counts committed RGB/pose frames. **Raw** and **Dense** count frames containing
each depth image. If they stay at zero, aim at a well-lit textured object about a
metre away and move sideways slowly. The per-stream wait counts also appear in
exported metadata after Stop.

Offline room/object scanning with a Kotlin ARCore recorder and a Python
PySide6/Open3D reconstruction application for Windows and Linux. CPU processing
works without CUDA, external sensors or a cloud service.

**MVP: compiled Android debug APK; Windows/Linux synthetic reconstruction and
frozen-package self-tests pass. A recovered phone scan was imported and
reconstructed on Windows. Physical scale, color alignment, NAS hardware and
manual Debian 13 GUI checks still require acceptance testing.**
See [DEVELOPMENT_STATUS.md](DEVELOPMENT_STATUS.md) for precise
verification and remaining features.

## Record → transfer → reconstruct

1. Install the debug APK on an ARCore Depth-capable Android phone (Android 8+).
   Google Play Services for AR must already be installed for offline use.
2. Grant camera access, choose capture rate, tap **Start**, and move slowly across
   a textured scene. In the normal **Camera** view, blue shading marks surfaces
   in saved frames. Green marks surfaces seen from two saved viewpoints at least
   10 cm apart with confident raw depth. Move sideways to improve blue areas.
   **Scan coverage** also shades visible areas needing frames amber. Both views
   check the current depth, so revisiting a surface brings its color back during
   the same scan. Missing depth stays clear. The overlay estimates coverage at
   0.2–5 m and remembers up to 60,000 patches of 12 cm. Camera tracking must be
   active. Starting a new scan or switching camera configurations resets the map.
    A **corner minimap** additionally plots every saved patch top-down: green for
    multi-view, orange for single-view, red for unseen, with a white dot and line
    showing the phone's position and heading. The **Veil** button (options row)
    toggles a finer per-point coverage tint reprojected straight onto the camera
    image; it sits alongside the tile grid and can be switched off if busy.
3. Use **Pause** to pause/resume, then **Stop** and wait for saving.
4. Tap **Export**, select a stored scan and save its ZIP. Keep the recorder
   open until **Verified** appears before copying the file to another device.
   To send a finished scan directly, tap **Send to…**, select the scan, then
   choose a receiving app from the Android Share menu.
5. On the PC, launch `arcore-scan`, import the directory or ZIP, inspect frame
   images and trajectory, select raw/dense depth and reconstruction parameters.
6. Click **Reconstruct** to see a colored surface model. Dense depth and **Build
   surface mesh (TSDF)** are selected by default when dense data is present.
   Drag to orbit, use the wheel to zoom, or select **Fit view**. **Show camera
   path** overlays the recorded trajectory. Clear the mesh checkbox for a point
   cloud. **Use camera photos for texture** selects camera views and
   projects the recorded RGB photos onto visible, depth-consistent triangles.
   Unmatched triangles retain their fused vertex colors. The preview reports
   the mapped triangle percentage. GLB embeds the photo atlas. For OBJ, keep
   the OBJ, MTL and PNG together. PLY stores vertex colors and STL stores the
   surface geometry. Point clouds export as PLY. Windows uses the graphics
   driver to orbit meshes and point clouds. **Detailed textures** allows up to
   96 source photos and an 8192-pixel atlas. Turn it off for a smaller output.
   **Reject conflicting dense depth** removes apparent foreground surfaces
   when multiple nearby viewpoints saw open space there.

Scans remain in app-specific external storage under
`Android/data/io.arcorescan/files/scans/`. Uninstalling the app can remove them:
export scans before uninstalling. A four-frame queue drops captures if disk
storage cannot keep up. A missing depth image is recorded as unavailable. Each
saved frame contains a tracked pose and a camera image. Reconstruction uses the
frames that contain the selected depth source.

## Android settings and ZIP verification

Open **Settings** between recordings. **Rear camera and resolution** lists the
camera ID, recorded RGB resolution, preview resolution and camera rate reported
by ARCore. **Automatic** uses the device default. The recorder checks Depth
support when applying a profile. Depth resolution is supplied by ARCore and
appears in each frame's metadata. **Saved frames per second** sets the recording
target to 3, 5, 10, 15 or 30 FPS, subject to tracking, image availability and
storage speed. **Select highest RGB** picks the largest ARCore rear-camera RGB
stream in the list. Tap **Save** to apply it. The recorder displays the acquired
RGB and depth dimensions during recording. A 12 MP camera or RAW video mode
in another app does not guarantee a 12 MP ARCore recording stream.

**Settings → Check for app update** queries GitHub releases, including these
Windows/Android prereleases. For the private repository, use a fine-grained
GitHub token restricted to this repository with Contents read permission. The
token stays in memory during the operation. The app verifies the asset size,
SHA-256, package identity, version code and installed signer before opening
the Android installation confirmation. Android may ask you to allow installs
from this app. Offline recording works without GitHub access.

**Scan name prefix** changes the local directory and suggested ZIP name, for
example `Kitchen_20261205_085519_826.zip`. **ZIP destination** defaults to the
system file picker. Choose a default folder to reuse it, including a writable
folder exposed by an installed NAS provider. Each export still offers a filename
and **Save elsewhere**. Local originals stay in the app's scans directory.

After closing the ZIP, the recorder reopens the destination and checks every
byte against the size and SHA-256 calculated during the write. **Settings →
Last export details** shows the result and selectable checksum. If a copy on
Windows fails to open, compare the SHA-256 shown there with
`Get-FileHash -LiteralPath 'C:\Users\you\Downloads\scan.zip'`. A mismatch
after a verified export identifies a changed or incomplete copy. If the phone
reports an incomplete or unverifiable ZIP, export the stored scan again to a
local folder and wait for verification.

## Desktop setup

Use **Python 3.11 or 3.12** (64-bit), preferably 3.12. Open3D is deliberately pinned
to **0.19.0**: 0.20.0 reproduces the empty-TSDF regression tracked in
[Open3D issue 7592](https://github.com/isl-org/Open3D/issues/7592). Do not upgrade it
without passing the mesh integration test.

```shell
python -m venv .venv
# Windows: .venv\Scripts\activate
# Linux: source .venv/bin/activate
python -m pip install -e ".[test,nas,package]"
arcore-scan
```

For locked dependencies with uv: `uv sync --frozen --extra test --extra nas --extra
package`, then `uv run arcore-scan`. The committed lockfile resolves Windows/Linux
dependencies for Python 3.11–3.12.

For Linux Qt/Open3D, install the distribution's OpenGL/EGL and Qt XCB runtime
libraries. On Debian/Ubuntu the initial set is `libegl1 libgl1 libxkbcommon0
libxcb-cursor0`. A CPU-rendered Qt viewport avoids dependence on Open3D's GUI
renderer. Automated Linux execution is verified on Ubuntu 22.04 in GitHub CI;
manual Debian 13 interactive operation is not claimed.

```shell
arcore-scan-cli synthetic scans/synthetic-plane
arcore-scan-cli validate scans/synthetic-plane
arcore-scan-cli reconstruct scans/synthetic-plane cloud.ply
arcore-scan-cli reconstruct scans/synthetic-plane model.glb --mesh --source dense
python -m pytest -q
```

Synthetic scans are labeled and are never substituted for phone data. Recovery
of an interrupted scan is explicit in the CLI (`validate SCAN --recover`) and
reported by the GUI. Local ICP is optional and disabled by default; it permits
small corrections only and does not provide loop closure or multi-scan alignment.

## Android build

Install JDK 17, Android SDK platform 35 and build-tools 35.0.0. Set `ANDROID_HOME`
or create `android/local.properties` with `sdk.dir=...`.

```shell
cd android
# Windows: gradlew.bat
./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. This is a debug-signed
development build, not a Play Store release. No emulator can establish physical
Depth API compatibility or replace testing on the target Xiaomi 15 Ultra.

## Data integrity and geometry

[SCAN_FORMAT.md](docs/SCAN_FORMAT.md) documents the shared schema, source bytes,
timestamp rules, calibration, original CPU YUV storage and crash recovery.
The recorder preserves raw/dense unsigned 16-bit millimetres, uint8 confidence,
each source timestamp, ARCore camera-to-world poses and per-frame calibration.
Image resources close immediately after copying. File I/O, JPEG encoding and ZIP
export run outside the camera rendering thread.

The desktop uses `T_world_cv = T_world_arcore @ diag(1,-1,-1,1)` and its inverse
for TSDF integration. Depth intrinsics come from texture calibration. RGB alignment
uses the recorded `transformCoordinates2d` mapping, rather than resizing the CPU
image. Reprojected raw-depth source timestamps are integrated once. Dense depth
does not have a confidence map, so its coverage is not masked by sparse raw
confidence. Full hardware alignment/scale acceptance tests remain necessary.

## NAS and packaging

An optional encrypted SMB transfer command uploads a file without retaining its
password. Export the scan ZIP first; no live NAS test has been performed.

```shell
arcore-scan-cli upload Scan.zip nas-host scans --folder incoming --username scanner
```

The destination must already exist. Existing files are never overwritten. Uploads
use unique partial files and rename on completion; interruption resumes are not
implemented. Android direct SMB/Keystore settings remain future work; use its
file picker with an installed NAS provider in the meantime.

```shell
python packaging/build_desktop.py
# Windows:
dist\ARCoreScan\ARCoreScan.exe --self-test
# Linux:
dist/ARCoreScan/ARCoreScan --self-test
```

Distribute the **entire** `dist/ARCoreScan` folder, not only the executable. CI builds
Windows/Linux packages and the debug APK; passing CI/device tests must be observed,
not assumed. No release signing keys or NAS credentials belong in this repository.
