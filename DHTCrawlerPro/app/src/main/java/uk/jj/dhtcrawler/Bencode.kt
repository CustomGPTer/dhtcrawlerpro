// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.io.ByteArrayOutputStream

/** Small bounded bencode codec used by the crawler. Maps decode to String keys; strings decode to ByteArray. */
object Bencode {
    class Decoded(val value: Any, val end: Int)

    fun decode(data: ByteArray, maxItems: Int = 4096, maxDepth: Int = 16): Any {
        val d = decodePrefix(data, 0, maxItems, maxDepth)
        require(d.end == data.size) { "Trailing data" }
        return d.value
    }

    /** Decodes one value starting at [start] and reports where it ended. */
    fun decodePrefix(data: ByteArray, start: Int, maxItems: Int = 4096, maxDepth: Int = 16): Decoded {
        val p = Reader(data, start, maxItems, maxDepth)
        val v = p.read(0)
        return Decoded(v, p.pos)
    }

    fun encode(value: Any): ByteArray = ByteArrayOutputStream().also { write(it, value) }.toByteArray()

    private fun write(out: ByteArrayOutputStream, v: Any) {
        when (v) {
            is ByteArray -> { out.write("${v.size}:".toByteArray(Charsets.US_ASCII)); out.write(v) }
            is String -> write(out, v.toByteArray(Charsets.UTF_8))
            is Int -> out.write("i${v}e".toByteArray(Charsets.US_ASCII))
            is Long -> out.write("i${v}e".toByteArray(Charsets.US_ASCII))
            is List<*> -> { out.write('l'.code); v.forEach { write(out, it!!) }; out.write('e'.code) }
            is Map<*, *> -> {
                out.write('d'.code)
                v.entries.map { it.key.toString() to it.value!! }
                    .sortedWith { a, b -> compareBytes(a.first.toByteArray(Charsets.UTF_8), b.first.toByteArray(Charsets.UTF_8)) }
                    .forEach { (k, value) -> write(out, k); write(out, value) }
                out.write('e'.code)
            }
            else -> error("Cannot encode ${v::class.java.simpleName}")
        }
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) { val d = (a[i].toInt() and 255) - (b[i].toInt() and 255); if (d != 0) return d }
        return a.size - b.size
    }

    private class Reader(val data: ByteArray, var pos: Int, val maxItems: Int, val maxDepth: Int) {
        var items = 0
        fun read(depth: Int): Any {
            require(depth <= maxDepth && ++items <= maxItems && pos < data.size) { "Bencode limit" }
            return when (data[pos].toInt().toChar()) {
                'd' -> { pos++; val m = LinkedHashMap<String, Any>(); while (peek() != 'e') { val k = bytes().toString(Charsets.ISO_8859_1); require(k !in m); m[k] = read(depth + 1) }; pos++; m }
                'l' -> { pos++; val l = ArrayList<Any>(); while (peek() != 'e') l.add(read(depth + 1)); pos++; l }
                'i' -> { pos++; val s = pos; while (peek() != 'e') { pos++; require(pos - s <= 20) }; val n = String(data, s, pos - s, Charsets.US_ASCII).toLong(); pos++; n }
                in '0'..'9' -> bytes()
                else -> error("Invalid bencode")
            }
        }
        fun peek(): Char { require(pos < data.size) { "Truncated" }; return data[pos].toInt().toChar() }
        fun bytes(): ByteArray {
            val s = pos
            while (peek() != ':') { require(peek() in '0'..'9' && pos - s < 9); pos++ }
            val n = String(data, s, pos - s, Charsets.US_ASCII).toInt(); pos++
            require(n >= 0 && n <= data.size - pos) { "Truncated string" }
            val b = data.copyOfRange(pos, pos + n); pos += n; return b
        }
    }
}

fun Map<*, *>.bytes(key: String): ByteArray? = this[key] as? ByteArray
fun Map<*, *>.text(key: String): String? = (this[key] as? ByteArray)?.toString(Charsets.US_ASCII)
fun Map<*, *>.long(key: String): Long? = this[key] as? Long
fun Map<*, *>.dict(key: String): Map<*, *>? = this[key] as? Map<*, *>
