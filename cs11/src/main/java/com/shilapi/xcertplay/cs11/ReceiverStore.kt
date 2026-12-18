package com.shilapi.xcertplay.cs11

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.compat.Base64Compat
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.transport.LockdownPairRecord
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Only this app can read the pairing material. The manifest disables Android backup. */
internal class ReceiverStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("receiver", Context.MODE_PRIVATE)
    private val usb = context.getSharedPreferences("wired", Context.MODE_PRIVATE)
    private val peers = context.getSharedPreferences("controllers", Context.MODE_PRIVATE)
    private val root = if (Build.VERSION.SDK_INT >= 21) context.noBackupFilesDir else context.filesDir
    private val directory = File(root, LocalMfiAuthenticationClient.DIRECTORY)
    private val names = listOf("identity.pk8", "certificate.p7b")

    fun provisioned() = directory.isDirectory ||
        context.assets.list("offline-mfi").orEmpty().toList().containsAll(names)

    fun prepare() {
        if (!directory.exists()) install { name -> context.assets.open("offline-mfi/$name") }
    }

    /** Never replace a working identity or retain the URI grants. Publish only a validated pair. */
    fun install(open: (String) -> InputStream) {
        check(!directory.exists())
        val staging = File(root, "staging")
        staging.deleteRecursively()
        check(staging.mkdir())
        try {
            for (name in names) {
                open(name).use { input ->
                    File(staging, name).outputStream().use { output ->
                        val buffer = ByteArray(1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            require(read > 0 && total <= 16 * 1024)
                            output.write(buffer, 0, read)
                        }
                        buffer.fill(0)
                        require(total > 0)
                    }
                }
            }
            LocalMfiAuthenticationClient.load(staging)
            check(staging.renameTo(directory))
        } finally { staging.deleteRecursively() }
    }

    fun identity(): AirPlayIdentity {
        val id = prefs.getString("id", null)
        if (id != null) return AirPlayIdentity(
            Base64Compat.decode(prefs.getString("private", "")!!),
            Base64Compat.decode(prefs.getString("public", "")!!), id)
        val key = AirPlayIdentity.generate()
        check(prefs.edit().putString("id", key.pairingId)
            .putString("private", Base64Compat.encode(key.privateKey))
            .putString("public", Base64Compat.encode(key.publicKey)).commit())
        return key
    }

    fun pairings(): PairingStore {
        val store = PairingStore { id, key -> peers.edit().putString(id, Base64Compat.encode(key)).apply() }
        peers.all.forEach { (id, key) -> store.save(id, Base64Compat.decode(key as String)) }
        return store
    }

    private fun id(key: ByteArray) = MessageDigest.getInstance("SHA-256").digest(key)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun ids() = usb.getString("ids", "").orEmpty().split(',').filter { it.isNotEmpty() }

    @Synchronized fun save(record: LockdownPairRecord) {
        val previous = if (usb.contains("host")) read("") else null
        val editor = usb.edit()
        val ordered = ids().toMutableList()
        fun put(item: LockdownPairRecord) = with(item) {
            val prefix = id(devicePublicKeyPem)
            ordered.remove(prefix)
            ordered.add(0, prefix)
            editor.putString(prefix + "host", hostId).putString(prefix + "system", systemBuid)
                .putString(prefix + "mac", wifiMacAddress)
            listOf(devicePublicKeyPem, deviceCertificatePem, hostPrivateKeyPem, hostCertificatePem,
                rootPrivateKeyPem, rootCertificatePem).forEachIndexed { i, bytes ->
                editor.putString(prefix + i, Base64Compat.encode(bytes))
            }
        }
        if (previous != null) { editor.clear(); put(previous) }
        put(record)
        ordered.drop(8).forEach { prefix -> usb.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) } }
        editor.putString("ids", ordered.take(8).joinToString(",")).apply()
    }

    private fun read(prefix: String): LockdownPairRecord? {
        if (!usb.contains(prefix + "host")) return null
        fun field(name: String) = requireNotNull(usb.getString(prefix + name, null))
        fun bytes(i: Int) = Base64Compat.decode(field(i.toString()))
        return LockdownPairRecord.restore(field("host"), field("system"), field("mac"),
            bytes(0), bytes(1), bytes(2), bytes(3), bytes(4), bytes(5))
    }

    @Synchronized fun load(key: ByteArray? = null): LockdownPairRecord? {
        val prefix = if (usb.contains("host")) "" else key?.let(::id) ?: ids().firstOrNull() ?: return null
        return read(prefix)?.takeIf { key == null || MessageDigest.isEqual(key, it.devicePublicKeyPem) }
    }

    @Synchronized fun clear(key: ByteArray) {
        if (load(key) == null) return
        if (usb.contains("host")) return usb.edit().clear().apply()
        val prefix = id(key)
        val editor = usb.edit()
        usb.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.putString("ids", (ids() - prefix).joinToString(",")).apply()
    }
}
