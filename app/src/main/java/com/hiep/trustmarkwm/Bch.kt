package com.hiep.trustmarkwm

/** Lược đồ sửa lỗi của TrustMark: 100 bit = dữ liệu + ECC + 4 bit nhận dạng phiên bản. */
enum class Schema(val label: String, val t: Int, val dataBits: Int, val tag: String) {
    SUPER("BCH_SUPER", 8, 40, "0000"),
    BCH5("BCH_5", 5, 61, "0001"),
    BCH4("BCH_4", 4, 68, "0010"),
    BCH3("BCH_3", 3, 75, "0011");

    /** Số bit ECC được giữ lại trong gói 100 bit */
    val eccBits: Int get() = 96 - dataBits

    /** Dữ liệu được đệm 0 cho tròn byte trước khi tính BCH (giống bản Python/Rust của Adobe) */
    val paddedBits: Int get() = (dataBits + 7) / 8 * 8

    companion object {
        fun fromTag(s: String): Schema? = values().firstOrNull { it.tag == s }
    }
}

class BchResult(val data: String, val schema: Schema, val flips: Int)

/**
 * BCH trên GF(2^7), đa thức nguyên thuỷ 137 (x^7 + x^3 + 1), mã hoá hệ thống, bit cao đi trước.
 * Khớp từng bit với test vector trong bản Rust của Adobe (xem BchTest).
 */
object Bch {
    private const val M = 7
    private const val PRIM = 137
    private const val N = (1 shl M) - 1 // 127

    private val exp = IntArray(2 * N)
    private val log = IntArray(N + 1)
    private val gens = HashMap<Int, IntArray>()

    init {
        var x = 1
        for (i in 0 until N) {
            exp[i] = x; log[x] = i
            x = x shl 1
            if (x and (1 shl M) != 0) x = x xor PRIM
        }
        for (i in N until 2 * N) exp[i] = exp[i - N]
    }

    private fun gmul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]

    /** Đa thức sinh g(x) = BCNN các đa thức tối thiểu của α^1..α^2t; g[i] là hệ số x^i (0/1) */
    private fun genPoly(t: Int): IntArray = synchronized(gens) {
        gens.getOrPut(t) {
            val seen = BooleanArray(N)
            var g = intArrayOf(1)
            for (s in 1..2 * t) {
                if (seen[s % N]) continue
                val coset = ArrayList<Int>()
                var e = s
                while (!coset.contains(e)) { coset.add(e); e = (e * 2) % N }
                for (c in coset) seen[c] = true
                var mp = intArrayOf(1)
                for (c in coset) {
                    val root = exp[c]
                    val nw = IntArray(mp.size + 1)
                    for (i in mp.indices) {
                        nw[i + 1] = nw[i + 1] xor mp[i]
                        nw[i] = nw[i] xor gmul(mp[i], root)
                    }
                    mp = nw
                }
                val res = IntArray(g.size + mp.size - 1)
                for (i in g.indices) if (g[i] != 0) for (j in mp.indices) if (mp[j] != 0) res[i + j] = res[i + j] xor 1
                g = res
            }
            g
        }
    }

    /** Phần dư của msg(x)·x^deg chia cho g(x); phần tử 0 là hệ số cao nhất */
    private fun remainder(msg: IntArray, t: Int): IntArray {
        val g = genPoly(t)
        val deg = g.size - 1
        val reg = IntArray(deg)
        for (b in msg) {
            val fb = b xor reg[0]
            System.arraycopy(reg, 1, reg, 0, deg - 1)
            reg[deg - 1] = 0
            if (fb != 0) for (i in 0 until deg) if (g[deg - 1 - i] != 0) reg[i] = reg[i] xor 1
        }
        return reg
    }

    /** Gói 100 bit (chuỗi '0'/'1') gồm dữ liệu + ECC + 4 bit phiên bản */
    fun encodePacket(dataBits: String, schema: Schema): String {
        require(dataBits.all { it == '0' || it == '1' }) { "Chỉ nhận bit 0/1" }
        require(dataBits.length <= schema.dataBits) { "Tối đa ${schema.dataBits} bit" }
        val data = dataBits.padEnd(schema.dataBits, '0')
        val msg = IntArray(schema.paddedBits) { if (it < schema.dataBits && data[it] == '1') 1 else 0 }
        val ecc = remainder(msg, schema.t)
        val sb = StringBuilder(data)
        for (i in 0 until schema.eccBits) sb.append(ecc[i])
        sb.append(schema.tag)
        return sb.toString()
    }

    /** Giải mã gói 100 bit; null nếu hỏng quá nặng / không có thủy vân hợp lệ */
    fun decodePacket(bits: String): BchResult? {
        if (bits.length != 100 || bits.any { it != '0' && it != '1' }) return null
        val first = Schema.fromTag(bits.substring(96)) ?: Schema.SUPER
        val order = listOf(first) + listOf(Schema.BCH3, Schema.BCH4, Schema.BCH5, Schema.SUPER).filter { it != first }
        for (s in order) decodeWith(bits, s)?.let { return it }
        return null
    }

    private fun decodeWith(bits: String, s: Schema): BchResult? {
        val db = s.dataBits
        val eb = s.eccBits
        val k = s.paddedBits
        val cw = IntArray(k + eb)
        for (i in 0 until db) cw[i] = bits[i] - '0'
        for (i in 0 until eb) cw[k + i] = bits[db + i] - '0'
        val flips = correct(cw, s.t) ?: return null
        // Bit đệm phải còn bằng 0, nếu không là sửa nhầm
        for (i in db until k) if (cw[i] != 0) return null
        val sb = StringBuilder()
        for (i in 0 until db) sb.append(cw[i])
        return BchResult(sb.toString(), s, flips)
    }

    private fun syndromes(cw: IntArray, t: Int): IntArray {
        val n = cw.size
        return IntArray(2 * t) { j0 ->
            val j = j0 + 1
            var s = 0
            for (i in 0 until n) if (cw[i] != 0) s = s xor exp[(j * (n - 1 - i)) % N]
            s
        }
    }

    /** Sửa tại chỗ tối đa t bit; trả về số bit đã sửa hoặc null nếu không sửa được */
    private fun correct(cw: IntArray, t: Int): Int? {
        val n = cw.size
        val s = syndromes(cw, t)
        if (s.all { it == 0 }) return 0

        // Berlekamp–Massey
        var c = intArrayOf(1)
        var b = intArrayOf(1)
        var l = 0
        var m = 1
        var bd = 1
        for (k in 0 until 2 * t) {
            var d = s[k]
            for (i in 1..l) if (i < c.size) d = d xor gmul(c[i], s[k - i])
            if (d == 0) {
                m++
            } else {
                val tmp = c.copyOf()
                val coef = gmul(d, exp[(N - log[bd]) % N])
                val need = b.size + m
                if (c.size < need) c = c.copyOf(need)
                for (i in b.indices) c[i + m] = c[i + m] xor gmul(coef, b[i])
                if (2 * l <= k) {
                    l = k + 1 - l; b = tmp; bd = d; m = 1
                } else {
                    m++
                }
            }
        }
        if (l > t) return null

        // Chien search
        val roots = ArrayList<Int>()
        for (dpos in 0 until n) {
            var v = 0
            for (i in 0..l) {
                val ci = if (i < c.size) c[i] else 0
                if (ci != 0) v = v xor exp[(log[ci] + i * ((N - dpos) % N)) % N]
            }
            if (v == 0) roots.add(dpos)
        }
        if (roots.size != l) return null
        for (dpos in roots) cw[n - 1 - dpos] = cw[n - 1 - dpos] xor 1
        if (syndromes(cw, t).any { it != 0 }) return null
        return l
    }
}
