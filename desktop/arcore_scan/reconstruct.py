from dataclasses import dataclass
from pathlib import Path
import numpy as np
from .geometry import project, aligned_rgb, depth_intrinsics, world_to_camera, camera_to_world

@dataclass
class Settings:
    source: str = 'raw'
    confidence: int = 128
    minimum: float = .2
    maximum: float = 5.
    voxel: float = .02
    truncation: float = .06
    step: int = 2
    outliers: bool = False
    refine: bool = False
    photo_textures: bool = False
    consistent_depth: bool = False
    detailed_textures: bool = False
    denoise: bool = False
    def validate(self):
        if self.source not in ('raw','dense') or not 0 <= self.confidence <= 255 or not 0 < self.minimum < self.maximum or not 0 < self.voxel < self.truncation or self.step < 1:
            raise ValueError('Invalid reconstruction parameters')

def reconstruct(scan, settings, mesh=False, progress=lambda value: None, cancelled=lambda: False):
    import open3d as o3d
    settings.validate()
    scan.validate()
    cloud = o3d.geometry.PointCloud()
    volume = o3d.pipelines.integration.ScalableTSDFVolume(voxel_length=settings.voxel, sdf_trunc=settings.truncation, color_type=o3d.pipelines.integration.TSDFVolumeColorType.RGB8, depth_sampling_stride=1)
    integrated = set()
    photo_views = []
    bake = mesh and settings.photo_textures
    consistency = None
    if mesh and settings.consistent_depth and settings.source == 'dense':
        from .depth_consistency import DepthConsistency
        consistency = DepthConsistency(scan)
    previous_cloud = None
    for i, f in enumerate(scan.frames):
        if cancelled():
            raise InterruptedError('Reconstruction cancelled')
        # Older scans used the raw timestamp as the gate for both sources.
        stamp = f['raw_timestamp_ns']
        if scan.partial:
            stamp = f[settings.source + '_timestamp_ns']
        if stamp is None or stamp in integrated:
            continue
        if settings.source == 'raw' and settings.confidence > 0 and f['confidence'] is None:
            continue
        integrated.add(stamp)
        raw, dense, confidence, rgb = scan.load(f)
        depth = raw if settings.source == 'raw' else dense
        # Raw confidence only describes raw pixels. Dense mode has no dense confidence;
        # applying sparse raw confidence to it would silently erase dense coverage.
        quality = confidence if settings.source == 'raw' else None
        if quality is None:
            # Only used when confidence filtering is disabled or dense depth is selected.
            quality = np.zeros(depth.shape, dtype=np.uint8)
        threshold = settings.confidence if settings.source == 'raw' else 0
        points, colors = project(f, depth, quality, rgb, settings.minimum, settings.maximum, threshold, settings.step)
        part = o3d.geometry.PointCloud()
        part.points = o3d.utility.Vector3dVector(points)
        part.colors = o3d.utility.Vector3dVector(colors)
        correction = np.eye(4)
        if settings.refine and previous_cloud is not None:
            correction = refine_alignment(part, previous_cloud, settings.voxel)
            part.transform(correction)
        if settings.refine:
            previous_cloud = part.voxel_down_sample(settings.voxel)
        if mesh:
            if bake:
                photo_views.append((f, correction @ camera_to_world(f)))
            aligned, valid = aligned_rgb(f, rgb)
            filtered = depth.copy()
            filtered[(quality < threshold) | ~valid | (depth < settings.minimum*1000) | (depth > settings.maximum*1000)] = 0
            if consistency is not None:
                filtered = consistency.filter(i, filtered)
            color = o3d.geometry.Image(aligned)
            d = o3d.geometry.Image(np.ascontiguousarray(filtered))
            rgbd = o3d.geometry.RGBDImage.create_from_color_and_depth(color, d, depth_scale=1000., depth_trunc=settings.maximum, convert_rgb_to_intensity=False)
            w, h = f['depth_size']
            intrinsic = o3d.camera.PinholeCameraIntrinsic(w,h,*depth_intrinsics(f))
            volume.integrate(rgbd, intrinsic, world_to_camera(f) @ np.linalg.inv(correction))
        else:
            cloud += part
            # Bound intermediate memory while retaining original measurements on disk.
            if len(cloud.points) > 2_000_000:
                cloud = cloud.voxel_down_sample(settings.voxel)
        progress(round((77 if bake else 99)*(i+1)/len(scan.frames)))
    if not integrated:
        if settings.source == 'raw' and settings.confidence and any(f['raw'] for f in scan.frames):
            raise ValueError('Raw depth is missing confidence. Set raw confidence to 0 or use dense depth.')
        raise ValueError(f'No {settings.source} depth was recorded. Inspect other streams in the frame viewer.')
    if mesh:
        result = volume.extract_triangle_mesh()
        if settings.denoise and len(result.vertices):
            # Taubin smoothing: suppresses TSDF voxel-grid staircasing and scan
            # noise while preserving sharp edges and overall scale (unlike plain
            # Laplacian smoothing it does not shrink the model).
            smoothed = result
            for _ in range(2):
                smoothed = smoothed.filter_smooth_taubin(number_of_iterations=10, lambda_filter=0.5, mu=-0.53)
            if len(smoothed.triangles) == len(result.triangles):
                result = smoothed
        if not len(result.triangles):
            raise ValueError('No surface reconstructed; try dense depth or a larger voxel size')
        result.compute_vertex_normals()
        if bake:
            from .photo_texture import bake_photos
            bake_photos(result, scan, photo_views, settings, progress, cancelled)
        progress(100)
        return result
    if not len(cloud.points):
        raise ValueError('No valid depth samples within the current distance and confidence settings.')
    cloud = cloud.voxel_down_sample(settings.voxel)
    if settings.outliers and len(cloud.points) > 20:
        cloud, _ = cloud.remove_statistical_outlier(nb_neighbors=20, std_ratio=2.)
    progress(100)
    return cloud

def refine_alignment(source, target, voxel):
    """Small point-to-point ICP correction, initialized by ARCore world poses.

    Conservative gates reject low overlap and large jumps. This is local alignment,
    not loop closure; sparse/planar scenes can still be underconstrained.
    """
    import open3d as o3d
    a=source.voxel_down_sample(voxel); b=target.voxel_down_sample(voxel)
    if min(len(a.points),len(b.points)) < 50: return np.eye(4)
    result=o3d.pipelines.registration.registration_icp(a,b,max(.03,voxel*3),np.eye(4),o3d.pipelines.registration.TransformationEstimationPointToPoint(),o3d.pipelines.registration.ICPConvergenceCriteria(max_iteration=30))
    t=result.transformation
    angle=np.arccos(np.clip((np.trace(t[:3,:3])-1)/2,-1,1))
    if result.fitness < .5 or result.inlier_rmse > max(.02,voxel*2) or np.linalg.norm(t[:3,3]) > .15 or angle > np.deg2rad(10):
        return np.eye(4)
    return t

def trajectory(scan):
    import open3d as o3d
    points = [camera_to_world(f)[:3,3] for f in scan.frames]
    lines = [[i,i+1] for i in range(len(points)-1)]
    return o3d.geometry.LineSet(o3d.utility.Vector3dVector(points), o3d.utility.Vector2iVector(lines))

def export(result, destination):
    import open3d as o3d
    path = Path(destination)
    suffix = path.suffix.lower()
    is_mesh = isinstance(result, o3d.geometry.TriangleMesh)
    if not is_mesh:
        if suffix != '.ply':
            raise ValueError('Point clouds export as PLY; reconstruct a mesh for STL, OBJ or GLB')
        ok = o3d.io.write_point_cloud(str(path), result)
    elif suffix in ('.glb','.obj') and result.has_triangle_uvs() and len(result.textures):
        from .photo_texture import export_photos
        export_photos(result, path)
        ok = path.is_file()
    elif suffix == '.glb':
        import trimesh
        colors = (np.asarray(result.vertex_colors)*255).astype(np.uint8) if result.has_vertex_colors() else None
        trimesh.Trimesh(vertices=np.asarray(result.vertices), faces=np.asarray(result.triangles), vertex_colors=colors, process=False).export(str(path))
        ok = path.is_file()
    elif suffix in ('.ply','.stl','.obj'):
        result.compute_vertex_normals()
        ok = o3d.io.write_triangle_mesh(str(path), result)
    else:
        raise ValueError('Supported exports: PLY, STL, OBJ, GLB')
    if not ok:
        raise OSError('Export failed')
