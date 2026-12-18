package io.github.kineks0_0.luminaweave.platform

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal actual val encryptsServiceKeys = true
private const val alias = "luminaweave.services"
private val key: SecretKey by lazy {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        generateKey()
    }
}

/** 密钥密文前存放 12 字节的 IV。服务地址参与认证，解密时必须使用同一地址。 */
internal actual fun encodeServiceKey(url: String, value: String): ByteArray {
    if (value.isEmpty()) return byteArrayOf()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD(url.encodeToByteArray())
    return cipher.iv + cipher.doFinal(value.encodeToByteArray())
}

internal actual fun decodeServiceKey(url: String, value: ByteArray): String {
    if (value.isEmpty()) return ""
    return runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, value, 0, 12))
        cipher.updateAAD(url.encodeToByteArray())
        cipher.doFinal(value, 12, value.size - 12).decodeToString()
    }.getOrDefault("")
}
