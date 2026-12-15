package vn.tdh.quet3d.mesh

/**
 * Lưới tam giác. Đơn vị: MÉT, hệ toạ độ thế giới ARCore (Y hướng lên).
 * vertices: x0,y0,z0,x1,... ; normals cùng độ dài (có thể null);
 * indices: 3 chỉ số / tam giác, thứ tự ngược chiều kim đồng hồ nhìn từ ngoài vào;
 * colors: r,g,b (0..255 dạng byte) mỗi đỉnh, có thể null.
 */
class Mesh(
    val vertices: FloatArray,
    val indices: IntArray,
    var normals: FloatArray? = null,
    var colors: ByteArray? = null
) {
    val vertexCount get() = vertices.size / 3
    val triangleCount get() = indices.size / 3
}
