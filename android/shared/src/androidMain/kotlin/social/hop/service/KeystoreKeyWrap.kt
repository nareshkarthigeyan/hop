package social.hop.service

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import social.hop.data.KeyWrap

/** Per-item AES-GCM keys in the Android Keystore (StrongBox when there is one); never exportable. */
class KeystoreKeyWrap : KeyWrap {
    private val ks: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newKey(alias: String): SecretKey {
        fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        return runCatching { gen.init(spec(true)); gen.generateKey() }.getOrElse { gen.init(spec(false)); gen.generateKey() }
    }

    override fun wrap(alias: String, key: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, newKey(alias))
        val ct = c.doFinal(key)
        return byteArrayOf(c.iv.size.toByte()) + c.iv + ct
    }

    override fun unwrap(alias: String, wrapped: ByteArray): ByteArray? {
        val k = ks.getKey(alias, null) as? SecretKey ?: return null
        val n = wrapped[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, wrapped, 1, n))
        return c.doFinal(wrapped, 1 + n, wrapped.size - 1 - n)
    }

    override fun delete(alias: String) {
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }
}
