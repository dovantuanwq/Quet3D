package vn.tdh.quet3d

import android.app.Activity
import android.graphics.Color
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import vn.tdh.quet3d.gl.GlUtil
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.sqrt

class ViewerActivity : Activity(), GLSurfaceView.Renderer {

    private lateinit var dir: File
    private lateinit var glView: GLSurfaceView
    private lateinit var info: TextView
    private lateinit var btnMeasure: Button

    private var verts = FloatArray(0); private var norms = FloatArray(0)
    private var cols: ByteArray? = null; private var idx = IntArray(0)
    private val center = FloatArray(3); private var radius = 100f

    @Volatile private var rotX = -60f; @Volatile private var rotZ = 30f
    @Volatile private var zoom = 1f; @Volatile private var panX = 0f; @Volatile private var panY = 0f
    private var measureMode = false
    private val picks = ArrayList<FloatArray>()

    private var prog = 0; private var lineProg = 0
    private val vbo = IntArray(4)
    private var viewW = 1; private var viewH = 1
    private val mvp = FloatArray(16); private val model = FloatArray(16)
    private val viewM = FloatArray(16); private val proj = FloatArray(16)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dir = File(intent.getStringExtra("dir") ?: run { finish(); return })
        load()
        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 24, 0)
            setRenderer(this@ViewerActivity)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        root.addView(glView)
        info = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0x99000000.toInt()); setPadding(24, 60, 24, 16); textSize = 14f
        }
        root.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(16, 16, 16, 48); setBackgroundColor(0x99000000.toInt()) }
        btnMeasure = Button(this).apply { text = "Đo"; setOnClickListener { toggleMeasure() } }
        val lp = LinearLayout.LayoutParams(0, -2, 1f)
        bar.addView(btnMeasure, lp)
        bar.addView(Button(this).apply { text = "Đặt lại"; setOnClickListener { rotX = -60f; rotZ = 30f; zoom = 1f; panX = 0f; panY = 0f; glView.requestRender() } }, LinearLayout.LayoutParams(lp))
        bar.addView(Button(this).apply { text = "Chia sẻ ZIP"; setOnClickListener { Share.shareZip(this@ViewerActivity, dir) } }, LinearLayout.LayoutParams(lp))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        setupTouch()
        updateInfo()
    }

    private fun load() {
        val bytes = File(dir, "mesh.bin").readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val vc = bb.int; val tc = bb.int; val hasColor = bb.int == 1
        verts = FloatArray(vc * 3).also { bb.asFloatBuffer().get(it) }; bb.position(bb.position() + vc * 12)
        norms = FloatArray(vc * 3).also { bb.asFloatBuffer().get(it) }; bb.position(bb.position() + vc * 12)
        if (hasColor) { cols = ByteArray(vc * 3).also { bb.get(it) } }
        idx = IntArray(tc * 3).also { bb.asIntBuffer().get(it) }
        if (vc == 0) return
        val mn = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        val mx = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in 0 until vc) for (k in 0..2) { val v = verts[i * 3 + k]; if (v < mn[k]) mn[k] = v; if (v > mx[k]) mx[k] = v }
        for (k in 0..2) center[k] = (mn[k] + mx[k]) / 2
        radius = max(1f, sqrt(((mx[0] - mn[0]) * (mx[0] - mn[0]) + (mx[1] - mn[1]) * (mx[1] - mn[1]) + (mx[2] - mn[2]) * (mx[2] - mn[2])).toDouble()).toFloat() / 2)
        aabb = floatArrayOf(mx[0] - mn[0], mx[1] - mn[1], mx[2] - mn[2])
    }
    private var aabb = floatArrayOf(0f, 0f, 0f)

    private fun updateInfo() {
        val sb = StringBuilder("${dir.name}\nHộp bao (AABB): %.1f × %.1f × %.1f mm • %d tam giác".format(aabb[0], aabb[1], aabb[2], idx.size / 3))
        if (measureMode) {
            sb.append("\nĐO: chạm 2 điểm trên vật")
            if (picks.size == 2) {
                val a = picks[0]; val b = picks[1]
                val d = sqrt(((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2])).toDouble())
                sb.append(" → %.1f mm (ΔX %.1f, ΔY %.1f, ΔZ %.1f)".format(d, b[0] - a[0], b[1] - a[1], b[2] - a[2]))
            }
        }
        info.text = sb.toString()
    }

    private fun toggleMeasure() {
        measureMode = !measureMode; picks.clear()
        btnMeasure.text = if (measureMode) "Thoát đo" else "Đo"
        updateInfo(); glView.requestRender()
    }

    // ---------------- Cảm ứng ----------------
    private fun setupTouch() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { zoom = (zoom * d.scaleFactor).coerceIn(0.1f, 20f); glView.requestRender(); return true }
        })
        var lx = 0f; var ly = 0f; var downX = 0f; var downY = 0f; var multi = false
        glView.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; downX = e.x; downY = e.y; multi = false }
                MotionEvent.ACTION_POINTER_DOWN -> { multi = true; lx = avgX(e); ly = avgY(e) }
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount >= 2) {
                        val x = avgX(e); val y = avgY(e)
                        val k = 2f * radius / zoom / viewH
                        panX += (x - lx) * k; panY -= (y - ly) * k; lx = x; ly = y
                    } else if (!multi) {
                        rotZ += (e.x - lx) * 0.4f; rotX = (rotX + (e.y - ly) * 0.4f).coerceIn(-180f, 0f)
                        lx = e.x; ly = e.y
                    }
                    glView.requestRender()
                }
                MotionEvent.ACTION_UP -> {
                    if (measureMode && !multi && kotlin.math.abs(e.x - downX) < 20 && kotlin.math.abs(e.y - downY) < 20) pick(e.x, e.y)
                }
            }
            true
        }
    }
    private fun avgX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun avgY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2

    /** Bắn tia từ điểm chạm, tìm tam giác gần nhất (Möller–Trumbore). */
    private fun pick(sx: Float, sy: Float) {
        val m = computeMvp()
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, m, 0)) return
        val nx = 2f * sx / viewW - 1f; val ny = 1f - 2f * sy / viewH
        val p0 = unproject(inv, nx, ny, -1f); val p1 = unproject(inv, nx, ny, 1f)
        val d = floatArrayOf(p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2])
        var bestT = Float.MAX_VALUE
        val v = verts
        var t = 0
        while (t < idx.size) {
            val a = idx[t] * 3; val b = idx[t + 1] * 3; val c = idx[t + 2] * 3
            val e1x = v[b] - v[a]; val e1y = v[b + 1] - v[a + 1]; val e1z = v[b + 2] - v[a + 2]
            val e2x = v[c] - v[a]; val e2y = v[c + 1] - v[a + 1]; val e2z = v[c + 2] - v[a + 2]
            val px = d[1] * e2z - d[2] * e2y; val py = d[2] * e2x - d[0] * e2z; val pz = d[0] * e2y - d[1] * e2x
            val det = e1x * px + e1y * py + e1z * pz
            if (kotlin.math.abs(det) > 1e-12f) {
                val invDet = 1f / det
                val sx0 = p0[0] - v[a]; val sy0 = p0[1] - v[a + 1]; val sz0 = p0[2] - v[a + 2]
                val u = (sx0 * px + sy0 * py + sz0 * pz) * invDet
                if (u in 0f..1f) {
                    val qx = sy0 * e1z - sz0 * e1y; val qy = sz0 * e1x - sx0 * e1z; val qz = sx0 * e1y - sy0 * e1x
                    val w = (d[0] * qx + d[1] * qy + d[2] * qz) * invDet
                    if (w >= 0f && u + w <= 1f) {
                        val tt = (e2x * qx + e2y * qy + e2z * qz) * invDet
                        if (tt > 0f && tt < bestT) bestT = tt
                    }
                }
            }
            t += 3
        }
        if (bestT == Float.MAX_VALUE) return
        val hit = floatArrayOf(p0[0] + d[0] * bestT, p0[1] + d[1] * bestT, p0[2] + d[2] * bestT)
        if (picks.size >= 2) picks.clear()
        picks.add(hit)
        updateInfo(); glView.requestRender()
    }

    private fun unproject(inv: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        val o = FloatArray(4)
        Matrix.multiplyMV(o, 0, inv, 0, floatArrayOf(x, y, z, 1f), 0)
        return floatArrayOf(o[0] / o[3], o[1] / o[3], o[2] / o[3])
    }

    private fun computeMvp(): FloatArray {
        val dist = radius * 3f / zoom
        Matrix.perspectiveM(proj, 0, 40f, viewW.toFloat() / viewH, max(0.1f, dist - radius * 4), dist + radius * 4)
        Matrix.setLookAtM(viewM, 0, panX * 0f, 0f, dist, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, panX, panY, 0f)
        Matrix.rotateM(model, 0, rotX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, rotZ, 0f, 0f, 1f)
        Matrix.translateM(model, 0, -center[0], -center[1], -center[2])
        val mv = FloatArray(16)
        Matrix.multiplyMM(mv, 0, viewM, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
        return mvp.clone()
    }

    // ---------------- GL ----------------
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.12f, 0.14f, 0.17f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        prog = GlUtil.program(
            """
            uniform mat4 uMvp; uniform mat4 uModel; uniform float uHasColor;
            attribute vec3 aPos; attribute vec3 aNrm; attribute vec3 aCol;
            varying vec3 vN; varying vec3 vC;
            void main(){ gl_Position = uMvp * vec4(aPos,1.0); vN = mat3(uModel) * aNrm;
              vC = uHasColor > 0.5 ? aCol : vec3(0.62,0.72,0.78); }
            """.trimIndent(),
            """
            precision mediump float; varying vec3 vN; varying vec3 vC;
            void main(){ vec3 n = normalize(vN); vec3 l = normalize(vec3(0.3,0.5,1.0));
              float d = abs(dot(n,l)); gl_FragColor = vec4(vC*(0.35+0.75*d),1.0); }
            """.trimIndent()
        )
        lineProg = GlUtil.program(
            "uniform mat4 uMvp; attribute vec3 aPos; void main(){ gl_Position = uMvp*vec4(aPos,1.0); gl_PointSize = 18.0; }",
            "precision mediump float; void main(){ gl_FragColor = vec4(1.0,0.3,0.2,1.0); }"
        )
        GLES30.glGenBuffers(4, vbo, 0)
        fun upload(i: Int, target: Int, buf: java.nio.Buffer, bytes: Int) {
            GLES30.glBindBuffer(target, vbo[i]); GLES30.glBufferData(target, bytes, buf, GLES30.GL_STATIC_DRAW)
        }
        upload(0, GLES30.GL_ARRAY_BUFFER, GlUtil.floatBuffer(verts), verts.size * 4)
        upload(1, GLES30.GL_ARRAY_BUFFER, GlUtil.floatBuffer(norms), norms.size * 4)
        val c = cols ?: ByteArray(3)
        upload(2, GLES30.GL_ARRAY_BUFFER, ByteBuffer.allocateDirect(c.size).put(c).position(0), c.size)
        val ib = ByteBuffer.allocateDirect(idx.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(idx).position(0)
        upload(3, GLES30.GL_ELEMENT_ARRAY_BUFFER, ib, idx.size * 4)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width; viewH = height; GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (idx.isEmpty()) return
        val m = computeMvp()
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uMvp"), 1, false, m, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uModel"), 1, false, model, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uHasColor"), if (cols != null) 1f else 0f)
        val aPos = GLES30.glGetAttribLocation(prog, "aPos")
        val aNrm = GLES30.glGetAttribLocation(prog, "aNrm")
        val aCol = GLES30.glGetAttribLocation(prog, "aCol")
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 0, 0); GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[1])
        GLES30.glVertexAttribPointer(aNrm, 3, GLES30.GL_FLOAT, false, 0, 0); GLES30.glEnableVertexAttribArray(aNrm)
        if (cols != null && aCol >= 0) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[2])
            GLES30.glVertexAttribPointer(aCol, 3, GLES30.GL_UNSIGNED_BYTE, true, 0, 0); GLES30.glEnableVertexAttribArray(aCol)
        } else if (aCol >= 0) GLES30.glDisableVertexAttribArray(aCol)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vbo[3])
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, idx.size, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aNrm)
        if (aCol >= 0) GLES30.glDisableVertexAttribArray(aCol)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

        if (picks.isNotEmpty()) {
            val pts = FloatArray(picks.size * 3)
            for (i in picks.indices) { pts[i * 3] = picks[i][0]; pts[i * 3 + 1] = picks[i][1]; pts[i * 3 + 2] = picks[i][2] }
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(lineProg)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(lineProg, "uMvp"), 1, false, m, 0)
            val a = GLES30.glGetAttribLocation(lineProg, "aPos")
            GLES30.glVertexAttribPointer(a, 3, GLES30.GL_FLOAT, false, 0, GlUtil.floatBuffer(pts))
            GLES30.glEnableVertexAttribArray(a)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, picks.size)
            if (picks.size == 2) { GLES30.glLineWidth(6f); GLES30.glDrawArrays(GLES30.GL_LINES, 0, 2) }
            GLES30.glDisableVertexAttribArray(a)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        }
    }
}
