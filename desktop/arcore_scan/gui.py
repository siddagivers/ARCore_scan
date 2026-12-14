"""PySide6 GUI; CPU viewport remains usable without an OpenGL driver."""
import math
import sys
import tempfile
from pathlib import Path
import numpy as np
from PySide6 import QtCore, QtGui, QtWidgets
from .scan import Scan, extract_scan
from .geometry import camera_to_world
from .reconstruct import Settings, reconstruct, export
from .surface_view import SurfaceView, orbit_axes

class Viewport(QtWidgets.QWidget):
    def __init__(self):
        super().__init__()
        self.setMinimumSize(480,360)
        self.points=np.empty((0,3)); self.colors=np.empty((0,3)); self.path=np.empty((0,3))
        self.yaw=.3; self.pitch=-.2; self.zoom=160.; self.pan=np.zeros(2); self.last=None
        self.center=np.zeros(3)
        self.surface = None
        self.show_path = False
        self.image = None
        self.image_key = None
        self.model = self.gpu = None
        self.gpu_error = ''
        if QtGui.QGuiApplication.platformName() == 'windows':
            from .gpu_view import GpuView
            self.gpu = GpuView(self)
    def cpu_fallback(self):
        if self.gpu:
            self.gpu_error = self.gpu.problem or 'OpenGL context unavailable'
            self.gpu.hide()
        self.update()
    def resizeEvent(self,event):
        super().resizeEvent(event)
        if self.gpu: self.gpu.setGeometry(self.rect())
    def update(self):
        super().update()
        if self.gpu and self.gpu.isVisible(): self.gpu.update()
    def set_scan(self, scan):
        self.model = None
        if self.gpu:
            self.gpu.hide()
            self.gpu.uploaded = None
        self.surface = None
        self.image = self.image_key = None
        self.points = np.empty((0, 3))
        self.path = np.array([camera_to_world(f)[:3, 3] for f in scan.frames])
        self.pan[:] = 0
        self.fit()
        self.update()
    def fit(self):
        samples = self.points if len(self.points) else self.path
        if not len(samples):
            return
        axes = orbit_axes(self.yaw, self.pitch)
        projected = samples @ axes.T
        lo, hi = projected.min(axis=0), projected.max(axis=0)
        self.center = ((lo + hi) / 2) @ axes
        self.pan[:] = 0
        self.zoom = .87 * min(self.width() / max(.1, hi[0]-lo[0]), self.height() / max(.1, hi[1]-lo[1]))
        self.image_key = None
        self.update()
    def set_result(self,result,scan):
        self.set_scan(scan)
        self.model = result
        if hasattr(result, 'triangles') and (self.gpu is None or self.gpu_error):
            self.surface = SurfaceView(result)
        points=np.asarray(result.points if hasattr(result,'points') else result.vertices)
        colors=np.asarray(result.colors if hasattr(result,'colors') else result.vertex_colors)
        stride=max(1,math.ceil(len(points)/80000))
        self.points=points[::stride].copy()
        self.colors=colors[::stride].copy() if len(colors)==len(points) else np.full(self.points.shape,.7)
        if len(points):
            toward_camera = np.median(self.path, axis=0) - np.median(self.points, axis=0)
            self.yaw = math.atan2(toward_camera[0], toward_camera[2])
            self.pitch = .18
            self.fit()
        if self.gpu and not self.gpu_error:
            self.gpu.setGeometry(self.rect()); self.gpu.show()
            if not self.gpu.isValid(): self.cpu_fallback()
        self.update()
    def paintEvent(self,event):
        if self.gpu and not self.gpu.isHidden() and self.model is not None: return
        if self.surface is None and hasattr(self.model,'triangles'):
            self.surface = SurfaceView(self.model)
        p=QtGui.QPainter(self); p.fillRect(self.rect(),QtGui.QColor('#15202b'))
        if not len(self.points) and not (self.show_path and len(self.path)):
            text = 'Click Reconstruct to build the model' if len(self.path) else 'Import a scan to get started'
            p.setPen(QtCore.Qt.GlobalColor.white); p.drawText(self.rect(),QtCore.Qt.AlignmentFlag.AlignCenter,text); return
        r=orbit_axes(self.yaw, self.pitch)
        def screen(points):
            v=(points-self.center)@r.T
            return np.column_stack((v[:,0]*self.zoom+self.width()/2+self.pan[0],-v[:,1]*self.zoom+self.height()/2+self.pan[1],v[:,2]))
        if self.surface is not None:
            w, h = self.width(), self.height()
            key = (w, h, self.yaw, self.pitch, self.zoom, tuple(self.pan))
            if self.image_key != key:
                # Render at native resolution for a sharp surface; only cap very large viewports to
                # bound raycast cost. The old 960px cap downscaled most maximised windows and then
                # smoothed the upscale, which is what made the model look blurred.
                factor = min(1., 2048 / max(w, h))
                rw, rh = max(1, round(w*factor)), max(1, round(h*factor))
                rgb = self.surface.render(rw, rh, r, self.center, self.zoom * factor, self.pan * factor)
                self.image = QtGui.QImage(rgb.data, rgb.shape[1], rgb.shape[0], rgb.strides[0],
                                          QtGui.QImage.Format.Format_RGB888).copy()
                self.image_key = key
            # Only smooth when the cached image is actually being resampled (huge viewports).
            if abs(self.image.width() - w) > 1 or abs(self.image.height() - h) > 1:
                p.setRenderHint(QtGui.QPainter.RenderHint.SmoothPixmapTransform)
            p.drawImage(self.rect(), self.image)
        else:
            self.draw_points(p, screen(self.points))
        if self.show_path:
            path=screen(self.path); p.setPen(QtGui.QPen(QtGui.QColor('#ffbc42'),2))
            for a,b in zip(path[:-1],path[1:]):
                p.drawLine(QtCore.QPointF(*a[:2]),QtCore.QPointF(*b[:2]))
    def draw_points(self, p, projected):
        for i in np.argsort(projected[:,2]):
            x,y,_=projected[i]
            if 0<=x<self.width() and 0<=y<self.height():
                c=np.clip(self.colors[i],0,1)
                p.setPen(QtGui.QColor.fromRgbF(*c)); p.drawPoint(int(x),int(y))
    def mousePressEvent(self,event): self.last=event.position()
    def mouseMoveEvent(self,event):
        if self.last is None: return
        d=event.position()-self.last; self.last=event.position()
        if event.buttons() & QtCore.Qt.MouseButton.RightButton: self.pan+=np.array([d.x(),d.y()])
        else: self.yaw-=d.x()*.01; self.pitch=float(np.clip(self.pitch+d.y()*.01,-1.55,1.55))
        self.update()
    def wheelEvent(self,event): self.zoom*=1.15**(event.angleDelta().y()/120); self.update()

class Worker(QtCore.QThread):
    progress=QtCore.Signal(int); done=QtCore.Signal(object); failed=QtCore.Signal(str)
    def __init__(self,scan,settings,mesh):
        super().__init__(); self.scan=scan; self.settings=settings; self.mesh=mesh
    def run(self):
        try: self.done.emit(reconstruct(self.scan,self.settings,self.mesh,self.progress.emit,self.isInterruptionRequested))
        except Exception as exc: self.failed.emit(str(exc))

class Window(QtWidgets.QMainWindow):
    def __init__(self):
        super().__init__(); self.setWindowTitle('ARCore_scan — offline reconstruction'); self.resize(1250,800)
        self.scan=None; self.result=None; self.worker=None; self.temp=[]
        root=QtWidgets.QWidget(); self.setCentralWidget(root); layout=QtWidgets.QHBoxLayout(root)
        panel=QtWidgets.QWidget(); panel.setMaximumWidth(320); form=QtWidgets.QFormLayout(panel); layout.addWidget(panel)
        self.open=QtWidgets.QPushButton('Import scan directory'); form.addRow(self.open); self.open.clicked.connect(self.import_directory)
        archive=QtWidgets.QPushButton('Import ZIP / ZIP64'); form.addRow(archive); archive.clicked.connect(self.import_archive); self.archive=archive
        self.source=QtWidgets.QComboBox(); self.source.addItems(['dense','raw']); form.addRow('Depth source',self.source)
        self.conf=QtWidgets.QSpinBox(); self.conf.setRange(0,255); self.conf.setValue(128); form.addRow('Raw confidence',self.conf)
        self.conf.setEnabled(False); self.source.currentTextChanged.connect(lambda source: self.conf.setEnabled(source == 'raw'))
        self.minimum=self.number(.01,20,.2,.1); form.addRow('Minimum distance (m)',self.minimum)
        self.maximum=self.number(.1,65,5.,.5); form.addRow('Maximum distance (m)',self.maximum)
        self.voxel=self.number(.002,.5,.02,.005); form.addRow('Voxel size (m)',self.voxel)
        self.trunc=self.number(.004,1.,.06,.01); form.addRow('TSDF truncation (m)',self.trunc)
        self.outliers=QtWidgets.QCheckBox('Remove statistical outliers'); form.addRow(self.outliers)
        self.refine=QtWidgets.QCheckBox('Refine poses with local ICP'); form.addRow(self.refine)
        self.refine.setToolTip('Experimental local correction. Trajectory shows original recorded ARCore poses. No loop closure.')
        self.mesh=QtWidgets.QCheckBox('Build surface mesh (TSDF)'); self.mesh.setChecked(True); form.addRow(self.mesh)
        self.photos=QtWidgets.QCheckBox('Use camera photos for texture'); self.photos.setChecked(True); form.addRow(self.photos)
        self.detail = QtWidgets.QCheckBox('Detailed textures (up to 8K)'); form.addRow(self.detail)
        self.consistency = QtWidgets.QCheckBox('Reject conflicting dense depth'); form.addRow(self.consistency)
        self.denoise = QtWidgets.QCheckBox('Smooth mesh surface'); form.addRow(self.denoise)
        self.denoise.setToolTip('Taubin smoothing reduces voxel staircasing and sensor noise without shrinking the model.')
        windows = sys.platform == 'win32'
        self.detail.setVisible(windows); self.consistency.setVisible(windows)
        self.detail.setChecked(windows); self.consistency.setChecked(windows)
        def update_mesh_options():
            self.photos.setEnabled(self.mesh.isChecked())
            self.detail.setEnabled(self.mesh.isChecked() and self.photos.isChecked())
            self.consistency.setEnabled(self.mesh.isChecked() and self.source.currentText() == 'dense')
            self.denoise.setEnabled(self.mesh.isChecked())
        self.mesh.toggled.connect(update_mesh_options)
        self.photos.toggled.connect(update_mesh_options)
        self.source.currentTextChanged.connect(update_mesh_options)
        self.build=QtWidgets.QPushButton('Reconstruct'); form.addRow(self.build); self.build.clicked.connect(self.start)
        self.cancel=QtWidgets.QPushButton('Cancel'); form.addRow(self.cancel); self.cancel.clicked.connect(self.stop)
        self.save=QtWidgets.QPushButton('Export PLY / STL / OBJ / GLB'); form.addRow(self.save); self.save.clicked.connect(self.save_result)
        self.bar=QtWidgets.QProgressBar(); form.addRow(self.bar)
        self.log=QtWidgets.QPlainTextEdit(); self.log.setReadOnly(True); form.addRow(self.log)
        self.view=Viewport(); right=QtWidgets.QVBoxLayout(); layout.addLayout(right,1); right.addWidget(self.view,3)
        tools=QtWidgets.QHBoxLayout(); right.addLayout(tools)
        path=QtWidgets.QCheckBox('Show camera path'); tools.addWidget(path)
        path.toggled.connect(self.toggle_path)
        fit=QtWidgets.QPushButton('Fit view'); tools.addWidget(fit); fit.clicked.connect(self.view.fit)
        tools.addStretch()
        row=QtWidgets.QHBoxLayout(); right.addLayout(row)
        self.preview=QtWidgets.QLabel(); self.preview.setMinimumHeight(150); row.addWidget(self.preview)
        self.mode=QtWidgets.QComboBox(); self.mode.addItems(['RGB','Raw depth','Dense depth','Confidence']); row.addWidget(self.mode)
        self.timeline=QtWidgets.QSlider(QtCore.Qt.Orientation.Horizontal); right.addWidget(self.timeline)
        self.timeline.valueChanged.connect(self.show_frame); self.mode.currentIndexChanged.connect(self.show_frame)
        self.log.appendPlainText('Drag to orbit · Right drag to pan · Wheel to zoom')
    def toggle_path(self, visible):
        self.view.show_path = visible
        self.view.update()
    def number(self,minimum,maximum,value,step):
        widget=QtWidgets.QDoubleSpinBox(); widget.setDecimals(3); widget.setRange(minimum,maximum); widget.setValue(value); widget.setSingleStep(step); return widget
    def import_directory(self):
        directory=QtWidgets.QFileDialog.getExistingDirectory(self,'Open scan')
        if directory: self.load(directory)
    def import_archive(self):
        archive,_=QtWidgets.QFileDialog.getOpenFileName(self,'Open archive',filter='Scan archives (*.zip)')
        if not archive: return
        try:
            temp=tempfile.TemporaryDirectory(prefix='arcore-scan-'); self.temp.append(temp)
            directory=extract_scan(archive,Path(temp.name)/'scan')
            self.load(directory)
        except Exception as exc: self.error(str(exc))
    def load(self,directory):
        try:
            scan=Scan(directory,recover=True); warnings=scan.validate()
            self.scan=scan; self.result=None; self.view.set_scan(scan)
            raw_count = sum(f['raw'] is not None for f in scan.frames)
            dense_count = sum(f['dense'] is not None for f in scan.frames)
            self.source.setCurrentText('dense' if dense_count else 'raw')
            self.log.appendPlainText(f'RGB/pose: {len(scan.frames)} · raw depth: {raw_count} · dense depth: {dense_count}')
            self.timeline.setRange(0,len(scan.frames)-1); self.timeline.setValue(0); self.show_frame()
            self.log.appendPlainText(f'Validated {len(scan.frames)} frames: {directory}\n'+ '\n'.join(warnings))
        except Exception as exc: self.error(str(exc))
    def show_frame(self,*args):
        if self.scan is None: return
        try:
            raw,dense,conf,rgb=self.scan.load(self.scan.frames[self.timeline.value()])
            mode=self.mode.currentIndex()
            if mode:
                plane = [raw,dense,conf][mode-1]
                if plane is None:
                    self.preview.setText(f'{self.mode.currentText()} unavailable for this frame')
                    return
                a=plane.astype(float)
                if mode<3: a=np.clip(a/self.maximum.value()/1000*255,0,255)
                rgb=np.repeat(a.astype('uint8')[...,None],3,axis=2)
            rgb=np.ascontiguousarray(rgb)
            image=QtGui.QImage(rgb.data,rgb.shape[1],rgb.shape[0],rgb.strides[0],QtGui.QImage.Format.Format_RGB888).copy()
            self.preview.setPixmap(QtGui.QPixmap.fromImage(image).scaled(400,190,QtCore.Qt.AspectRatioMode.KeepAspectRatio))
        except Exception as exc: self.error(str(exc))
    def start(self):
        if self.scan is None: self.error('Import a scan first'); return
        settings=Settings(source=self.source.currentText(),confidence=self.conf.value(),minimum=self.minimum.value(),maximum=self.maximum.value(),voxel=self.voxel.value(),truncation=self.trunc.value(),outliers=self.outliers.isChecked(),refine=self.refine.isChecked(),photo_textures=self.photos.isChecked(),
                          consistent_depth=self.consistency.isChecked(), detailed_textures=self.detail.isChecked(), denoise=self.denoise.isChecked())
        self.worker=Worker(self.scan,settings,self.mesh.isChecked()); self.bar.setValue(0)
        self.worker.progress.connect(self.bar.setValue); self.worker.done.connect(self.completed); self.worker.failed.connect(self.error); self.worker.finished.connect(self.finished)
        for b in (self.open,self.archive,self.build,self.save): b.setEnabled(False)
        self.worker.start()
    def completed(self,result):
        self.result=result; self.view.set_result(result,self.scan)
        if hasattr(result, 'triangles'):
            self.log.appendPlainText(f'Surface model · {len(result.triangles):,} triangles')
            if result.has_triangle_uvs() and len(result.textures):
                mapped = np.asarray(result.triangle_uvs).reshape(-1,3,2)[:,0,0] >= 0
                self.log.appendPlainText(f'Camera photos on {mapped.mean():.0%} of triangles. GLB embeds the photo atlas.')
        else:
            self.log.appendPlainText(f'Point cloud · {len(result.points):,} points')
    def finished(self):
        for b in (self.open,self.archive,self.build,self.save): b.setEnabled(True)
    def stop(self):
        if self.worker: self.worker.requestInterruption()
    def error(self,message): self.log.appendPlainText('Error: '+message)
    def save_result(self):
        if self.result is None:
            QtWidgets.QMessageBox.warning(self,'Export','Reconstruct first: click Reconstruct, then export the result.')
            self.error('Reconstruct first'); return
        filename,_=QtWidgets.QFileDialog.getSaveFileName(self,'Export model',filter='PLY (*.ply);;STL (*.stl);;OBJ (*.obj);;GLB (*.glb)')
        if not filename: return
        suffix=Path(filename).suffix.lower()
        is_mesh=hasattr(self.result,'triangles')
        if not is_mesh and suffix in ('.stl','.obj','.glb'):
            QtWidgets.QMessageBox.warning(self,'Mesh required',
                f'{suffix.lstrip(".").upper()} export needs a surface mesh, but the current result is a point cloud.\n\n'
                'Tick "Build surface mesh (TSDF)" and click Reconstruct, then export again.')
            self.log.appendPlainText(f'Export cancelled: {suffix} requires a mesh; the current result is a point cloud')
            return
        try:
            export(self.result,filename)
            size=Path(filename).stat().st_size if Path(filename).is_file() else 0
            self.log.appendPlainText(f'Exported {filename} ({size:,} bytes)')
            QtWidgets.QMessageBox.information(self,'Export complete',f'Saved {size:,} bytes to:\n{filename}')
        except Exception as exc:
            self.error(str(exc))
            QtWidgets.QMessageBox.critical(self,'Export failed',str(exc))
    def closeEvent(self,event):
        if self.worker and self.worker.isRunning():
            self.stop(); self.log.appendPlainText('Cancelling processing; close again after it stops'); event.ignore(); return
        for temp in self.temp: temp.cleanup()
        event.accept()

def main():
    app=QtWidgets.QApplication(sys.argv); window=Window(); window.show(); sys.exit(app.exec())

if __name__=='__main__': main()
