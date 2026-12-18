package com.shilapi.xcertplay.transport

/** Values negotiated on the USB control interface. The remainder applies to the Ethernet payload. */
internal data class NtbLayout(val input: Int, val output: Int, val divisor: Int, val remainder: Int, val alignment: Int)

/**
 * Minimal NTB16 codec for the iPhone NCM data link.
 *
 * Only the 16-bit transfer-block layout used by LIVI's `iap2-usbmux/src/ntb.rs` is implemented:
 * one NTH16 header, one NDP16 table with one datagram, and the USB short-packet pad byte. There
 * is no NTB32 or CRC handling here.
 */
object Ntb16Codec {
    const val NTH16_SIG = 0x484d434e
    const val NDP16_SIG = 0x304d434e

    private const val NTH_LENGTH = 12
    private const val NDP_LENGTH = 16
    private const val DATAGRAM_INDEX = 28
    private const val USB_PACKET_SIZE = 512

    // Same bound as the bridge's frame queue, which fails the session past it.
    private const val MAX_ENTRIES_PER_BLOCK = 256

    /** Wraps one Ethernet frame in one NTB16 block, padding an exact 512-byte boundary. */
    fun build(frame: ByteArray, sequence: Int): ByteArray = build(frame, sequence, null, USB_PACKET_SIZE)

    internal fun build(frame: ByteArray, sequence: Int, layout: NtbLayout?, packetSize: Int): ByteArray {
        require(frame.isNotEmpty()) { "frame must not be empty" }
        require(frame.size <= MAX_DATAGRAM_BYTES) { "frame exceeds the NTB16 length field" }
        require(sequence in 0..0xffff) { "sequence must fit in u16" }

        val ndp = if (layout == null) NTH_LENGTH else
            (NTH_LENGTH + layout.alignment - 1) and -layout.alignment
        val start = ndp + NDP_LENGTH
        val index = if (layout == null) DATAGRAM_INDEX else
            start + ((layout.remainder - start - 14) and (layout.divisor - 1))
        val blockLength = index + frame.size
        require(blockLength <= (layout?.output ?: 65535)) { "Frame exceeds negotiated NTB size" }
        val block = ByteArray(blockLength)
        putU32(block, 0, NTH16_SIG)
        putU16(block, 4, NTH_LENGTH)
        putU16(block, 6, sequence)
        putU16(block, 8, blockLength)
        putU16(block, 10, ndp)

        putU32(block, ndp, NDP16_SIG)
        putU16(block, ndp + 4, NDP_LENGTH)
        putU16(block, ndp + 6, 0)
        putU16(block, ndp + 8, index)
        putU16(block, ndp + 10, frame.size)
        putU16(block, ndp + 12, 0)
        putU16(block, ndp + 14, 0)

        frame.copyInto(block, index)
        // A transfer that ends exactly on a USB packet boundary is read as a short packet.
        val packet = if (layout != null && packetSize > 0) packetSize else USB_PACKET_SIZE
        return if (block.size % packet == 0 && block.size != layout?.output) block + byteArrayOf(0) else block
    }

    /**
     * Extracts the Ethernet frames carried by one NTB16 block.
     *
     * Wire garbage returns an empty list instead of throwing; malformed entries are skipped where
     * a bounds check fails. A block that repeats an NDP offset, lists more than
     * [MAX_ENTRIES_PER_BLOCK] entries or yields more datagram bytes than its own length (entries
     * that overlap) is dropped whole.
     */
    fun parse(block: ByteArray): List<ByteArray> = parse(block, 0, block.size)

    /** Parses one NTB16 block from [offset] without copying the containing buffer. */
    fun parse(block: ByteArray, offset: Int, length: Int): List<ByteArray> {
        require(offset >= 0 && length >= 0 && offset <= block.size - length) {
            "NTB16 range is outside the source buffer"
        }
        val end = offset + length
        if (length < NTH_LENGTH || readU32(block, offset) != NTH16_SIG) return emptyList()

        val datagrams = ArrayList<ByteArray>(1)
        var ndpOffset = offset + readU16(block, offset + 10)
        val visitedNdps = HashSet<Int>()
        var entries = 0
        var totalBytes = 0
        while (ndpOffset != 0) {
            if (ndpOffset < offset || ndpOffset + 12 > end) break
            if (!visitedNdps.add(ndpOffset)) return emptyList()
            if (readU32(block, ndpOffset) and 0x00ffffff != NDP16_SIG and 0x00ffffff) break
            val ndpLength = readU16(block, ndpOffset + 4)
            val nextNdp = readU16(block, ndpOffset + 6)
            var entry = ndpOffset + 8
            val ndpEnd = minOf(ndpOffset + ndpLength, end)
            while (entry + 4 <= ndpEnd) {
                val datagramIndex = readU16(block, entry)
                val datagramLength = readU16(block, entry + 2)
                if (datagramIndex == 0 || datagramLength == 0) break
                if (++entries > MAX_ENTRIES_PER_BLOCK) return emptyList()
                val datagramStart = offset + datagramIndex
                val datagramEnd = datagramStart + datagramLength
                if (datagramStart >= offset && datagramStart <= end && datagramEnd <= end) {
                    totalBytes += datagramLength
                    if (totalBytes > length) return emptyList()
                    datagrams.add(block.copyOfRange(datagramStart, datagramEnd))
                }
                entry += 4
            }
            ndpOffset = if (nextNdp == 0) 0 else offset + nextNdp
        }
        return datagrams
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = value.toByte()
        target[offset + 1] = (value ushr 8).toByte()
    }

    private fun putU32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = value.toByte()
        target[offset + 1] = (value ushr 8).toByte()
        target[offset + 2] = (value ushr 16).toByte()
        target[offset + 3] = (value ushr 24).toByte()
    }

    private fun readU16(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xff) or ((source[offset + 1].toInt() and 0xff) shl 8)

    private fun readU32(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xff) or
            ((source[offset + 1].toInt() and 0xff) shl 8) or
            ((source[offset + 2].toInt() and 0xff) shl 16) or
            ((source[offset + 3].toInt() and 0xff) shl 24)

    private const val MAX_DATAGRAM_BYTES = 0xffff - DATAGRAM_INDEX
}
