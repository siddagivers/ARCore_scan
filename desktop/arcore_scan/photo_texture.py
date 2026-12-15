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
        # A face is only trustworthy if every corner agrees with the measured depth;
        # corners landing on depth that contradicts their surface mean the photo pixel
        # belongs to another object (occluder/adjacent furniture) that would be ghosted
        # onto this surface. Missing depth (0) passes; the centroid ray test already
        # validated the middle of the face.
        uc = np.rint(fx*corners[:,:,0]/corner_z+cx).astype(int)
        vc = np.rint(fy*corners[:,:,1]/corner_z+cy).astype(int)
        inb = (uc >= 0) & (vc >= 0) & (uc < w) & (vc < h)
        cd = np.zeros(uc.shape, dtype=np.float32)
        cd[inb] = depth[vc[inb],uc[inb]].astype(np.float32)*.001
        tolc = max(.035, 2*settings.voxel) + .022*corner_z
        corner_ok = (~inb) | (cd <= 0) | (np.abs(cd-corner_z) <= tolc)
        px = color_coordinates(frame, fx*corners[:,:,0]/corner_z+cx, fy*corners[:,:,1]/corner_z+cy)
        rw, rh = photo.size
        inside = ((corners[:,:,2] > 0) & (px[:,:,0] >= 0) & (px[:,:,1] >= 0) &
                  (px[:,:,0] <= rw-1) & (px[:,:,1] <= rh-1)).all(axis=1) & corner_ok.all(axis=1)
        ix, px = ix[inside], px[inside]
        # Erode each UV triangle towards its centroid by at least ~1.5 atlas texels
        # so bilinear sampling near an edge cannot read pixels just outside the
        # triangle's footprint in the photo (neighbouring surfaces bleeding across
        # every triangle boundary - the fine-grained patchwork in exports).
        if len(ix):
            cen = px.mean(axis=1, keepdims=True)
            maxe = np.maximum(np.linalg.norm(px[:,1]-px[:,0],axis=1),
                   np.maximum(np.linalg.norm(px[:,2]-px[:,1],axis=1), np.linalg.norm(px[:,0]-px[:,2],axis=1)))
            area2 = np.abs(np.cross(px[:,1]-px[:,0], px[:,2]-px[:,0]))
            ratio = (1.5/max(scale,1e-2))*maxe/np.maximum(area2, 1e-6)
            px = cen + (px-cen)*np.clip(1-ratio, .35, 1.)[:,None,None]
        best[ix] = score[inside]
        pw, ph = max(1, round(rw*scale)), max(1, round(rh*scale))
        ox, oy = (slot%cols)*tw, (slot//cols)*th
        tile = np.asarray(photo.resize((pw,ph), Image.Resampling.LANCZOS))
        atlas[oy:oy+ph+4, ox:ox+pw+4] = np.pad(tile, ((2,2),(2,2),(0,0)), mode='edge')
        uv[ix,:,0] = (ox+2+(px[:,:,0]+.5)*pw/rw)/atlas.shape[1]
        uv[ix,:,1] = 1-(oy+2+(px[:,:,1]+.5)*ph/rh)/atlas.shape[0]
        progress(78 + round(21*(slot+1)/len(chosen)))
    if np.any(best):
        level_seams(atlas, uv, faces, chosen, scale, tw, th, cols)
        mesh.triangle_uvs = o3d.utility.Vector2dVector(uv.reshape(-1,2))
        mesh.textures = [o3d.geometry.Image(atlas)]


def level_seams(atlas, uv, faces, chosen, scale, tw, th, cols):
    """Fit one per-channel gain per photo tile so both sides of every cross-tile
    mesh edge agree in colour. Global exposure matching (above) equalises whole
    photos; this removes the residual hard steps exactly where two different
    frames meet on the surface, which is what reads as 'bad stitching'.
    Median-ratio fits are robust to moving objects and a few bad faces."""
    rows = atlas.shape[0]//th
    H, W = atlas.shape[:2]
    # uv v is stored flipped (1 - y/H) for GL conventions; atlas rows are y.
    cen_uv = uv.mean(axis=1)
    slot = (((1-cen_uv[:,1])*H//th).astype(np.int64)*cols +
            (cen_uv[:,0]*W//tw).astype(np.int64))
    slot[uv[:,0,0] < 0] = -1
    F = len(faces)
    edges = np.vstack((faces[:,[0,1]], faces[:,[1,2]], faces[:,[2,0]]))
    key = np.sort(edges, axis=1)
    order = np.lexsort((key[:,1], key[:,0]))
    adj = (key[order][1:] == key[order][:-1]).all(axis=1)
    fa = order[:-1][adj] % F
    fb = order[1:][adj] % F
    both = (slot[fa] >= 0) & (slot[fb] >= 0) & (slot[fa] != slot[fb])
    fa, fb = fa[both], fb[both]
    if not len(fa):
        return
    ca = np.stack((cen_uv[fa,0]*(W-1), (1-cen_uv[fa,1])*(H-1)), axis=1).astype(int).clip([0,0],[W-1,H-1])
    cb = np.stack((cen_uv[fb,0]*(W-1), (1-cen_uv[fb,1])*(H-1)), axis=1).astype(int).clip([0,0],[W-1,H-1])
    tile_a, tile_b = slot[fa], slot[fb]
    rect_w = np.array([max(1, round(f['rgb_size'][0]*scale)) for f, _ in chosen])
    rect_h = np.array([max(1, round(f['rgb_size'][1]*scale)) for f, _ in chosen])
    sa = atlas[ca[:,1], ca[:,0]].astype(np.float64)
    sb = atlas[cb[:,1], cb[:,0]].astype(np.float64)
    # Global least squares over per-tile log gains: minimise the summed squared
    # log colour differences across every cross-tile edge. Pairwise matching
    # would diverge (A chases B while B chases A); solving the whole graph at
    # once is consistent and needs one 96x96 linear system per channel.
    n = cols * rows
    gains = np.ones((n, 3))
    for ch in range(3):
        keep = (sa[:,ch] > 8) & (sb[:,ch] > 8) & (sa[:,ch] < 254) & (sb[:,ch] < 254)
        if keep.sum() < 20:
            continue
        a_, b_ = tile_a[keep], tile_b[keep]
        d = np.log((sb[keep,ch]+1.)/(sa[keep,ch]+1.))
        med = np.median(d)
        mad = np.median(np.abs(d-med)) * 1.4826
        sel = np.abs(d-med) < max(3*mad, .15)  # drop ghosts/moving objects
        if sel.sum() < 20:
            continue
        a_, b_, d = a_[sel], b_[sel], d[sel]
        M = np.zeros((n, n))
        rhs = np.zeros(n)
        idx = np.arange(len(a_))
        np.add.at(M, (a_, a_), 1.); np.add.at(M, (b_, b_), 1.)
        np.add.at(M, (a_, b_), -1.); np.add.at(M, (b_, a_), -1.)
        # Minimise sum ((L_b - L_a) + d)^2 where d = log(sb/sa): derivative
        # gives Laplacian L with rhs[a] += d, rhs[b] -= d.
        np.add.at(rhs, a_, d); np.add.at(rhs, b_, -d)
        M[np.arange(n), np.arange(n)] += .25  # keep gains near neutral where unconstrained
        try:
            L = np.linalg.solve(M, rhs)
        except np.linalg.LinAlgError:
            continue
        gains[:, ch] = np.clip(np.exp(L), .5, 2.)
    for t in np.flatnonzero((gains != 1.).any(axis=1)):
        ox, oy = (t % cols)*tw, (t//cols)*th
        core = atlas[oy+2:oy+2+rect_h[t], ox+2:ox+2+rect_w[t]]
        if core.size:
            core[...] = np.clip(core*gains[t], 0, 255).astype(np.uint8)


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
