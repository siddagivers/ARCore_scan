# Scan formats arcore-scan/1 and arcore-scan/2

Recorder 0.1.1 writes version 2. Each tracked frame with an available CPU
camera image retains RGB, pose and calibration. All acquisitions belong to
one ARCore Frame before the next Session.update(). The original sensor times,
ARCore frame timestamp and Android camera timestamp are stored independently.
The reader uses same-frame acquisition to associate the images. It does not
assume that clocks for different products have identical numeric timestamps.

Version 2 has explicit null path/timestamp pairs for unavailable raw depth,
dense depth and confidence. Depth dimensions are null when no grid arrived.
The manifest commits only after every present payload is written. RGB-only
frames can be inspected on desktop. Reconstruction needs the selected depth
source and deduplicates that source's timestamps. Raw confidence filtering
requires an available confidence image unless the user sets the threshold to 0.
The executable v2 schema is `desktop/arcore_scan/frame-v2.schema.json`.
The original v1 contract follows below and remains supported for import.

Each directory contains `metadata.json`, an append-only `frames.jsonl`, and one
subdirectory per frame. The executable frame schema is
`desktop/arcore_scan/frame.schema.json`. Android records every required field.

```
Scan_20261204_220000_000/
  metadata.json
  frames.jsonl
  000000/
    rgb.yuv
    rgb.jpg
    raw.bin
    dense.bin
    confidence.bin
```

* `raw.bin`, `dense.bin`: row-major, tightly packed **unsigned little-endian uint16
  millimetres**, no header, no compression. Zero means unavailable. These are
  axial Z distances, not radial range; preserve all 16 bits.
* `confidence.bin`: tightly packed unsigned uint8 0–255. This is **raw** confidence;
  dense depth has no corresponding confidence product. Dense reconstruction does
  not mask dense pixels using raw confidence.
* `rgb.yuv`: original `YUV_420_888` samples copied losslessly into planar I420,
  Y then U then V. Chroma width/height are ceil(width/2), ceil(height/2).
  Android row padding and interleaving are removed; sensor sample values are not
  converted. The JPEG is only a quality-95 derivative, in CPU-image orientation.
* No EXIF rotation is applied. `display_rotation` is Android Surface rotation
  (0,1,2,3); it is for UI, not calibration or reconstruction.
* Timestamps are integer nanoseconds from ARCore/Android's monotonic clock, not
  UTC. Store each source independently. RGB must match the frame/pose timestamp,
  and raw/confidence timestamps must match. Dense timestamps remain independent.
* `raw_depth_new` compares the raw source timestamp to the last committed source
  timestamp. Reprojected measurements are retained in storage but reconstruction
  integrates each raw timestamp once. Dense reconstruction uses this same fresh
  frame gate to avoid overweighting correlated depth. Missing products or tracking
  loss skip a capture, rather than inventing measurements.

## Coordinates and calibration

World coordinates remain ARCore right-handed, metres, gravity Y up. Camera ARCore
coordinates have X right, Y up, forward negative Z. CV camera coordinates have X
right, Y down, forward positive Z.

`pose_arcore_column_major` is the 16-element `Camera.pose.toMatrix()` array:

```python
T_world_ar_camera = np.array(values).reshape(4, 4, order='F')
C = np.diag([1, -1, -1, 1])
T_world_cv_camera = T_world_ar_camera @ C
extrinsic_for_open3d = np.linalg.inv(T_world_cv_camera)
```

Multiplication uses column vectors. `translation_m` is in world metres;
`quaternion_xyzw` is the ARCore camera-to-world quaternion, X,Y,Z,W.

Following Google's `raw_depth_java/PointCloudHelper.java`, scale the **texture**
intrinsics to depth width and height independently. Depth pixels follow the
texture field of view, which may crop the CPU camera image. For depth pixel (u,v):

```
z = uint16_depth / 1000
x = (u - cx_depth) * z / fx_depth
y = (v - cy_depth) * z / fy_depth
```

Do not resize the CPU RGB image to align colors. For every recorded frame, the
recorder calls `Frame.transformCoordinates2d(TEXTURE_NORMALIZED, ...,
IMAGE_PIXELS, ...)` for (0,0), (1,0), (0,1). The three output corners define the
affine `texture_to_image_pixels` mapping used by the desktop. Pixel sampling uses
(u/depth_width,v/depth_height), consistent with Google's raw-depth sample. Depth
intrinsics and RGB alignment do not depend on the portrait/landscape display.
Both image and texture calibration are retained for reprocessing.

## Durability and recovery

The writer has a four-frame bounded queue. Payload files are flushed and synced
before their single manifest line is appended, flushed and synced. Frame counts
refer to committed entries. `complete=false` indicates a running or interrupted
session. Export retains that state. Recovery reads committed lines and, only in
explicit recovery mode, ignores a truncated final JSON line. Orphan payloads are
not integrated. Completion metadata is replaced after the queue drains.

ZIP export streams files and uses Java ZIP64 support automatically for large
entries/archives. Desktop import refuses traversal, links, duplicate paths and
archives exceeding a configurable uncompressed limit (default 100 GiB). No files
from the original scan are modified during reconstruction. There are no NAS
credentials in the format.
