# Sources and third-party components

Implementation references Google's Apache-2.0 ARCore Android samples at commit
`204ddfd1715eb0cb775bf7528c9aee9d93cd4d4a`:

- https://github.com/google-ar/arcore-android-sdk/tree/204ddfd1715eb0cb775bf7528c9aee9d93cd4d4a/samples/raw_depth_java
- https://github.com/google-ar/arcore-android-sdk/tree/204ddfd1715eb0cb775bf7528c9aee9d93cd4d4a/samples/hello_ar_kotlin

Texture calibration scaling and RGB alignment follow `PointCloudHelper.java`;
session lifecycle and OES preview follow HelloAR's documented APIs. Application
code is written for this project; Google sample source is not bundled. Gradle
wrapper scripts/JAR, when generated, are Apache-2.0 Gradle components.

ARCore is subject to Google's SDK terms. Desktop dependencies retain their own
licenses (PySide6 LGPLv3/GPLv3/commercial, Open3D MIT, NumPy BSD, Pillow HPND,
trimesh MIT, jsonschema MIT, smbprotocol MIT). Review distribution obligations
before making signed/public production packages.

Official references:
- https://developers.google.com/ar/develop/java/depth/raw-depth
- https://developers.google.com/ar/reference/java/com/google/ar/core/Frame
- https://www.open3d.org/docs/release/tutorial/pipelines/rgbd_integration.html
