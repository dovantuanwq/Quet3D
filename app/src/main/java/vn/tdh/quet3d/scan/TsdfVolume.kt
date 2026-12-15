package vn.tdh.quet3d.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lưới TSDF lập phương n^3. Quy ước xem SPEC_CHATGPT.md.
 * Dung hợp kiểu "ray-driven": mỗi điểm ảnh độ sâu cập nhật các voxel trong dải ±trunc quanh bề mặt.
 */
class TsdfVolume(val n: Int, val size: Float, val origin: FloatArray) {
    val voxelSize = size / n
    val trunc = max(voxelSize * 4f, 0.006f)
    val tsdf = ShortArray(n * n * n) { 32767 }
    val weight = ByteArray(n * n * n)
    @Volatile var framesFused = 0
    @Volatile var observedVoxels = 0

    /**
     * depthMm: độ sâu (mm, không dấu trong Short), conf: độ tin cậy 0..255 (có thể null),
     * w,h: kích thước ảnh độ sâu; fx,fy,cx,cy: nội tại theo ảnh độ sâu;
     * pose: ma trận 4x4 cột-trước (column-major, kiểu OpenGL) camera→thế giới, camera nhìn theo -Z, +Y lên.
     */
    fun integrate(
        depthMm: ShortArray, conf: ByteArray?, w: Int, h: Int,
        fx: Float, fy: Float, cx: Float, cy: Float,
        pose: FloatArray, minConf: Int, minDepth: Float, maxDepth: Float
    ) {
        val r00 = pose[0]; val r10 = pose[1]; val r20 = pose[2]
        val r01 = pose[4]; val r11 = pose[5]; val r21 = pose[6]
        val r02 = pose[8]; val r12 = pose[9]; val r22 = pose[10]
        val tx = pose[12]; val ty = pose[13]; val tz = pose[14]
        val ox = origin[0]; val oy = origin[1]; val oz = origin[2]
        val inv = 1f / voxelSize
        val step = voxelSize * 0.7f
        var newObs = 0

        for (v in 0 until h) {
            val yr = -(v + 0.5f - cy) / fy
            val rowOff = v * w
            for (u in 0 until w) {
                val i = rowOff + u
                val dmm = depthMm[i].toInt() and 0xFFFF
                if (dmm == 0) continue
                if (conf != null && (conf[i].toInt() and 0xFF) < minConf) continue
                val d = dmm * 0.001f
                if (d < minDepth || d > maxDepth) continue
                val xr = (u + 0.5f - cx) / fx
                // hướng tia trong camera (z = -1 trên mỗi mét độ sâu)
                val dirx = r00 * xr + r01 * yr - r02
                val diry = r10 * xr + r11 * yr - r12
                val dirz = r20 * xr + r21 * yr - r22
                val rayLen = sqrt(xr * xr + yr * yr + 1f)
                // trọng số theo độ tin cậy và khoảng cách
                val cw = if (conf != null) (conf[i].toInt() and 0xFF) / 255f else 0.6f
                val wNew = max(1, (cw * 10f / (0.5f + d)).toInt())
                // đi dọc tia theo độ sâu từ d-trunc tới d+trunc (độ sâu dọc trục Z)
                val dStart = d - trunc / rayLen
                val dEnd = d + trunc / rayLen
                val dStep = step / rayLen
                var dd = dStart
                var lastIdx = -1
                while (dd <= dEnd) {
                    val px = tx + dirx * dd
                    val py = ty + diry * dd
                    val pz = tz + dirz * dd
                    val ix = ((px - ox) * inv).toInt()
                    val iy = ((py - oy) * inv).toInt()
                    val iz = ((pz - oz) * inv).toInt()
                    if (ix in 0 until n && iy in 0 until n && iz in 0 until n) {
                        val idx = ix + n * (iy + n * iz)
                        if (idx != lastIdx) {
                            lastIdx = idx
                            // khoảng cách có dấu dọc tia, tính từ tâm voxel
                            val vx = ox + (ix + 0.5f) * voxelSize - tx
                            val vy = oy + (iy + 0.5f) * voxelSize - ty
                            val vz = oz + (iz + 0.5f) * voxelSize - tz
                            // độ sâu của tâm voxel dọc trục nhìn của camera (-Z camera)
                            val vDepth = -(r02 * vx + r12 * vy + r22 * vz)
                            val sdf = (d - vDepth) * rayLen
                            val s = min(1f, max(-1f, sdf / trunc))
                            val wOld = weight[idx].toInt() and 0xFF
                            if (wOld == 0) newObs++
                            val tOld = tsdf[idx] / 32767f
                            val wSum = wOld + wNew
                            val t = (tOld * wOld + s * wNew) / wSum
                            tsdf[idx] = (t * 32767f).toInt().toShort()
                            weight[idx] = min(200, wSum).toByte()
                        }
                    }
                    dd += dStep
                }
            }
        }
        observedVoxels += newObs
        framesFused++
    }

    /** Lấy điểm bề mặt để xem trước (toạ độ thế giới), tối đa maxPts điểm. */
    fun surfacePoints(maxPts: Int): FloatArray {
        val thr = (0.35f * 32767).toInt()
        var count = 0
        val total = n * n * n
        for (i in 0 until total) {
            if (weight[i].toInt() and 0xFF >= 3 && abs(tsdf[i].toInt()) < thr) count++
        }
        if (count == 0) return FloatArray(0)
        val stride = max(1, count / maxPts)
        val out = FloatArray(min(count, maxPts + 1) * 3 + 3)
        var k = 0; var seen = 0
        for (z in 0 until n) for (y in 0 until n) for (x in 0 until n) {
            val i = x + n * (y + n * z)
            if (weight[i].toInt() and 0xFF >= 3 && abs(tsdf[i].toInt()) < thr) {
                if (seen % stride == 0 && k + 3 <= out.size) {
                    out[k++] = origin[0] + (x + 0.5f) * voxelSize
                    out[k++] = origin[1] + (y + 0.5f) * voxelSize
                    out[k++] = origin[2] + (z + 0.5f) * voxelSize
                }
                seen++
            }
        }
        return out.copyOf(k)
    }
}
