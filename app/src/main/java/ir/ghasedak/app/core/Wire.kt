package ir.ghasedak.app.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * One decoded frame.
 *
 * The payload is a window into the reader's buffer, so it stays valid only
 * until the next [Wire.receive] call. Consumers either copy it or write it out
 * straight away, which keeps a 1 MB chunk from being copied three times.
 */
class Frame(
    val type: Int,
    val header: String,
    val buffer: ByteArray,
    val offset: Int,
    val length: Int
) {
    fun bytes(): ByteArray = buffer.copyOfRange(offset, offset + length)
}

/**
 * Length-prefixed, optionally encrypted framing over a TCP stream.
 *
 * Wire format: [4 byte big-endian length][body]
 * Body (plaintext): [1 byte type][4 byte header length][header UTF-8][binary payload]
 * When a [CryptoBox] is attached the body is AES-GCM sealed, IV prefixed.
 *
 * All buffers are reused across frames; a transfer moves gigabytes through
 * here and per-frame allocation is what turns into GC stutter.
 */
class Wire(input: InputStream, output: OutputStream, private var box: CryptoBox? = null) {

    private val din = DataInputStream(BufferedInputStream(input, 256 * 1024))
    private val dout = DataOutputStream(BufferedOutputStream(output, 256 * 1024))
    private val writeLock = Any()

    private var readBuf = ByteArray(64 * 1024)
    private var bodyBuf = ByteArray(64 * 1024)
    private var sendBuf = ByteArray(64 * 1024)
    private var wireBuf = ByteArray(64 * 1024)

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
        val len = readLength() ?: return null
        if (len > MAX_FRAME) throw IOException("bad frame size: $len")
        ensureRead(len)
        din.readFully(readBuf, 0, len)
        return readBuf.copyOf(len)
    }

    private fun readLength(): Int? {
        val len = try {
            din.readInt()
        } catch (e: EOFException) {
            return null
        }
        if (len <= 0) throw IOException("bad frame size: $len")
        return len
    }

    private fun ensureRead(size: Int) {
        if (readBuf.size < size) readBuf = ByteArray(size)
    }

    private fun ensureBody(size: Int) {
        if (bodyBuf.size < size) bodyBuf = ByteArray(size)
    }

    private fun ensureSend(size: Int) {
        if (sendBuf.size < size) sendBuf = ByteArray(size)
    }

    fun send(type: Int, header: String, data: ByteArray? = null, dataOffset: Int = 0, dataLength: Int = -1) {
        val hb = header.toByteArray(StandardCharsets.UTF_8)
        val payloadLen = if (data == null) 0 else if (dataLength < 0) data.size else dataLength
        val plainLen = 5 + hb.size + payloadLen
        synchronized(writeLock) {
            ensureSend(plainLen)
            sendBuf[0] = type.toByte()
            writeInt(sendBuf, 1, hb.size)
            System.arraycopy(hb, 0, sendBuf, 5, hb.size)
            if (payloadLen > 0 && data != null) {
                System.arraycopy(data, dataOffset, sendBuf, 5 + hb.size, payloadLen)
            }
            val active = box
            if (active == null) {
                dout.writeInt(plainLen)
                dout.write(sendBuf, 0, plainLen)
            } else {
                val sealedLen = active.sealInto(sendBuf, 0, plainLen, ensureWire(plainLen + Crypto.OVERHEAD))
                dout.writeInt(sealedLen)
                dout.write(wireBuf, 0, sealedLen)
            }
            dout.flush()
        }
    }

    private fun ensureWire(size: Int): ByteArray {
        if (wireBuf.size < size) wireBuf = ByteArray(size)
        return wireBuf
    }

    private fun writeInt(buf: ByteArray, at: Int, value: Int) {
        buf[at] = (value ushr 24).toByte()
        buf[at + 1] = (value ushr 16).toByte()
        buf[at + 2] = (value ushr 8).toByte()
        buf[at + 3] = value.toByte()
    }

    private fun readInt(buf: ByteArray, at: Int): Int =
        ((buf[at].toInt() and 0xFF) shl 24) or
            ((buf[at + 1].toInt() and 0xFF) shl 16) or
            ((buf[at + 2].toInt() and 0xFF) shl 8) or
            (buf[at + 3].toInt() and 0xFF)

    fun receive(): Frame? {
        val len = readLength() ?: return null
        if (len > MAX_FRAME) throw IOException("bad frame size: $len")
        ensureRead(len)
        din.readFully(readBuf, 0, len)

        val active = box
        val body: ByteArray
        val bodyLen: Int
        if (active == null) {
            body = readBuf
            bodyLen = len
        } else {
            ensureBody(len)
            body = bodyBuf
            bodyLen = try {
                active.openInto(readBuf, 0, len, body)
            } catch (e: Exception) {
                throw IOException("frame authentication failed", e)
            }
        }
        if (bodyLen < 5) throw IOException("short frame")
        val type = body[0].toInt() and 0xFF
        val headerLen = readInt(body, 1)
        if (headerLen < 0 || headerLen > bodyLen - 5) throw IOException("bad header length")
        val header = String(body, 5, headerLen, StandardCharsets.UTF_8)
        val dataOff = 5 + headerLen
        return Frame(type, header, body, dataOff, bodyLen - dataOff)
    }

    fun close() {
        runCatching { dout.flush() }
        runCatching { din.close() }
        runCatching { dout.close() }
    }

    companion object {
        const val MAX_FRAME = 8 * 1024 * 1024

        /** 512 KiB chunks keep the AES-GCM overhead low without stalling the socket. */
        const val CHUNK_SIZE = 512 * 1024
    }
}
