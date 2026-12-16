package io.arcorescan

import android.opengl.GLES20 as GL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/** On-phone "stitch" cloud: world positions plus an optional packed RGB per point. */
internal class PointCloud(val xyz: FloatArray, val center: FloatArray, val rgb: IntArray? = null)

/** Uses the existing camera EGL context. Dragging only changes the projection uniforms. */
internal class CloudRenderer {
    private var program = 0
    private var buffer = 0
    private var position = 0
    private var color = 0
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
            attribute vec3 col;
            uniform vec3 center, right, up;
            varying vec3 vcol;
            void main() {
                vec3 offset = pos - center;
                gl_Position = vec4(dot(right, offset), dot(up, offset), 0.0, 1.0);
                gl_PointSize = 2.0;
                vcol = col;
            }
        """.trimIndent())
        val fragment = compileShader(GL.GL_FRAGMENT_SHADER,
            "precision mediump float; varying vec3 vcol; void main(){gl_FragColor=vec4(vcol,1.0);}")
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
        color = GL.glGetAttribLocation(program, "col")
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
            // Interleaved pos(3)+col(3) floats per point; colour defaults to cyan.
            val n = cloud.xyz.size/3
            val data = ByteBuffer.allocateDirect(n*24).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val rgb = cloud.rgb
            for (i in 0 until n) {
                data.put(cloud.xyz, i*3, 3)
                val c = rgb?.get(i)
                if (c == null) { data.put(.2f); data.put(.9f); data.put(1f) }
                else { data.put(((c shr 16) and 255)/255f); data.put(((c shr 8) and 255)/255f); data.put((c and 255)/255f) }
            }
            data.position(0)
            GL.glBufferData(GL.GL_ARRAY_BUFFER, n*24, data, GL.GL_DYNAMIC_DRAW)
            uploaded = cloud
        }
        val sx = 2*zoom/w.coerceAtLeast(1)
        val sy = 2*zoom/h.coerceAtLeast(1)
        GL.glUniform3fv(center, 1, cloud.center, 0)
        GL.glUniform3f(right, cos(yaw)*sx, 0f, sin(yaw)*sx)
        GL.glUniform3f(up, sin(pitch)*sin(yaw)*sy, cos(pitch)*sy, -sin(pitch)*cos(yaw)*sy)
        GL.glEnableVertexAttribArray(position)
        GL.glVertexAttribPointer(position, 3, GL.GL_FLOAT, false, 24, 0)
        if (color >= 0) {
            GL.glEnableVertexAttribArray(color)
            GL.glVertexAttribPointer(color, 3, GL.GL_FLOAT, false, 24, 12)
        }
        GL.glDrawArrays(GL.GL_POINTS, 0, cloud.xyz.size/3)
        GL.glDisableVertexAttribArray(position)
        if (color >= 0) GL.glDisableVertexAttribArray(color)
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, 0)
    }
}