"""Orthographic, two-sided CPU surface preview for the Qt viewport."""
import numpy as np


BACKGROUND = (21, 32, 43)


def orbit_axes(yaw, pitch):
    cy, sy = np.cos(yaw), np.sin(yaw)
    cp, sp = np.cos(pitch), np.sin(pitch)
    return np.array([[cy, 0, -sy], [-sy * sp, cp, -cy * sp], [sy * cp, sp, cy * cp]],
                    dtype=np.float32)


class SurfaceView:
    def __init__(self, mesh):
        import open3d as o3d

        self.triangles = np.asarray(mesh.triangles, dtype=np.uint32)
        vertices = np.asarray(mesh.vertices, dtype=np.float32)
        self.colors = (np.asarray(mesh.vertex_colors, dtype=np.float32) if mesh.has_vertex_colors()
                       else np.full(vertices.shape, 0.75, dtype=np.float32))
        self.bounds = np.array([vertices.min(axis=0), vertices.max(axis=0)])
        self.uv = self.atlas = None
        if mesh.has_triangle_uvs() and len(mesh.textures):
            self.uv = np.asarray(mesh.triangle_uvs, dtype=np.float32).reshape(-1,3,2)
            self.atlas = np.asarray(mesh.textures[0])
        self.scene = o3d.t.geometry.RaycastingScene()
        self.scene.add_triangles(o3d.core.Tensor(vertices), o3d.core.Tensor(self.triangles))

    def render(self, width, height, axes, center, zoom, pan):
        import open3d as o3d

        right, up, back = axes
        x = (np.arange(width, dtype=np.float32) + 0.5 - width / 2 - pan[0]) / zoom
        y = (height / 2 + pan[1] - np.arange(height, dtype=np.float32) - 0.5) / zoom
        # All rays start in front of the nearest corner of the bounding box.
        front = np.where(back > 0, self.bounds[1], self.bounds[0])
        origin = center + (np.dot(front - center, back) + 1.0) * back
        rays = np.empty((height, width, 6), dtype=np.float32)
        rays[:, :, :3] = origin + right * x[None, :, None] + up * y[:, None, None]
        rays[:, :, 3:] = -back
        hits = self.scene.cast_rays(o3d.core.Tensor.from_numpy(rays))
        valid = np.isfinite(hits['t_hit'].numpy())
        image = np.full((height, width, 3), BACKGROUND, dtype=np.uint8)
        ids = hits['primitive_ids'].numpy()[valid]
        faces = self.triangles[ids]
        uv = hits['primitive_uvs'].numpy()[valid]
        colors = self.colors[faces]
        rgb = (colors[:, 0] + uv[:, :1] * (colors[:, 1] - colors[:, 0])
               + uv[:, 1:] * (colors[:, 2] - colors[:, 0]))
        if self.atlas is not None:
            photo = self.uv[ids,0,0] >= 0
            corners = self.uv[ids[photo]]
            bary = uv[photo]
            coords = corners[:,0] + bary[:,:1]*(corners[:,1]-corners[:,0]) + bary[:,1:]*(corners[:,2]-corners[:,0])
            h,w = self.atlas.shape[:2]
            x = np.clip(coords[:,0]*w-.5,0,w-1)
            y = np.clip((1-coords[:,1])*h-.5,0,h-1)
            x0,y0 = x.astype(int),y.astype(int)
            x1,y1 = np.minimum(x0+1,w-1),np.minimum(y0+1,h-1)
            a,b = (x-x0)[:,None],(y-y0)[:,None]
            rgb[photo] = ((1-b)*((1-a)*self.atlas[y0,x0]+a*self.atlas[y0,x1]) +
                          b*((1-a)*self.atlas[y1,x0]+a*self.atlas[y1,x1])) / 255.
        normals = hits['primitive_normals'].numpy()[valid]
        light = 0.8 * back + 0.48 * up - 0.36 * right
        shade = 0.73 + 0.27 * np.abs(normals @ light)
        image[valid] = np.clip(rgb * shade[:, None] * 255, 0, 255).astype(np.uint8)
        return image
