import numpy as np
import open3d as o3d
import trimesh
from PIL import Image
from arcore_scan.geometry import camera_to_world
from arcore_scan.photo_texture import bake_photos
from arcore_scan.reconstruct import Settings, export
from arcore_scan.scan import Scan
from arcore_scan.surface_view import SurfaceView, orbit_axes
from arcore_scan.synthetic import create


def test_photo_mapping_orientation_occlusion_and_export(tmp_path):
    scan = Scan(create(tmp_path/'scan', count=1))
    frame = scan.frames[0]
    rgb = np.zeros((60,80,3), dtype=np.uint8)
    rgb[:30,:,0] = 250
    rgb[30:,:,2] = 250
    Image.fromarray(rgb).save(scan.root/frame['rgb'])
    front = np.array([[-.7,-.6,-2],[.7,-.6,-2],[.7,.6,-2],[-.7,.6,-2]])
    verts = np.vstack([front, front+[0,0,-1]])
    faces = [[0,1,2],[0,2,3],[4,5,6],[4,6,7]]
    mesh = o3d.geometry.TriangleMesh(o3d.utility.Vector3dVector(verts),o3d.utility.Vector3iVector(faces))
    mesh.vertex_colors = o3d.utility.Vector3dVector(np.full_like(verts,.5))
    bake_photos(mesh,scan,[(frame,camera_to_world(frame))],Settings(),lambda _:None,lambda:False)
    uv = np.asarray(mesh.triangle_uvs).reshape(-1,3,2)
    assert (uv[:2]>=0).all() and (uv[2:]<0).all()
    view = SurfaceView(mesh).render(100,100,orbit_axes(0,0),np.array([0,0,-2.]),50,(0,0))
    assert view[36,50,0]>200 and view[64,50,2]>200
    model = tmp_path/'plane.glb'
    export(mesh,model)
    scene = trimesh.load_scene(model,process=False)
    assert sum(len(g.faces) for g in scene.geometry.values())==4
    assert any(g.visual.kind=='texture' and g.visual.material.baseColorTexture is not None for g in scene.geometry.values())
    export(mesh,tmp_path/'plane.obj')
    assert (tmp_path/'plane.png').is_file() and 'map_Kd plane.png' in (tmp_path/'plane.mtl').read_text()
