// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of Voge Pocket TFT, community «Possessori Voge Sfida SR450X Italia». Free software under the GNU AGPL v3 or later; see NOTICE.
package dev.zanderp.opencfmoto

import java.io.ByteArrayOutputStream

/**
 * RTP (RFC 2435) → JPEG pictures. The packets carry only the scan: the headers are rebuilt here from the quantisation
 * tables in the first packet (or from the quality number) and the standard Huffman tables. A picture with a lost packet
 * is thrown away.
 */
class JpegDepacketizer(private val emit: (ByteArray, Long) -> Unit) {
    private val scan = ByteArrayOutputStream(64 * 1024)
    private var ts = -1L
    private var tsBase = -1L
    private var ok = false
    private var head: ByteArray? = null
    private var tables: ByteArray? = null

    fun onRtp(p: ByteArray, len: Int) {
        if (len < 20 || (p[0].toInt() and 0xc0) != 0x80) return
        fun u8(i: Int) = p[i].toInt() and 0xff
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        val marker = (u8(1) and 0x80) != 0
        val t = (u16(4).toLong() shl 16) or u16(6).toLong()
        var o = 12 + (u8(0) and 0x0f) * 4
        var end = len
        if ((u8(0) and 0x10) != 0) { if (o + 4 > len) return; o += 4 + u16(o + 2) * 4 }
        if ((u8(0) and 0x20) != 0) end -= u8(len - 1)
        if (o + 8 > end) return
        val offset = (u8(o + 1) shl 16) or u16(o + 2)
        val type = u8(o + 4); val q = u8(o + 5); val w = u8(o + 6) * 8; val h = u8(o + 7) * 8
        o += 8
        var dri = 0
        if (type and 0x40 != 0) { if (o + 4 > end) return; dri = u16(o); o += 4 }
        if (offset == 0) {
            scan.reset(); ts = t; ok = (type and 0x3f) <= 1 && w > 0 && h > 0
            if (q >= 128) {
                if (o + 4 > end) { ok = false; return }
                val n = u16(o + 2); o += 4
                if (o + n > end) { ok = false; return }
                // Length 0: "same tables as before" (only for q < 255).
                if (n > 0) { tables = p.copyOfRange(o, o + n); o += n }
            } else tables = scaled(q)
            val tb = tables
            if (tb == null || tb.size < 64) { ok = false; return }
            head = header(type and 0x3f, w, h, tb, dri)
        } else if (t != ts || offset != scan.size()) ok = false
        if (!ok) return
        scan.write(p, o, end - o)
        if (marker) {
            val hd = head ?: return
            val out = ByteArray(hd.size + scan.size() + 2)
            System.arraycopy(hd, 0, out, 0, hd.size)
            val body = scan.toByteArray()
            System.arraycopy(body, 0, out, hd.size, body.size)
            out[out.size - 2] = 0xff.toByte(); out[out.size - 1] = 0xd9.toByte()
            if (tsBase < 0) tsBase = ts
            ok = false
            emit(out, ((ts - tsBase) and 0xffffffffL) * 1000L / 90L)
        }
    }

    private fun header(type: Int, w: Int, h: Int, tb: ByteArray, dri: Int): ByteArray {
        val b = ByteArrayOutputStream(700)
        fun put(vararg v: Int) = v.forEach { b.write(it) }
        put(0xff, 0xd8)
        for (k in 0..1) { put(0xff, 0xdb, 0, 67, k); b.write(tb, if (tb.size >= 128) k * 64 else 0, 64) }
        if (dri > 0) put(0xff, 0xdd, 0, 4, dri shr 8, dri and 0xff)
        // Type 0: 4:2:2, type 1: 4:2:0.
        put(0xff, 0xc0, 0, 17, 8, h shr 8, h and 0xff, w shr 8, w and 0xff, 3, 1, if (type == 0) 0x21 else 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
        for ((id, bits, vals) in HUFF) { put(0xff, 0xc4, 0, 3 + 16 + vals.size, id); bits.forEach { b.write(it) }; vals.forEach { b.write(it) } }
        put(0xff, 0xda, 0, 12, 3, 1, 0, 2, 0x11, 3, 0x11, 0, 63, 0)
        return b.toByteArray()
    }

    private fun scaled(q: Int): ByteArray {
        val f = q.coerceIn(1, 99); val s = if (f < 50) 5000 / f else 200 - f * 2
        return ByteArray(128) { i -> (((if (i < 64) LUMA[i] else CHROMA[i - 64]) * s + 50) / 100).coerceIn(1, 255).toByte() }
    }

    private companion object {
        fun ints(s: String) = s.trim().split(Regex("\\s+")).map { it.toInt() }.toIntArray()
        fun hex(s: String) = s.filterNot { it.isWhitespace() }.chunked(2).map { it.toInt(16) }.toIntArray()

        // Standard tables, zig-zag order.
        val LUMA = ints("16 11 12 14 12 10 16 14 13 14 18 17 16 19 24 40 26 24 22 22 24 49 35 37 29 40 58 51 61 60 57 51 56 55 64 72 92 78 64 68 87 69 55 56 80 109 81 87 95 98 103 104 103 62 77 113 121 112 100 120 92 101 103 99")
        val CHROMA = ints("17 18 18 24 21 24 47 26 26 47 99 66 56 66 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99 99")
        val DC = IntArray(12) { it }
        val HUFF = listOf(
            Triple(0x00, ints("0 1 5 1 1 1 1 1 1 0 0 0 0 0 0 0"), DC),
            Triple(0x10, ints("0 2 1 3 3 2 4 3 5 5 4 4 0 0 1 125"), hex("""
                01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a43444546474849
                4a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5
                c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa""")),
            Triple(0x01, ints("0 3 1 1 1 1 1 1 1 1 1 0 0 0 0 0"), DC),
            Triple(0x11, ints("0 2 1 2 4 4 3 4 7 5 4 4 0 1 2 119"), hex("""
                0001020311040521310612415107617113223281081442 91a1b1c109233352f0156272d10a162434e125f11718191a262728292a35363738393a43444546474849
                4a535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4
                c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa""")),
        )
    }
}
