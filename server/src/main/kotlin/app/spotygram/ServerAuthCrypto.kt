package app.spotygram

import com.password4j.Argon2Function
import com.password4j.Password
import com.password4j.types.Argon2
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object Tokens {
    private val random = SecureRandom()

    fun newToken(bytes: Int = 32): String {
        val data = ByteArray(bytes).also { random.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data)
    }

    fun randomBytes(bytes: Int): ByteArray = ByteArray(bytes).also { random.nextBytes(it) }
}

internal object TokenHash {
    fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}

internal object PasswordHasher {
    private val function =
        Argon2Function.getInstance(19_456, 2, 1, 32, Argon2.ID)

    fun hash(password: String): String =
        Password.hash(password).addRandomSalt(16).with(function).result

    fun verify(password: String, encoded: String): Boolean {
        if (encoded.isEmpty()) return false
        return runCatching { Password.check(password, encoded).with(function) }.getOrDefault(false)
    }
}

internal object Totp {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val STEP_MILLIS = 30_000L
    private const val DIGITS = 6

    fun generateSecret(): String = base32Encode(Tokens.randomBytes(20))

    fun code(secret: String, timeMillis: Long): String = codeForCounter(secret, timeMillis / STEP_MILLIS)

    fun verify(secret: String, value: String?, timeMillis: Long, window: Int = 1): Boolean {
        val candidate = value?.trim().orEmpty()
        if (candidate.length != DIGITS || !candidate.all { it in '0'..'9' }) return false
        val counter = timeMillis / STEP_MILLIS
        for (delta in -window..window) {
            if (counter + delta < 0) continue
            if (MessageDigest.isEqual(
                    candidate.toByteArray(Charsets.UTF_8),
                    codeForCounter(secret, counter + delta).toByteArray(Charsets.UTF_8),
                )
            ) {
                return true
            }
        }
        return false
    }

    fun otpauthUri(secret: String, username: String): String =
        "otpauth://totp/MLib:$username?secret=$secret&issuer=MLib&algorithm=SHA1&digits=6&period=30"

    private fun codeForCounter(secret: String, counter: Long): String {
        val key = base32Decode(secret)
        val message = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(message)
        val offset = hash[hash.size - 1].toInt() and 0x0f
        val binary =
            ((hash[offset].toInt() and 0x7f) shl 24) or
                ((hash[offset + 1].toInt() and 0xff) shl 16) or
                ((hash[offset + 2].toInt() and 0xff) shl 8) or
                (hash[offset + 3].toInt() and 0xff)
        return (binary % 1_000_000).toString().padStart(DIGITS, '0')
    }

    private fun base32Encode(bytes: ByteArray): String {
        val out = StringBuilder()
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(ALPHABET[(buffer shr bits) and 31])
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    private fun base32Decode(secret: String): ByteArray {
        val clean = secret.trim().uppercase().trimEnd('=')
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (char in clean) {
            val value = ALPHABET.indexOf(char)
            require(value >= 0) { "Invalid base32 TOTP secret" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }
}

internal class SecretBox(private val keyProvider: () -> String) {
    fun encrypt(plaintext: String): String {
        val iv = Tokens.randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key(), "AES"),
            GCMParameterSpec(128, iv),
        )
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.getEncoder().encodeToString(iv + encrypted)
    }

    fun decrypt(encoded: String): String? {
        if (!encoded.startsWith(PREFIX)) return null
        return runCatching {
            val data = Base64.getDecoder().decode(encoded.removePrefix(PREFIX))
            if (data.size < 12 + 16) return null
            val iv = data.copyOfRange(0, 12)
            val ciphertext = data.copyOfRange(12, data.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key(), "AES"),
                GCMParameterSpec(128, iv),
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun key(): ByteArray {
        val decoded =
            runCatching { Base64.getDecoder().decode(keyProvider()) }
                .getOrElse { throw IllegalStateException("Server data key is malformed") }
        check(decoded.size == 32) { "Server data key must be 32 bytes" }
        return decoded
    }

    private companion object {
        const val PREFIX = "v1:"
    }
}
