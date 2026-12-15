package ir.ghasedak.app.core

import android.util.Base64
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end crypto for the local link.
 *
 * Handshake is an ephemeral ECDH (secp256r1) exchange. Both sides derive a
 * 256-bit AES key through HKDF-SHA256 and every frame is sealed with AES-GCM,
 * so someone sniffing the shared Wi-Fi sees only ciphertext.
 */
object Crypto {

    private val rnd = SecureRandom()
    private const val GCM_TAG_BITS = 128
    private const val IV_LEN = 12

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    /** Short numeric-free token used inside QR payloads. */
    fun randomToken(): String = Base64.encodeToString(randomBytes(12), Base64.NO_WRAP or Base64.URL_SAFE)
        .replace("=", "")

    /** Six digit pairing code. */
    fun numericCode(): String {
        val n = rnd.nextInt(1_000_000)
        return n.toString().padStart(6, '0')
    }

    fun generateKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    fun encodePublic(pub: PublicKey): String = Base64.encodeToString(pub.encoded, Base64.NO_WRAP)

    fun decodePublic(b64: String): PublicKey {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    fun encodePrivate(priv: PrivateKey): String = Base64.encodeToString(priv.encoded, Base64.NO_WRAP)

    fun decodePrivate(b64: String): PrivateKey {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        return KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes))
    }

    fun deriveKey(privateKey: PrivateKey, peerPublic: PublicKey, salt: ByteArray): SecretKey {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peerPublic, true)
        val secret = ka.generateSecret()
        val okm = hkdf(secret, salt, "ghasedak/v1".toByteArray(Charsets.UTF_8), 32)
        return SecretKeySpec(okm, "AES")
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            mac.reset()
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    fun seal(key: SecretKey, plain: ByteArray): ByteArray {
        val iv = randomBytes(IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plain)
        val out = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ct, 0, out, iv.size, ct.size)
        return out
    }

    fun open(key: SecretKey, packed: ByteArray): ByteArray {
        require(packed.size > IV_LEN) { "bad frame" }
        val iv = packed.copyOfRange(0, IV_LEN)
        val ct = packed.copyOfRange(IV_LEN, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    fun sha256(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        return d.joinToString("") { "%02x".format(it) }
    }

    fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))

    fun sha256Stream(input: InputStream, onProgress: ((Long) -> Unit)? = null): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
            total += n
            onProgress?.invoke(total)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256File(file: File): String = file.inputStream().use { sha256Stream(it) }

    /** Short fingerprint of a public key, shown in the UI so users can compare. */
    fun fingerprint(publicKeyB64: String): String {
        val h = sha256(publicKeyB64)
        return h.chunked(4).take(4).joinToString(":").uppercase()
    }
}

/** Holds the AES key for one established link. */
class CryptoBox(private val key: SecretKey) {
    fun seal(plain: ByteArray): ByteArray = Crypto.seal(key, plain)
    fun open(packed: ByteArray): ByteArray = Crypto.open(key, packed)
}
