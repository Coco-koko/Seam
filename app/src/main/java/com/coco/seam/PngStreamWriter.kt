package com.coco.seam

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs

/**
 * 逐行寫出 PNG。PNG 是無損格式，這裡只做 zlib 壓縮（不會動到任何像素），
 * 而且一次只拿一行在手上，所以再長的圖也不用整張放進記憶體。
 */
class PngStreamWriter(
    private val out: OutputStream,
    val width: Int,
    val height: Int,
    private val alpha: Boolean,
    level: Int = 6,
) {
    private val bpp = if (alpha) 4 else 3
    private val rowBytes: Int
    private var prev: ByteArray
    private var cur: ByteArray
    private var best: ByteArray
    private var trial: ByteArray
    private val deflater = Deflater(level)
    private val zbuf = ByteArray(64 * 1024)
    private val idat = ByteArray(1 shl 20)
    private var idatLen = 0
    private val crc = CRC32()
    private val int4 = ByteArray(4)
    var rowsWritten = 0
        private set

    init {
        require(width > 0 && height > 0) { "bad size: ${width}x$height" }
        val rb = width.toLong() * bpp
        require(rb + 1 < Int.MAX_VALUE) { "row too wide" }
        rowBytes = rb.toInt()
        prev = ByteArray(rowBytes)
        cur = ByteArray(rowBytes)
        best = ByteArray(rowBytes + 1)
        trial = ByteArray(rowBytes + 1)

        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArray(13)
        putInt(ihdr, 0, width)
        putInt(ihdr, 4, height)
        ihdr[8] = 8                                // 每通道 8 bit
        ihdr[9] = if (alpha) 6 else 2              // RGBA / RGB
        ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0   // deflate、標準濾波、不交錯
        chunk("IHDR", ihdr, ihdr.size)
        chunk("sRGB", byteArrayOf(0), 1)
    }

    /** argb[offset until offset+width] 是一行非預乘的 ARGB。 */
    fun writeRow(argb: IntArray, offset: Int) {
        check(rowsWritten < height) { "too many rows" }
        val c = cur
        var j = 0
        if (alpha) {
            for (i in 0 until width) {
                val p = argb[offset + i]
                c[j] = (p shr 16).toByte(); c[j + 1] = (p shr 8).toByte()
                c[j + 2] = p.toByte(); c[j + 3] = (p ushr 24).toByte()
                j += 4
            }
        } else {
            for (i in 0 until width) {
                val p = argb[offset + i]
                c[j] = (p shr 16).toByte(); c[j + 1] = (p shr 8).toByte(); c[j + 2] = p.toByte()
                j += 3
            }
        }

        // 五種 PNG 濾波都試一次，挑壓得最小的那種。只影響檔案大小，不影響畫質。
        var bestSum = Long.MAX_VALUE
        for (type in 0..4) {
            val sum = filter(type, trial)
            if (sum < bestSum) {
                bestSum = sum
                val t = best; best = trial; trial = t
            }
        }

        deflater.setInput(best, 0, rowBytes + 1)
        while (!deflater.needsInput()) {
            val n = deflater.deflate(zbuf, 0, zbuf.size, Deflater.NO_FLUSH)
            if (n > 0) appendIdat(zbuf, n)
        }
        val t = prev; prev = cur; cur = t
        rowsWritten++
    }

    fun finish() {
        check(rowsWritten == height) { "wrote $rowsWritten of $height rows" }
        deflater.finish()
        while (!deflater.finished()) {
            val n = deflater.deflate(zbuf)
            if (n > 0) appendIdat(zbuf, n)
        }
        flushIdat()
        chunk("IEND", ByteArray(0), 0)
        deflater.end()
        out.flush()
    }

    private fun filter(type: Int, dst: ByteArray): Long {
        dst[0] = type.toByte()
        val c = cur
        val p = prev
        val n = rowBytes
        val b = bpp
        var sum = 0L
        when (type) {
            0 -> for (i in 0 until n) {
                val v = c[i]; dst[i + 1] = v; sum += abs(v.toInt())
            }
            1 -> for (i in 0 until n) {
                val left = if (i >= b) c[i - b].toInt() and 0xFF else 0
                val v = ((c[i].toInt() and 0xFF) - left).toByte()
                dst[i + 1] = v; sum += abs(v.toInt())
            }
            2 -> for (i in 0 until n) {
                val v = ((c[i].toInt() and 0xFF) - (p[i].toInt() and 0xFF)).toByte()
                dst[i + 1] = v; sum += abs(v.toInt())
            }
            3 -> for (i in 0 until n) {
                val left = if (i >= b) c[i - b].toInt() and 0xFF else 0
                val up = p[i].toInt() and 0xFF
                val v = ((c[i].toInt() and 0xFF) - ((left + up) ushr 1)).toByte()
                dst[i + 1] = v; sum += abs(v.toInt())
            }
            else -> for (i in 0 until n) {
                val a = if (i >= b) c[i - b].toInt() and 0xFF else 0
                val up = p[i].toInt() and 0xFF
                val ul = if (i >= b) p[i - b].toInt() and 0xFF else 0
                val est = a + up - ul
                val pa = abs(est - a); val pb = abs(est - up); val pc = abs(est - ul)
                val pred = if (pa <= pb && pa <= pc) a else if (pb <= pc) up else ul
                val v = ((c[i].toInt() and 0xFF) - pred).toByte()
                dst[i + 1] = v; sum += abs(v.toInt())
            }
        }
        return sum
    }

    private fun appendIdat(src: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = minOf(len - off, idat.size - idatLen)
            System.arraycopy(src, off, idat, idatLen, n)
            idatLen += n; off += n
            if (idatLen == idat.size) flushIdat()
        }
    }

    private fun flushIdat() {
        if (idatLen == 0) return
        chunk("IDAT", idat, idatLen)
        idatLen = 0
    }

    private fun chunk(type: String, data: ByteArray, len: Int) {
        val t = type.toByteArray(Charsets.US_ASCII)
        writeInt(len)
        out.write(t)
        out.write(data, 0, len)
        crc.reset(); crc.update(t); crc.update(data, 0, len)
        writeInt(crc.value.toInt())
    }

    private fun writeInt(v: Int) {
        putInt(int4, 0, v); out.write(int4)
    }

    private fun putInt(a: ByteArray, o: Int, v: Int) {
        a[o] = (v ushr 24).toByte(); a[o + 1] = (v ushr 16).toByte()
        a[o + 2] = (v ushr 8).toByte(); a[o + 3] = v.toByte()
    }
}
