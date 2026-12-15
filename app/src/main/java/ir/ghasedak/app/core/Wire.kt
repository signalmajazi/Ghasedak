package ir.ghasedak.app.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

class Frame(val type: Int, val header: String, val data: ByteArray)

/**
 * Length-prefixed, optionally encrypted framing over a TCP stream.
 *
 * Wire format: [4 byte big-endian length][body]
 * Body (plaintext): [1 byte type][4 byte header length][header UTF-8][binary payload]
 * When a [CryptoBox] is attached the body is AES-GCM sealed, IV prefixed.
 */
class Wire(input: InputStream, output: OutputStream, private var box: CryptoBox? = null) {

    private val din = DataInputStream(BufferedInputStream(input, 512 * 1024))
    private val dout = DataOutputStream(BufferedOutputStream(output, 512 * 1024))
    private val writeLock = Any()

    fun setBox(newBox: CryptoBox) {
        box = newBox
    }

    fun writeRaw(payload: ByteArray) {
        synchronized(writeLock) {
            dout.writeInt(payload.size)
            dout.write(payload)
            dout.flush()
        }
    }

    fun readRaw(): ByteArray? {
        val len = try {
            din.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (len <= 0 || len > MAX_FRAME) throw IOException("bad frame size: $len")
        val buf = ByteArray(len)
        din.readFully(buf)
        return buf
    }

    fun send(type: Int, header: String, data: ByteArray? = null) {
        val hb = header.toByteArray(StandardCharsets.UTF_8)
        val plain = ByteArrayOutputStream(9 + hb.size + (data?.size ?: 0))
        val os = DataOutputStream(plain)
        os.writeByte(type)
        os.writeInt(hb.size)
        os.write(hb)
        if (data != null && data.isNotEmpty()) os.write(data)
        os.flush()
        val body = plain.toByteArray()
        val sealed = box?.seal(body) ?: body
        writeRaw(sealed)
    }

    fun receive(): Frame? {
        val raw = readRaw() ?: return null
        val body = try {
            box?.open(raw) ?: raw
        } catch (e: Exception) {
            throw IOException("frame authentication failed", e)
        }
        if (body.size < 5) throw IOException("short frame")
        val stream = DataInputStream(ByteArrayInputStream(body))
        val type = stream.readUnsignedByte()
        val headerLen = stream.readInt()
        if (headerLen < 0 || headerLen > body.size - 5) throw IOException("bad header length")
        val hb = ByteArray(headerLen)
        stream.readFully(hb)
        val rest = ByteArray(body.size - 5 - headerLen)
        if (rest.isNotEmpty()) stream.readFully(rest)
        return Frame(type, String(hb, StandardCharsets.UTF_8), rest)
    }

    fun close() {
        runCatching { dout.flush() }
        runCatching { din.close() }
        runCatching { dout.close() }
    }

    companion object {
        const val MAX_FRAME = 8 * 1024 * 1024
        const val CHUNK_SIZE = 1024 * 1024
    }
}
