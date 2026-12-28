package com.studyontv.parent.runtime

import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale

/**
 * 家长设备长期身份证明。凭据根是首次配对后保存在家长端的软件 P-256 私钥，
 * 每次会话用新的 ECDH linkKey 与随机 nonce 签名，电视端只保存公钥。
 */
object RemoteDeviceAuth {
    const val PROTOCOL_VERSION = 1
    private const val SIGN_CONTEXT = "sotv-parent-auth-v1"
    private const val PROOF_TS_SKEW_MS = 10L * 60L * 1000L

    fun newDeviceId(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return B64.encode(bytes)
    }

    fun newKeyPair(): Pair<String, String>? = try {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val pair = generator.generateKeyPair()
        B64.encode(pair.private.encoded) to B64.encode(pair.public.encoded)
    } catch (_: Exception) {
        null
    }

    fun isValidDeviceId(id: String): Boolean =
        id.length in 16..64 && id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    fun parsePublicKey(b64: String): PublicKey? = try {
        val raw = B64.decode(b64) ?: return null
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(raw)) as? ECPublicKey ?: return null
        val params = key.params
        if (params.curve.field.fieldSize == 256 && params.order.bitLength() == 256 && params.cofactor == 1) key else null
    } catch (_: Exception) { null }

    fun isValidPublicKey(b64: String): Boolean = parsePublicKey(b64) != null

    private fun parsePrivateKey(b64: String): PrivateKey? = try {
        val raw = B64.decode(b64) ?: return null
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(raw))
    } catch (_: Exception) { null }

    fun attachProof(
        obj: JSONObject,
        privateKeyB64: String,
        deviceId: String,
        roomId: String,
        linkKey: ByteArray,
        kind: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isValidDeviceId(deviceId)) return false
        val privateKey = parsePrivateKey(privateKeyB64) ?: return false
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val nonceB64 = B64.encode(nonce)
        obj.put("pd", deviceId).put("pt", nowMs).put("pn", nonceB64)
        val payload = canonical(kind, roomId, linkKey, obj)
        return try {
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(privateKey)
            signer.update(payload.toByteArray(Charsets.UTF_8))
            obj.put("ps", B64.encode(signer.sign()))
            true
        } catch (_: Exception) {
            obj.remove("ps")
            false
        }
    }

    /** 返回 null 表示缺少完整证明字段；false 表示字段齐全但签名/公钥无效。 */
    fun verifyProof(
        obj: JSONObject,
        publicKeyB64: String,
        kind: String,
        roomId: String,
        linkKey: ByteArray
    ): Boolean? {
        val deviceId = obj.optString("pd")
        val ts = obj.optString("pt")
        val nonce = obj.optString("pn")
        val sig = obj.optString("ps")
        if (deviceId.isEmpty() || ts.isEmpty() || nonce.isEmpty() || sig.isEmpty()) return null
        if (!isValidDeviceId(deviceId) || nonce.length !in 16..64) return false
        val publicKey = parsePublicKey(publicKeyB64) ?: return false
        val sigBytes = B64.decode(sig) ?: return false
        return try {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(canonical(kind, roomId, linkKey, obj).toByteArray(Charsets.UTF_8))
            verifier.verify(sigBytes)
        } catch (_: Exception) {
            false
        }
    }

    fun isFresh(obj: JSONObject, nowMs: Long = System.currentTimeMillis()): Boolean {
        val ts = obj.optString("pt").toLongOrNull() ?: return false
        return kotlin.math.abs(nowMs - ts) <= PROOF_TS_SKEW_MS
    }

    fun canonical(kind: String, roomId: String, linkKey: ByteArray, obj: JSONObject): String {
        val sb = StringBuilder()
        sb.append(SIGN_CONTEXT).append('\n')
        sb.append(kind).append('\n')
        sb.append(roomId).append('\n')
        sb.append(hex(linkKey)).append('\n')
        sb.append(obj.optString("id")).append('\n')
        sb.append(obj.optString("pd")).append('\n')
        sb.append(obj.optString("pt")).append('\n')
        sb.append(obj.optString("pn"))
        if (kind == "req") {
            sb.append('\n').append(obj.optString("m").uppercase(Locale.US))
            sb.append('\n').append(obj.optString("p"))
            sb.append('\n').append(obj.optString("ct"))
            sb.append('\n').append(obj.optString("gz"))
            sb.append('\n').append(obj.optInt("i", 0))
            sb.append('\n').append(obj.optInt("n", 1))
            sb.append('\n').append(obj.optString("b"))
        } else if (kind == "p2p") {
            sb.append('\n').append(obj.optInt("v", PROTOCOL_VERSION))
            val arr = obj.optJSONArray("c")
            val count = arr?.length() ?: 0
            for (i in 0 until count) sb.append('\n').append(arr?.optString(i).orEmpty())
        }
        return sb.toString()
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }


    private object B64 {
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun encode(data: ByteArray): String {
            val sb = StringBuilder((data.size * 4 + 2) / 3)
            var i = 0
            while (i + 3 <= data.size) {
                val n = ((data[i].toInt() and 0xff) shl 16) or ((data[i + 1].toInt() and 0xff) shl 8) or (data[i + 2].toInt() and 0xff)
                sb.append(ALPHABET[(n ushr 18) and 63]).append(ALPHABET[(n ushr 12) and 63])
                    .append(ALPHABET[(n ushr 6) and 63]).append(ALPHABET[n and 63])
                i += 3
            }
            val left = data.size - i
            if (left == 1) {
                val n = (data[i].toInt() and 0xff) shl 16
                sb.append(ALPHABET[(n ushr 18) and 63]).append(ALPHABET[(n ushr 12) and 63])
            } else if (left == 2) {
                val n = ((data[i].toInt() and 0xff) shl 16) or ((data[i + 1].toInt() and 0xff) shl 8)
                sb.append(ALPHABET[(n ushr 18) and 63]).append(ALPHABET[(n ushr 12) and 63])
                    .append(ALPHABET[(n ushr 6) and 63])
            }
            return sb.toString()
        }

        fun decode(text: String): ByteArray? {
            if (text.isEmpty()) return ByteArray(0)
            val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
            var buffer = 0
            var bits = 0
            for (ch in text) {
                val v = when (ch) {
                    in 'A'..'Z' -> ch - 'A'
                    in 'a'..'z' -> ch - 'a' + 26
                    in '0'..'9' -> ch - '0' + 52
                    '-' -> 62
                    '_' -> 63
                    else -> return null
                }
                buffer = (buffer shl 6) or v
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    out.write((buffer ushr bits) and 0xff)
                }
            }
            return out.toByteArray()
        }
    }
}
