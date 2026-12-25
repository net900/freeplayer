package cn.freeplayer.mini.core.player

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * E2E envelope for the public MQTT relay. Without this, every room code and
 * every playing title/cover/position would be visible to anyone subscribed to
 * the broker's wildcard topic. Topics are derived from a hash of the room code,
 * and payloads use AES-256-GCM so a guest without the code cannot read or
 * forge them. The 8-digit room code is stretched with PBKDF2 (120k iterations)
 * and the derived material is cached per session, making offline brute force of
 * the whole code space expensive while adding only one derivation per room.
 */
internal object TogetherRelayCrypto {
    private const val TOPIC_ROOT = "fpmini/v2/"
    private const val PREFIX = "v2:"
    private const val SALT = "freeplayer-mini-together-v2"
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val MAX_ENVELOPE_BYTES = 48 * 1024
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private val random = SecureRandom()
    private val derivedCache = object : LinkedHashMap<String, Derived>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Derived>?): Boolean = size > 8
    }

    private class Derived(val key: SecretKeySpec, val topicId: String)

    fun stateTopic(code: String): String = topic(code, "s")

    fun presenceTopic(code: String): String = topic(code, "p")

    fun seal(code: String, plaintext: String): String? = runCatching {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, derive(code).key, GCMParameterSpec(128, nonce))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        if (ciphertext.size > MAX_ENVELOPE_BYTES) return@runCatching null
        PREFIX + (nonce + ciphertext).toByteString().base64()
    }.getOrNull()

    fun open(code: String, envelope: String): String? = runCatching {
        if (!envelope.startsWith(PREFIX)) return@runCatching null
        val raw = envelope.substring(PREFIX.length).decodeBase64()?.toByteArray() ?: return@runCatching null
        if (raw.size < NONCE_BYTES + TAG_BYTES || raw.size > MAX_ENVELOPE_BYTES) {
            return@runCatching null
        }
        val nonce = raw.copyOfRange(0, NONCE_BYTES)
        val ciphertext = raw.copyOfRange(NONCE_BYTES, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(code).key, GCMParameterSpec(128, nonce))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }.getOrNull()

    private fun topic(code: String, leaf: String): String =
        TOPIC_ROOT + derive(code).topicId + "/" + leaf

    private fun derive(code: String): Derived = synchronized(derivedCache) {
        derivedCache.getOrPut(code) {
            val spec = PBEKeySpec(code.toCharArray(), SALT.toByteArray(Charsets.UTF_8), PBKDF2_ITERATIONS, KEY_BITS)
            val raw = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
            Derived(
                key = SecretKeySpec(raw, "AES"),
                topicId = sha256Hex(MessageDigest.getInstance("SHA-256").digest(raw + code.toByteArray(Charsets.UTF_8))).take(32),
            )
        }
    }
}

private fun sha256Hex(bytes: ByteArray): String =
    bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

