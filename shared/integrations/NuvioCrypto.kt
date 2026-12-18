package com.devxrohan.nuvora

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object NuvioCrypto {
    private val random = SecureRandom()
    private val hex = HexFormat.Default
    private val algorithms = mapOf(
        "MD5" to "MD5", "SHA1" to "SHA-1", "SHA224" to "SHA-224", "SHA256" to "SHA-256",
        "SHA384" to "SHA-384", "SHA512" to "SHA-512",
    )

    fun handle(request: JSONObject): String = try {
        val operation = request.optString("op")
        val algorithm = request.optString("alg").uppercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        val digest = algorithms[algorithm] ?: "SHA-256"
        val mac = "Hmac" + digest.replace("-", "")
        val result = when (operation) {
            "digest" -> MessageDigest.getInstance(digest).digest(request.bytes("data"))
            "hmac" -> mac(mac, request.bytes("key")).doFinal(request.bytes("data"))
            "pbkdf2" -> pbkdf2(
                mac, request.bytes("pass"), request.bytes("salt"),
                request.optInt("iterations", 1000), request.optInt("bits", 256),
            )
            "aes_encrypt", "aes_decrypt" -> aes(request, encrypt = operation == "aes_encrypt")
            "random" -> ByteArray(request.optInt("bytes").coerceIn(0, 1 shl 16)).also(random::nextBytes)
            else -> throw IllegalArgumentException("Unsupported crypto operation")
        }
        result.toHexString(hex)
    } catch (error: Exception) {
        "__NUVIO_ERR__${error.message ?: "Crypto operation failed"}"
    }

    private fun JSONObject.bytes(key: String): ByteArray {
        val raw = optString(key)
        require(raw.length <= 4 * 1024 * 1024) { "Crypto input is too large" }
        val filtered = raw.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val padded = if (filtered.length % 2 == 0) filtered else "0$filtered"
        return padded.hexToByteArray(hex)
    }

    private fun mac(algorithm: String, key: ByteArray): Mac = Mac.getInstance(algorithm).apply {
        init(SecretKeySpec(key.ifEmptyKey(), algorithm))
    }

    private fun ByteArray.ifEmptyKey() = if (isEmpty()) byteArrayOf(0) else this

    private fun pbkdf2(
        algorithm: String, password: ByteArray, salt: ByteArray, iterations: Int, bits: Int,
    ): ByteArray {
        require(iterations in 1..250_000 && bits in 1..4096 && salt.size <= 65_536) { "Unsupported PBKDF2 parameters" }
        val output = ByteArray((bits + 7) / 8)
        val engine = mac(algorithm, password)
        require(iterations.toLong() * ((output.size + engine.macLength - 1) / engine.macLength) <= 500_000) {
            "PBKDF2 work limit exceeded"
        }
        var written = 0
        var block = 1
        while (written < output.size) {
            engine.update(salt)
            var digest = engine.doFinal(byteArrayOf(
                (block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte(),
            ))
            val mixed = digest.copyOf()
            repeat(iterations - 1) {
                digest = engine.doFinal(digest)
                for (index in mixed.indices) mixed[index] = (mixed[index].toInt() xor digest[index].toInt()).toByte()
            }
            val bytes = minOf(mixed.size, output.size - written)
            mixed.copyInto(output, destinationOffset = written, endIndex = bytes)
            written += bytes
            block++
        }
        return output
    }

    private fun aes(request: JSONObject, encrypt: Boolean): ByteArray {
        val mode = request.optString("mode", "AES-CBC").uppercase(Locale.ROOT)
        val key = SecretKeySpec(request.bytes("key"), "AES")
        val iv = request.bytes("iv")
        val action = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        val cipher = when {
            "GCM" in mode -> Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(action, key, GCMParameterSpec(128, if (iv.isEmpty()) ByteArray(12) else iv))
            }
            "CTR" in mode -> Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(action, key, IvParameterSpec(iv.copyOf(16)))
            }
            else -> {
                val padding = if ("NOPADDING" in mode) "NoPadding" else "PKCS5Padding"
                if ("ECB" in mode) Cipher.getInstance("AES/ECB/$padding").apply { init(action, key) }
                else Cipher.getInstance("AES/CBC/$padding").apply { init(action, key, IvParameterSpec(iv.copyOf(16))) }
            }
        }
        return cipher.doFinal(request.bytes("data"))
    }
}
