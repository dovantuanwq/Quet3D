package vn.tdh.quet3d.gl

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

object GlUtil {
    fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw RuntimeException("Shader: " + GLES20.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    fun floatBuffer(a: FloatArray): FloatBuffer {
        val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        b.put(a).position(0)
        return b
    }
}

/** Vẽ ảnh camera nền (texture OES) – theo mẫu hello_ar của ARCore. */
class BackgroundRenderer {
    var textureId = -1; private set
    private var prog = 0
    private val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadBuf = GlUtil.floatBuffer(quad)
    val texCoords: FloatBuffer = GlUtil.floatBuffer(FloatArray(8))

    fun create() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        textureId = t[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        prog = GlUtil.program(
            """
            attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;
            void main(){ gl_Position = aPos; vTex = aTex; }
            """.trimIndent(),
            """
            #extension GL_OES_EGL_image_external : require
            precision mediump float; varying vec2 vTex; uniform samplerExternalOES uTex;
            void main(){ gl_FragColor = texture2D(uTex, vTex); }
            """.trimIndent()
        )
    }

    val ndcQuad: FloatBuffer get() = quadBuf

    fun draw() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aTex = GLES20.glGetAttribLocation(prog, "aTex")
        quadBuf.position(0); texCoords.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quadBuf)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }
}

/** Vẽ đường/điểm màu đơn với ma trận MVP. */
class SimpleRenderer {
    private var prog = 0
    fun create() {
        prog = GlUtil.program(
            """
            uniform mat4 uMvp; uniform float uSize; attribute vec4 aPos;
            void main(){ gl_Position = uMvp * aPos; gl_PointSize = uSize; }
            """.trimIndent(),
            """
            precision mediump float; uniform vec4 uColor;
            void main(){ gl_FragColor = uColor; }
            """.trimIndent()
        )
    }

    fun draw(mode: Int, data: FloatBuffer, count: Int, mvp: FloatArray, color: FloatArray, size: Float = 4f) {
        if (count <= 0) return
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(prog, "uColor"), 1, color, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uSize"), size)
        val a = GLES20.glGetAttribLocation(prog, "aPos")
        data.position(0)
        GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 0, data)
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glDrawArrays(mode, 0, count)
        GLES20.glDisableVertexAttribArray(a)
    }
}
