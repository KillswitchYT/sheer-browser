package com.killswitch.sheer

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A COSE symmetric key as Bitwarden's version 2 accounts use it. [alg] is Bitwarden's private-use algorithm number. */
class BwCoseKey(val alg: Long, val key: ByteArray, val kid: ByteArray?) {
    fun wipe() { key.fill(0) }
}

/** The small part of CBOR (RFC 8949) that COSE messages and keys need: definite lengths, ints, byte and text strings, arrays, maps. */
object BwCbor {
    private fun damaged() = BwError("A value from the server is damaged (bad CBOR)", BwError.Kind.Unsupported)

    private class Reader(val b: ByteArray) {
        var pos = 0
        private fun need(n: Int) { if (n < 0 || n > b.size - pos) throw damaged() }
        private fun arg(ai: Int): Long = when {
            ai < 24 -> ai.toLong()
            ai == 24 -> { need(1); (b[pos++].toLong() and 0xff) }
            ai == 25 -> { need(2); var v = 0L; repeat(2) { v = (v shl 8) or (b[pos++].toLong() and 0xff) }; v }
            ai == 26 -> { need(4); var v = 0L; repeat(4) { v = (v shl 8) or (b[pos++].toLong() and 0xff) }; v }
            ai == 27 -> { need(8); var v = 0L; repeat(8) { v = (v shl 8) or (b[pos++].toLong() and 0xff) }; if (v < 0) throw damaged(); v }
            else -> throw damaged() // reserved, or an endless item: never produced by the Bitwarden clients
        }
        private fun bytes(n: Long): ByteArray {
            if (n < 0 || n > (b.size - pos).toLong()) throw damaged()
            val r = b.copyOfRange(pos, pos + n.toInt()); pos += n.toInt(); return r
        }
        fun item(depth: Int): Any? {
            if (depth > 12) throw damaged()
            need(1)
            val ib = b[pos++].toInt() and 0xff
            val major = ib shr 5; val ai = ib and 31
            return when (major) {
                0 -> arg(ai)
                1 -> -1L - arg(ai)
                2 -> bytes(arg(ai))
                3 -> String(bytes(arg(ai)), Charsets.UTF_8)
                4 -> { val n = arg(ai); if (n > (b.size - pos).toLong()) throw damaged(); val l = ArrayList<Any?>(); for (i in 0 until n.toInt()) l.add(item(depth + 1)); l }
                5 -> { val n = arg(ai); if (n > (b.size - pos).toLong()) throw damaged(); val m = LinkedHashMap<Any?, Any?>(); for (i in 0 until n.toInt()) { val k = item(depth + 1); m[k] = item(depth + 1) }; m }
                6 -> { arg(ai); item(depth + 1) } // a tag: the value inside is what counts
                else -> when (ai) { 20 -> false; 21 -> true; 22, 23 -> null; else -> throw damaged() }
            }
        }
    }

    /** Reads exactly one CBOR item (the whole input). Numbers come back as Long, maps as LinkedHashMap with Long or String keys. */
    fun parse(b: ByteArray): Any? {
        val r = Reader(b)
        val v = r.item(0)
        if (r.pos != b.size) throw damaged()
        return v
    }

    private fun head(o: ByteArrayOutputStream, major: Int, n: Long) {
        val m = major shl 5
        when {
            n < 24 -> o.write(m or n.toInt())
            n < 256 -> { o.write(m or 24); o.write(n.toInt()) }
            n < 65536 -> { o.write(m or 25); o.write((n shr 8).toInt()); o.write(n.toInt() and 0xff) }
            else -> { o.write(m or 26); for (s in intArrayOf(24, 16, 8, 0)) o.write(((n shr s) and 0xff).toInt()) }
        }
    }
    fun int(o: ByteArrayOutputStream, v: Long) { if (v >= 0) head(o, 0, v) else head(o, 1, -1L - v) }
    fun bstr(o: ByteArrayOutputStream, b: ByteArray) { head(o, 2, b.size.toLong()); o.write(b) }
    fun tstr(o: ByteArrayOutputStream, s: String) { val b = s.toByteArray(Charsets.UTF_8); head(o, 3, b.size.toLong()); o.write(b) }
    fun array(o: ByteArrayOutputStream, n: Int) = head(o, 4, n.toLong())
    fun map(o: ByteArrayOutputStream, n: Int) = head(o, 5, n.toLong())
}

/**
 * Bitwarden's "version 2" encryption: values are COSE_Encrypt0 messages (EncString type 7) and keys are COSE keys. New accounts use XAES-256-GCM;
 * older version 2 accounts XChaCha20-Poly1305. Text is padded to a multiple of 32 bytes before it is encrypted. Written from Bitwarden's public SDK
 * source and the C2SP XAES-256-GCM specification, and tested against their published test values (tools/BwTest.kt).
 */
object BwCose {
    const val XCHACHA20_POLY1305 = -70000L
    const val XAES_256_GCM = -70010L
    const val AES_256_CBC_HMAC_AEAD = -70011L
    const val UTF8_PADDED = "application/x.bitwarden.utf8-padded"
    const val LEGACY_KEY = "application/x.bitwarden.legacy-key"
    private val rnd = SecureRandom()

    private fun damaged() = BwError("A value from the server is damaged (bad COSE message)", BwError.Kind.Unsupported)

    // ---- padding (PKCS7-like: the last N bytes all have the value N) ----

    fun pad(b: ByteArray, minLength: Int): ByteArray {
        val n = maxOf(minLength - b.size, 1)
        if (n > 255) throw BwError("A value is too long to pad", BwError.Kind.Unsupported)
        return b + ByteArray(n) { n.toByte() }
    }

    fun unpad(b: ByteArray): ByteArray {
        if (b.isEmpty()) throw damaged()
        val n = b[b.size - 1].toInt() and 0xff
        if (n == 0 || n > b.size) throw damaged()
        for (i in b.size - n until b.size) if ((b[i].toInt() and 0xff) != n) throw damaged()
        return b.copyOfRange(0, b.size - n)
    }

    // ---- keys ----

    @Suppress("UNCHECKED_CAST")
    fun parseKey(bytes: ByteArray): BwCoseKey {
        val m = BwCbor.parse(bytes) as? Map<Any?, Any?> ?: throw BwError("An account key is damaged", BwError.Kind.Unsupported)
        if (m[1L] != 4L) throw BwError("An account key is not a symmetric key", BwError.Kind.Unsupported)
        val alg = m[3L] as? Long ?: throw BwError("An account key has no algorithm", BwError.Kind.Unsupported)
        val k = m[-1L] as? ByteArray ?: throw BwError("An account key has no key data", BwError.Kind.Unsupported)
        if (alg != XAES_256_GCM && alg != XCHACHA20_POLY1305) throw BwError("This account uses an encryption algorithm ($alg) that Sheer cannot read yet", BwError.Kind.Unsupported)
        if (k.size != 32) throw BwError("An account key has the wrong size", BwError.Kind.Unsupported)
        return BwCoseKey(alg, k, m[2L] as? ByteArray)
    }

    /** Test and tooling helper: the COSE key bytes, padded the way Bitwarden stores them (to at least 65 bytes). */
    fun encodeKey(k: BwCoseKey): ByteArray {
        val o = ByteArrayOutputStream()
        BwCbor.map(o, 5)
        BwCbor.int(o, 1); BwCbor.int(o, 4)
        BwCbor.int(o, 2); BwCbor.bstr(o, k.kid ?: ByteArray(16))
        BwCbor.int(o, 3); BwCbor.int(o, k.alg)
        BwCbor.int(o, 4); BwCbor.array(o, 4); for (op in 3..6) BwCbor.int(o, op.toLong())
        BwCbor.int(o, -1); BwCbor.bstr(o, k.key)
        return pad(o.toByteArray(), 65)
    }

    // ---- primitives ----

    private fun aesBlock(key: ByteArray, block: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/ECB/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return c.doFinal(block)
    }

    /** XAES-256-GCM (C2SP spec): a 24 byte nonce is turned into a one-off AES key plus a 12 byte GCM nonce, using a CMAC style subkey. */
    private fun xaesDerive(k: ByteArray, nonce: ByteArray): Pair<ByteArray, ByteArray> {
        if (k.size != 32 || nonce.size != 24) throw BwError("XAES-256-GCM needs a 32 byte key and a 24 byte nonce", BwError.Kind.Unsupported)
        val l = aesBlock(k, ByteArray(16))
        val k1 = ByteArray(16)
        var carry = 0
        for (i in 15 downTo 0) { val v = l[i].toInt() and 0xff; k1[i] = (((v shl 1) or carry) and 0xff).toByte(); carry = v shr 7 }
        if ((l[0].toInt() and 0x80) != 0) k1[15] = (k1[15].toInt() xor 0x87).toByte()
        fun m(n: Int): ByteArray {
            val x = ByteArray(16)
            x[1] = n.toByte(); x[2] = 0x58
            System.arraycopy(nonce, 0, x, 4, 12)
            for (i in 0 until 16) x[i] = (x[i].toInt() xor k1[i].toInt()).toByte()
            return x
        }
        return (aesBlock(k, m(1)) + aesBlock(k, m(2))) to nonce.copyOfRange(12, 24)
    }

    fun xaesSeal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val (kx, n12) = xaesDerive(key, nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kx, "AES"), GCMParameterSpec(128, n12))
        c.updateAAD(aad)
        return c.doFinal(plain)
    }

    fun xaesOpen(key: ByteArray, nonce: ByteArray, boxed: ByteArray, aad: ByteArray): ByteArray {
        val (kx, n12) = xaesDerive(key, nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(kx, "AES"), GCMParameterSpec(128, n12))
        c.updateAAD(aad)
        return c.doFinal(boxed)
    }

    private fun rotl(v: Int, n: Int) = (v shl n) or (v ushr (32 - n))
    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
    private fun quarter(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 7)
    }

    /** HChaCha20: the step that turns XChaCha20's 24 byte nonce into a subkey. */
    private fun hchacha20(key: ByteArray, n16: ByteArray): ByteArray {
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = le32(key, i * 4)
        for (i in 0 until 4) s[12 + i] = le32(n16, i * 4)
        repeat(10) {
            quarter(s, 0, 4, 8, 12); quarter(s, 1, 5, 9, 13); quarter(s, 2, 6, 10, 14); quarter(s, 3, 7, 11, 15)
            quarter(s, 0, 5, 10, 15); quarter(s, 1, 6, 11, 12); quarter(s, 2, 7, 8, 13); quarter(s, 3, 4, 9, 14)
        }
        val out = ByteArray(32)
        val words = intArrayOf(s[0], s[1], s[2], s[3], s[12], s[13], s[14], s[15])
        for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (words[i] ushr (8 * j)).toByte()
        return out
    }

    private fun xchacha(encrypt: Boolean, key: ByteArray, nonce: ByteArray, data: ByteArray, aad: ByteArray): ByteArray {
        if (key.size != 32 || nonce.size != 24) throw BwError("XChaCha20-Poly1305 needs a 32 byte key and a 24 byte nonce", BwError.Kind.Unsupported)
        val sub = hchacha20(key, nonce.copyOfRange(0, 16))
        val n12 = ByteArray(12); System.arraycopy(nonce, 16, n12, 4, 8)
        val c = ChaCha20Poly1305()
        c.init(encrypt, AEADParameters(KeyParameter(sub), 128, n12, aad))
        val out = ByteArray(c.getOutputSize(data.size))
        var n = c.processBytes(data, 0, data.size, out, 0)
        n += c.doFinal(out, n)
        return out.copyOf(n)
    }
    fun xchachaSeal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray) = xchacha(true, key, nonce, plain, aad)
    fun xchachaOpen(key: ByteArray, nonce: ByteArray, boxed: ByteArray, aad: ByteArray) = xchacha(false, key, nonce, boxed, aad)

    // ---- COSE_Encrypt0 ----

    /** The data the cipher also authenticates: ["Encrypt0", protected header bytes, external data (empty)]. */
    private fun aadFor(protectedBytes: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        BwCbor.array(o, 3); BwCbor.tstr(o, "Encrypt0"); BwCbor.bstr(o, protectedBytes); BwCbor.bstr(o, ByteArray(0))
        return o.toByteArray()
    }

    /** Opens a COSE_Encrypt0 message with a version 2 key. Wrong key, changed data and wrong algorithm all end as a [BwError]. */
    @Suppress("UNCHECKED_CAST")
    fun decrypt(message: ByteArray, key: BwCoseKey): ByteArray {
        val top = BwCbor.parse(message) as? List<Any?> ?: throw damaged()
        if (top.size != 3) throw damaged()
        val prot = top[0] as? ByteArray ?: throw damaged()
        val unprot = top[1] as? Map<Any?, Any?> ?: throw damaged()
        val ct = top[2] as? ByteArray ?: throw damaged()
        val ph = if (prot.isEmpty()) emptyMap() else BwCbor.parse(prot) as? Map<Any?, Any?> ?: throw damaged()
        val alg = ph[1L] as? Long ?: throw damaged()
        if (alg != key.alg) {
            if (alg == AES_256_CBC_HMAC_AEAD) throw BwError("This account uses an encryption algorithm Sheer cannot read yet", BwError.Kind.Unsupported)
            throw BwError("A value was encrypted with a different kind of key", BwError.Kind.Unsupported)
        }
        val kid = ph[4L] as? ByteArray ?: unprot[4L] as? ByteArray
        if (kid != null && key.kid != null && !kid.contentEquals(key.kid)) throw BwError("A value was encrypted with a different key than the one that opened it", BwError.Kind.Unsupported)
        val iv = unprot[5L] as? ByteArray ?: ph[5L] as? ByteArray ?: throw damaged()
        val aad = aadFor(prot)
        val plain = try {
            when (alg) {
                XAES_256_GCM -> xaesOpen(key.key, iv, ct, aad)
                XCHACHA20_POLY1305 -> xchachaOpen(key.key, iv, ct, aad)
                else -> throw BwError("This account uses an encryption algorithm ($alg) that Sheer cannot read yet", BwError.Kind.Unsupported)
            }
        } catch (e: GeneralSecurityException) { throw BwError("Wrong master password, or the data is damaged", BwError.Kind.WrongPassword)
        } catch (e: InvalidCipherTextException) { throw BwError("Wrong master password, or the data is damaged", BwError.Kind.WrongPassword) }
        return if (ph[3L] == UTF8_PADDED) unpad(plain) else plain
    }

    /** Encrypts text as a COSE_Encrypt0 message, padded to a multiple of 32 bytes like Bitwarden's own apps do. */
    fun encryptText(plain: ByteArray, key: BwCoseKey, nonce: ByteArray = ByteArray(24).also { rnd.nextBytes(it) }): ByteArray {
        val padded = pad(plain, 32 * (1 + plain.size / 32))
        val ph = ByteArrayOutputStream()
        BwCbor.map(ph, if (key.kid != null) 3 else 2)
        BwCbor.int(ph, 1); BwCbor.int(ph, key.alg)
        BwCbor.int(ph, 3); BwCbor.tstr(ph, UTF8_PADDED)
        if (key.kid != null) { BwCbor.int(ph, 4); BwCbor.bstr(ph, key.kid) }
        val prot = ph.toByteArray()
        val aad = aadFor(prot)
        val ct = when (key.alg) {
            XAES_256_GCM -> xaesSeal(key.key, nonce, padded, aad)
            XCHACHA20_POLY1305 -> xchachaSeal(key.key, nonce, padded, aad)
            else -> throw BwError("This account's encryption algorithm cannot be written by Sheer", BwError.Kind.Unsupported)
        }
        val o = ByteArrayOutputStream()
        BwCbor.array(o, 3); BwCbor.bstr(o, prot)
        BwCbor.map(o, 1); BwCbor.int(o, 5); BwCbor.bstr(o, nonce)
        BwCbor.bstr(o, ct)
        return o.toByteArray()
    }

    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
}
