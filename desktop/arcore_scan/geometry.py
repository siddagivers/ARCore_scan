"""World remains ARCore right-handed, Y up. Camera CV basis is X right/Y down/Z forward."""
import numpy as np

CAMERA_CV_TO_AR = np.diag([1., -1., -1., 1.])

def camera_to_world(frame):
    # ARCore Pose.toMatrix returns column-major; never reshape in C order.
    return np.asarray(frame["pose_arcore_column_major"], dtype=np.float64).reshape(4, 4, order="F") @ CAMERA_CV_TO_AR

def world_to_camera(frame):
    return np.linalg.inv(camera_to_world(frame))

def depth_intrinsics(frame):
    k = frame["texture_intrinsics"]
    w, h = frame["depth_size"]
    sx, sy = w / k["width"], h / k["height"]
    return k["fx"] * sx, k["fy"] * sy, k["cx"] * sx, k["cy"] * sy

def color_coordinates(frame, u, v):
    """Affine mapping of texture-normalized corners captured by transformCoordinates2d.

    Stored corners are (0,0), (1,0), (0,1). Depth follows texture orientation,
    independent of display rotation and CPU image crop/aspect ratio.
    """
    p0, px, py = np.asarray(frame["texture_to_image_pixels"], dtype=float)
    w, h = frame["depth_size"]
    return p0 + (u / w)[..., None] * (px - p0) + (v / h)[..., None] * (py - p0)

def aligned_rgb(frame, rgb):
    w, h = frame["depth_size"]
    v, u = np.indices((h, w))
    uv = color_coordinates(frame, u, v)
    x, y = np.rint(uv[..., 0]).astype(int), np.rint(uv[..., 1]).astype(int)
    valid = (x >= 0) & (x < rgb.shape[1]) & (y >= 0) & (y < rgb.shape[0])
    colors = rgb[np.clip(y, 0, rgb.shape[0]-1), np.clip(x, 0, rgb.shape[1]-1)].copy()
    colors[~valid] = 0
    return np.ascontiguousarray(colors), valid

def project(frame, depth, confidence, rgb, minimum=.2, maximum=5., threshold=128, step=1):
    colors, in_image = aligned_rgb(frame, rgb)
    z = depth.astype(np.float64) / 1000.
    v, u = np.indices(z.shape)
    valid = (z >= minimum) & (z <= maximum) & (confidence >= threshold) & in_image
    valid &= (u % step == 0) & (v % step == 0)
    fx, fy, cx, cy = depth_intrinsics(frame)
    points = np.column_stack(((u[valid]-cx)*z[valid]/fx, (v[valid]-cy)*z[valid]/fy, z[valid]))
    t = camera_to_world(frame)
    return points @ t[:3, :3].T + t[:3, 3], colors[valid] / 255.
