package app.stikling.labels

/**
 * Stikling's label link is always a short, uppercase alphanumeric URL. That contract fits one QR
 * Model 2 version 3-M block (44 data + 26 parity codewords). Fixed mask 0 and four clear modules
 * outside the 29×29 symbol. Refuse other input rather than printing an unreadable or truncated
 * link.
 */
internal object LabelMatrix {
    private const val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    fun make(link: String): Array<BooleanArray> {
        require(link.length in 1..61 && link.all { it in alphabet })
        val bits = mutableListOf<Int>()
        fun emit(n: Int, k: Int) {
            for (i in k - 1 downTo 0) bits.add((n ushr i) and 1)
        }
        emit(2, 4)
        emit(link.length, 9)
        link.chunked(2).forEach { p ->
            val n = alphabet.indexOf(p[0])
            if (p.length == 1) emit(n, 6) else emit(45 * n + alphabet.indexOf(p[1]), 11)
        }
        emit(0, minOf(4, 352 - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        var pad = 0
        while (bits.size < 352) emit(if (pad++ % 2 == 0) 0xec else 0x11, 8)
        val data = bits.chunked(8).map { b -> b.fold(0) { n, v -> n * 2 + v } }
        fun mul(a: Int, b: Int): Int {
            var x = a
            var y = b
            var z = 0
            while (y != 0) {
                if (y and 1 != 0) z = z xor x
                x = (x shl 1) xor (if (x and 128 != 0) 0x11d else 0)
                y = y ushr 1
            }
            return z
        }
        var poly = intArrayOf(1)
        var root = 1
        repeat(26) {
            val p = IntArray(poly.size + 1)
            for (i in poly.indices) {
                p[i] = p[i] xor poly[i]
                p[i + 1] = p[i + 1] xor mul(poly[i], root)
            }
            poly = p
            root = mul(root, 2)
        }
        val rem = IntArray(26)
        data.forEach { n ->
            val f = n xor rem[0]
            for (i in rem.indices) rem[i] = (if (i == 25) 0 else rem[i + 1]) xor mul(poly[i + 1], f)
        }
        rem.forEach { emit(it, 8) }
        val size = 29
        val m = Array(size) { BooleanArray(size) }
        val reserved = Array(size) { BooleanArray(size) }
        fun set(x: Int, y: Int, v: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                m[y][x] = v
                reserved[y][x] = true
            }
        }
        for (i in 0 until size) {
            set(6, i, i % 2 == 0)
            set(i, 6, i % 2 == 0)
        }
        for ((x, y) in listOf(3 to 3, 25 to 3, 3 to 25)) for (j in -4..4) for (i in -4..4) set(
            x + i,
            y + j,
            maxOf(kotlin.math.abs(i), kotlin.math.abs(j)) !in listOf(2, 4),
        )
        for (j in -2..2) for (i in -2..2) set(
            22 + i,
            22 + j,
            maxOf(kotlin.math.abs(i), kotlin.math.abs(j)) != 1,
        )
        // M, mask zero: BCH-protected format bits xor 0x5412.
        fun f(i: Int) = ((0x5412 ushr i) and 1) != 0
        for (i in 0..5) set(8, i, f(i))
        set(8, 7, f(6))
        set(8, 8, f(7))
        set(7, 8, f(8))
        for (i in 9..14) set(14 - i, 8, f(i))
        for (i in 0..7) set(size - 1 - i, 8, f(i))
        for (i in 8..14) set(8, size - 15 + i, f(i))
        set(8, size - 8, true)
        var idx = 0
        var x = size - 1
        var up = true
        while (x > 0) {
            if (x == 6) x--
            for (j in 0 until size) {
                val y = if (up) size - 1 - j else j
                for (xx in x downTo x - 1) if (!reserved[y][xx]) {
                    m[y][xx] = (bits.getOrElse(idx++) { 0 } == 1) xor ((xx + y) % 2 == 0)
                }
            }
            x -= 2
            up = !up
        }
        return m
    }
}
