package com.shilapi.xcertplay.network

import java.io.Closeable

/** Optional in-process network, used only by the KitKat USB build. */
internal interface UsbIpStack : Closeable {
    fun publishTcp(port: Int)
    /** Returns the loopback destination for packets sent back to the phone. */
    fun publishUdp(port: Int, remotePort: Int = 0): Int
    fun withdraw(port: Int, udp: Boolean)
    fun start(name: String, port: Int, txt: Map<String, String>)
}

/** Own the ports negotiated by one RTSP session, including partial stream teardown. */
internal class UsbSessionPorts(private val stack: UsbIpStack) : Closeable {
    private data class Port(val number: Int, val udp: Boolean, val stream: Int?)
    private val active = mutableListOf<Port>()
    private var closed = false

    @Synchronized fun publish(port: Int, udp: Boolean, stream: Int? = null, peer: Int = 0): Int {
        check(!closed)
        val relay = if (udp) stack.publishUdp(port, peer) else {
            stack.publishTcp(port)
            port
        }
        active.add(Port(port, udp, stream))
        return relay
    }

    @Synchronized fun remove(stream: Int) {
        active.removeAll {
            if (it.stream != stream) false else {
                stack.withdraw(it.number, it.udp)
                true
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        active.forEach { stack.withdraw(it.number, it.udp) }
        active.clear()
    }
}
