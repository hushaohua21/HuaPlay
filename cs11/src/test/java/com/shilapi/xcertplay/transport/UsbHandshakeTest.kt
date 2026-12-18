package com.shilapi.xcertplay.transport

import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.*
import org.junit.Test

/** Exercise Lockdown's SSLEngine and fragmented USB reads, without a device or stored pair records. */
class UsbHandshakeTest {
    @Test fun lockdownCanNegotiateTls12And13WithAnEphemeralPeer() {
        val temp = Files.createTempDirectory("huaplay-tls")
        val file = temp.resolve("test.p12")
        val password = "temporary".toCharArray()
        val keys = KeyStore.getInstance("PKCS12")
        try {
            val tool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString()
            val p = ProcessBuilder(tool, "-genkeypair", "-alias", "test", "-keyalg", "RSA",
                "-keysize", "2048", "-sigalg", "SHA256withRSA", "-dname", "CN=localhost", "-validity", "1", "-storetype", "PKCS12",
                "-keystore", file.toString(), "-storepass", String(password)).redirectErrorStream(true).start()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            assertEquals(p.inputStream.bufferedReader().readText(), 0, p.exitValue())
            Files.newInputStream(file).use { keys.load(it, password) }
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(temp)
        }
        fun pem(kind: String, bytes: ByteArray) =
            "-----BEGIN $kind-----\n${Base64.getMimeEncoder().encodeToString(bytes)}\n-----END $kind-----\n".toByteArray()
        val cert = pem("CERTIFICATE", keys.getCertificate("test").encoded)
        val key = pem("PRIVATE KEY", keys.getKey("test", password).encoded)
        val pair = LockdownPairRecord.restore("test", "test", "test", byteArrayOf(1), cert, key, cert, key, cert)
        val km = KeyManagerFactory.getInstance("SunX509").apply { init(keys, password) }
        val tm = TrustManagerFactory.getInstance("PKIX").apply { init(keys) }
        val server = SSLContext.getInstance("TLS", "SunJSSE").apply { init(km.keyManagers, tm.trustManagers, null) }
        for (version in listOf("TLSv1.2", "TLSv1.3")) {
            val addr = InetAddress.getLoopbackAddress()
            (server.serverSocketFactory.createServerSocket(0, 1, addr) as SSLServerSocket).use { listener ->
                listener.enabledProtocols = arrayOf(version)
                listener.needClientAuth = true
                val peer = FutureTask {
                    (listener.accept() as SSLSocket).use {
                        it.soTimeout = 5000
                        it.startHandshake()
                        assertEquals(version, it.session.protocol)
                        assertEquals(42, it.inputStream.read())
                        it.outputStream.write(43)
                    }
                }
                Thread(peer, "test-usb-tls").apply { isDaemon = true; start() }
                val socket = Socket(addr, listener.localPort)
                val pipe = object : BlockingDuplexByteStream {
                    override fun send(data: ByteArray) = socket.getOutputStream().write(data)
                    override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray {
                        socket.soTimeout = timeoutMillis.toInt()
                        val buf = ByteArray(minOf(97, maxBytes))
                        return buf.copyOf(socket.getInputStream().read(buf).coerceAtLeast(0))
                    }
                    override fun close() = socket.close()
                }
                try {
                    TlsDuplexChannel.open(pipe, pair).use { tls ->
                        tls.send(byteArrayOf(42))
                        assertArrayEquals(byteArrayOf(43), tls.recv(1, 5000))
                    }
                } catch (failure: Exception) {
                    runCatching { peer.get(5, TimeUnit.SECONDS) }.exceptionOrNull()?.let(failure::addSuppressed)
                    throw AssertionError("USB negotiation failed with $version", failure)
                } finally {
                    socket.close()
                }
                peer.get(5, TimeUnit.SECONDS)
            }
        }
    }
}
