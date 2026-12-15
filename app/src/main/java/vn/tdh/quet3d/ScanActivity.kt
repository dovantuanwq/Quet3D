package vn.tdh.quet3d

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import vn.tdh.quet3d.gl.BackgroundRenderer
import vn.tdh.quet3d.gl.GlUtil
import vn.tdh.quet3d.gl.SimpleRenderer
import vn.tdh.quet3d.scan.Keyframe
import vn.tdh.quet3d.scan.ScanProcessor
import vn.tdh.quet3d.scan.TsdfVolume
import java.io.File
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.acos
import kotlin.math.abs
import kotlin.math.sqrt

class ScanActivity : Activity(), GLSurfaceView.Renderer {

    private enum class State { FIND_PLANE, READY, SCANNING, PAUSED, PROCESSING }

    private lateinit var glView: GLSurfaceView
    private lateinit var status: TextView
    private lateinit var btnMain: Button
    private lateinit var btnDone: Button
    private var session: Session? = null
    private var installRequested = false

    private val bg = BackgroundRenderer()
    private val simple = SimpleRenderer()
    private var viewW = 1; private var viewH = 1

    @Volatile private var state = State.FIND_PLANE
    private var boxSize = 0.3f
    private var res = 192
    private var volume: TsdfVolume? = null
    private var planeY = 0f
    private var boxLines: FloatBuffer? = null

    private val worker = Executors.newSingleThreadExecutor()
    private val previewWorker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val previewBusy = AtomicBoolean(false)
    @Volatile private var previewPts: FloatBuffer? = null
    @Volatile private var previewCount = 0
    private var lastPreviewMs = 0L
    private var lastDepthTs = 0L

    private lateinit var scanDir: File
    private val keyframes = ArrayList<Keyframe>()
    private var lastKfPose: FloatArray? = null
    private val maxKeyframes = 48

    @Volatile private var pendingTap: FloatArray? = null
    @Volatile private var trackingMsg = ""
    @Volatile private var planeFound = false
    @Volatile private var autoStart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        boxSize = intent.getFloatExtra("size", 0.3f)
        res = intent.getIntExtra("res", 192)
        val name = "Quet_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        scanDir = File(getExternalFilesDir("scans"), name).apply { mkdirs() }
        File(scanDir, "frames").mkdirs()

        val root = FrameLayout(this)
        glView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@ScanActivity)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        root.addView(glView)
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f
            setBackgroundColor(0x99000000.toInt()); setPadding(24, 60, 24, 16)
            text = "Đang khởi động camera…"
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setBackgroundColor(0x99000000.toInt()); setPadding(16, 16, 16, 48)
        }
        val btnCancel = Button(this).apply { text = "Huỷ"; setOnClickListener { cancelScan() } }
        btnMain = Button(this).apply { text = "Bắt đầu"; setOnClickListener { toggleScan() } }
        btnDone = Button(this).apply { text = "Hoàn tất"; isEnabled = false; setOnClickListener { finishScan() } }
        val lp = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(8, 0, 8, 0) }
        bar.addView(btnCancel, lp); bar.addView(btnMain, LinearLayout.LayoutParams(lp)); bar.addView(btnDone, LinearLayout.LayoutParams(lp))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        glView.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_UP && (state == State.FIND_PLANE || state == State.READY)) {
                pendingTap = floatArrayOf(e.x, e.y)
            }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return }
                    else -> {}
                }
                val s = Session(this)
                chooseCameraConfig(s)
                val cfg = Config(s)
                cfg.depthMode = when {
                    s.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY) -> Config.DepthMode.RAW_DEPTH_ONLY
                    s.isDepthModeSupported(Config.DepthMode.AUTOMATIC) -> Config.DepthMode.AUTOMATIC
                    else -> Config.DepthMode.DISABLED
                }
                if (cfg.depthMode == Config.DepthMode.DISABLED) {
                    Toast.makeText(this, "Máy không hỗ trợ ARCore Depth", Toast.LENGTH_LONG).show()
                    finish(); return
                }
                cfg.focusMode = Config.FocusMode.AUTO
                cfg.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                cfg.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                cfg.lightEstimationMode = Config.LightEstimationMode.DISABLED
                s.configure(cfg)
                session = s
            } catch (e: Exception) {
                val msg = when (e) {
                    is com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException,
                    is com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException ->
                        "Chưa cài \"Google Play Services for AR\". Tải APK tại github.com/google-ar/arcore-android-sdk/releases rồi cài."
                    is com.google.ar.core.exceptions.UnavailableApkTooOldException ->
                        "Bản \"Google Play Services for AR\" quá cũ – cài bản mới nhất từ GitHub google-ar."
                    is com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException ->
                        "ARCore báo máy không tương thích (thường do bản ROM Trung Quốc)."
                    else -> "Lỗi ARCore: ${e.javaClass.simpleName}: ${e.message}"
                }
                android.app.AlertDialog.Builder(this).setTitle("Không khởi động được ARCore").setMessage(msg)
                    .setPositiveButton("Đóng") { _, _ -> finish() }.setCancelable(false).show()
                return
            }
        }
        try { session?.resume() } catch (e: Exception) {
            Toast.makeText(this, "Không mở được camera: ${e.message}", Toast.LENGTH_LONG).show(); finish(); return
        }
        glView.onResume()
    }

    /** Chọn cấu hình camera có ảnh CPU lớn nhất (≤1920) để ảnh màu nét hơn. */
    private fun chooseCameraConfig(s: Session) {
        val filter = CameraConfigFilter(s).setFacingDirection(CameraConfig.FacingDirection.BACK)
        val list = s.getSupportedCameraConfigs(filter)
        val best = list.filter { it.imageSize.width <= 1920 }
            .maxByOrNull { it.imageSize.width * it.imageSize.height }
        if (best != null) s.cameraConfig = best
    }

    override fun onPause() {
        super.onPause()
        if (state == State.SCANNING) state = State.PAUSED
        glView.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown(); previewWorker.shutdown()
        session?.close(); session = null
    }

    // ---------------- GL ----------------
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        bg.create(); simple.create()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width; viewH = height
        GLES20.glViewport(0, 0, width, height)
        session?.setDisplayGeometry(windowManager.defaultDisplay.rotation, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (state == State.PROCESSING) return
        s.setCameraTextureName(bg.textureId)
        val frame: Frame = try { s.update() } catch (e: Exception) { return }
        if (frame.hasDisplayGeometryChanged()) {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, bg.ndcQuad,
                Coordinates2d.TEXTURE_NORMALIZED, bg.texCoords
            )
        }
        if (frame.timestamp == 0L) return
        bg.draw()
        val cam = frame.camera

        trackingMsg = if (cam.trackingState == TrackingState.TRACKING) "" else when (cam.trackingFailureReason) {
            TrackingFailureReason.INSUFFICIENT_LIGHT -> "Thiếu sáng – bật thêm đèn"
            TrackingFailureReason.EXCESSIVE_MOTION -> "Di chuyển chậm lại"
            TrackingFailureReason.INSUFFICIENT_FEATURES -> "Hướng camera vào vùng có nhiều chi tiết"
            else -> "Đang định vị lại…"
        }
        if (cam.trackingState != TrackingState.TRACKING) { updateStatus(); return }

        val proj = FloatArray(16); val view = FloatArray(16); val vp = FloatArray(16)
        cam.getProjectionMatrix(proj, 0, 0.03f, 20f)
        cam.getViewMatrix(view, 0)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

        handleTap(frame)

        if (state == State.FIND_PLANE) {
            planeFound = s.getAllTrackables(Plane::class.java).any { it.trackingState == TrackingState.TRACKING }
        }

        if (state == State.SCANNING) {
            fuseDepth(frame)
            captureKeyframe(frame)
            requestPreview()
        }

        if (state == State.FIND_PLANE || state == State.READY) {
            updatePointCloud(frame)
            pointCloudBuf?.let { simple.draw(GLES20.GL_POINTS, it, pointCloudCount, vp, floatArrayOf(1f, 1f, 1f, 0.9f), 8f) }
        }
        boxLines?.let { simple.draw(GLES20.GL_LINES, it, 24, vp, floatArrayOf(0.1f, 0.9f, 1f, 1f)) }
        previewPts?.let { simple.draw(GLES20.GL_POINTS, it, previewCount, vp, floatArrayOf(1f, 0.75f, 0.1f, 1f), 5f) }
        updateStatus()
    }

    private fun handleTap(frame: Frame) {
        val tap = pendingTap ?: return
        pendingTap = null
        val start = autoStart; autoStart = false
        val hits = frame.hitTest(tap[0], tap[1])
        // ưu tiên mặt phẳng ngang, sau đó bất kỳ điểm nào (điểm độ sâu, điểm đặc trưng)
        val hit = hits.firstOrNull { val t = it.trackable; t is Plane && t.type == Plane.Type.HORIZONTAL_UPWARD_FACING && t.isPoseInPolygon(it.hitPose) }
            ?: hits.firstOrNull()
        val cx: Float; val cz: Float
        if (hit != null) {
            val p = hit.hitPose
            planeY = p.ty(); cx = p.tx(); cz = p.tz()
        } else if (start) {
            // không chạm trúng gì: đặt hộp cách camera 30 cm theo hướng nhìn
            val cp = frame.camera.pose
            val f = cp.zAxis   // trục Z camera (hướng ra sau)
            val px = cp.tx() - f[0] * 0.3f; val py = cp.ty() - f[1] * 0.3f; val pz = cp.tz() - f[2] * 0.3f
            planeY = py - boxSize / 2; cx = px; cz = pz
        } else {
            runOnUiThread { Toast.makeText(this, "Chưa chạm trúng bề mặt – lia máy thêm cho có nhiều chấm trắng rồi chạm lại", Toast.LENGTH_SHORT).show() }
            return
        }
        val origin = floatArrayOf(cx - boxSize / 2, planeY - 0.01f, cz - boxSize / 2)
        volume = TsdfVolume(res, boxSize, origin)
        boxLines = GlUtil.floatBuffer(boxVertices(origin, boxSize))
        if (start) {
            state = State.SCANNING
            runOnUiThread { btnMain.text = "Tạm dừng"; btnDone.isEnabled = true }
        } else {
            state = State.READY
            runOnUiThread { btnMain.text = "Bắt đầu" }
        }
    }

    private var pointCloudBuf: FloatBuffer? = null
    private var pointCloudCount = 0
    private fun updatePointCloud(frame: Frame) {
        try {
            frame.acquirePointCloud().use { pc ->
                val src = pc.points
                val n = src.remaining() / 4
                val a = FloatArray(n * 3)
                for (i in 0 until n) { a[i * 3] = src.get(i * 4); a[i * 3 + 1] = src.get(i * 4 + 1); a[i * 3 + 2] = src.get(i * 4 + 2) }
                pointCloudBuf = GlUtil.floatBuffer(a); pointCloudCount = n
            }
        } catch (_: Exception) {}
    }

    private fun boxVertices(o: FloatArray, s: Float): FloatArray {
        val c = Array(8) { i -> floatArrayOf(o[0] + if (i and 1 != 0) s else 0f, o[1] + if (i and 2 != 0) s else 0f, o[2] + if (i and 4 != 0) s else 0f) }
        val e = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 0, 2, 1, 3, 4, 6, 5, 7, 0, 4, 1, 5, 2, 6, 3, 7)
        val out = FloatArray(e.size * 3)
        for (i in e.indices) { out[i * 3] = c[e[i]][0]; out[i * 3 + 1] = c[e[i]][1]; out[i * 3 + 2] = c[e[i]][2] }
        return out
    }

    private fun fuseDepth(frame: Frame) {
        val vol = volume ?: return
        if (busy.get()) return
        val depthImg = try { frame.acquireRawDepthImage16Bits() } catch (e: NotYetAvailableException) { return } catch (e: Exception) {
            try { frame.acquireDepthImage16Bits() } catch (e2: Exception) { return }
        }
        try {
            if (depthImg.timestamp == lastDepthTs) return
            lastDepthTs = depthImg.timestamp
            val w = depthImg.width; val h = depthImg.height
            val plane = depthImg.planes[0]
            val sb = plane.buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
            val rowShorts = plane.rowStride / 2
            val depth = ShortArray(w * h)
            for (r in 0 until h) { sb.position(r * rowShorts); sb.get(depth, r * w, w) }
            var conf: ByteArray? = null
            try {
                frame.acquireRawDepthConfidenceImage().use { ci ->
                    val cp = ci.planes[0]; val cb = cp.buffer
                    val a = ByteArray(w * h)
                    for (r in 0 until h) { cb.position(r * cp.rowStride); cb.get(a, r * w, w) }
                    conf = a
                }
            } catch (_: Exception) {}
            val intr = frame.camera.textureIntrinsics
            val dims = intr.imageDimensions
            val sx = w.toFloat() / dims[0]; val sy = h.toFloat() / dims[1]
            val f = intr.focalLength; val pp = intr.principalPoint
            val pose = FloatArray(16); frame.camera.pose.toMatrix(pose, 0)
            busy.set(true)
            val c = conf
            worker.execute {
                try {
                    vol.integrate(depth, c, w, h, f[0] * sx, f[1] * sy, pp[0] * sx, pp[1] * sy, pose,
                        minConf = 60, minDepth = 0.08f, maxDepth = 1.2f)
                } finally { busy.set(false) }
            }
        } finally { depthImg.close() }
    }

    private fun captureKeyframe(frame: Frame) {
        if (keyframes.size >= maxKeyframes) return
        val pose = FloatArray(16); frame.camera.pose.toMatrix(pose, 0)
        val last = lastKfPose
        if (last != null) {
            val dx = pose[12] - last[12]; val dy = pose[13] - last[13]; val dz = pose[14] - last[14]
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            val dot = (pose[8] * last[8] + pose[9] * last[9] + pose[10] * last[10]).coerceIn(-1f, 1f)
            val ang = Math.toDegrees(acos(dot).toDouble())
            if (dist < 0.06f && ang < 12.0) return
        }
        val img = try { frame.acquireCameraImage() } catch (e: Exception) { return }
        try {
            val intr = frame.camera.imageIntrinsics
            val f = intr.focalLength; val pp = intr.principalPoint
            val file = File(scanDir, "frames/kf_%02d.jpg".format(keyframes.size))
            Keyframe.saveYuvAsJpeg(img, file)
            keyframes.add(Keyframe(file, pose, f[0], f[1], pp[0], pp[1], img.width, img.height))
            lastKfPose = pose
        } catch (_: Exception) {
        } finally { img.close() }
    }

    private fun requestPreview() {
        val vol = volume ?: return
        val now = System.currentTimeMillis()
        if (now - lastPreviewMs < 1200 || previewBusy.get()) return
        lastPreviewMs = now
        previewBusy.set(true)
        previewWorker.execute {
            try {
                val pts = vol.surfacePoints(40000)
                previewPts = GlUtil.floatBuffer(pts)
                previewCount = pts.size / 3
            } finally { previewBusy.set(false) }
        }
    }

    private var lastStatus = ""
    private fun updateStatus() {
        val vol = volume
        val msg = when (state) {
            State.FIND_PLANE -> (if (planeFound) "✓ Đã nhận mặt bàn. " else "") + "Đặt vật lên bàn, lia máy chậm cho hiện chấm trắng.\nChạm vào mặt bàn ngay dưới vật để đặt hộp ${(boxSize * 100).toInt()} cm – hoặc hướng vật vào giữa màn hình rồi bấm Bắt đầu."
            State.READY -> "Hộp quét đã đặt (chạm lại để dời). Bấm Bắt đầu rồi đi vòng quanh vật, cách 20–40 cm, quét cả phía trên."
            State.SCANNING -> "Đang quét: ${vol?.framesFused ?: 0} khung độ sâu, ${keyframes.size} ảnh màu.\nĐi chậm vòng quanh, nghiêng máy nhìn từ trên xuống và ngang thân vật."
            State.PAUSED -> "Tạm dừng. Bấm Tiếp tục hoặc Hoàn tất."
            State.PROCESSING -> "Đang xử lý…"
        } + if (trackingMsg.isNotEmpty()) "\n⚠ $trackingMsg" else ""
        if (msg != lastStatus) { lastStatus = msg; runOnUiThread { status.text = msg } }
    }

    // ---------------- Điều khiển ----------------
    private fun toggleScan() {
        when (state) {
            State.FIND_PLANE -> { autoStart = true; pendingTap = floatArrayOf(viewW / 2f, viewH / 2f) }
            State.READY, State.PAUSED -> { state = State.SCANNING; btnMain.text = "Tạm dừng"; btnDone.isEnabled = true }
            State.SCANNING -> { state = State.PAUSED; btnMain.text = "Tiếp tục" }
            else -> {}
        }
    }

    private fun cancelScan() {
        state = State.PROCESSING
        scanDir.deleteRecursively()
        finish()
    }

    private fun finishScan() {
        val vol = volume ?: return
        if (vol.framesFused < 5) { Toast.makeText(this, "Chưa đủ dữ liệu, quét thêm", Toast.LENGTH_SHORT).show(); return }
        state = State.PROCESSING
        btnMain.isEnabled = false; btnDone.isEnabled = false
        session?.pause()
        status.text = "Đang xử lý…"
        val kfs = ArrayList(keyframes)
        Thread {
            // chờ lượt dung hợp cuối xong
            while (busy.get()) Thread.sleep(20)
            try {
                ScanProcessor.process(vol, kfs, planeY, scanDir) { p ->
                    runOnUiThread { status.text = "Đang xử lý: $p" }
                }
                runOnUiThread {
                    startActivity(Intent(this, ViewerActivity::class.java).putExtra("dir", scanDir.absolutePath))
                    finish()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    status.text = "Lỗi xử lý: ${e.message}"
                    Toast.makeText(this, "Lỗi: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    @Suppress("unused") private fun View.hide() { visibility = View.GONE }
    @Suppress("unused") private fun absf(v: Float) = abs(v)
}
