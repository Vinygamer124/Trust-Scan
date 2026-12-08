package com.hiep.trustmarkwm

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputFilter
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    companion object {
        /** Cạnh dài tối đa khi mở ảnh (giới hạn RAM) */
        private const val MAX_SIDE = 4096f
    }

    private lateinit var zoom: ZoomView
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var payloadLayout: TextInputLayout
    private lateinit var payloadEdit: TextInputEditText
    private lateinit var payloadMode: MaterialButtonToggleGroup
    private lateinit var modes: MaterialButtonToggleGroup
    private lateinit var embedPanel: View
    private lateinit var strength: Slider
    private lateinit var btnPick: Button
    private lateinit var btnRun: Button
    private lateinit var btnSave: Button
    private val engine by lazy { TrustMark(filesDir) }

    private var source: Bitmap? = null // ảnh gốc người dùng chọn
    private var result: Bitmap? = null // ảnh đã nhúng thủy vân
    private var embedMode = true
    private var textPayload = true
    private var busy = false

    @Volatile
    private var resizedFrom: String? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load(uri)
    }

    private fun work(f: () -> Unit) {
        setBusy(true)
        thread {
            try {
                f()
            } catch (e: Throwable) {
                val msg = if (e is OutOfMemoryError) "Hết bộ nhớ, hãy thử ảnh nhỏ hơn" else (e.message ?: e.javaClass.simpleName)
                runOnUiThread { status.text = "Lỗi: $msg" }
            }
            runOnUiThread { setBusy(false) }
        }
    }

    private fun setBusy(b: Boolean) {
        busy = b
        refresh()
    }

    private fun refresh() {
        val on = !busy
        btnPick.isEnabled = on
        btnRun.isEnabled = on && source != null
        btnSave.isEnabled = on && result != null
        for (i in 0 until modes.childCount) modes.getChildAt(i).isEnabled = on
        for (i in 0 until payloadMode.childCount) payloadMode.getChildAt(i).isEnabled = on
        payloadLayout.isEnabled = on
        strength.isEnabled = on
        progress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        btnRun.text = if (embedMode) "Nhúng" else "Kiểm tra"
        embedPanel.visibility = if (embedMode) View.VISIBLE else View.GONE
    }

    private fun decode(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.isMutableRequired = true
        val longest = maxOf(info.size.width, info.size.height)
        val scale = minOf(1f, MAX_SIDE / longest)
        if (scale < 1f) resizedFrom = "${info.size.width}×${info.size.height}"
        d.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            ins
        }

        zoom = findViewById(R.id.zoom)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        payloadLayout = findViewById(R.id.payloadLayout)
        payloadEdit = findViewById(R.id.payloadEdit)
        payloadMode = findViewById(R.id.payloadMode)
        modes = findViewById(R.id.modeGroup)
        embedPanel = findViewById(R.id.embedPanel)
        strength = findViewById(R.id.strengthSlider)
        btnPick = findViewById(R.id.btnPick)
        btnRun = findViewById(R.id.btnRun)
        btnSave = findViewById(R.id.btnSave)
        val zoomChip = findViewById<Chip>(R.id.zoomChip)
        val strengthValue = findViewById<TextView>(R.id.strengthValue)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.main)
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_about) { about(); true } else false
        }

        // --- Chế độ ---
        modes.check(R.id.btnEmbed)
        modes.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { embedMode = id == R.id.btnEmbed; refresh() }
        }

        // --- Nội dung thủy vân ---
        payloadMode.check(R.id.btnText)
        payloadMode.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { textPayload = id == R.id.btnText; applyPayloadMode() }
        }
        applyPayloadMode()

        strength.addOnChangeListener { _, v, _ ->
            strengthValue.text = String.format(Locale.forLanguageTag("vi"), "%.2f", v)
        }

        // --- Zoom ---
        zoom.onZoomChanged = { z -> zoomChip.text = "${(z * 100).toInt()}%" }
        zoomChip.setOnClickListener { zoom.fit() }

        // --- Nút chính ---
        btnPick.setOnClickListener { picker.launch(arrayOf("image/*")) }
        btnRun.setOnClickListener { if (embedMode) doEmbed() else doVerify() }
        btnSave.setOnClickListener { save() }
        refresh()
    }

    private fun applyPayloadMode() {
        payloadEdit.setText("")
        if (textPayload) {
            payloadLayout.hint = "Nội dung (tối đa 8 ký tự ASCII)"
            payloadEdit.filters = arrayOf(InputFilter.LengthFilter(8))
            payloadEdit.inputType = InputType.TYPE_CLASS_TEXT
        } else {
            payloadLayout.hint = "Chuỗi bit 0/1 (tối đa ${Schema.BCH5.dataBits} bit)"
            payloadEdit.filters = arrayOf(InputFilter.LengthFilter(Schema.BCH5.dataBits))
            payloadEdit.inputType = InputType.TYPE_CLASS_NUMBER
            payloadEdit.keyListener = DigitsKeyListener.getInstance("01")
        }
    }

    private fun load(uri: Uri) {
        work {
            resizedFrom = null
            val b = decode(uri)
            val from = resizedFrom
            runOnUiThread {
                source = b
                result = null
                zoom.set(b)
                status.text = if (from != null) "Ảnh $from được thu nhỏ còn ${b.width}×${b.height} để xử lý."
                else "${b.width}×${b.height} px. Nhập nội dung rồi bấm Nhúng."
                refresh()
            }
        }
    }

    private fun doEmbed() {
        val src = source ?: run { status.text = "Hãy chọn ảnh trước"; return }
        val typed = payloadEdit.text?.toString().orEmpty()
        val bits = try {
            if (textPayload) Payload.fromText(typed) else Payload.fromBits(typed)
        } catch (e: IllegalArgumentException) {
            status.text = e.message ?: "Nội dung không hợp lệ"
            return
        }
        val k = strength.value
        val what = if (textPayload) "\"$typed\"" else "${bits.length} bit"
        work {
            val out = engine.embed(src, bits, k) { t -> runOnUiThread { status.text = t } }
            runOnUiThread {
                result = out
                zoom.set(out, resetView = false)
                status.text = "Đã nhúng $what (độ mạnh ${String.format(Locale.forLanguageTag("vi"), "%.2f", k)}). " +
                    "Bấm Lưu PNG, hoặc chuyển sang Kiểm tra để đọc lại thủy vân."
                refresh()
            }
        }
    }

    private fun doVerify() {
        val img = zoom.image ?: run { status.text = "Hãy chọn ảnh trước"; return }
        work {
            val d = engine.detect(img) { t -> runOnUiThread { status.text = t } }
            val msg = describe(d)
            runOnUiThread { status.text = msg }
        }
    }

    private fun describe(d: Detection): String {
        val r = d.result
            ?: return "Không tìm thấy thủy vân TrustMark hợp lệ.\n" +
                "Ảnh có thể chưa được nhúng, đã bị cắt/nén/chỉnh sửa quá nhiều, " +
                "hoặc nhúng bằng biến thể khác (app này chỉ đọc biến thể Q)."
        val info = Payload.describe(r.data)
        val sb = StringBuilder("Tìm thấy thủy vân TrustMark (${r.schema.label}).\n")
        if (info.text != null) sb.append("Văn bản: ${info.text}\n")
        sb.append("Bit: ${info.bits}\nHex: ${info.hex}")
        if (r.flips > 0) sb.append("\nĐã tự sửa ${r.flips}/${r.schema.t} bit lỗi")
        if (r.flips >= r.schema.t) sb.append(" (sát giới hạn, độ tin cậy thấp)")
        return sb.toString()
    }

    private fun save() {
        val b = result ?: return
        work {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "thuyvan_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ThuyVan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                ?: error("Không tạo được file ảnh")
            contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                ?: error("Không ghi được file ảnh")
            v.clear()
            v.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, v, null, null)
            runOnUiThread {
                status.text = "Đã lưu PNG vào Pictures/ThuyVan. PNG giữ nguyên thủy vân; " +
                    "ứng dụng chat/mạng xã hội nén lại ảnh có thể làm yếu hoặc mất thủy vân."
            }
        }
    }

    private fun about() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Về TrustMark")
            .setMessage(
                "TrustMark là thủy vân ảnh mã nguồn mở của Adobe. App tải mô hình ONNX gốc (biến thể Q) " +
                    "từ Hugging Face ở lần dùng đầu, sau đó chạy offline trên máy.\n\n" +
                    "• Encoder ~17 MB (tải khi nhúng lần đầu)\n" +
                    "• Decoder ~47 MB (tải khi kiểm tra lần đầu)\n" +
                    "• Mỗi file được kiểm SHA-256.\n\n" +
                    "Nguồn: huggingface.co/jean-is/trustmark-onnx. " +
                    "Hãy đọc điều khoản của model ở trang đó trước khi phát hành app."
            )
            .setPositiveButton("Mở Hugging Face") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TmModels.REPO)))
            }
            .setNegativeButton("Đóng", null)
            .show()
    }
}
