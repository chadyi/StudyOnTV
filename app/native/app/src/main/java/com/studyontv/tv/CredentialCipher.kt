package com.studyontv.tv

import android.content.Context
import android.os.Build
import android.security.KeyPairGeneratorSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.security.auth.x500.X500Principal

/**
 * 设备本地凭据的落盘保护：明文只交给 Android Keystore 持有的 RSA 公钥加密随机 AES 密钥，
 * 正文用 AES-GCM 认证加密。进程内不缓存明文，密钥不可导出，旧系统退回 Keystore RSA 包装。
 */
internal object CredentialCipher {
    private const val KEY_ALIAS = "sotv_credential_wrap_v1"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val PREFIX = "enc:v1:"
    private const val GCM_TAG_BITS = 128
    private val random = SecureRandom()

    @Volatile
    private var cachedPublic: PublicKey? = null

    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    fun encrypt(context: Context, plaintext: String): String {
        if (plaintext.isEmpty()) return plaintext
        val dek = KeyGenerator.getInstance("AES").apply { init(256, random) }.generateKey()
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
        val body = iv + cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        wrapper.init(Cipher.ENCRYPT_MODE, wrapPublicKey(context))
        val wrapped = wrapper.doFinal(dek.encoded)
        return PREFIX + Base64.encodeToString(wrapped, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(body, Base64.NO_WRAP)
    }

    /** 解密失败直接返回空串，绝不把密文或损坏数据当明文继续使用。 */
    fun decrypt(context: Context, stored: String): String {
        if (!isEncrypted(stored)) return stored
        return try {
            val parts = stored.removePrefix(PREFIX).split(':')
            if (parts.size != 2) return ""
            val wrapped = Base64.decode(parts[0], Base64.NO_WRAP)
            val body = Base64.decode(parts[1], Base64.NO_WRAP)
            if (body.size < 12 + 16) return ""
            val unwrap = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            unwrap.init(Cipher.DECRYPT_MODE, wrapPrivateKey())
            val dekBytes = unwrap.doFinal(wrapped)
            val dek = javax.crypto.spec.SecretKeySpec(dekBytes, "AES")
            val iv = body.copyOfRange(0, 12)
            val decrypt = Cipher.getInstance("AES/GCM/NoPadding")
            decrypt.init(Cipher.DECRYPT_MODE, dek, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(decrypt.doFinal(body, 12, body.size - 12), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    @Synchronized
    private fun ensureKeyPair(context: Context) {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) return
        val app = context.applicationContext ?: context
        val generator = KeyPairGenerator.getInstance("RSA", KEYSTORE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            generator.initialize(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                    .build()
            )
        } else {
            @Suppress("DEPRECATION")
            generator.initialize(
                KeyPairGeneratorSpec.Builder(app)
                    .setAlias(KEY_ALIAS)
                    .setSubject(X500Principal("CN=sotv-credential"))
                    .setSerialNumber(BigInteger.ONE)
                    .setStartDate(Date(0))
                    .setEndDate(Date(4102444800000L))
                    .setKeySize(2048)
                    .build()
            )
        }
        generator.generateKeyPair()
        cachedPublic = null
    }

    private fun wrapPublicKey(context: Context): PublicKey {
        cachedPublic?.let { return it }
        synchronized(this) {
            cachedPublic?.let { return it }
            ensureKeyPair(context)
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            val publicKey = keyStore.getCertificate(KEY_ALIAS)?.publicKey
                ?: throw IllegalStateException("credential key missing")
            cachedPublic = publicKey
            return publicKey
        }
    }

    private fun wrapPrivateKey(): PrivateKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? PrivateKey
            ?: throw IllegalStateException("credential key missing")
    }
}
