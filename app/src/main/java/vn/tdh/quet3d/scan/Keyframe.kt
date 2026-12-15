package vn.tdh.quet3d.scan

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import java.io.File
import java.io.FileOutputStream

/** Ảnh màu chụp tự động khi quét, kèm tư thế camera (cột-trước, camera→thế giới) và nội tại theo ảnh. */
class Keyframe(
    val file: File,
    val pose: FloatArray,
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
    val width: Int, val height: Int
) {
    companion object {
        /** Chuyển ảnh YUV_420_888 của ARCore sang JPEG. */
        fun saveYuvAsJpeg(img: Image, out: File, quality: Int = 92) {
            val w = img.width; val h = img.height
            val nv21 = ByteArray(w * h * 3 / 2)
            val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
            val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
            var k = 0
            for (r in 0 until h) {
                val base = r * yP.rowStride
                for (c in 0 until w) nv21[k++] = yb.get(base + c * yP.pixelStride)
            }
            val ch = h / 2; val cw = w / 2
            for (r in 0 until ch) {
                val ub0 = r * uP.rowStride; val vb0 = r * vP.rowStride
                for (c in 0 until cw) {
                    nv21[k++] = vb.get(vb0 + c * vP.pixelStride)
                    nv21[k++] = ub.get(ub0 + c * uP.pixelStride)
                }
            }
            FileOutputStream(out).use {
                YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), quality, it)
            }
        }
    }
}
