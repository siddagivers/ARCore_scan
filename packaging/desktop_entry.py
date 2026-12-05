"""Frozen GUI entry point; --self-test validates the packaged reconstruction stack."""
import sys

gpu_test = '--self-test-gpu' in sys.argv
if '--self-test' in sys.argv or gpu_test:
    import os
    os.environ['QT_QPA_PLATFORM'] = 'windows' if gpu_test else 'offscreen'
    import tempfile
    from pathlib import Path
    from PySide6.QtCore import Qt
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
        app=QApplication([]); window=Window()
        if gpu_test:
            window.setAttribute(Qt.WidgetAttribute.WA_DontShowOnScreen)
        window.load(str(scan.root)); window.show(); app.processEvents()
        window.completed(mesh); app.processEvents()
        if gpu_test:
            gpu = window.view.gpu
            assert gpu.isValid() and not window.view.gpu_error, window.view.gpu_error
            assert gpu.uploaded is mesh
            image = gpu.grabFramebuffer()
            pixel = image.pixelColor(image.width()//2, image.height()//2)
            assert pixel.blue() > 160 and pixel.green() > 90, pixel.name()
            gpu.makeCurrent()
            print('OpenGL renderer:', gpu.context().functions().glGetString(0x1F01), flush=True)
            gpu.doneCurrent()
        else:
            assert window.view.image is not None and not window.view.image.isNull()
        window.view.set_result(cloud,scan); app.processEvents()
        if gpu_test:
            window.view.gpu.grabFramebuffer()
            assert window.view.gpu.uploaded is cloud and not window.view.gpu_error
        assert not window.grab().isNull()
        window.close()
        print('PACKAGED SELF TEST PASSED',flush=True)
else:
    from arcore_scan.gui import main
    main()
