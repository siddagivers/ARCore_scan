"""Frozen GUI entry point; --self-test validates the packaged reconstruction stack."""
import sys

if '--self-test' in sys.argv:
    import os
    os.environ['QT_QPA_PLATFORM']='offscreen'
    import tempfile
    from pathlib import Path
    from PySide6.QtWidgets import QApplication
    from arcore_scan.synthetic import create
    from arcore_scan.scan import Scan
    from arcore_scan.reconstruct import Settings, reconstruct, export
    from arcore_scan.gui import Window
    with tempfile.TemporaryDirectory(prefix='arcore-selftest-') as tmp:
        root=Path(tmp)
        scan=Scan(create(root/'scan'))
        cloud=reconstruct(scan,Settings())
        mesh=reconstruct(scan,Settings(source='dense',photo_textures=True),mesh=True)
        assert mesh.has_triangle_uvs() and len(mesh.textures)
        for ext in ['ply','stl','obj','glb']: export(mesh,root/f'model.{ext}')
        app=QApplication([]); window=Window(); window.load(str(scan.root)); window.show()
        window.completed(mesh); app.processEvents()
        assert window.view.image is not None and not window.view.image.isNull()
        window.view.set_result(cloud,scan); app.processEvents()
        assert not window.grab().isNull()
        window.close()
        print('PACKAGED SELF TEST PASSED',flush=True)
else:
    from arcore_scan.gui import main
    main()
