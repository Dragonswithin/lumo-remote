/**
 * Protects the complete remote record on DeviceStore's worker. Android Keystore holds the
 * non-exportable key. Each write uses a fresh provider-generated IV. The file carries the
 * authenticated format version, IV, ciphertext and tag. A missing key on read or a damaged
 * record fails closed. DeviceStore handles the old JSON format and reports a fixed error.
 */
package app.lumoremote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val REMOTE_ALIAS = "remote-storage-v1"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private val format = "LumoRemote\u0001".toByteArray()

/** Creation is allowed only for a new store or an already validated legacy record. */
@Synchronized
internal fun remoteKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = store.getKey(REMOTE_ALIAS, null)
    if (existing != null) return existing as SecretKey
    check(create && !store.containsAlias(REMOTE_ALIAS))
    val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    val spec = KeyGenParameterSpec.Builder(REMOTE_ALIAS, purposes)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        .apply { init(spec) }
        .generateKey()
}

internal class RemoteEncryption(private val key: (create: Boolean) -> SecretKey) {
    private var active: SecretKey? = null

    fun encrypt(clear: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, active ?: key(true))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        cipher.updateAAD(format)
        return format + iv + cipher.doFinal(clear)
    }

    /** Reload the key for each opening and staged check. Clear temporary bytes even on a parse failure. */
    fun <T> read(record: ByteArray, use: (ByteArray) -> T): T {
        val start = format.size + IV_BYTES
        require(record.size > start + TAG_BITS / 8 && record.copyOf(format.size).contentEquals(format))
        val stored = key(false)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, stored, GCMParameterSpec(TAG_BITS, record, format.size, IV_BYTES))
        cipher.updateAAD(format)
        val clear = cipher.doFinal(record, start, record.size - start)
        try {
            return use(clear).also { active = stored }
        } finally {
            clear.fill(0)
        }
    }
}
