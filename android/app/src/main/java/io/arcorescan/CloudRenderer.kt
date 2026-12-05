package io.arcorescan

import android.opengl.GLES20 as GL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

internal class PointCloud(val xyz: FloatArray, val center: FloatArray)

/** Uses the existing camera EGL context. Dragging only changes the projection uniforms. */
internal class CloudRenderer {
    private var program = 0
    private var buffer = 0
    private var position = 0
    private var center = 0
    private var right = 0
    private var up = 0
    private var uploaded: PointCloud? = null

    fun resetContext() {
        program = 0
        uploaded = null
    }

    private fun create() {
        val vertex = compileShader(GL.GL_VERTEX_SHADER, """
            attribute vec3 pos;
            uniform vec3 center, right, up;
            void main() {
                vec3 offset = pos - center;
                gl_Position = vec4(dot(right, offset), dot(up, offset), 0.0, 1.0);
                gl_PointSize = 2.0;
            }
        """.trimIndent())
        val fragment = compileShader(GL.GL_FRAGMENT_SHADER,
            "precision mediump float; void main(){gl_FragColor=vec4(0.2,0.9,1.0,1.0);}")
        program = GL.glCreateProgram()
        GL.glAttachShader(program, vertex)
        GL.glAttachShader(program, fragment)
        GL.glLinkProgram(program)
        GL.glDeleteShader(vertex)
        GL.glDeleteShader(fragment)
        val id = IntArray(1)
        GL.glGetProgramiv(program, GL.GL_LINK_STATUS, id, 0)
        check(id[0] != 0) { GL.glGetProgramInfoLog(program) }
        GL.glGenBuffers(1, id, 0)
        buffer = id[0]
        position = GL.glGetAttribLocation(program, "pos")
        center = GL.glGetUniformLocation(program, "center")
        right = GL.glGetUniformLocation(program, "right")
        up = GL.glGetUniformLocation(program, "up")
    }

    fun draw(cloud: PointCloud, w: Int, h: Int, yaw: Float, pitch: Float, zoom: Float) {
        if (program == 0) create()
        GL.glClearColor(.06f,.10f,.14f,1f)
        GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        GL.glDisable(GL.GL_DEPTH_TEST)
        GL.glUseProgram(program)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, buffer)
        if (cloud !== uploaded) {
            val data = ByteBuffer.allocateDirect(cloud.xyz.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            data.put(cloud.xyz).position(0)
            GL.glBufferData(GL.GL_ARRAY_BUFFER, cloud.xyz.size*4, data, GL.GL_DYNAMIC_DRAW)
            uploaded = cloud
        }
        val sx = 2*zoom/w.coerceAtLeast(1)
        val sy = 2*zoom/h.coerceAtLeast(1)
        GL.glUniform3fv(center, 1, cloud.center, 0)
        GL.glUniform3f(right, cos(yaw)*sx, 0f, sin(yaw)*sx)
        GL.glUniform3f(up, sin(pitch)*sin(yaw)*sy, cos(pitch)*sy, -sin(pitch)*cos(yaw)*sy)
        GL.glEnableVertexAttribArray(position)
        GL.glVertexAttribPointer(position, 3, GL.GL_FLOAT, false, 0, 0)
        GL.glDrawArrays(GL.GL_POINTS, 0, cloud.xyz.size/3)
        GL.glDisableVertexAttribArray(position)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, 0)
    }
}
