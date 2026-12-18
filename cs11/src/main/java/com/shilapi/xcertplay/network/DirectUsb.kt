package com.shilapi.xcertplay.network

import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.transport.EthernetIpv6Codec
import com.shilapi.xcertplay.transport.NcmUsbBridge
import com.shilapi.xcertplay.transport.UsbNeighborDiscovery
import java.io.IOException

internal fun directUsbStack(
    ncm: NcmUsbBridge,
    mac: ByteArray,
    address: ByteArray,
    onError: (Throwable) -> Unit,
): UsbIpStack? = if (Build.VERSION.SDK_INT < 21) DirectUsb(ncm, mac, address, onError) else null

/** lwIP in NO_SYS mode has one global stack. All JNI calls hold this monitor. */
private object UsbNet {
    init { System.loadLibrary("cs11net") }
    var owner: DirectUsb? = null
    external fun start(address: ByteArray): Boolean
    external fun step(bytes: ByteArray?, offset: Int, length: Int)
    external fun output(): ByteArray?
    external fun bind(kind: Int, port: Int, peer: Int): Int
    external fun unbind(kind: Int, port: Int)
    external fun stop()
}

internal class DirectUsb(
    private val ncm: NcmUsbBridge,
    private val mac: ByteArray,
    private val address: ByteArray,
    private val onError: (Throwable) -> Unit,
) : UsbIpStack {
    @Volatile private var closed = false
    private val worker = Thread(::pump, "cs11-usb-ipv6")

    init {
        synchronized(UsbNet) {
            check(UsbNet.owner == null && UsbNet.start(address)) { "USB IPv6 网络仍在使用" }
            UsbNet.owner = this
        }
    }

    private lateinit var discovery: UsbDiscovery

    override fun start(name: String, port: Int, txt: Map<String, String>) {
        discovery = UsbDiscovery(address, name, port, txt)
        Log.i(TAG, "Starting app-local USB IPv6")
        worker.start()
    }

    private fun bind(kind: Int, port: Int, peer: Int) = synchronized(UsbNet) {
        check(UsbNet.owner === this && !closed)
        val relay = UsbNet.bind(kind, port, peer)
        if (relay == 0) throw IOException("USB 网络端口无法打开 ($kind/$port)")
        relay
    }

    override fun publishTcp(port: Int) { bind(TCP, port, 0) }
    override fun publishUdp(port: Int, remotePort: Int) = bind(UDP, port, remotePort)
    override fun withdraw(port: Int, udp: Boolean) = synchronized(UsbNet) {
        if (UsbNet.owner === this) UsbNet.unbind(if (udp) UDP else TCP, port)
    }

    private fun pump() {
        var peerMac: ByteArray? = null
        var announces = 0
        var nextAnnounce = 0L
        try {
            while (!closed) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (announces < 2 && now >= nextAnnounce) {
                    val announce = discovery.announcement
                    val sent = ncm.send(EthernetIpv6Codec.build(mac,
                        checkNotNull(EthernetIpv6Codec.multicastDestinationMac(announce)), announce), 100)
                    if (sent) announces++
                    nextAnnounce = now + if (sent) 1000 else 500
                }
                val frame = ncm.recv(4)
                val ip = frame?.let { EthernetIpv6Codec.parseIpv6View(it) }?.takeUnless { view ->
                    val base = view.payloadOffset
                    val mdns = view.payloadLength >= 60 && frame[base + 6].toInt() == 17 &&
                        frame[base + 42].toInt() == 0x14 && frame[base + 43].toInt() == 0xe9
                    if (mdns) {
                        val reply = discovery.answer(frame.copyOfRange(base, base + view.payloadLength), now)
                        if (reply != null) {
                            val destination = EthernetIpv6Codec.multicastDestinationMac(reply) ?: view.sourceMac
                            ncm.send(EthernetIpv6Codec.build(mac, destination, reply), 100)
                        }
                    }
                    // Discovery is local, but the lwIP timers must still run.
                    mdns
                }
                if (ip != null) {
                    val base = ip.payloadOffset
                    if (ip.payloadLength >= 64 && frame[base + 6].toInt() == 58 &&
                        frame[base + 40].toInt() and 255 == 135) {
                        val reply = UsbNeighborDiscovery.advertisement(
                            frame.copyOfRange(base, base + ip.payloadLength), address, mac,
                        )
                        if (reply != null) {
                            ncm.trySendAdvertisement(EthernetIpv6Codec.build(mac, ip.sourceMac, reply), 100)
                        }
                    }
                    if (ip.payloadLength >= 40 && address.indices.all { address[it] == frame[base + 24 + it] }) {
                        if (peerMac == null) Log.i(TAG, "Received USB IPv6 unicast")
                        peerMac = ip.sourceMac
                    }
                }
                var packet = synchronized(UsbNet) {
                    if (closed || UsbNet.owner !== this) return
                    if (ip == null) UsbNet.step(null, 0, 0) else UsbNet.step(frame, ip.payloadOffset, ip.payloadLength)
                    UsbNet.output()
                }
                while (!closed && packet != null) {
                    val destination = EthernetIpv6Codec.multicastDestinationMac(packet) ?: peerMac
                    if (destination != null) ncm.send(EthernetIpv6Codec.build(mac, destination, packet), 100)
                    packet = synchronized(UsbNet) { if (UsbNet.owner === this) UsbNet.output() else null }
                }
            }
        } catch (error: Exception) {
            if (!closed) onError(error)
        }
    }

    override fun close() {
        synchronized(UsbNet) {
            if (closed) return
            closed = true
            if (UsbNet.owner === this) {
                UsbNet.stop()
                UsbNet.owner = null
            }
        }
        ncm.close()
        if (Thread.currentThread() !== worker) runCatching { worker.join(500) }
    }

    companion object {
        private const val TAG = "HuaPlayUSB"
        private const val TCP = 0
        private const val UDP = 1
        private const val MIC = 2

        fun microphone(localPort: Int, remotePort: Int, send: (Int) -> Unit) {
            val owner = synchronized(UsbNet) { checkNotNull(UsbNet.owner) }
            val relay = owner.bind(MIC, localPort, remotePort)
            try {
                send(relay)
            } finally {
                synchronized(UsbNet) {
                    if (UsbNet.owner === owner) UsbNet.unbind(MIC, localPort)
                }
            }
        }
    }
}
