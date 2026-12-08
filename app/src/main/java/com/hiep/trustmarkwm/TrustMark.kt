package com.hiep.trustmarkwm

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/** Một file model trên Hugging Face, kiểm SHA-256 sau khi tải. */
class TmAsset(val file: String, val label: String, val size: Long, val sha256: String) {
    val url: String get() = TmModels.BASE + file
}

/**
 * TrustMark (Adobe), biến thể Q, bản ONNX nguyên gốc do Adobe phát hành và được sao lưu ở
 * https://huggingface.co/jean-is/trustmark-onnx (không chỉnh sửa gì).
 */
object TmModels {
    const val REPO = "https://huggingface.co/jean-is/trustmark-onnx"
    const val BASE = "$REPO/resolve/main/"
    val ENCODER = TmAsset("encoder_Q.onnx", "encoder Q", 17_312_208L, "19b3d1b25836130ffd78775a8f61539f993375d1823ef0e59ba5b8dffb4f892d")
    val DECODER = TmAsset("decoder_Q.onnx", "decoder Q", 47_401_222L, "ee3268f057c9dabef680e169302f5973d0589feea86189ed229a896cc3aa88df")
}

/** Chuyển nội dung người dùng nhập <-> chuỗi bit 61 bit của lược đồ BCH_5. */
object Payload {
    class Info(val bits: String, val hex: String, val text: String?)

    /** Mỗi ký tự ASCII = 7 bit, tối đa 8 ký tự (56 bit). Đây là quy ước riêng của app. */
    fun fromText(s: String): String {
        require(s.isNotEmpty()) { "Hãy nhập nội dung thủy vân" }
        require(s.length <= 8) { "Tối đa 8 ký tự" }
        require(s.all { it.code in 0..127 }) { "Chỉ nhận ký tự ASCII (không dấu)" }
        return s.map { Integer.toBinaryString(it.code).padStart(7, '0') }.joinToString("")
    }

    fun fromBits(s: String): String {
        require(s.isNotEmpty()) { "Hãy nhập chuỗi bit" }
        require(s.all { it == '0' || it == '1' }) { "Chỉ nhận bit 0/1" }
        require(s.length <= Schema.BCH5.dataBits) { "Tối đa ${Schema.BCH5.dataBits} bit" }
        return s
    }

    fun describe(data: String): Info {
        val hex = data.padEnd((data.length + 3) / 4 * 4, '0').chunked(4)
            .joinToString("") { Integer.toHexString(Integer.parseInt(it, 2)) }
        val n = data.length / 7
        var ok = data.substring(n * 7).all { it == '0' }
        val sb = StringBuilder()
        for (i in 0 until n) sb.append(data.substring(i * 7, i * 7 + 7).toInt(2).toChar())
        val txt = sb.toString().trimEnd('\u0000')
        ok = ok && txt.isNotEmpty() && txt.all { it.code in 32..126 }
        return Info(data, hex, if (ok) txt else null)
    }
}

class Detection(val result: BchResult?, val raw: String)

internal class Taps(val start: IntArray, val count: IntArray, val w: FloatArray, val maxTaps: Int)

/** Vùng ảnh đưa vào model: ảnh quá dài/quá rộng (tỉ lệ > 2:1) thì cắt hình vuông ở giữa. */
internal class Crop(val left: Int, val top: Int, val w: Int, val h: Int, val cropped: Boolean)

/** Trường residual: 256x256 (có thể đệm giá trị trung bình cho ảnh bị cắt) */
internal class Field(val sw: Int, val sh: Int, val offX: Int, val offY: Int, val r: FloatArray, val mean: FloatArray?) {
    fun get(c: Int, y: Int, x: Int): Float {
        if (mean != null) {
            val ry = y - offY
            val rx = x - offX
            // Viền 2 px của residual và vùng đệm đều thay bằng trung bình (giảm vạch dọc ở biên)
            if (ry < 2 || ry >= TrustMark.S - 2 || rx < 2 || rx >= TrustMark.S - 2) return mean[c]
            return r[(c * TrustMark.S + ry) * TrustMark.S + rx]
        }
        return r[(c * TrustMark.S + y) * TrustMark.S + x]
    }
}

class TrustMark(private val root: File) {
    companion object {
        const val S = 256
    }

    private val env = OrtEnvironment.getEnvironment()
    private var enc: OrtSession? = null
    private var dec: OrtSession? = null

    // ---------- Tải model ----------

    private fun download(a: TmAsset, out: File, log: (String) -> Unit) {
        val c = URL(a.url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000; c.instanceFollowRedirects = true
        check(c.responseCode in 200..299) { "Tải model lỗi HTTP ${c.responseCode}" }
        val total = if (c.contentLengthLong > 0) c.contentLengthLong else a.size
        val md = MessageDigest.getInstance("SHA-256")
        c.inputStream.use { ins ->
            out.outputStream().use { os ->
                val buf = ByteArray(1 shl 16)
                var got = 0L
                var lastPct = -2
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n); md.update(buf, 0, n); got += n
                    val pct = (got * 100 / total).toInt().coerceIn(0, 100)
                    if (pct != lastPct) {
                        lastPct = pct
                        log("Đang tải ${a.label} từ Hugging Face… $pct%")
                    }
                }
            }
        }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        check(sha == a.sha256) { "Sai SHA-256, file tải về bị lỗi" }
    }

    private fun fetch(a: TmAsset, log: (String) -> Unit): File {
        val dir = File(root, "trustmark")
        dir.mkdirs()
        val f = File(dir, a.file)
        if (f.exists() && f.length() == a.size) return f
        f.delete()
        val tmp = File(dir, a.file + ".part")
        try {
            download(a, tmp, log)
            check(tmp.renameTo(f)) { "Không lưu được model" }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        return f
    }

    private fun open(file: File): OrtSession =
        OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            env.createSession(file.absolutePath, o)
        }

    private fun encoder(log: (String) -> Unit): OrtSession {
        enc?.let { return it }
        val file = fetch(TmModels.ENCODER, log)
        log("Đang nạp model…")
        return open(file).also { enc = it }
    }

    private fun decoder(log: (String) -> Unit): OrtSession {
        dec?.let { return it }
        val file = fetch(TmModels.DECODER, log)
        log("Đang nạp model…")
        return open(file).also { dec = it }
    }

    /** Input ảnh là tensor 4 chiều; input còn lại (nếu có) là 100 bit payload. */
    private fun imageInput(s: OrtSession): String =
        s.inputNames.firstOrNull { (s.inputInfo[it]!!.info as TensorInfo).shape.size == 4 } ?: s.inputNames.first()

    private fun bitsInput(s: OrtSession): String =
        s.inputNames.firstOrNull { (s.inputInfo[it]!!.info as TensorInfo).shape.size != 4 } ?: s.inputNames.last()

    // ---------- Nhúng ----------

    /** Nhúng [payload] (tối đa 61 bit) vào ảnh, giữ nguyên độ phân giải và kênh alpha. */
    fun embed(src: Bitmap, payload: String, strength: Float, log: (String) -> Unit): Bitmap {
        val w = src.width
        val h = src.height
        val packet = Bch.encodePacket(payload, Schema.BCH5)
        val sess = encoder(log)

        log("Đang chuẩn bị ảnh…")
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val crop = cropFor(w, h)
        val input = toModelInput(px, w, crop)

        log("AI đang nhúng thủy vân…")
        val out = runEncoder(sess, input, packet)

        // Residual = độ mạnh × (ảnh model trả về − ảnh vào), kẹp trong ±0.2
        val res = FloatArray(out.size)
        for (i in res.indices) res[i] = (strength * (out[i] - input[i])).coerceIn(-0.2f, 0.2f)

        log("Đang áp thủy vân lên ảnh gốc…")
        val opaque = applyField(px, w, h, buildField(res, w, h, crop.cropped))
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        if (opaque) bmp.setHasAlpha(false)
        return bmp
    }

    private fun runEncoder(s: OrtSession, input: FloatArray, packet: String): FloatArray {
        val fi = floatBuf(input.size)
        fi.put(input); fi.rewind()
        val fb = floatBuf(100)
        for (i in 0 until 100) fb.put(if (packet[i] == '1') 1f else 0f)
        fb.rewind()
        val shape = longArrayOf(1, 3, S.toLong(), S.toLong())
        return OnnxTensor.createTensor(env, fi, shape).use { ti ->
            OnnxTensor.createTensor(env, fb, longArrayOf(1, 100)).use { tb ->
                s.run(mapOf(imageInput(s) to ti, bitsInput(s) to tb)).use { r ->
                    readFloats(r[0] as OnnxTensor, 3 * S * S)
                }
            }
        }
    }

    private fun buildField(res: FloatArray, w: Int, h: Int, cropped: Boolean): Field {
        if (!cropped) return Field(S, S, 0, 0, res, null)
        val mean = FloatArray(3) { c ->
            var sum = 0.0
            for (i in 0 until S * S) sum += res[c * S * S + i]
            (sum / (S * S)).toFloat()
        }
        return if (w > h) {
            val other = ((w.toFloat() / h.toFloat()) * 256f).toInt()
            Field(other, S, (other - S) / 2, 0, res, mean)
        } else {
            val other = ((h.toFloat() / w.toFloat()) * 256f).toInt()
            Field(S, other, 0, (other - S) / 2, res, mean)
        }
    }

    /** Phóng residual lên kích thước ảnh (nội suy tam giác) rồi cộng vào RGB; trả về true nếu ảnh không có alpha. */
    private fun applyField(px: IntArray, w: Int, h: Int, f: Field): Boolean {
        val tx = taps(f.sw, w)
        val ty = taps(f.sh, h)
        val row = FloatArray(3 * f.sw)
        var opaque = true
        for (y in 0 until h) {
            val y0 = ty.start[y]
            val ny = ty.count[y]
            val tyb = y * ty.maxTaps
            for (c in 0..2) {
                for (sx in 0 until f.sw) {
                    var v = 0f
                    for (j in 0 until ny) v += ty.w[tyb + j] * f.get(c, y0 + j, sx)
                    row[c * f.sw + sx] = v
                }
            }
            val ob = y * w
            for (x in 0 until w) {
                val x0 = tx.start[x]
                val nx = tx.count[x]
                val txb = x * tx.maxTaps
                var dr = 0f
                var dg = 0f
                var db = 0f
                for (i in 0 until nx) {
                    val wv = tx.w[txb + i]
                    dr += wv * row[x0 + i]
                    dg += wv * row[f.sw + x0 + i]
                    db += wv * row[2 * f.sw + x0 + i]
                }
                val p = px[ob + x]
                val a = p ushr 24
                if (a != 255) opaque = false
                // residual nằm trong [-1,1] còn pixel trong [0,255] => nhân 127,5
                val r = clamp8(((p shr 16) and 255) + dr * 127.5f)
                val g = clamp8(((p shr 8) and 255) + dg * 127.5f)
                val b = clamp8((p and 255) + db * 127.5f)
                px[ob + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return opaque
    }

    // ---------- Kiểm tra ----------

    fun detect(src: Bitmap, log: (String) -> Unit): Detection {
        val sess = decoder(log)
        log("Đang đọc ảnh…")
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val input = toModelInput(px, w, cropFor(w, h))

        log("AI đang tìm thủy vân…")
        val fi = floatBuf(input.size)
        fi.put(input); fi.rewind()
        val shape = longArrayOf(1, 3, S.toLong(), S.toLong())
        val out = OnnxTensor.createTensor(env, fi, shape).use { ti ->
            sess.run(mapOf(imageInput(sess) to ti)).use { r ->
                readFloats(r[0] as OnnxTensor, 100)
            }
        }
        val raw = String(CharArray(100) { if (out[it] < 0f) '0' else '1' })
        return Detection(Bch.decodePacket(raw), raw)
    }

    // ---------- Xử lý ảnh ----------

    private fun floatBuf(n: Int) = ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun readFloats(t: OnnxTensor, n: Int): FloatArray {
        val ti = t.info as TensorInfo
        check(ti.numElements == n.toLong()) { "Output model có kích thước lạ: ${ti.shape.toList()}" }
        val fb = t.floatBuffer
        return FloatArray(n) { fb.get(it) }
    }

    private fun clamp8(v: Float): Int = Math.round(v).coerceIn(0, 255)

    private fun cropFor(w: Int, h: Int): Crop {
        if (h > w * 2 || w > h * 2) {
            val m = min(w, h)
            val off = (max(w, h) - m) / 2
            return if (h > w) Crop(0, off, m, m, true) else Crop(off, 0, m, m, true)
        }
        return Crop(0, 0, w, h, false)
    }

    /**
     * Bộ trọng số nội suy tam giác có khử răng cưa khi thu nhỏ (giống PIL BILINEAR / fast_image_resize).
     * Với mỗi điểm đích: chỉ số nguồn đầu tiên, số điểm nguồn, và trọng số đã chuẩn hoá.
     */
    private fun taps(src: Int, dst: Int): Taps {
        val scale = src.toDouble() / dst
        val fscale = max(scale, 1.0)
        val maxTaps = Math.ceil(fscale * 2).toInt() + 1
        val start = IntArray(dst)
        val count = IntArray(dst)
        val w = FloatArray(dst * maxTaps)
        for (d in 0 until dst) {
            val center = (d + 0.5) * scale
            var xmin = (center - fscale + 0.5).toInt()
            if (xmin < 0) xmin = 0
            var xmax = (center + fscale + 0.5).toInt()
            if (xmax > src) xmax = src
            val n = xmax - xmin
            if (n <= 0) {
                start[d] = center.toInt().coerceIn(0, src - 1)
                count[d] = 1
                w[d * maxTaps] = 1f
                continue
            }
            var sum = 0.0
            for (i in 0 until n) {
                val t = (i + xmin - center + 0.5) / fscale
                val v = if (Math.abs(t) < 1.0) 1.0 - Math.abs(t) else 0.0
                w[d * maxTaps + i] = v.toFloat()
                sum += v
            }
            if (sum != 0.0) for (i in 0 until n) w[d * maxTaps + i] = (w[d * maxTaps + i] / sum).toFloat()
            start[d] = xmin
            count[d] = n
        }
        return Taps(start, count, w, maxTaps)
    }

    /** Cắt (nếu cần) rồi thu về 256x256, trả về tensor NCHW trong [-1,1]. */
    private fun toModelInput(px: IntArray, w: Int, crop: Crop): FloatArray {
        val tx = taps(crop.w, S)
        val ty = taps(crop.h, S)
        // Bước ngang: [hàng nguồn][x đích][kênh]
        val tmp = FloatArray(crop.h * S * 3)
        for (row in 0 until crop.h) {
            val base = (crop.top + row) * w + crop.left
            for (x in 0 until S) {
                val s0 = tx.start[x]
                val n = tx.count[x]
                val tb = x * tx.maxTaps
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in 0 until n) {
                    val p = px[base + s0 + i]
                    val wv = tx.w[tb + i]
                    r += wv * ((p shr 16) and 255)
                    g += wv * ((p shr 8) and 255)
                    b += wv * (p and 255)
                }
                val o = (row * S + x) * 3
                tmp[o] = r; tmp[o + 1] = g; tmp[o + 2] = b
            }
        }
        // Bước dọc
        val out = FloatArray(3 * S * S)
        for (y in 0 until S) {
            val s0 = ty.start[y]
            val n = ty.count[y]
            val tb = y * ty.maxTaps
            for (x in 0 until S) {
                for (c in 0..2) {
                    var v = 0f
                    for (i in 0 until n) v += ty.w[tb + i] * tmp[((s0 + i) * S + x) * 3 + c]
                    // làm tròn về 8 bit như bản gốc rồi chuẩn hoá về [-1,1]
                    out[(c * S + y) * S + x] = clamp8(v) / 255f * 2f - 1f
                }
            }
        }
        return out
    }
}
