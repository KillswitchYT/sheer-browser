package com.killswitch.sheer

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Something went wrong that the person can be told about in plain words. */
class BwError(message: String, val kind: Kind = Kind.Other) : Exception(message) {
    enum class Kind { Other, WrongPassword, Unsupported, Network, Blocked, Locked }
}

/** How the master key is stretched. type 0 = PBKDF2-SHA256, 1 = Argon2id (memory in MiB). */
class BwKdf(val type: Int, val iterations: Int, val memoryMib: Int = 0, val parallelism: Int = 0)

/**
 * A Bitwarden key. Older accounts: 64 bytes, an AES-256 key and an HMAC-SHA256 key ([enc], [mac]). Version 2 accounts: one COSE key ([cose], XAES-256-GCM or
 * XChaCha20-Poly1305). A key never changes kind, so every value it opens is of the matching kind.
 */
class BwKeys private constructor(val enc: ByteArray, val mac: ByteArray, val cose: BwCoseKey?) {
    constructor(enc: ByteArray, mac: ByteArray) : this(enc, mac, null) { require(enc.size == 32 && mac.size == 32) { "key halves must be 32 bytes" } }
    val isV2 get() = cose != null
    fun bytes(): ByteArray = enc + mac
    /** Overwrites the key in memory. Called when the vault locks. */
    fun wipe() { enc.fill(0); mac.fill(0); cose?.wipe() }
    companion object {
        /** 64 bytes = an older key; longer = a padded COSE key (version 2). */
        fun of(b: ByteArray): BwKeys {
            if (b.size == 64) return BwKeys(b.copyOfRange(0, 32), b.copyOfRange(32, 64))
            if (b.size > 64) { val k = BwCose.parseKey(BwCose.unpad(b)); return BwKeys(k.key.copyOf(), ByteArray(0), k) }
            throw BwError("This key has an unexpected size (${b.size} bytes)", BwError.Kind.Unsupported)
        }
    }
}

/**
 * Bitwarden's documented client crypto, written with javax.crypto and BouncyCastle (Argon2id only). No Android types, so it runs on a plain JVM
 * and tools/EngineTest.kt checks it against values made by Python's argon2-cffi and cryptography.
 * Only EncString type 2 (AES-256-CBC + HMAC-SHA256) is read and written. Other types give a clear "unsupported" error and never garbage.
 */
object BwCrypto {
    private val rnd = SecureRandom()
    private val b64 = Base64.getEncoder()
    private val unb64 = Base64.getDecoder()

    fun b64(b: ByteArray): String = b64.encodeToString(b)
    fun unb64(s: String): ByteArray = try { unb64.decode(s.trim()) } catch (e: IllegalArgumentException) { throw BwError("A value from the server is not valid base64") }

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { m.update(it) }
        return m.doFinal()
    }

    private fun pbkdf2(secret: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        // PBEKeySpec wants chars, and Android's PBKDF2 turns them into UTF-8; the hash step uses the key bytes as "chars" of latin-1, so do it by hand.
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        var prev = u
        for (i in 2..iterations) {
            prev = mac.doFinal(prev)
            for (j in out.indices) out[j] = (out[j].toInt() xor prev[j].toInt()).toByte()
        }
        return out
    }

    /**
     * The server tells the client how to stretch the password, so a hostile or hacked server could say "1 round" (the password hash it receives is then
     * easy to crack offline) or "64 GiB" (the app freezes). Bitwarden's own clients enforce the same floor and ceiling.
     */
    fun checkKdf(k: BwKdf) {
        val ok = when (k.type) {
            0 -> k.iterations in 5000..2_000_000
            1 -> k.iterations in 2..20 && k.memoryMib in 15..1024 && k.parallelism in 1..16
            else -> throw BwError("This account uses a key setting (type ${k.type}) that Sheer does not know", BwError.Kind.Unsupported)
        }
        if (!ok) throw BwError("The server sent key settings outside Bitwarden's safe limits, so Sheer will not use them", BwError.Kind.Unsupported)
    }

    /** Master key: PBKDF2-HMAC-SHA256(password, lowercase trimmed email) or Argon2id (salt = SHA-256 of that email). */
    fun masterKey(password: String, email: String, kdf: BwKdf): ByteArray {
        checkKdf(kdf)
        val mail = email.trim().lowercase().toByteArray(Charsets.UTF_8)
        val pw = password.toByteArray(Charsets.UTF_8)
        return when (kdf.type) {
            0 -> {
                if (kdf.iterations < 1) throw BwError("The server sent a bad key setting", BwError.Kind.Unsupported)
                pbkdf2Fast(pw, mail, kdf.iterations)
            }
            1 -> {
                if (kdf.iterations < 1 || kdf.memoryMib < 1 || kdf.parallelism < 1) throw BwError("The server sent a bad key setting", BwError.Kind.Unsupported)
                val salt = MessageDigest.getInstance("SHA-256").digest(mail)
                val p = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withIterations(kdf.iterations)
                    .withMemoryAsKB(kdf.memoryMib * 1024)
                    .withParallelism(kdf.parallelism)
                    .withSalt(salt)
                    .build()
                val out = ByteArray(32)
                val g = Argon2BytesGenerator()
                g.init(p)
                g.generateBytes(pw, out)
                out
            }
            else -> throw BwError("This account uses a key setting (type ${kdf.type}) that Sheer does not know", BwError.Kind.Unsupported)
        }
    }

    /** The platform PBKDF2 is far faster than the hand loop; it takes chars, so it is used only when the secret survives a UTF-8 round trip. */
    private fun pbkdf2Fast(secret: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val text = String(secret, Charsets.UTF_8)
        if (text.toByteArray(Charsets.UTF_8).contentEquals(secret)) {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(text.toCharArray(), salt, iterations, 256)).encoded
        }
        return pbkdf2(secret, salt, iterations)
    }

    /** What is sent to the server instead of the password: base64(PBKDF2(masterKey, salt = password, 1 round)). */
    fun loginHash(masterKey: ByteArray, password: String): String =
        b64(pbkdf2(masterKey, password.toByteArray(Charsets.UTF_8), 1))

    /** HKDF-Expand-SHA256 with the master key as the pseudo-random key; info "enc" and "mac", one block each. */
    fun stretch(masterKey: ByteArray): BwKeys {
        fun expand(info: String) = hmac(masterKey, info.toByteArray(Charsets.US_ASCII), byteArrayOf(1))
        return BwKeys(expand("enc"), expand("mac"))
    }

    /** Decrypts an EncString "2.iv|ciphertext|mac" (all base64). The MAC is checked before anything is decrypted. */
    fun decrypt(encString: String, keys: BwKeys): ByteArray {
        val dot = encString.indexOf('.')
        val type = if (dot > 0) encString.substring(0, dot).toIntOrNull() else null
        if (type == null) throw BwError("A value from the server is not an encrypted string", BwError.Kind.Unsupported)
        if (type == 7) {
            if (keys.cose == null) throw BwError("A value uses Bitwarden's newer encryption but this account's key is the older kind", BwError.Kind.Unsupported)
            return BwCose.decrypt(unb64(encString.substring(dot + 1)), keys.cose)
        }
        if (type != 2) throw BwError("This account has data with an encryption type (type $type) that Sheer cannot read", BwError.Kind.Unsupported)
        if (keys.cose != null) throw BwError("A value uses the older encryption but this account's key is the newer kind", BwError.Kind.Unsupported)
        val parts = encString.substring(dot + 1).split('|')
        if (parts.size != 3) throw BwError("An encrypted value is damaged", BwError.Kind.Unsupported)
        val iv = unb64(parts[0]); val ct = unb64(parts[1]); val mac = unb64(parts[2])
        if (iv.size != 16 || ct.isEmpty() || ct.size % 16 != 0) throw BwError("An encrypted value is damaged", BwError.Kind.Unsupported)
        val want = hmac(keys.mac, iv, ct)
        if (!MessageDigest.isEqual(want, mac)) throw BwError("Wrong master password, or the data is damaged", BwError.Kind.WrongPassword)
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.enc, "AES"), IvParameterSpec(iv))
        return c.doFinal(ct)
    }

    fun decryptString(encString: String?, keys: BwKeys): String? =
        if (encString.isNullOrEmpty()) null else String(decrypt(encString, keys), Charsets.UTF_8)

    /** A string that cannot be decrypted becomes null; one bad item must not hide the whole vault. */
    fun tryDecryptString(encString: String?, keys: BwKeys): String? =
        try { decryptString(encString, keys) } catch (e: BwError) { null } catch (e: java.security.GeneralSecurityException) { null }

    fun encrypt(plain: ByteArray, keys: BwKeys, iv: ByteArray = ByteArray(16).also { rnd.nextBytes(it) }): String {
        keys.cose?.let { return "7." + BwCose.b64(BwCose.encryptText(plain, it)) }
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.enc, "AES"), IvParameterSpec(iv))
        val ct = c.doFinal(plain)
        return "2.${b64(iv)}|${b64(ct)}|${b64(hmac(keys.mac, iv, ct))}"
    }

    fun encryptString(s: String?, keys: BwKeys): String? = if (s == null) null else encrypt(s.toByteArray(Charsets.UTF_8), keys)

    /** The account's user key: the "Key" the server sends, opened with the stretched master key. */
    fun openUserKey(encKey: String, masterKey: ByteArray): BwKeys {
        val dot = encKey.indexOf('.')
        if (dot > 0 && encKey.substring(0, dot) == "0") throw BwError("This account still uses a very old key format that Sheer does not read", BwError.Kind.Unsupported)
        return BwKeys.of(decrypt(encKey, stretch(masterKey)))
    }
}
