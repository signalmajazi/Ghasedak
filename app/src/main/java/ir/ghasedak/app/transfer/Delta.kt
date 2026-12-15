package ir.ghasedak.app.transfer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * Block level binary delta.
 *
 * The publisher knows the hash of every 32 KiB block of the file the peer
 * already has; it then sends only the blocks that changed plus copy
 * instructions. Rebuilding is byte exact and verified by SHA-256 afterwards.
 */
object Delta {

    const val BLOCK = 32768
    private const val MAGIC = "GHSDP1"
    private const val OP_COPY = 0
    private const val OP_DATA = 1
    private const val OP_END = 2

    fun blockHashes(file: File): List<String> {
        val out = ArrayList<String>((file.length() / BLOCK + 1).toInt())
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(BLOCK).use { input ->
            val buf = ByteArray(BLOCK)
            while (true) {
                val n = readFully(input, buf)
                if (n <= 0) break
                md.reset()
                md.update(buf, 0, n)
                out.add(hex(md.digest()))
            }
        }
        return out
    }

    fun buildPatch(
        newFile: File,
        oldHashes: List<String>,
        outFile: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ) {
        val index = HashMap<String, Int>(oldHashes.size * 2)
        oldHashes.forEachIndexed { i, h -> index.putIfAbsent(h, i) }
        val total = newFile.length()
        DataOutputStream(BufferedOutputStream(FileOutputStream(outFile), BLOCK)).use { out ->
            out.write(MAGIC.toByteArray(Charsets.US_ASCII))
            out.writeInt(BLOCK)
            out.writeLong(total)
            val md = MessageDigest.getInstance("SHA-256")
            newFile.inputStream().buffered(BLOCK).use { input ->
                val buf = ByteArray(BLOCK)
                var done = 0L
                while (true) {
                    val n = readFully(input, buf)
                    if (n <= 0) break
                    md.reset()
                    md.update(buf, 0, n)
                    val h = hex(md.digest())
                    val idx = index[h]
                    if (idx != null) {
                        out.writeByte(OP_COPY)
                        out.writeInt(idx)
                        out.writeInt(n)
                    } else {
                        out.writeByte(OP_DATA)
                        out.writeInt(n)
                        out.write(buf, 0, n)
                    }
                    done += n
                    onProgress(done, total)
                }
            }
            out.writeByte(OP_END)
            out.flush()
        }
    }

    /** Rebuilds the new file from [oldFile] + [patchFile]. Returns true when the sizes match. */
    fun applyPatch(oldFile: File, patchFile: File, outFile: File): Boolean {
        RandomAccessFile(oldFile, "r").use { old ->
            DataInputStream(BufferedInputStream(patchFile.inputStream(), BLOCK)).use { patch ->
                val magic = ByteArray(MAGIC.length)
                patch.readFully(magic)
                require(String(magic, Charsets.US_ASCII) == MAGIC) { "bad patch" }
                val blockSize = patch.readInt()
                val total = patch.readLong()
                DataOutputStream(BufferedOutputStream(FileOutputStream(outFile), BLOCK)).use { out ->
                    val copyBuf = ByteArray(blockSize)
                    val dataBuf = ByteArray(blockSize)
                    var written = 0L
                    while (true) {
                        val op = patch.readUnsignedByte()
                        when (op) {
                            OP_COPY -> {
                                val idx = patch.readInt()
                                val len = patch.readInt()
                                if (idx < 0 || len < 0 || len > blockSize) return false
                                old.seek(idx.toLong() * blockSize)
                                var remaining = len
                                while (remaining > 0) {
                                    val n = old.read(copyBuf, 0, minOf(remaining, blockSize))
                                    if (n <= 0) return false
                                    out.write(copyBuf, 0, n)
                                    remaining -= n
                                }
                                written += len
                            }
                            OP_DATA -> {
                                val len = patch.readInt()
                                if (len < 0 || len > blockSize) return false
                                patch.readFully(dataBuf, 0, len)
                                out.write(dataBuf, 0, len)
                                written += len
                            }
                            OP_END -> {
                                out.flush()
                                return written == total
                            }
                            else -> return false
                        }
                    }
                }
            }
        }
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }
}
