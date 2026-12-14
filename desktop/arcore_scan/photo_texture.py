"""Choose calibrated camera photos for visible mesh triangles and pack their UVs."""
import numpy as np
from PIL import Image

from .geometry import color_coordinates, depth_intrinsics
from .scan import safe_path


def select_views(scan, views, cancelled, limit=48):
    """Cover distinct camera positions and orientations; prefer sharp frames among nearby poses."""
    pool = np.linspace(0,len(views)-1,min(3*limit,len(views)),dtype=int)
    poses = np.stack([views[i][1] for i in pool])
    quality = []
    for i in pool:
        if cancelled():
            raise InterruptedError('Reconstruction cancelled')
        with Image.open(safe_path(scan.root, views[i][0]['rgb'])) as image:
            gray = np.asarray(image.convert('L').resize((160,120)), dtype=np.float32)
        quality.append(np.mean(np.abs(np.diff(gray,axis=1)))+np.mean(np.abs(np.diff(gray,axis=0))))
    quality = np.asarray(quality)
    weight = .7 + .3*quality/max(1., quality.max())
    nearest = np.full(len(pool),np.inf)
    selected = []
    index = int(np.argmax(quality))
    for _ in range(min(limit,len(pool))):
        selected.append(views[pool[index]])
        dist = np.linalg.norm(poses[:,:3,3]-poses[index,:3,3],axis=1)
        forward = 1 - np.clip(poses[:,:3,2] @ poses[index,:3,2],-1,1)
        roll = 1 - np.clip(poses[:,:3,0] @ poses[index,:3,0],-1,1)
        nearest = np.minimum(nearest,dist + np.sqrt(forward) + .2*np.sqrt(roll))
        nearest[index] = 0.
        index = int(np.argmax(weight*nearest))
        if nearest[index] < .025:
            break
    return selected


def bake_photos(mesh, scan, views, settings, progress, cancelled):
    import open3d as o3d

    if not views:
        return
    # Keep atlas memory bounded while sampling viewpoints across the whole scan.
    chosen = select_views(scan, views, cancelled, 96 if settings.detailed_textures else 48)
    side = 8192 if settings.detailed_textures else 4096
    max_w, max_h = np.max([f['rgb_size'] for f, _ in chosen], axis=0)
    cols = max(1, int(np.ceil(np.sqrt(len(chosen)*max_h/max_w))))
    rows = (len(chosen) + cols - 1) // cols
    scale = min(1., (side//cols-4)/max_w, (side//rows-4)/max_h)
    tw, th = round(max_w*scale)+4, round(max_h*scale)+4
    atlas = np.zeros((th*rows, tw*cols, 3), dtype=np.uint8)
    verts = np.asarray(mesh.vertices, dtype=np.float32)
    faces = np.asarray(mesh.triangles, dtype=np.int32)
    centroids = verts[faces].mean(axis=1)
    mesh.compute_triangle_normals()
    normals = np.asarray(mesh.triangle_normals, dtype=np.float32)
    uv = np.full((len(faces), 3, 2), -1., dtype=np.float32)
    best = np.zeros(len(faces), dtype=np.float32)
    scene = o3d.t.geometry.RaycastingScene()
    scene.add_triangles(o3d.core.Tensor(verts), o3d.core.Tensor(faces.astype(np.uint32)))
    # Neighbouring atlas tiles come from different photos whose exposure and
    # white balance differ; without correction this shows up as hard color
    # steps at texture seams. Match every photo's per-channel mean to the
    # first selected view (gains limited so dark frames are not amplified).
    reference = None
    for slot, (frame, pose) in enumerate(chosen):
        if cancelled():
            raise InterruptedError('Reconstruction cancelled')
        raw, dense, _, rgb = scan.load(frame)
        depth = dense if dense is not None else raw
        h, w = depth.shape
        fx, fy, cx, cy = depth_intrinsics(frame)
        rot = pose[:3, :3].astype(np.float32)
        eye = pose[:3, 3].astype(np.float32)
        delta = centroids - eye
        camera = delta @ rot
        z = camera[:, 2]
        safe_z = np.maximum(.01, z)
        u = np.rint(fx*camera[:,0]/safe_z + cx).astype(int)
        v = np.rint(fy*camera[:,1]/safe_z + cy).astype(int)
        valid = (z >= settings.minimum) & (z <= settings.maximum) & (u >= 0) & (v >= 0) & (u < w) & (v < h)
        ix = np.flatnonzero(valid)

        # Compare with both the measured depth and the nearest mesh surface in this view.
        yy, xx = np.indices((h,w), dtype=np.float32)
        directions = np.stack(((xx-cx)/fx, (yy-cy)/fy, np.ones_like(xx)), axis=-1) @ rot.T
        rays = np.empty((h,w,6), dtype=np.float32)
        rays[:,:,:3] = eye; rays[:,:,3:] = directions
        nearest = scene.cast_rays(o3d.core.Tensor.from_numpy(rays))['t_hit'].numpy()
        measured = depth[v[ix],u[ix]].astype(np.float32)*.001
        tolerance = max(.035, 2*settings.voxel) + .022*z[ix]
        ix = ix[(np.abs(measured-z[ix]) <= tolerance) & (np.abs(nearest[v[ix],u[ix]]-z[ix]) <= tolerance)]

        photo = Image.fromarray(rgb)
        # Harmonize exposure/white balance against the reference photo.
        small = np.asarray(photo.convert('RGB').resize((48, 36)), dtype=np.float32).reshape(-1, 3).mean(axis=0)
        if reference is None:
            reference = np.maximum(small, 1.)
        gain = np.clip(reference / np.maximum(small, 1.), .6, 1.6)
        rgb = np.clip(rgb.astype(np.float32) * gain, 0, 255).astype(np.uint8)
        photo = Image.fromarray(rgb)
        gray = np.asarray(photo.convert('L').resize((120,90)), dtype=np.float32)
        detail = np.clip(np.mean(np.abs(np.diff(gray,axis=1))) / 8, .65, 1.4)
        distance = np.maximum(.01, np.linalg.norm(delta[ix], axis=1))
        angle = np.abs(np.einsum('ij,ij->i', normals[ix], delta[ix])) / distance
        score = detail * angle / distance
        better = (angle > .20) & (score > best[ix]*1.18)
        ix, score = ix[better], score[better]
        # Check the whole face is in the image; do not extend a border texel across a triangle.
        corners = (verts[faces[ix]]-eye) @ rot
        corner_z = np.maximum(.01, corners[:,:,2])
        px = color_coordinates(frame, fx*corners[:,:,0]/corner_z+cx, fy*corners[:,:,1]/corner_z+cy)
        rw, rh = photo.size
        inside = ((corners[:,:,2] > 0) & (px[:,:,0] >= 0) & (px[:,:,1] >= 0) &
                  (px[:,:,0] <= rw-1) & (px[:,:,1] <= rh-1)).all(axis=1)
        ix, px = ix[inside], px[inside]
        best[ix] = score[inside]
        pw, ph = max(1, round(rw*scale)), max(1, round(rh*scale))
        ox, oy = (slot%cols)*tw, (slot//cols)*th
        tile = np.asarray(photo.resize((pw,ph), Image.Resampling.LANCZOS))
        atlas[oy:oy+ph+4, ox:ox+pw+4] = np.pad(tile, ((2,2),(2,2),(0,0)), mode='edge')
        uv[ix,:,0] = (ox+2+(px[:,:,0]+.5)*pw/rw)/atlas.shape[1]
        uv[ix,:,1] = 1-(oy+2+(px[:,:,1]+.5)*ph/rh)/atlas.shape[0]
        progress(78 + round(21*(slot+1)/len(chosen)))
    if np.any(best):
        mesh.triangle_uvs = o3d.utility.Vector2dVector(uv.reshape(-1,2))
        mesh.textures = [o3d.geometry.Image(atlas)]


def export_photos(mesh, path):
    import trimesh
    from trimesh.visual.material import PBRMaterial

    tri = np.asarray(mesh.triangles)
    xyz = np.asarray(mesh.vertices)
    uv = np.asarray(mesh.triangle_uvs).reshape(-1,3,2)
    marked = uv[:,0,0] >= 0
    image = Image.fromarray(np.asarray(mesh.textures[0]))
    colors = np.asarray(mesh.vertex_colors)
    # A vertex on a seam may have different UVs on its two incident faces.
    pairs = np.column_stack((tri[marked].ravel(), uv[marked].reshape(-1,2)))
    unique, ix = np.unique(pairs, axis=0, return_inverse=True)
    vertex_ids = unique[:,0].astype(int)
    textured_faces = ix.reshape(-1,3)
    if path.suffix.lower() == '.obj':
        # Keep companion paths portable even when the chosen filename contains spaces.
        png = path.with_suffix('.png'); mtl = path.with_suffix('.mtl')
        image.save(png)
        mtl.write_text('newmtl Photo\nKd 1 1 1\nmap_Kd '+png.name+'\nnewmtl Fused\nKd 1 1 1\n',encoding='utf-8')
        with path.open('w', encoding='utf-8') as out:
            out.write('mtllib '+mtl.name+'\n')
            np.savetxt(out,np.column_stack((xyz,colors)),fmt='v %.7g %.7g %.7g %.5f %.5f %.5f')
            np.savetxt(out,unique[:,1:],fmt='vt %.8f %.8f')
            out.write('usemtl Photo\n')
            np.savetxt(out,np.stack((tri[marked]+1,textured_faces+1),axis=2).reshape(-1,6),fmt='f %d/%d %d/%d %d/%d')
            if (~marked).any():
                out.write('usemtl Fused\n')
                np.savetxt(out,tri[~marked]+1,fmt='f %d %d %d')
        return
    material = PBRMaterial(baseColorTexture=image, metallicFactor=0, roughnessFactor=1, doubleSided=True)
    visual = trimesh.visual.TextureVisuals(uv=unique[:,1:], material=material)
    scene = trimesh.Scene()
    scene.add_geometry(trimesh.Trimesh(xyz[vertex_ids], textured_faces, visual=visual, process=False),geom_name='Photographed')
    if (~marked).any():
        ids, indices = np.unique(tri[~marked].ravel(), return_inverse=True)
        scene.add_geometry(trimesh.Trimesh(xyz[ids], indices.reshape(-1,3),
                           vertex_colors=np.rint(colors[ids]*255).astype('uint8'),process=False), geom_name='Fused colors')
    scene.export(str(path))
