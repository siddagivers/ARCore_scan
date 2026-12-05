import numpy as np
import open3d as o3d

from arcore_scan.surface_view import BACKGROUND, SurfaceView, orbit_axes


def test_filled_surface_uses_nearest_triangle_and_orbits():
    # Red and green triangles overlap completely when viewed along the Z axis.
    vertices = [[-1, -1, 0], [1, -1, 0], [0, 1, 0], [-1, -1, 1], [1, -1, 1], [0, 1, 1]]
    mesh = o3d.geometry.TriangleMesh(o3d.utility.Vector3dVector(vertices),
                                     o3d.utility.Vector3iVector([[0, 1, 2], [3, 4, 5]]))
    mesh.vertex_colors = o3d.utility.Vector3dVector([[1, 0, 0]] * 3 + [[0, 1, 0]] * 3)
    surface = SurfaceView(mesh)
    for angle, channel in [(0, 1), (np.pi, 0)]:
        image = surface.render(80, 80, orbit_axes(angle, 0), np.array([0, 0, .5]), 30, (0, 0))
        assert np.all(image[35:45, 35:45, channel] > 170)
        assert np.all(image[35:45, 35:45, 1-channel] == 0)
        np.testing.assert_array_equal(image[0, 0], BACKGROUND)
