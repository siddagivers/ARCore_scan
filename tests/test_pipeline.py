import json
import zipfile
import numpy as np
import pytest
from arcore_scan.synthetic import create
from arcore_scan.scan import Scan, extract_scan, safe_path
from arcore_scan.geometry import camera_to_world, world_to_camera, project, color_coordinates
from arcore_scan.reconstruct import Settings, reconstruct, export

@pytest.fixture
def scan(tmp_path):
    return Scan(create(tmp_path/'scan'))

def test_coordinate_basis_and_column_major(scan):
    f=scan.frames[0]; t=camera_to_world(f)
    np.testing.assert_allclose(t[:3,3],[-.15,0,0])
    np.testing.assert_allclose(t@np.array([0,1,2,1]),[-.15,-1,-2,1])
    np.testing.assert_allclose(world_to_camera(f)@t,np.eye(4))
    # Nontrivial 90-degree rotation catches a transposed matrix.
    ar=np.array([[0,0,1,1],[0,1,0,2],[-1,0,0,3],[0,0,0,1.]])
    f=dict(f,pose_arcore_column_major=ar.flatten(order='F').tolist())
    np.testing.assert_allclose(camera_to_world(f)@np.array([0,0,2,1]),[-1,2,3,1])

def test_projection_plane_and_crop(scan):
    f=scan.frames[0]; raw,dense,conf,rgb=scan.load(f)
    points,colors=project(f,raw,conf,rgb)
    np.testing.assert_allclose(points[:,2],-2)
    assert len(points)==80*60
    f=dict(f,texture_to_image_pixels=[[10,20],[50,20],[10,40]])
    np.testing.assert_allclose(color_coordinates(f,np.array([40]),np.array([30])),[[30,30]])
    conf[:]=0
    assert len(project(f,raw,conf,rgb)[0])==0

def test_validation_and_corrupt_payload(scan):
    assert scan.validate()==[]
    (scan.root/scan.frames[0]['raw']).write_bytes(b'bad')
    with pytest.raises(ValueError,match='payload'): scan.validate()

def test_reprojected_depth_not_reintegrated(scan):
    scan.frames[1]['raw_timestamp_ns']=scan.frames[0]['raw_timestamp_ns']
    scan.frames[1]['confidence_timestamp_ns']=scan.frames[0]['confidence_timestamp_ns']
    scan.frames[1]['raw_depth_new']=False
    assert scan.validate()==[]
    scan.frames[1]['raw_depth_new']=True
    with pytest.raises(ValueError,match='reprojected'): scan.validate()

@pytest.mark.parametrize('name',['../evil','/absolute','C:/evil','folder\\evil'])
def test_safe_paths(tmp_path,name):
    with pytest.raises(ValueError): safe_path(tmp_path,name)

def test_zip_roundtrip_and_traversal(tmp_path,scan):
    archive=tmp_path/'scan.zip'
    with zipfile.ZipFile(archive,'w',allowZip64=True) as z:
        for path in scan.root.rglob('*'):
            if path.is_file(): z.write(path,path.relative_to(scan.root).as_posix())
    assert Scan(extract_scan(archive,tmp_path/'import')).validate()==[]
    with zipfile.ZipFile(archive,'w') as z: z.writestr('../evil','no')
    with pytest.raises(ValueError): extract_scan(archive,tmp_path/'bad')
    assert not (tmp_path/'bad').exists()

def test_interrupted_manifest(scan):
    meta=scan.metadata; meta['complete']=False
    (scan.root/'metadata.json').write_text(json.dumps(meta))
    with (scan.root/'frames.jsonl').open('a') as f: f.write('{"id":')
    with pytest.raises(ValueError): Scan(scan.root)
    recovered=Scan(scan.root,recover=True)
    assert len(recovered.frames)==12 and len(recovered.validate())==2

def test_open3d_end_to_end_and_exports(scan,tmp_path):
    cloud=reconstruct(scan,Settings())
    assert len(cloud.points)>100
    np.testing.assert_allclose(np.asarray(cloud.points)[:,2],-2,atol=.001)
    export(cloud,tmp_path/'cloud.ply')
    mesh=reconstruct(scan,Settings(source='dense'),mesh=True)
    assert len(mesh.triangles)>100
    assert np.abs(np.asarray(mesh.vertices)[:,2]+2).max()<.03
    for extension in ['ply','stl','obj','glb']:
        path=tmp_path/f'model.{extension}'; export(mesh,path); assert path.stat().st_size>100
    smoothed=reconstruct(scan,Settings(source='dense',denoise=True),mesh=True)
    # Taubin smoothing keeps topology and overall scale.
    assert len(smoothed.triangles)==len(mesh.triangles)
    np.testing.assert_allclose(np.asarray(smoothed.vertices)[:,2],-2,atol=.03)

def test_gui_smoke(scan,monkeypatch):
    monkeypatch.setenv('QT_QPA_PLATFORM','offscreen')
    from PySide6.QtWidgets import QApplication
    from arcore_scan.gui import Window
    app=QApplication.instance() or QApplication([])
    window=Window(); window.load(str(scan.root)); window.show(); app.processEvents()
    assert window.scan is not None
    assert window.mesh.isChecked() and window.source.currentText() == 'dense'
    window.completed(reconstruct(scan, Settings(source='dense'), mesh=True)); app.processEvents()
    assert window.view.image is not None and not window.view.image.isNull()
    window.view.set_result(reconstruct(scan,Settings()),scan); app.processEvents()
    assert window.view.surface is None and window.view.image is None
    assert not window.grab().isNull()
    window.close()

def test_icp_small_correction_and_rejection():
    import open3d as o3d
    from arcore_scan.reconstruct import refine_alignment
    rng=np.random.default_rng(42)
    target=o3d.geometry.PointCloud(o3d.utility.Vector3dVector(rng.uniform(-.3,.3,(1000,3))))
    source=o3d.geometry.PointCloud(o3d.utility.Vector3dVector(np.asarray(target.points)+[.012,-.008,.01]))
    t=refine_alignment(source,target,.005)
    np.testing.assert_allclose(t[:3,3],[-.012,.008,-.01],atol=.002)
    source.translate([10,0,0])
    np.testing.assert_allclose(refine_alignment(source,target,.005),np.eye(4))

def test_duplicate_depth_is_not_integrated(scan):
    for f in scan.frames[1:]:
        f['raw_timestamp_ns']=scan.frames[0]['raw_timestamp_ns']
        f['confidence_timestamp_ns']=f['raw_timestamp_ns']; f['raw_depth_new']=False
        t=np.eye(4); t[0,3]=100
        f['pose_arcore_column_major']=t.flatten(order='F').tolist(); f['translation_m']=[100,0,0]
    cloud=reconstruct(scan,Settings())
    assert np.abs(np.asarray(cloud.points)[:,0]).max()<2

def test_cancellation_and_pose_validation(scan):
    with pytest.raises(InterruptedError): reconstruct(scan,Settings(),cancelled=lambda:True)
    scan.frames[0]['quaternion_xyzw']=[1,0,0,0]
    with pytest.raises(ValueError,match='Quaternion'): scan.validate()
