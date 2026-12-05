"""Discard foreground depth contradicted by several distinct nearby camera positions."""
from functools import lru_cache

import numpy as np

from .geometry import camera_to_world, depth_intrinsics


class DepthConsistency:
    def __init__(self, scan):
        self.frames = scan.frames
        self.poses = np.stack([camera_to_world(f) for f in self.frames]).astype(np.float32)
        self.depth = lru_cache(maxsize=12)(lambda i: scan.load_plane(self.frames[i], 'dense'))

    def neighbors(self, i):
        pose = self.poses[i]
        selected = []
        stamps = {self.frames[i]['dense_timestamp_ns']}
        # Compare temporally nearby views first to limit drift and moving objects.
        for offset in range(1, 41):
            for j in (i-offset, i+offset):
                if not 0 <= j < len(self.frames):
                    continue
                stamp = self.frames[j]['dense_timestamp_ns']
                if stamp is None or stamp in stamps:
                    continue
                other = self.poses[j]
                baseline = np.linalg.norm(other[:3, 3] - pose[:3, 3])
                if not .07 <= baseline <= 1 or pose[:3, 2] @ other[:3, 2] < .75:
                    continue
                if any(np.linalg.norm(other[:3, 3] - self.poses[k, :3, 3]) < .07 for k in selected):
                    continue
                selected.append(j)
                stamps.add(stamp)
                if len(selected) == 6:
                    return selected
        return selected

    def filter(self, i, depth):
        neighbors = self.neighbors(i)
        if len(neighbors) < 3:
            return depth
        v, u = np.nonzero(depth)
        z = depth[v, u].astype(np.float32) * .001
        fx, fy, cx, cy = depth_intrinsics(self.frames[i])
        xyz = np.column_stack(((u-cx)*z/fx, (v-cy)*z/fy, z)).astype(np.float32)
        pose = self.poses[i]
        world = xyz @ pose[:3, :3].T + pose[:3, 3]
        free = np.zeros(len(z), np.uint8)
        support = np.zeros_like(free)
        for j in neighbors:
            other = self.poses[j]
            camera = (world - other[:3, 3]) @ other[:3, :3]
            fx, fy, cx, cy = depth_intrinsics(self.frames[j])
            expected = camera[:, 2]
            reference = self.depth(j)
            h, w = reference.shape
            x = np.rint(fx*camera[:, 0]/np.maximum(.01, expected) + cx).astype(int)
            y = np.rint(fy*camera[:, 1]/np.maximum(.01, expected) + cy).astype(int)
            ix = np.flatnonzero((expected > .1) & (x >= 0) & (x < w) & (y >= 0) & (y < h))
            measured = reference[y[ix], x[ix]].astype(np.float32)*.001
            tolerance = .05 + .025*expected[ix]
            delta = measured - expected[ix]
            free[ix] += delta > tolerance
            support[ix] += (measured > 0) & (np.abs(delta) <= tolerance)
        rejected = (free >= 3) & (free >= 2*support + 2)
        result = depth.copy()
        result[v[rejected], u[rejected]] = 0
        return result
