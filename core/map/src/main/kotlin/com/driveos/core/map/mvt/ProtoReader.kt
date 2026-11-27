package com.driveos.core.map.mvt

/**
 * Minimal protobuf wire-format reader (no protobuf library), sufficient for Mapbox Vector Tile v2.
 *
 * Wire types: 0 varint, 1 fixed64, 2 length-delimited, 5 fixed32 (3/4 deprecated groups are rejected).
 * The reader is a bounded window `[pos, end)` over a shared byte array; sub-messages get their own window
 * without copying.
 */
internal class ProtoReader(
    private val buf: ByteArray,
    private var pos: Int = 0,
    private val end: Int = buf.size,
) {
    init {
        require(pos in 0..end && end <= buf.size) { "invalid window [$pos, $end) of ${buf.size}" }
    }

    val hasMore: Boolean get() = pos < end

    /** Reads the next field key; returns `fieldNumber shl 3 or wireType`. */
    fun readTag(): Int {
        val key = readVarint()
        if (key == 0L || key ushr 32 != 0L) throw MvtFormatException("invalid field key $key at $pos")
        return key.toInt()
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (pos >= end) throw MvtFormatException("truncated varint")
            val b = buf[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        throw MvtFormatException("malformed varint (> 10 bytes)")
    }

    fun readSVarint(): Long = zigZagDecode(readVarint())

    fun readFixed32(): Int {
        ensure(4)
        val v = (buf[pos].toInt() and 0xFF) or
            ((buf[pos + 1].toInt() and 0xFF) shl 8) or
            ((buf[pos + 2].toInt() and 0xFF) shl 16) or
            ((buf[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun readFixed64(): Long {
        val lo = readFixed32().toLong() and 0xFFFFFFFFL
        val hi = readFixed32().toLong() and 0xFFFFFFFFL
        return lo or (hi shl 32)
    }

    fun readFloat(): Float = Float.fromBits(readFixed32())

    fun readDouble(): Double = Double.fromBits(readFixed64())

    /** Window over the next length-delimited payload, advancing past it. */
    fun readMessage(): ProtoReader {
        val len = readLength()
        val sub = ProtoReader(buf, pos, pos + len)
        pos += len
        return sub
    }

    fun readString(): String {
        val len = readLength()
        val s = String(buf, pos, len, Charsets.UTF_8)
        pos += len
        return s
    }

    /** Reads a packed repeated varint field (wire type 2) into a growable buffer. */
    fun readPackedVarints(into: IntBuffer) {
        val sub = readMessage()
        while (sub.hasMore) into.add(sub.readVarint().toInt())
    }

    fun skip(wireType: Int) {
        when (wireType) {
            WIRE_VARINT -> readVarint()
            WIRE_FIXED64 -> { ensure(8); pos += 8 }
            WIRE_LENGTH_DELIMITED -> { val len = readLength(); pos += len }
            WIRE_FIXED32 -> { ensure(4); pos += 4 }
            else -> throw MvtFormatException("unsupported wire type $wireType")
        }
    }

    private fun readLength(): Int {
        val len = readVarint()
        if (len < 0 || len > end - pos) throw MvtFormatException("length $len exceeds remaining ${end - pos}")
        return len.toInt()
    }

    private fun ensure(n: Int) {
        if (end - pos < n) throw MvtFormatException("truncated: need $n bytes, have ${end - pos}")
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LENGTH_DELIMITED = 2
        const val WIRE_FIXED32 = 5

        fun zigZagDecode(n: Long): Long = (n ushr 1) xor -(n and 1)

        fun zigZagDecode(n: Int): Int = (n ushr 1) xor -(n and 1)
    }
}

/** Growable primitive int list (avoids boxing on hot geometry paths). */
internal class IntBuffer(initialCapacity: Int = 16) {
    private var data = IntArray(initialCapacity)
    var size: Int = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(maxOf(8, data.size * 2))
        data[size++] = v
    }

    operator fun get(i: Int): Int = data[i]

    fun clear() { size = 0 }

    fun toIntArray(): IntArray = data.copyOf(size)
}

internal class MvtFormatException(message: String) : RuntimeException(message)
