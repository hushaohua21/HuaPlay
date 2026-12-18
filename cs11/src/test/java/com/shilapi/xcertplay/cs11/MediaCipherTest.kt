package com.shilapi.xcertplay.cs11

import com.shilapi.xcertplay.airplay.AirPlayCrypto
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask

class MediaCipherTest {
    @Test fun bundledProviderOpensStandardFramesAndRejectsBadTags() {
        val previous = AirPlayCrypto.chachaProvider
        try {
            val provider = org.conscrypt.Conscrypt.newProvider()
            AirPlayCrypto.chachaProvider = provider
            val worker = FutureTask<Unit> {
                val key = ByteArray(32) { it.toByte() }
                val aad = ByteArray(128)
                val nonce = ByteArray(12)
                val bytes = ByteArray(81920) { it.toByte() }
                val sealed = AirPlayCrypto.chachaSealBouncyCastle(key, nonce, bytes, aad)
                assertArrayEquals(bytes, AirPlayCrypto.chachaOpen(key, nonce, sealed, aad))
                assertEquals(provider.name, AirPlayCrypto.chachaImplementation)
                sealed[0] = (sealed[0].toInt() xor 1).toByte()
                assertThrows(Exception::class.java) { AirPlayCrypto.chachaOpen(key, nonce, sealed, aad) }
                Unit
            }
            Thread(worker).start()
            worker.get()
        } finally {
            AirPlayCrypto.chachaProvider = previous
        }
    }
}
