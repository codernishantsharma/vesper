package `in`.nishantapps.vesper.data.monochrome

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keystore-sealed storage for the playback session, following Monochrome's `SecureStore`.
 *
 * The token lives in `noBackupFilesDir` (never backed up, never world readable) sealed with an
 * AES-256-GCM key that never leaves the AndroidKeyStore, so a session cannot be lifted by copying
 * app storage to another device. Every failure path degrades to "no session" — the worst outcome is
 * one more challenge, never a crash.
 */
internal class MonochromeSessionStore(
    context: Context,
    name: String = "monochrome-session.bin"
) {
    private val file = File(context.applicationContext.noBackupFilesDir, name)
    private val lock = Any()

    fun read(): MonochromeToken {
        val sealed = synchronized(lock) {
            runCatching { if (file.exists()) file.readBytes() else null }.getOrNull()
        } ?: return MonochromeToken()
        if (sealed.size <= IV_BYTES) return MonochromeToken()
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            val plain = cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            decodeMonochromeToken(String(plain, Charsets.UTF_8))
        }.getOrDefault(MonochromeToken())
    }

    fun write(token: MonochromeToken) {
        synchronized(lock) {
            if (!token.present) {
                runCatching { file.delete() }
                return
            }
            runCatching {
                val cipher = Cipher.getInstance(TRANSFORM)
                cipher.init(Cipher.ENCRYPT_MODE, key())
                val sealed = cipher.iv + cipher.doFinal(encodeMonochromeToken(token).toByteArray(Charsets.UTF_8))
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeBytes(sealed)
                if (!temp.renameTo(file)) {
                    file.writeBytes(sealed)
                    temp.delete()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) { runCatching { file.delete() } }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val ALIAS = "vesper-monochrome-session"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
