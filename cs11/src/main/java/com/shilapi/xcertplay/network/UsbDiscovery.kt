package com.shilapi.xcertplay.network

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** DNS-SD on one private NCM link. No Android socket or Wi-Fi multicast membership. */
internal class UsbDiscovery(private val local: ByteArray, name: String, port: Int, txt: Map<String, String>) {
    private val service = listOf("_airplay", "_tcp", "local")
    private val instance = listOf(name) + service
    private val host = listOf("huaplay-" + local.takeLast(6).joinToString("") { "%02x".format(it) }, "local")
    private val group = ByteArray(16).apply { this[0] = -1; this[1] = 2; this[15] = -5 }
    private var lastAnswer: Long? = null

    private fun encode(write: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(write)
        return bytes.toByteArray()
    }

    private fun DataOutputStream.label(value: String, limit: Int) {
        val data = value.toByteArray()
        require(data.size in 1..limit)
        writeByte(data.size)
        write(data)
    }

    private fun DataOutputStream.domain(labels: List<String>) {
        labels.forEach { label(it, 63) }
        writeByte(0)
    }

    private val records = encode {
        fun record(labels: List<String>, type: Int, body: DataOutputStream.() -> Unit) {
            domain(labels)
            writeShort(type)
            writeShort(if (type == 12) 1 else 0x8001)
            writeInt(120)
            val data = encode(body)
            writeShort(data.size)
            write(data)
        }
        writeShort(0)
        writeShort(0x8400)
        writeShort(0)
        writeShort(4)
        writeInt(0)
        record(service, 12) { domain(instance) }
        record(instance, 33) { writeInt(0); writeShort(port); domain(host) }
        record(instance, 16) { txt.forEach { (key, value) -> label("$key=$value", 255) } }
        record(host, 28) { write(local) }
    }
    val announcement = packet(local, group, records)

    // Normal mDNS questions only. Do not answer off-link traffic, replies or other services.
    fun answer(ip: ByteArray, now: Long): ByteArray? {
        if (ip.size !in 60..1500 || ip[0].toInt() ushr 4 != 6 || ip[6].toInt() != 17 ||
            ip[7].toInt() != -1 || ip[8].toInt() != -2 || ip[9].toInt() and 192 != 128 ||
            ip.word(4) != ip.size - 40 || ip.word(44) != ip.size - 40 || ip.word(46) == 0 ||
            ip.word(40) != 5353 || ip.word(42) != 5353 || ip.word(50) and 0xf800 != 0 ||
            checksum(ip) != 0 || lastAnswer?.let { now - it in 0..99 } == true) return null
        val dst = ip.copyOfRange(24, 40)
        if (!dst.contentEquals(group) && !dst.contentEquals(local)) return null
        val count = ip.word(52)
        if (count !in 1..32) return null
        var cursor = 60
        var found = false
        var multicast = false
        repeat(count) {
            var pos = cursor
            var next = -1
            val labels = mutableListOf<String>()
            var hops = 0
            while (true) {
                if (pos >= ip.size || ++hops > 32) return null
                val len = ip[pos++].toInt() and 255
                if (len == 0) break
                if (len >= 192) {
                    if (pos >= ip.size) return null
                    val target = 48 + (ip.word(pos - 1) and 0x3fff)
                    if (target !in 60 until cursor) return null
                    if (next < 0) next = pos + 1
                    pos = target
                } else {
                    if (len > 63 || pos + len > ip.size) return null
                    labels.add(String(ip, pos, len, Charsets.UTF_8))
                    pos += len
                }
            }
            cursor = if (next < 0) pos else next
            if (cursor + 4 > ip.size) return null
            val type = ip.word(cursor)
            val cls = ip.word(cursor + 2)
            cursor += 4
            fun matches(expected: List<String>) = labels.size == expected.size &&
                labels.indices.all { labels[it].equals(expected[it], true) }
            if (cls and 0x7fff == 1 && when {
                    matches(service) -> type == 12 || type == 255
                    matches(instance) -> type == 33 || type == 16 || type == 255
                    matches(host) -> type == 28 || type == 255
                    else -> false
                }) {
                found = true
                if (cls and 0x8000 == 0) multicast = true
            }
        }
        if (!found) return null
        lastAnswer = now
        return if (multicast && dst.contentEquals(group)) announcement
            else packet(local, ip.copyOfRange(8, 24), records)
    }

    companion object {
        private fun ByteArray.word(at: Int) = ((this[at].toInt() and 255) shl 8) or (this[at + 1].toInt() and 255)

        private fun checksum(data: ByteArray): Int {
            var sum = data.size - 40 + 17
            for (i in 8 until data.size - 1 step 2) sum += data.word(i)
            if (data.size % 2 != 0) sum += (data.last().toInt() and 255) shl 8
            while (sum > 65535) sum = (sum and 65535) + (sum ushr 16)
            return sum xor 65535
        }

        internal fun packet(src: ByteArray, dst: ByteArray, dns: ByteArray): ByteArray {
            require(src.size == 16 && dst.size == 16 && dns.size <= 1452)
            val len = (dns.size + 8).toShort()
            val buf = ByteBuffer.allocate(48 + dns.size)
            buf.putInt(0x60000000).putShort(len).put(17).put(-1).put(src).put(dst)
            buf.putShort(5353).putShort(5353).putShort(len).putShort(0).put(dns)
            val check = checksum(buf.array())
            buf.putShort(46, if (check == 0) -1 else check.toShort())
            return buf.array()
        }
    }
}
