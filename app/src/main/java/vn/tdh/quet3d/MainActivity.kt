package vn.tdh.quet3d

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import vn.tdh.quet3d.scan.ScanPackager
import java.io.File

class MainActivity : Activity() {

    private val sizes = floatArrayOf(0.1f, 0.2f, 0.3f, 0.5f)
    private val sizeLabels = arrayOf("10 cm", "20 cm", "30 cm", "50 cm")
    private val resValues = intArrayOf(128, 192, 256)
    private val resLabels = arrayOf("Nhanh", "Chuẩn", "Mịn")
    private lateinit var list: LinearLayout
    private lateinit var spSize: Spinner
    private lateinit var spRes: Spinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 72, 32, 32) }
        root.addView(TextView(this).apply { text = "Quét 3D"; textSize = 26f; setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply {
            text = "Quét chi tiết bằng cảm biến độ sâu ARCore, xuất gói STL/OBJ/STEP/DXF + ảnh + số liệu cho AI vẽ lại part."
            setTextColor(0xFFB0BEC5.toInt()); setPadding(0, 8, 0, 24)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply { text = "Vùng quét "; setTextColor(Color.WHITE) })
        spSize = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, sizeLabels)
            setSelection(prefs.getInt("size", 2))
        }
        row.addView(spSize)
        row.addView(TextView(this).apply { text = "  Độ mịn "; setTextColor(Color.WHITE) })
        spRes = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, resLabels)
            setSelection(prefs.getInt("res", 1))
        }
        row.addView(spRes)
        root.addView(row)
        root.addView(Button(this).apply {
            text = "Quét mới"; textSize = 18f
            setOnClickListener { startScan() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 16; bottomMargin = 24 })
        root.addView(TextView(this).apply { text = "Các bản quét"; textSize = 18f; setTextColor(Color.WHITE) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun startScan() {
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
            .putInt("size", spSize.selectedItemPosition).putInt("res", spRes.selectedItemPosition).apply()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1); return
        }
        startActivity(Intent(this, ScanActivity::class.java)
            .putExtra("size", sizes[spSize.selectedItemPosition])
            .putExtra("res", resValues[spRes.selectedItemPosition]))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startScan()
        else Toast.makeText(this, "Cần quyền camera để quét", Toast.LENGTH_LONG).show()
    }

    private fun refresh() {
        list.removeAllViews()
        val dirs = getExternalFilesDir("scans")?.listFiles()?.filter { it.isDirectory && File(it, "mesh.bin").exists() }
            ?.sortedByDescending { it.name } ?: emptyList()
        if (dirs.isEmpty()) {
            list.addView(TextView(this).apply { text = "Chưa có bản quét nào."; setTextColor(0xFF90A4AE.toInt()); setPadding(0, 16, 0, 0) })
        }
        for (d in dirs) list.addView(itemView(d))
    }

    private fun itemView(d: File): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 20, 24, 20)
            setBackgroundColor(0xFF263238.toInt())
        }
        box.addView(TextView(this).apply { text = d.name; textSize = 16f; setTextColor(Color.WHITE) })
        box.addView(TextView(this).apply { text = summary(d); setTextColor(0xFFB0BEC5.toInt()) })
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun b(t: String, f: () -> Unit) = btns.addView(Button(this).apply { text = t; textSize = 12f; setOnClickListener { f() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        b("Xem 3D") { startActivity(Intent(this, ViewerActivity::class.java).putExtra("dir", d.absolutePath)) }
        b("Chia sẻ") { Share.shareZip(this, d) }
        b("Thước cặp") { caliperDialog(d) }
        b("Xoá") {
            AlertDialog.Builder(this).setTitle("Xoá ${d.name}?").setPositiveButton("Xoá") { _, _ -> d.deleteRecursively(); refresh() }
                .setNegativeButton("Không", null).show()
        }
        box.addView(btns)
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 12, 0, 0) }
        wrap.addView(box)
        return wrap
    }

    private fun summary(d: File): String = try {
        val j = JSONObject(File(d, "info.json").readText())
        val s = j.optJSONObject("scan")
        val sb = StringBuilder()
        if (s != null) sb.append("${s.optInt("triangles")} tam giác • ${s.optInt("photos")} ảnh • sai số ${s.optString("estimated_accuracy_mm")}")
        val obb = j.optJSONObject("analysis")?.optJSONObject("obb")
        val dims = obb?.optJSONArray("sizeMm") ?: obb?.optJSONArray("dimensionsMm") ?: obb?.optJSONArray("size")
        if (dims != null && dims.length() >= 3)
            sb.append("\nHộp bao ≈ %.0f × %.0f × %.0f mm".format(dims.optDouble(0), dims.optDouble(1), dims.optDouble(2)))
        val cal = j.optJSONArray("caliper")
        if (cal != null && cal.length() > 0) sb.append("\nThước cặp: ${cal.length()} số đo")
        sb.toString()
    } catch (e: Exception) { "" }

    private fun caliperDialog(d: File) {
        val f = File(d, "caliper.txt")
        val et = EditText(this).apply {
            hint = "Mỗi dòng: Tên = giá trị mm\nVD: Đường kính lỗ = 8.5\nDài tổng = 120"
            minLines = 6; gravity = Gravity.TOP
            setText(if (f.exists()) f.readText() else "")
        }
        AlertDialog.Builder(this).setTitle("Kích thước đo bằng thước cặp (mm)").setView(et)
            .setPositiveButton("Lưu") { _, _ ->
                try {
                    val txt = et.text.toString()
                    f.writeText(txt)
                    val arr = JSONArray()
                    txt.lines().map { it.trim() }.filter { it.contains("=") }.forEach { line ->
                        val name = line.substringBefore("=").trim()
                        val v = line.substringAfter("=").trim().replace(",", ".").filter { it.isDigit() || it == '.' || it == '-' }
                        arr.put(JSONObject().put("name", name).put("mm", v.toDoubleOrNull() ?: JSONObject.NULL))
                    }
                    val infoF = File(d, "info.json")
                    val j = if (infoF.exists()) JSONObject(infoF.readText()) else JSONObject()
                    j.put("caliper", arr)
                    infoF.writeText(j.toString(2))
                    ScanPackager.rezip(d)
                    Toast.makeText(this, "Đã lưu ${arr.length()} số đo", Toast.LENGTH_SHORT).show()
                    refresh()
                } catch (e: Exception) { Toast.makeText(this, "Lỗi: ${e.message}", Toast.LENGTH_LONG).show() }
            }.setNegativeButton("Huỷ", null).show()
    }
}

object Share {
    /** Chép zip vào Download/Quet3D rồi trả về uri. */
    fun saveToDownloads(ctx: Context, d: File): Uri? {
        val zip = File(d, d.name + ".zip")
        if (!zip.exists()) ScanPackager.rezip(d)
        val cr = ctx.contentResolver
        // xoá bản cũ cùng tên nếu có
        cr.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
            arrayOf(zip.name, "Download/Quet3D/"))
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, zip.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Quet3D")
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
        cr.openOutputStream(uri)?.use { out -> zip.inputStream().use { it.copyTo(out) } }
        return uri
    }

    fun shareZip(act: Activity, d: File) {
        try {
            val uri = saveToDownloads(act, d) ?: throw IllegalStateException("không ghi được vào Download")
            Toast.makeText(act, "Đã lưu Download/Quet3D/${d.name}.zip", Toast.LENGTH_SHORT).show()
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            act.startActivity(Intent.createChooser(i, "Gửi gói quét cho AI"))
        } catch (e: Exception) {
            Toast.makeText(act, "Lỗi chia sẻ: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
