package vn.tdh.quet3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.tdh.quet3d.analysis.GeometryAnalyzer
import vn.tdh.quet3d.export.Exporters
import vn.tdh.quet3d.mesh.MarchingCubes
import vn.tdh.quet3d.mesh.Mesh
import vn.tdh.quet3d.mesh.MeshOps
import vn.tdh.quet3d.scan.TsdfVolume
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kiểm thử chuỗi xử lý bằng vật thể dựng sẵn biết trước kích thước.
 * Mọi kết quả in ra để đối chiếu, ghi vào build/test-report.txt.
 */
class PipelineTest {

    private val report = StringBuilder()
    private fun log(s: String) { println(s); report.append(s).append('\n') }
    private fun flush(name: String) {
        val f = File("build/test-report.txt"); f.parentFile?.mkdirs()
        f.appendText("=== $name ===\n$report\n")
    }

    /** Tạo TSDF giải tích từ hàm khoảng cách có dấu (mét, dương = ngoài vật). */
    private fun analyticVolume(n: Int, size: Float, origin: FloatArray, sdf: (Float, Float, Float) -> Float): TsdfVolume {
        val v = TsdfVolume(n, size, origin)
        for (z in 0 until n) for (y in 0 until n) for (x in 0 until n) {
            val px = origin[0] + (x + 0.5f) * v.voxelSize
            val py = origin[1] + (y + 0.5f) * v.voxelSize
            val pz = origin[2] + (z + 0.5f) * v.voxelSize
            val d = sdf(px, py, pz) / v.trunc
            val i = x + n * (y + n * z)
            v.tsdf[i] = (max(-1f, min(1f, d)) * 32767f).toInt().toShort()
            v.weight[i] = 10
        }
        return v
    }

    private fun boxSdf(x: Float, y: Float, z: Float, hx: Float, hy: Float, hz: Float): Float {
        val qx = abs(x) - hx; val qy = abs(y) - hy; val qz = abs(z) - hz
        val ox = max(qx, 0f); val oy = max(qy, 0f); val oz = max(qz, 0f)
        return sqrt(ox * ox + oy * oy + oz * oz) + min(max(qx, max(qy, qz)), 0f)
    }

    private fun checkMeshValid(m: Mesh) {
        for (i in m.indices) assertTrue("chỉ số đỉnh ngoài phạm vi", i in 0 until m.vertexCount)
        for (f in m.vertices) assertTrue("toạ độ NaN", !f.isNaN())
    }

    // ---------- 1. Khối hộp 60×40×20 mm ----------
    @Test fun box_dimensions_volume_planes() {
        // AR: Y lên. Hộp nửa cạnh hx=30, hy(cao)=10, hz=20 mm
        val vol = analyticVolume(128, 0.1f, floatArrayOf(-0.05f, -0.05f, -0.05f)) { x, y, z -> boxSdf(x, y, z, 0.030f, 0.010f, 0.020f) }
        val m = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 1)
        checkMeshValid(m)
        val a = GeometryAnalyzer.analyze(m)
        val d = a.obb.dimensionsMm
        log("Hộp thật 60×40×20 mm → OBB %.2f × %.2f × %.2f mm, tam giác %d".format(d[0], d[1], d[2], m.triangleCount))
        log("Thể tích thật 48000 mm³ → %s".format(a.volumeMm3?.let { "%.0f".format(it) } ?: "null (mesh hở)"))
        log("Số mặt phẳng tìm được: ${a.planes.size}")
        a.planes.forEach { log("  mặt n=(%.2f,%.2f,%.2f) d=%.2f diện tích %.0f %s".format(it.normal[0], it.normal[1], it.normal[2], it.distanceMm, it.areaMm2, it.relations)) }
        flush("box")
        assertEquals(60.0, d[0], 0.6); assertEquals(40.0, d[1], 0.6); assertEquals(20.0, d[2], 0.6)
        assertNotNull("mesh hộp phải kín", a.volumeMm3)
        assertEquals(48000.0, a.volumeMm3!!, 48000.0 * 0.03)
        assertEquals("hộp phải có đúng 6 mặt phẳng", 6, a.planes.size)
        assertTrue("phải có mặt X ±30", a.planes.any { abs(abs(it.normal[0]) - 1) < 0.01 && abs(abs(it.distanceMm) - 30) < 1 })
        // trục Z CAD = Y AR → AABB cao 20
        assertEquals(20.0, a.obb.maxMm[2] - a.obb.minMm[2], 1.0)
    }

    // ---------- 2. Tấm có lỗ xuyên Ø20 ----------
    @Test fun plate_with_hole_detected() {
        // Tấm 80×80×10 (cao theo Y AR), lỗ Ø20 xuyên theo Y
        val vol = analyticVolume(160, 0.12f, floatArrayOf(-0.06f, -0.06f, -0.06f)) { x, y, z ->
            val plate = boxSdf(x, y, z, 0.040f, 0.005f, 0.040f)
            val hole = 0.010f - sqrt(x * x + z * z)   // dương bên trong lỗ
            max(plate, hole)
        }
        val m = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 1)
        checkMeshValid(m)
        val a = GeometryAnalyzer.analyze(m)
        log("Tấm 80×80×10 lỗ Ø20 → OBB %.1f × %.1f × %.1f".format(a.obb.dimensionsMm[0], a.obb.dimensionsMm[1], a.obb.dimensionsMm[2]))
        a.holes.forEach { log("  lỗ/trụ: Ø%.2f type=%s tâm=(%.1f,%.1f,%.1f) trục=(%.2f,%.2f,%.2f) rms=%.3f".format(it.diameterMm, it.type, it.centerMm[0], it.centerMm[1], it.centerMm[2], it.axis[0], it.axis[1], it.axis[2], it.rmsMm)) }
        flush("plate_hole")
        assertEquals(80.0, a.obb.dimensionsMm[0], 1.5); assertEquals(80.0, a.obb.dimensionsMm[1], 1.5); assertEquals(10.0, a.obb.dimensionsMm[2], 1.0)
        val hole = a.holes.filter { it.type == "hole" }.minByOrNull { abs(it.diameterMm - 20.0) }
        assertNotNull("phải nhận ra lỗ", hole)
        assertEquals(20.0, hole!!.diameterMm, 1.0)
        assertTrue("trục lỗ phải theo Z CAD", abs(hole.axis[2]) > 0.95)
    }

    // ---------- 3. Dung hợp ảnh độ sâu giả lập: quả cầu R=40 mm ----------
    @Test fun depth_fusion_sphere() {
        val R = 0.04f
        val c = floatArrayOf(0f, 0.05f, 0f)
        val vol = TsdfVolume(128, 0.16f, floatArrayOf(-0.08f, -0.03f, -0.08f))
        val w = 160; val h = 120; val fx = 120f; val fy = 120f; val cx = 80f; val cy = 60f
        var frames = 0
        for (elev in floatArrayOf(-0.3f, 0.2f, 0.7f, 1.2f)) for (k in 0 until 12) {
            val az = k * (Math.PI.toFloat() * 2 / 12)
            val dist = 0.30f
            val eye = floatArrayOf(c[0] + dist * cos(elev) * cos(az), c[1] + dist * sin(elev), c[2] + dist * cos(elev) * sin(az))
            val pose = lookAtPose(eye, c)
            val depth = ShortArray(w * h)
            for (v in 0 until h) for (u in 0 until w) {
                val xr = (u + 0.5f - cx) / fx; val yr = -(v + 0.5f - cy) / fy
                val dx = pose[0] * xr + pose[4] * yr - pose[8]
                val dy = pose[1] * xr + pose[5] * yr - pose[9]
                val dz = pose[2] * xr + pose[6] * yr - pose[10]
                // giao tia eye + t*d với cầu
                val ox = eye[0] - c[0]; val oy = eye[1] - c[1]; val oz = eye[2] - c[2]
                val A = dx * dx + dy * dy + dz * dz; val B = 2 * (ox * dx + oy * dy + oz * dz); val C = ox * ox + oy * oy + oz * oz - R * R
                val disc = B * B - 4 * A * C
                if (disc > 0) { val t = (-B - sqrt(disc)) / (2 * A); if (t > 0) depth[v * w + u] = (t * 1000f).toInt().toShort() }
            }
            vol.integrate(depth, null, w, h, fx, fy, cx, cy, pose, 0, 0.05f, 1.5f)
            frames++
        }
        val m = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 2)
        checkMeshValid(m)
        var sum = 0.0; var maxErr = 0.0
        for (i in 0 until m.vertexCount) {
            val x = m.vertices[i * 3] - c[0]; val y = m.vertices[i * 3 + 1] - c[1]; val z = m.vertices[i * 3 + 2] - c[2]
            val e = abs(sqrt(x * x + y * y + z * z) - R) * 1000.0
            sum += e; maxErr = max(maxErr, e)
        }
        val mean = sum / max(1, m.vertexCount)
        val a = GeometryAnalyzer.analyze(m)
        log("Cầu R=40 mm, $frames khung giả lập, voxel %.2f mm → %d tam giác".format(vol.voxelSize * 1000, m.triangleCount))
        log("Sai số bán kính: trung bình %.3f mm, lớn nhất %.3f mm".format(mean, maxErr))
        log("OBB %.1f × %.1f × %.1f (thật 80×80×80)".format(a.obb.dimensionsMm[0], a.obb.dimensionsMm[1], a.obb.dimensionsMm[2]))
        flush("sphere_fusion")
        assertTrue("phải có bề mặt", m.triangleCount > 1000)
        assertTrue("sai số TB phải < 0.6 mm, được $mean", mean < 0.6)
        assertEquals(80.0, a.obb.dimensionsMm[0], 2.0)
    }

    /** Pose camera→thế giới, cột-trước, camera nhìn theo -Z, +Y lên. */
    private fun lookAtPose(eye: FloatArray, target: FloatArray): FloatArray {
        var fx = target[0] - eye[0]; var fy = target[1] - eye[1]; var fz = target[2] - eye[2]
        val fl = sqrt(fx * fx + fy * fy + fz * fz); fx /= fl; fy /= fl; fz /= fl
        // right = f × up(0,1,0)
        var rx = -fz; var ry = 0f; var rz = fx
        var rl = sqrt(rx * rx + rz * rz); if (rl < 1e-4f) { rx = 1f; rz = 0f; rl = 1f }
        rx /= rl; rz /= rl
        // up = right × f
        val ux = ry * fz - rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy - ry * fx
        return floatArrayOf(rx, ry, rz, 0f, ux, uy, uz, 0f, -fx, -fy, -fz, 0f, eye[0], eye[1], eye[2], 1f)
    }

    // ---------- 4. MeshOps ----------
    @Test fun meshops_clean_smooth_decimate() {
        // hộp chính + mảnh vụn nhỏ + "mặt bàn" mỏng ở đáy
        val vol = analyticVolume(128, 0.12f, floatArrayOf(-0.06f, -0.06f, -0.06f)) { x, y, z ->
            val main = boxSdf(x, y - 0.01f, z, 0.025f, 0.02f, 0.025f)
            val crumb = boxSdf(x - 0.045f, y - 0.04f, z - 0.045f, 0.002f, 0.002f, 0.002f)
            min(main, crumb)
        }
        val m0 = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 1)
        val m1 = MeshOps.keepLargestComponents(m0, 0.05f)
        val m2 = MeshOps.removeBelowPlane(m1, -0.01f, 0.002f)
        val m3 = MeshOps.smoothTaubin(m2, 1)
        val m4 = MeshOps.decimateClustering(m3, 0.003f)
        checkMeshValid(m1); checkMeshValid(m3); checkMeshValid(m4)
        fun bboxY(m: Mesh): Pair<Float, Float> { var a = 1f; var b = -1f; for (i in 0 until m.vertexCount) { a = min(a, m.vertices[i * 3 + 1]); b = max(b, m.vertices[i * 3 + 1]) }; return a to b }
        val (y0, y1) = bboxY(m2); val (y2, y3) = bboxY(m3); val (yA, yB) = bboxY(m1)
        log("Tam giác: gốc ${m0.triangleCount} → bỏ vụn ${m1.triangleCount} → cắt đáy ${m2.triangleCount} → làm mịn ${m3.triangleCount} → giảm ${m4.triangleCount}")
        log("Cao gốc %.2f mm (thật 40); sau cắt đáy %.2f; sau làm mịn %.2f".format((yB - yA) * 1000, (y1 - y0) * 1000, (y3 - y2) * 1000))
        flush("meshops")
        assertTrue("phải bỏ được mảnh vụn", m1.triangleCount < m0.triangleCount)
        assertTrue("cắt đáy phải bớt tam giác", m2.triangleCount < m1.triangleCount)
        assertTrue("giảm lưới phải bớt ≥ 50%", m4.triangleCount < m3.triangleCount / 2)
        assertEquals(40.0, ((yB - yA) * 1000).toDouble(), 0.6)
        assertEquals("làm mịn không được làm co", ((y1 - y0) * 1000).toDouble(), ((y3 - y2) * 1000).toDouble(), 0.2)
    }

    // ---------- 5. Xuất file ----------
    @Test fun exporters_formats() {
        val vol = analyticVolume(48, 0.06f, floatArrayOf(-0.03f, -0.03f, -0.03f)) { x, y, z -> boxSdf(x, y, z, 0.02f, 0.01f, 0.015f) }
        val m = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 1)
        m.colors = ByteArray(m.vertexCount * 3) { 100 }
        val stl = ByteArrayOutputStream().also { Exporters.writeStl(m, it) }.toByteArray()
        val obj = ByteArrayOutputStream().also { Exporters.writeObj(m, it) }.toString("UTF-8")
        val ply = ByteArrayOutputStream().also { Exporters.writePly(m, it) }.toByteArray()
        val step = ByteArrayOutputStream().also { Exporters.writeStepFaceted(m, it, "TEST") }.toString("US-ASCII")
        val a = GeometryAnalyzer.analyze(m)
        val dxf = ByteArrayOutputStream().also { Exporters.writeDxfSections(a.sections, it) }.toString("US-ASCII")
        File("build/test-out").mkdirs()
        File("build/test-out/box.step").writeText(step); File("build/test-out/box.stl").writeBytes(stl)
        File("build/test-out/box.dxf").writeText(dxf); File("build/test-out/box.obj").writeText(obj)
        File("build/test-out/box.ply").writeBytes(ply)
        val faces = Regex("=FACE\\(").findAll(step).count()
        log("STL ${stl.size} byte (mong đợi ${84 + 50 * m.triangleCount}), OBJ ${obj.lines().count { it.startsWith("f ") }} mặt, STEP $faces FACE / ${m.triangleCount} tam giác, DXF ${dxf.length} ký tự, ${a.sections.size} lát cắt")
        // toạ độ STL theo mm và Z lên: hộp cao (Y AR=20mm) → Z CAD 20mm
        var zmin = Float.MAX_VALUE; var zmax = -Float.MAX_VALUE
        val bb = java.nio.ByteBuffer.wrap(stl).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (t in 0 until m.triangleCount) for (k in 0..2) { val z = bb.getFloat(84 + t * 50 + 12 + k * 12 + 8); zmin = min(zmin, z); zmax = max(zmax, z) }
        log("STL chiều Z: %.2f mm (thật 20)".format(zmax - zmin))
        flush("exporters")
        assertEquals(84 + 50 * m.triangleCount, stl.size)
        assertEquals(m.triangleCount, faces)
        assertTrue(step.contains("FACETED_BREP_SHAPE_REPRESENTATION") && step.trim().endsWith("END-ISO-10303-21;"))
        assertTrue(dxf.trim().endsWith("EOF"))
        assertTrue(String(ply, 0, 200, Charsets.US_ASCII).contains("property uchar red"))
        assertEquals(20.0, (zmax - zmin).toDouble(), 1.0)
        val js = a.toJson().toString()
        assertTrue(js.contains("dimensionsMm"))
    }
}
