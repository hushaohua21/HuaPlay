"""Exercise the actual CS11 lwIP adapter offline. All OS sockets stay on ::1."""
import ctypes as C
from pathlib import Path
import socket
import struct
import subprocess
import tempfile
import time
import unittest

MODULE = Path(__file__).resolve().parents[3]
JNI = MODULE / "src/main/jni"
LWIP = MODULE / "build/native/lwip/src"
HOST = socket.inet_pton(socket.AF_INET6, "fe80::2")
PHONE = socket.inet_pton(socket.AF_INET6, "fe80::101")
TCP, UDP, MIC = range(3)


def checksum(data):
    if len(data) % 2:
        data += b"\0"
    total = sum(v for v, in struct.iter_unpack("!H", data))
    while total >> 16:
        total = (total & 65535) + (total >> 16)
    return total ^ 65535


def ipv6(proto, payload, source=PHONE):
    pseudo = source + HOST + struct.pack("!II", len(payload), proto)
    pos = 16 if proto == 6 else 6
    value = checksum(pseudo + payload) or 65535
    segment = payload[:pos] + struct.pack("!H", value) + payload[pos+2:]
    return struct.pack("!IHBB", 6 << 28, len(segment), proto, 64) + source + HOST + segment


class UsbNetworkTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not (LWIP / "core/init.c").exists():
            raise RuntimeError("Run ./gradlew -Pcs11 :cs11:prepareLwip first")
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "usbnet.so"
            subprocess.run(["cc", "-shared", "-fPIC", "-O1", "-std=gnu11",
                            "-I", JNI, "-I", LWIP / "include", JNI / "usbnet.c",
                            *sorted(LWIP.glob("core/*.c")), *sorted(LWIP.glob("core/ipv6/*.c")),
                            "-o", out], check=True)
            cls.net = C.CDLL(str(out))
        cls.net.usbnet_input.argtypes = [C.c_char_p, C.c_size_t]
        cls.net.usbnet_start.argtypes = [C.c_char_p]

    def setUp(self):
        self.assertEqual(1, self.net.usbnet_start(HOST))
        self.addCleanup(self.net.usbnet_stop)
        self.server = self.local_socket(socket.SOCK_STREAM)
        self.server.listen()
        self.port = self.server.getsockname()[1]
        self.seq, self.ack = 100, 0

    def local_socket(self, kind):
        s = socket.socket(socket.AF_INET6, kind)
        self.addCleanup(s.close)
        s.settimeout(1)
        s.bind(("::1", 0))
        return s

    def inject(self, packet):
        self.net.usbnet_input(packet, len(packet))
        self.net.usbnet_poll()

    def outgoing(self, proto, data=False):
        buf = C.create_string_buffer(1500)
        end = time.monotonic() + 1
        while time.monotonic() < end:
            self.net.usbnet_poll()
            n = self.net.usbnet_output(buf)
            if not n:
                time.sleep(.001)
                continue
            packet = buf.raw[:n]
            if packet[6] != proto:
                continue
            self.assertEqual(HOST + PHONE, packet[8:40])
            body = packet[40:]
            self.assertEqual(0, checksum(packet[8:40] + struct.pack("!II", len(body), proto) + body))
            if data and len(body) == (body[12] >> 4) * 4:
                continue
            return body
        self.fail(f"No outgoing packet for protocol {proto}")

    def tcp(self, flags, payload=b""):
        header = struct.pack("!HHIIBBHHH", 51001, self.port, self.seq, self.ack,
                             5 << 4, flags, 32768, 0, 0)
        self.inject(ipv6(6, header + payload))
        self.seq += len(payload) + int(bool(flags & 3))

    def connect(self):
        self.assertEqual(self.port, self.net.usbnet_bind(TCP, self.port, 0))
        self.tcp(2)
        synack = self.outgoing(6)
        self.assertEqual(0x12, synack[13] & 0x12)
        self.ack = (struct.unpack_from("!I", synack, 4)[0] + 1) & 0xffffffff
        self.tcp(16)
        stream, _ = self.server.accept()
        self.addCleanup(stream.close)
        stream.settimeout(1)
        return stream

    def test_start_announces_mdns_membership(self):
        group = socket.inet_pton(socket.AF_INET6, "ff02::fb")
        buf = C.create_string_buffer(1500)
        for _ in range(32):
            self.net.usbnet_poll()
            n = self.net.usbnet_output(buf)
            if not n:
                break
            packet = buf.raw[:n]
            # IPv6 + hop-by-hop Router Alert + ICMPv6 MLDv1 membership report
            if packet[24:40] == group and packet[6] == 0 and packet[40] == 58 and packet[48] == 131:
                self.assertEqual(group, packet[56:72])
                return
        self.fail("Missing ff02::fb membership report")

    def test_tcp_both_directions_and_stream_bytes(self):
        stream = self.connect()
        data = bytes(range(256)) * 5
        for _ in range(64):
            self.tcp(24, data)
            self.assertEqual(data, stream.recv(len(data), socket.MSG_WAITALL))
        stream.sendall(b"control reply")
        reply = self.outgoing(6, data=True)
        self.assertEqual(b"control reply", reply[(reply[12] >> 4)*4:])

    def test_udp_timing_audio_and_microphone(self):
        self.connect()
        for kind in (UDP, MIC):
            sock = self.local_socket(socket.SOCK_DGRAM)
            port = sock.getsockname()[1]
            relay = self.net.usbnet_bind(kind, port, 55123)
            self.assertGreater(relay, 0)
            if kind == UDP:
                msg = b"audio"
                self.inject(ipv6(17, struct.pack("!HHHH", 55123, port, len(msg)+8, 0) + msg))
                packet, sender = sock.recvfrom(100)
                self.assertEqual((msg, relay), (packet, sender[1]))
            sock.sendto(b"outbound", ("::1", relay))
            reply = self.outgoing(17)
            self.assertEqual(55123, struct.unpack_from("!H", reply, 2)[0])
            self.assertEqual(b"outbound", reply[8:])
            self.net.usbnet_unbind(kind, port)

    def test_stop_while_connected_and_rebind(self):
        self.connect()
        self.net.usbnet_stop()
        self.assertEqual(1, self.net.usbnet_start(HOST))
        self.seq, self.ack = 201, 0
        self.connect()

    def test_restart_during_handshake(self):
        self.assertEqual(self.port, self.net.usbnet_bind(TCP, self.port, 0))
        self.tcp(2)
        self.outgoing(6)
        self.net.usbnet_stop()
        self.assertEqual(1, self.net.usbnet_start(HOST))
        self.connect()

    def test_withdrawing_one_stream_releases_its_accepted_socket(self):
        stream = self.connect()
        self.net.usbnet_unbind(TCP, self.port)
        self.assertEqual(b"", stream.recv(1))
        self.assertEqual(self.port, self.net.usbnet_bind(TCP, self.port, 0))

    def test_duplicate_publisher_does_not_break_a_live_listener(self):
        self.assertEqual(self.port, self.net.usbnet_bind(TCP, self.port, 0))
        self.assertEqual(0, self.net.usbnet_bind(TCP, self.port, 0))
        self.tcp(2)
        self.assertEqual(0x12, self.outgoing(6)[13] & 0x12)


if __name__ == "__main__":
    unittest.main(verbosity=2)
