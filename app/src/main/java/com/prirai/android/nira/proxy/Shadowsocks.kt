package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val MAX_CHUNK = 0x3FFF
private const val TAG_LEN = 16
private val RANDOM = SecureRandom()

/** Shadowsocks AEAD ciphers. More (e.g. xchacha20, SS2022) belong to future work / the Xray module. */
enum class SsMethod(
    val wire: String,
    internal val keyLen: Int,
    internal val saltLen: Int,
    internal val keyAlgorithm: String,
    internal val transformations: List<String>,
) {
    AES_128_GCM("aes-128-gcm", 16, 16, "AES", listOf("AES/GCM/NoPadding")),
    AES_192_GCM("aes-192-gcm", 24, 24, "AES", listOf("AES/GCM/NoPadding")),
    AES_256_GCM("aes-256-gcm", 32, 32, "AES", listOf("AES/GCM/NoPadding")),
    CHACHA20_IETF_POLY1305(
        "chacha20-ietf-poly1305", 32, 32, "ChaCha20",
        listOf("ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding"),
    );

    internal val isGcm get() = keyAlgorithm == "AES"

    /** ChaCha20-Poly1305 is missing from the JCA on older Android versions. */
    val isAvailable: Boolean get() = transformations.any { t ->
        try { Cipher.getInstance(t); true } catch (_: GeneralSecurityException) { false }
    }

    internal fun transformation(): String =
        transformations.firstOrNull { t -> try { Cipher.getInstance(t); true } catch (_: GeneralSecurityException) { false } }
            ?: throw UnsupportedOperationException("cipher $wire is not available on this device")

    companion object {
        fun parse(name: String?): SsMethod? {
            val n = name?.trim()?.lowercase() ?: return null
            return when (n) {
                "chacha20-poly1305" -> CHACHA20_IETF_POLY1305
                else -> entries.firstOrNull { it.wire == n }
            }
        }
    }
}

internal object SsKdf {
    /** OpenSSL EVP_BytesToKey with MD5, one iteration (what every Shadowsocks implementation uses for passwords). */
    fun evpBytesToKey(password: ByteArray, keyLen: Int): ByteArray {
        val md = MessageDigest.getInstance("MD5")
        var prev = ByteArray(0)
        val out = ByteArrayOutputStream()
        while (out.size() < keyLen) {
            md.update(prev)
            md.update(password)
            prev = md.digest()
            out.write(prev)
        }
        return out.toByteArray().copyOf(keyLen)
    }

    fun hkdfSha1(masterKey: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(salt, "HmacSHA1"))
        val prk = mac.doFinal(masterKey)
        mac.init(SecretKeySpec(prk, "HmacSHA1"))
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < length) {
            mac.update(t)
            mac.update(info)
            mac.update(i.toByte())
            t = mac.doFinal()
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun subkey(method: SsMethod, masterKey: ByteArray, salt: ByteArray): ByteArray =
        hkdfSha1(masterKey, salt, "ss-subkey".toByteArray(Charsets.US_ASCII), method.keyLen)
}

/** One direction of an AEAD stream: fixed subkey, 12-byte little-endian counter nonce. */
internal class SsAead(private val method: SsMethod, subkey: ByteArray) {
    private val key = SecretKeySpec(subkey, method.keyAlgorithm)
    private val nonce = ByteArray(12)
    private val transformation = method.transformation()

    private fun cipher(mode: Int): Cipher {
        val spec: AlgorithmParameterSpec = if (method.isGcm) GCMParameterSpec(TAG_LEN * 8, nonce) else IvParameterSpec(nonce)
        return Cipher.getInstance(transformation).also { it.init(mode, key, spec) }
    }

    fun seal(data: ByteArray, off: Int, len: Int): ByteArray {
        val out = cipher(Cipher.ENCRYPT_MODE).doFinal(data, off, len)
        increment()
        return out
    }

    fun open(data: ByteArray, off: Int, len: Int): ByteArray {
        try {
            val out = cipher(Cipher.DECRYPT_MODE).doFinal(data, off, len)
            increment()
            return out
        } catch (e: GeneralSecurityException) {
            throw IOException("shadowsocks: authentication failed (wrong password or cipher?)", e)
        }
    }

    private fun increment() {
        for (i in nonce.indices) {
            nonce[i] = nonce[i].inc()
            if (nonce[i] != 0.toByte()) break
        }
    }
}

/** Writes the salt and the first chunk (target address), then length+payload chunks. */
internal class SsOutput(
    private val out: OutputStream,
    method: SsMethod,
    masterKey: ByteArray,
    firstChunk: ByteArray,
) : OutputStream() {
    private val aead: SsAead

    init {
        val salt = ByteArray(method.saltLen).also { RANDOM.nextBytes(it) }
        aead = SsAead(method, SsKdf.subkey(method, masterKey, salt))
        out.write(salt + frame(firstChunk, 0, firstChunk.size))
        out.flush()
    }

    private fun frame(b: ByteArray, off: Int, len: Int): ByteArray {
        val encLen = aead.seal(byteArrayOf((len ushr 8).toByte(), len.toByte()), 0, 2)
        return encLen + aead.seal(b, off, len)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        var left = len
        while (left > 0) {
            val n = minOf(left, MAX_CHUNK)
            out.write(frame(b, o, n))
            o += n
            left -= n
        }
    }

    override fun flush() = out.flush()
}

/** Reads the server salt lazily, then decrypts chunks. */
internal class SsInput(
    private val src: InputStream,
    private val method: SsMethod,
    private val masterKey: ByteArray,
) : InputStream() {
    private var aead: SsAead? = null
    private var buf = ByteArray(0)
    private var pos = 0
    private var eof = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (pos >= buf.size) {
            if (eof || !nextChunk()) {
                eof = true
                return -1
            }
        }
        val n = minOf(len, buf.size - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    override fun available() = buf.size - pos

    private fun nextChunk(): Boolean {
        var a = aead
        if (a == null) {
            val salt = ByteArray(method.saltLen)
            if (!readFully(salt, allowEofAtStart = true)) return false
            a = SsAead(method, SsKdf.subkey(method, masterKey, salt))
            aead = a
        }
        val encLen = ByteArray(2 + TAG_LEN)
        if (!readFully(encLen, allowEofAtStart = true)) return false
        val lenBytes = a.open(encLen, 0, encLen.size)
        val len = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
        if (len > MAX_CHUNK) throw IOException("shadowsocks: bad chunk length")
        val enc = ByteArray(len + TAG_LEN)
        readFully(enc, allowEofAtStart = false)
        buf = a.open(enc, 0, enc.size)
        pos = 0
        return true
    }

    private fun readFully(dst: ByteArray, allowEofAtStart: Boolean): Boolean {
        var got = 0
        while (got < dst.size) {
            val n = src.read(dst, got, dst.size - got)
            if (n < 0) {
                if (got == 0 && allowEofAtStart) return false
                throw EOFException("shadowsocks: truncated stream")
            }
            got += n
        }
        return true
    }
}

class ShadowsocksUpstream(private val entry: ProxyEntry) : Upstream {
    private val method = SsMethod.parse(entry.method)
        ?: throw IllegalArgumentException("unsupported Shadowsocks cipher: ${entry.method}")
    private val masterKey = SsKdf.evpBytesToKey((entry.password ?: "").toByteArray(Charsets.UTF_8), method.keyLen)

    init {
        require(method.isAvailable) { "cipher ${method.wire} is not available on this device" }
    }

    override val id get() = entry.id
    override val label get() = entry.label

    override fun connect(host: String, port: Int): Tunnel {
        val header = try {
            Target.encode(host, port)
        } catch (e: IllegalArgumentException) {
            throw UpstreamException(Kind.TARGET_FAILED, "bad target address")
        }
        val socket = openProxySocket(entry.host, entry.port, tls = false)
        return handshake(socket) {
            val out = SsOutput(socket.getOutputStream(), method, masterKey, header)
            Tunnel(SsInput(socket.getInputStream(), method, masterKey), out, socket)
        }
    }
}
