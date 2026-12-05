"""Resident OpenGL buffers for orbiting the reconstructed model in the Qt viewport."""
import numpy as np
from PySide6 import QtCore, QtGui
from PySide6.QtOpenGL import QOpenGLBuffer, QOpenGLShader, QOpenGLShaderProgram, QOpenGLTexture
from PySide6.QtOpenGLWidgets import QOpenGLWidget
from .surface_view import orbit_axes

VERTEX = """
attribute vec3 position; attribute vec3 color; attribute vec2 uv;
uniform vec3 rightAxis, upAxis, backAxis, center;
uniform vec2 scale, pan; uniform float depthScale;
varying vec3 rgb; varying vec2 tex;
void main() {
    vec3 d=position-center;
    gl_Position=vec4(vec2(dot(d,rightAxis),dot(d,upAxis))*scale+pan,-dot(d,backAxis)*depthScale,1.);
    gl_PointSize=2.; rgb=color; tex=uv;
}"""
FRAGMENT = """
varying vec3 rgb; varying vec2 tex; uniform sampler2D atlas; uniform bool textured;
void main() {
    vec3 c=rgb;
    if(textured && tex.x>=0.) c=texture2D(atlas,tex).rgb;
    gl_FragColor=vec4(c,1.);
}"""


class GpuView(QOpenGLWidget):
    def __init__(self, owner):
        super().__init__(owner)
        self.owner = owner
        fmt = QtGui.QSurfaceFormat()
        fmt.setVersion(2, 1)
        fmt.setDepthBufferSize(24)
        self.setFormat(fmt)
        self.setAttribute(QtCore.Qt.WidgetAttribute.WA_TransparentForMouseEvents)
        self.setFocusPolicy(QtCore.Qt.FocusPolicy.NoFocus)
        self.program = self.buffer = self.texture = None
        self.uploaded = None
        self.problem = None
        self.hide()

    def initializeGL(self):
        try:
            self.gl = self.context().functions()
            self.gl.initializeOpenGLFunctions()
            self.program = QOpenGLShaderProgram(self)
            for kind, source in ((QOpenGLShader.ShaderTypeBit.Vertex, VERTEX),
                                 (QOpenGLShader.ShaderTypeBit.Fragment, FRAGMENT)):
                if not self.program.addShaderFromSourceCode(kind, source):
                    raise RuntimeError(self.program.log())
            if not self.program.link():
                raise RuntimeError(self.program.log())
            self.buffer = QOpenGLBuffer()
            if not self.buffer.create():
                raise RuntimeError("Graphics buffer unavailable")
            self.uploaded = None
            self.context().aboutToBeDestroyed.connect(self.release_resources)
        except Exception as exc:
            self.failed(exc)

    def failed(self, reason):
        self.problem = str(reason)
        QtCore.QTimer.singleShot(0, self.owner.cpu_fallback)

    def release_resources(self):
        self.makeCurrent()
        if self.texture: self.texture.destroy()
        if self.buffer: self.buffer.destroy()
        if self.program: self.program.removeAllShaders()
        self.texture = self.buffer = self.program = self.uploaded = None
        self.doneCurrent()

    def upload(self, result):
        self.mesh = hasattr(result, 'triangles')
        xyz = np.asarray(result.vertices if self.mesh else result.points)
        colors = np.asarray(result.vertex_colors if self.mesh else result.colors)
        faces = np.asarray(result.triangles).ravel() if self.mesh else slice(None)
        self.count = len(faces) if self.mesh else len(xyz)
        self.path_count = len(self.owner.path)
        data = np.empty((self.count+self.path_count, 8),np.float32)
        data[:self.count,:3] = xyz[faces]
        data[:self.count,3:6] = colors[faces] if len(colors)==len(xyz) else .75
        data[:,6:] = -1
        data[self.count:,:3] = self.owner.path
        data[self.count:,3:6] = [1.,.72,.24]
        self.depth_span = max(1., 2*np.linalg.norm(np.ptp(xyz,axis=0)))
        if self.texture: self.texture.destroy()
        self.texture = None
        if self.mesh and result.has_triangle_uvs() and len(result.textures):
            image = np.ascontiguousarray(np.asarray(result.textures[0]))
            qimage = QtGui.QImage(image.data,image.shape[1],image.shape[0],image.strides[0],
                                  QtGui.QImage.Format.Format_RGB888)
            self.texture = QOpenGLTexture(qimage.mirrored(False,True))
            if not self.texture.isCreated(): raise RuntimeError("Texture allocation failed")
            self.texture.setMinificationFilter(QOpenGLTexture.Filter.LinearMipMapLinear)
            self.texture.setMagnificationFilter(QOpenGLTexture.Filter.Linear)
            data[:self.count,6:] = np.asarray(result.triangle_uvs)
        self.buffer.bind()
        self.buffer.allocate(data.tobytes(),data.nbytes)
        if self.buffer.size()!=data.nbytes: raise RuntimeError("Model exceeds graphics buffer capacity")
        self.uploaded = result

    def paintGL(self):
        if self.problem or not self.program or self.owner.model is None: return
        try:
            v=self.owner; g=self.gl; prog=self.program
            if self.uploaded is not v.model: self.upload(v.model)
            g.glClearColor(21/255,32/255,43/255,1.)
            g.glClear(0x4000 | 0x0100)
            g.glEnable(0x0B71)  # GL_DEPTH_TEST
            prog.bind(); self.buffer.bind()
            for name,size,offset in [('position',3,0),('color',3,12),('uv',2,24)]:
                loc=prog.attributeLocation(name); prog.enableAttributeArray(loc)
                prog.setAttributeBuffer(loc,0x1406,offset,size,32)
            for name,axis in zip(('rightAxis','upAxis','backAxis'),orbit_axes(v.yaw,v.pitch)):
                prog.setUniformValue(name,QtGui.QVector3D(*axis))
            prog.setUniformValue('center',QtGui.QVector3D(*v.center))
            prog.setUniformValue('scale',QtGui.QVector2D(2*v.zoom/self.width(),2*v.zoom/self.height()))
            prog.setUniformValue('pan',QtGui.QVector2D(2*v.pan[0]/self.width(),-2*v.pan[1]/self.height()))
            prog.setUniformValue(prog.uniformLocation('depthScale'),float(1/self.depth_span))
            prog.setUniformValue(prog.uniformLocation('atlas'),0)
            prog.setUniformValue(prog.uniformLocation('textured'),int(self.texture is not None))
            if self.texture: self.texture.bind(0)
            g.glDrawArrays(0x0004 if self.mesh else 0x0000,0,self.count)
            if v.show_path:
                g.glDisable(0x0B71)
                g.glDrawArrays(0x0003,self.count,self.path_count)
            if self.texture: self.texture.release()
            self.buffer.release(); prog.release()
        except Exception as exc:
            self.failed(exc)
