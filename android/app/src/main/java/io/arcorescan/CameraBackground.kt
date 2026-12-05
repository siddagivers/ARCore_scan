package io.arcorescan

import android.opengl.GLES11Ext
import android.opengl.GLES20 as GL
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Same display-geometry transform and external-OES pipeline used by official HelloAR. */
class CameraBackground {
    private fun floats(vararg data: Float): FloatBuffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data).apply { position(0) }
    private val vertices = floats(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f)
    private val uv = floats(0f,0f, 0f,0f, 0f,0f, 0f,0f)
    var texture = 0
        private set
    private var program = 0
    fun create() {
        val names = IntArray(1); GL.glGenTextures(1, names, 0); texture = names[0]
        GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
        GL.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
        program = GL.glCreateProgram()
        GL.glAttachShader(program, compileShader(GL.GL_VERTEX_SHADER, "attribute vec2 p; attribute vec2 t; varying vec2 uv; void main(){gl_Position=vec4(p,0.,1.);uv=t;}"))
        GL.glAttachShader(program, compileShader(GL.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES image; varying vec2 uv; void main(){gl_FragColor=texture2D(image,uv);}"))
        GL.glLinkProgram(program)
        val ok=IntArray(1); GL.glGetProgramiv(program,GL.GL_LINK_STATUS,ok,0); check(ok[0]!=0) { GL.glGetProgramInfoLog(program) }
    }
    fun draw(frame: Frame) {
        vertices.position(0); uv.position(0)
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, vertices, Coordinates2d.TEXTURE_NORMALIZED, uv)
        GL.glDisable(GL.GL_DEPTH_TEST); GL.glUseProgram(program)
        GL.glActiveTexture(GL.GL_TEXTURE0); GL.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GL.glUniform1i(GL.glGetUniformLocation(program, "image"), 0)
        val p = GL.glGetAttribLocation(program, "p"); val t = GL.glGetAttribLocation(program, "t")
        vertices.position(0); uv.position(0)
        GL.glEnableVertexAttribArray(p); GL.glEnableVertexAttribArray(t)
        GL.glVertexAttribPointer(p, 2, GL.GL_FLOAT, false, 0, vertices); GL.glVertexAttribPointer(t, 2, GL.GL_FLOAT, false, 0, uv)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
        GL.glDisableVertexAttribArray(p); GL.glDisableVertexAttribArray(t)
    }
}

internal fun compileShader(type: Int, text: String): Int {
    val s = GL.glCreateShader(type); GL.glShaderSource(s, text); GL.glCompileShader(s)
    val ok = IntArray(1); GL.glGetShaderiv(s, GL.GL_COMPILE_STATUS, ok, 0)
    check(ok[0] != 0) { GL.glGetShaderInfoLog(s) }; return s
}
