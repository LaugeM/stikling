package app.stikling.core.pots

import app.stikling.core.model.DotNetText

import kotlin.uuid.Uuid

// ContainerName.IdFor uses the same fixed UUID v5 namespace as names from other devices.
internal fun containerId(name: String): String {
    val namespace = Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93")
    // Invariant .NET casing leaves capital dotted I unchanged, unlike English or Danish casing.
    val lower = name.split('\u0130').joinToString("\u0130", transform = DotNetText::lower)
    return nameBasedRecordId(namespace, "container:$lower")
}

/** UUID v5 wire identity shared with the web client's NameBasedId.For. */
internal fun nameBasedRecordId(namespace: Uuid, value: String): String {
    val bytes = namespace.toByteArray() + value.encodeToByteArray()
    val hash = sha1Prefix(bytes)
    hash[6] = (hash[6].toInt() and 15 or 0x50).toByte()
    hash[8] = (hash[8].toInt() and 63 or 0x80).toByte()
    return Uuid.fromByteArray(hash).toString()
}

// UUID v5 takes the first 16 bytes of SHA-1 in network order.
private fun sha1Prefix(input: ByteArray): ByteArray {
    val padded = input.copyOf((input.size + 72) / 64 * 64)
    padded[input.size] = 0x80.toByte()
    val bits = input.size * 8L
    repeat(8) { padded[padded.lastIndex - it] = (bits ushr (8 * it)).toByte() }
    val state = intArrayOf(0x67452301, 0xefcdab89.toInt(), 0x98badcfe.toInt(), 0x10325476, 0xc3d2e1f0.toInt())
    val w = IntArray(80)
    for (offset in padded.indices step 64) {
        for (i in 0..15) {
            var word = 0
            repeat(4) { word = (word shl 8) or (padded[offset + 4 * i + it].toInt() and 255) }
            w[i] = word
        }
        for (i in 16..79) w[i] = (w[i-3] xor w[i-8] xor w[i-14] xor w[i-16]).rotateLeft(1)
        var (a, b, c, d, e) = state
        for (i in w.indices) {
            val term = when (i) {
                in 0..19 -> ((b and c) or (b.inv() and d)) + 0x5a827999
                in 20..39 -> (b xor c xor d) + 0x6ed9eba1
                in 40..59 -> ((b and c) or (b and d) or (c and d)) + 0x8f1bbcdc.toInt()
                else -> (b xor c xor d) + 0xca62c1d6.toInt()
            }
            val next = a.rotateLeft(5) + term + e + w[i]
            e = d
            d = c
            c = b.rotateLeft(30)
            b = a
            a = next
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
        state[4] += e
    }
    return ByteArray(16) { (state[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
}
