package `in`.nishantapps.vesper.data.session

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists the playback session token between launches.
 *
 * The token is a credential, so it is encrypted with an AES-256-GCM key that lives in the
 * Android Keystore (never leaves it) and written to `noBackupFilesDir` so it is not swept
 * into cloud backups or device-transfer copies. Losing the Keystore key (restore, factory
 * reset, app data clear) simply looks like "no token" and the challenge runs again.
 */
internal class SessionStore(context: Context) {

    data class Saved(val token: String, val expires: Long)

    private val file = File(context.noBackupFilesDir, FILE)

    fun load(): Saved? = runCatching {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        if (bytes.size <= IV_LEN) return null
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_LEN))
        val plain = String(cipher.doFinal(bytes, IV_LEN, bytes.size - IV_LEN), Charsets.UTF_8)
        val json = JSONObject(plain)
        val token = json.optString("session", "")
        val expires = json.optLong("expires", 0L)
        if (token.isEmpty() || expires <= 0L) null else Saved(token, expires)
    }.getOrNull()

    fun save(token: String, expires: Long): Boolean =
        runCatching {
            val payload = JSONObject().put("session", token).put("expires", expires).toString()
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            val out = iv + cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(out)
            if (!tmp.renameTo(file)) {
                file.writeBytes(out)
                tmp.delete()
            }
            true
        }.getOrDefault(false)

    /** Also used when the server rejects the token, so a dead value never comes back. */
    fun clear() {
        runCatching { file.delete() }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val FILE = "session.bin"
        const val ALIAS = "vesper_session"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_LEN = 12
        const val TAG_BITS = 128
    }
}
