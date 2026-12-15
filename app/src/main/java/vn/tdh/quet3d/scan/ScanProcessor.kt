package vn.tdh.quet3d.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import org.json.JSONArray
import org.json.JSONObject
import vn.tdh.quet3d.analysis.GeometryAnalyzer
import vn.tdh.quet3d.export.Exporters
import vn.tdh.quet3d.mesh.MarchingCubes
import vn.tdh.quet3d.mesh.Mesh
import vn.tdh.quet3d.mesh.MeshOps
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max

object ScanProcessor {

    fun process(vol: TsdfVolume, kfs: List<Keyframe>, planeY: Float, dir: File, progress: (String) -> Unit) {
        progress("tạo lưới tam giác…")
        var m = MarchingCubes.extract(vol.tsdf, vol.weight, vol.n, vol.voxelSize, vol.origin, 2)
        if (m.triangleCount == 0) throw IllegalStateException("Không có bề mặt nào – quét lại gần vật hơn")
        progress("làm sạch (${m.triangleCount} tam giác)…")
        m = MeshOps.removeBelowPlane(m, planeY, max(vol.voxelSize * 1.5f, 0.002f))
        m = MeshOps.keepLargestComponents(m, 0.05f)
        if (m.triangleCount == 0) throw IllegalStateException("Sau khi cắt mặt bàn không còn gì – vật quá thấp hoặc quét thiếu")
        m = MeshOps.smoothTaubin(m, 1)
        MeshOps.computeNormals(m)

        progress("tô màu từ ${kfs.size} ảnh…")
        colorize(m, kfs)

        progress("phân tích hình học…")
        var am = m
        var acell = vol.voxelSize * 1.2f
        while (am.triangleCount > 80000 && acell < 0.05f) { am = MeshOps.decimateClustering(m, acell); acell *= 1.4f }
        val analysis = GeometryAnalyzer.analyze(am)

        val name = dir.name
        progress("ghi file…")
        FileOutputStream(File(dir, "$name.stl")).buffered().use { Exporters.writeStl(m, it) }
        FileOutputStream(File(dir, "$name.obj")).buffered().use { Exporters.writeObj(m, it) }
        FileOutputStream(File(dir, "$name.ply")).buffered().use { Exporters.writePly(m, it) }
        // STEP dạng mặt tam giác: giảm còn ≤ ~40k tam giác để SolidWorks/AI mở nổi
        var stepMesh = m
        var cell = vol.voxelSize * 1.5f
        while (stepMesh.triangleCount > 40000 && cell < 0.05f) {
            stepMesh = MeshOps.decimateClustering(m, cell); cell *= 1.4f
        }
        FileOutputStream(File(dir, "$name.step")).buffered().use { Exporters.writeStepFaceted(stepMesh, it, name) }
        FileOutputStream(File(dir, "${name}_sections.dxf")).buffered().use { Exporters.writeDxfSections(analysis.sections, it) }
        writeMeshBin(m, File(dir, "mesh.bin"))
        writePhotos(kfs, File(dir, "photos"))

        val info = JSONObject()
        info.put("name", name)
        info.put("created", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        info.put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        info.put("units", "mm")
        info.put("axes", "X phải, Y sâu, Z hướng lên (mặt bàn ở Z≈0)")
        info.put("scan", JSONObject().apply {
            put("box_size_mm", vol.size * 1000.0)
            put("grid", vol.n)
            put("voxel_mm", vol.voxelSize * 1000.0)
            put("depth_frames", vol.framesFused)
            put("photos", kfs.size)
            put("triangles", m.triangleCount)
            put("step_triangles", stepMesh.triangleCount)
            put("estimated_accuracy_mm", "±" + String.format(Locale.US, "%.1f", max(2.0, vol.voxelSize * 1000.0 * 1.5)) + " (ước lượng, phụ thuộc bề mặt/ánh sáng)")
        })
        info.put("analysis", analysis.toJson())
        info.put("caliper", JSONArray())
        File(dir, "info.json").writeText(info.toString(2))
        File(dir, "README_AI.txt").writeText(readme(name))

        progress("đóng gói ZIP…")
        ScanPackager.rezip(dir)
    }

    /** Tô màu đỉnh: mỗi đỉnh lấy màu từ ảnh nhìn thẳng mặt nhất. */
    private fun colorize(m: Mesh, kfs: List<Keyframe>) {
        val nrm = m.normals ?: return
        if (kfs.isEmpty()) return
        val vc = m.vertexCount
        val best = FloatArray(vc) { -1f }
        val colors = ByteArray(vc * 3) { 0x9A.toByte() }
        val opt = BitmapFactory.Options().apply { inSampleSize = 2 }
        for (kf in kfs) {
            val bmp = BitmapFactory.decodeFile(kf.file.absolutePath, opt) ?: continue
            val sc = bmp.width.toFloat() / kf.width
            val p = kf.pose
            val tx = p[12]; val ty = p[13]; val tz = p[14]
            for (i in 0 until vc) {
                val vx = m.vertices[i * 3] - tx; val vy = m.vertices[i * 3 + 1] - ty; val vz = m.vertices[i * 3 + 2] - tz
                // về toạ độ camera: c = R^T v
                val cx = p[0] * vx + p[1] * vy + p[2] * vz
                val cy = p[4] * vx + p[5] * vy + p[6] * vz
                val cz = p[8] * vx + p[9] * vy + p[10] * vz
                if (cz > -0.05f) continue
                val d = -cz
                val len = kotlin.math.sqrt(vx * vx + vy * vy + vz * vz)
                // mức "nhìn thẳng": pháp tuyến ngược hướng tia nhìn
                val facing = -(nrm[i * 3] * vx + nrm[i * 3 + 1] * vy + nrm[i * 3 + 2] * vz) / len
                if (facing <= best[i] || facing < 0.2f) continue
                val u = (kf.fx * cx / d + kf.cx) * sc
                val v = (kf.fy * (-cy) / d + kf.cy) * sc
                if (u < 0 || v < 0 || u >= bmp.width - 1 || v >= bmp.height - 1) continue
                val c = bmp.getPixel(u.toInt(), v.toInt())
                colors[i * 3] = (c shr 16 and 0xFF).toByte()
                colors[i * 3 + 1] = (c shr 8 and 0xFF).toByte()
                colors[i * 3 + 2] = (c and 0xFF).toByte()
                best[i] = facing
            }
            bmp.recycle()
        }
        m.colors = colors
    }

    /** mesh.bin cho trình xem: mm, trục CAD (x, -z, y). */
    private fun writeMeshBin(m: Mesh, f: File) {
        val vc = m.vertexCount; val tc = m.triangleCount
        val hasColor = m.colors != null
        val size = 12 + vc * 24 + (if (hasColor) vc * 3 else 0) + tc * 12
        val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(vc).putInt(tc).putInt(if (hasColor) 1 else 0)
        val v = m.vertices
        for (i in 0 until vc) { bb.putFloat(v[i * 3] * 1000f).putFloat(-v[i * 3 + 2] * 1000f).putFloat(v[i * 3 + 1] * 1000f) }
        val n = m.normals ?: FloatArray(vc * 3)
        for (i in 0 until vc) { bb.putFloat(n[i * 3]).putFloat(-n[i * 3 + 2]).putFloat(n[i * 3 + 1]) }
        if (hasColor) bb.put(m.colors!!)
        for (idx in m.indices) bb.putInt(idx)
        FileOutputStream(f).use { it.write(bb.array()) }
    }

    /** Ảnh cho AI: xoay đứng (cảm biến camera sau nằm ngang 90°), giảm còn ≤ 1600 px. */
    private fun writePhotos(kfs: List<Keyframe>, out: File) {
        out.mkdirs()
        if (kfs.isEmpty()) return
        val step = max(1, kfs.size / 16)
        var k = 0
        for (i in kfs.indices step step) {
            val bmp = BitmapFactory.decodeFile(kfs[i].file.absolutePath) ?: continue
            val mtx = Matrix().apply { postRotate(90f) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mtx, true)
            FileOutputStream(File(out, "anh_%02d.jpg".format(k++))).use { r.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (r !== bmp) r.recycle(); bmp.recycle()
        }
    }

    private fun readme(name: String) = """
GÓI QUÉT 3D: $name  (app Quét 3D – OPPO Find X8 Pro, ARCore Depth)

YÊU CẦU CHO AI
Hãy dựng lại chi tiết này thành PART CAD tham số (sketch + feature: extrude, revolve, cut, hole, fillet…),
KHÔNG dùng mesh làm hình cuối cùng. Thứ tự ưu tiên dữ liệu:
 1. caliper.txt / info.json "caliper": số đo thước cặp – ĐÚNG NHẤT, luôn ưu tiên.
 2. info.json "analysis": hộp bao (obb), các mặt phẳng (planes, góc giữa các mặt), lỗ/trụ (holes: tâm, trục, đường kính).
 3. ${name}_sections.dxf: biên dạng lát cắt 2D tại 25/50/75% mỗi trục – dùng để vẽ sketch.
 4. photos/*.jpg: ảnh thật nhiều góc – để hiểu chi tiết nhỏ, vát mép, ren, chữ.
 5. $name.stl / .obj / .ply / .step: lưới bề mặt (STEP là dạng mặt tam giác) – chỉ để tham khảo hình dạng.
Làm tròn kích thước về giá trị hợp lý (0.5 mm hoặc theo tiêu chuẩn: lỗ bu lông, ống, thép tấm…).
Mặt đáy đặt trên mặt bàn nên có thể bị thiếu; coi đáy là mặt phẳng tại Z = 0 nếu hợp lý.
Liệt kê các kích thước còn nghi ngờ để người dùng đo lại.

QUY ƯỚC
 - Đơn vị: mm. Trục: X phải, Y sâu, Z hướng lên, mặt bàn ≈ Z = 0.
 - Sai số quét ước lượng: xem info.json "scan.estimated_accuracy_mm" (cảm biến độ sâu điện thoại, thường ±2–5 mm).
 - Bề mặt bóng/trong suốt/đen bóng có thể bị thiếu hoặc méo.
""".trimIndent()
}

object ScanPackager {
    /** Đóng gói lại toàn bộ file cho AI thành <tên>.zip trong thư mục bản quét. */
    fun rezip(dir: File) {
        val zip = File(dir, dir.name + ".zip")
        val tmp = File(dir, dir.name + ".zip.tmp")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zos ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(dir).path.replace('\\', '/')
                if (rel.endsWith(".zip") || rel.endsWith(".tmp") || rel == "mesh.bin" || rel.startsWith("frames/")) return@forEach
                zos.putNextEntry(ZipEntry("${dir.name}/$rel"))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        zip.delete(); tmp.renameTo(zip)
    }

    @Suppress("unused") private fun DataOutputStream.unused() = Unit
}
