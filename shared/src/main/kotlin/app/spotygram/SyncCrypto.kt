package app.spotygram

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Single source of truth for CloudSync wire versions.
 *
 * - [FORMAT] is the caption/protocol version written today. Readers accept
 *   [MIN_FORMAT]..[FORMAT] (1..6) for migration.
 * - [AAD_PREFIX] is the historical additional-authenticated-data literal kept for
 *   compatibility. It remains `mlib-sync/4` even though the wire format is 6; changing it
 *   would make older encrypted packages undecryptable.
 * - [ENVELOPE_MAGIC] identifies the AES-GCM envelope introduced with protocol 4.
 */
internal object SyncProtocol {
    const val MIN_FORMAT = 1
    const val FORMAT = 6
    const val CAPTION_PREFIX = "mlib-sync"
    const val AAD_VERSION = 4
    const val AAD_PREFIX = "$CAPTION_PREFIX/$AAD_VERSION"
    const val ENVELOPE_MAGIC = "MLIB4"

    fun associatedData(account: Long, kind: String, through: Long): ByteArray =
        "$AAD_PREFIX|$account|$kind|$through".toByteArray(Charsets.UTF_8)
}

/** Authenticated envelope for MLib CloudSync; the magic bytes are historical since protocol 4. */
internal object SyncCrypto {
    private val magic = SyncProtocol.ENVELOPE_MAGIC.toByteArray(Charsets.US_ASCII)
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun encrypt(plain: ByteArray, key: ByteArray, associatedData: ByteArray): ByteArray {
        require(key.size == 32) { "Invalid MLib sync key" }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData)
        val encrypted = cipher.doFinal(plain)
        return magic + nonce + encrypted
    }

    fun decrypt(envelope: ByteArray, key: ByteArray, associatedData: ByteArray): ByteArray {
        require(key.size == 32) { "Invalid MLib sync key" }
        require(envelope.size >= magic.size + NONCE_BYTES + TAG_BITS / 8) { "Invalid encrypted sync envelope" }
        require(envelope.copyOfRange(0, magic.size).contentEquals(magic)) { "Unsupported encrypted sync envelope" }
        val nonce = envelope.copyOfRange(magic.size, magic.size + NONCE_BYTES)
        val encrypted = envelope.copyOfRange(magic.size + NONCE_BYTES, envelope.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(encrypted)
    }
}
