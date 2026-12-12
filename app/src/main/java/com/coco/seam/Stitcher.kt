package com.coco.seam

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Direction { VERTICAL, HORIZONTAL }

/** 豎拼時是「寬度」怎麼對齊，橫拼時是「高度」。 */
enum class Fit { LARGEST, ORIGINAL, SMALLEST }

data class Options(
    var direction: Direction = Direction.VERTICAL,
    var fit: Fit = Fit.LARGEST,
    var gap: Int = 0,
    var background: Int = Color.WHITE,
)

/** 一張來源圖。width/height 是轉正（EXIF）之後的原圖尺寸；preview 只拿來顯示。 */
class Item(val uri: Uri, val width: Int, val height: Int, val preview: Bitmap) {
    val sx = preview.width.toFloat() / width
    val sy = preview.height.toFloat() / height
    var cropTop = 0
    var cropBottom = 0
    var cropLeft = 0
    var cropRight = 0

    fun src(dir: Direction): Rect =
        if (dir == Direction.VERTICAL) Rect(0, cropTop, width, height - cropBottom)
        else Rect(cropLeft, 0, width - cropRight, height)
}

class Placement(val index: Int, val src: Rect, val dst: Rect)

class StitchLayout(val width: Int, val height: Int, val placements: List<Placement>) {
    companion object {
        val EMPTY = StitchLayout(0, 0, emptyList())
    }
}

class ExportResult(val uri: Uri, val name: String, val width: Int, val height: Int, val bytes: Long)

object Stitcher {
    private const val BAND = 32

    fun layout(items: List<Item>, o: Options): StitchLayout {
        if (items.isEmpty()) return StitchLayout.EMPTY
        val vertical = o.direction == Direction.VERTICAL
        val srcs = items.map { it.src(o.direction) }
        val cross = srcs.map { if (vertical) it.width() else it.height() }
        val target = if (o.fit == Fit.SMALLEST) cross.min() else cross.max()
        val list = ArrayList<Placement>(items.size)
        var pos = 0
        srcs.forEachIndexed { i, s ->
            val along = if (vertical) s.height() else s.width()
            val dCross: Int
            val dAlong: Int
            val off: Int
            if (o.fit == Fit.ORIGINAL || cross[i] == target) {
                dCross = cross[i]; dAlong = along; off = (target - cross[i]) / 2
            } else {
                dCross = target
                dAlong = max(1, (along.toDouble() * target / cross[i]).roundToInt())
                off = 0
            }
            val dst = if (vertical) Rect(off, pos, off + dCross, pos + dAlong)
            else Rect(pos, off, pos + dAlong, off + dCross)
            list += Placement(i, s, dst)
            pos += dAlong + o.gap
        }
        val total = pos - o.gap
        return if (vertical) StitchLayout(target, total, list) else StitchLayout(total, target, list)
    }

    /** 讀尺寸和一張縮小的預覽圖。 */
    fun probe(cr: ContentResolver, uri: Uri): Item {
        var rw = 0
        var rh = 0
        var n = 1
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { d, info, _ ->
            rw = info.size.width
            rh = info.size.height
            n = sampleFor(rw, rh)
            d.setTargetSampleSize(n)
        }
        // ImageDecoder 會依 EXIF 把照片轉正；用預覽的形狀判斷原圖轉正後是哪個方向
        val asIs = abs(bmp.width * n - rw) + abs(bmp.height * n - rh)
        val swapped = abs(bmp.width * n - rh) + abs(bmp.height * n - rw)
        return if (swapped < asIs) Item(uri, rh, rw, bmp) else Item(uri, rw, rh, bmp)
    }

    /**
     * 原尺寸解碼，不縮小、不重新壓縮。
     * unpremultiplied = true 時半透明像素不會先乘上透明度再除回來，顏色一點誤差都沒有；
     * 但這種點陣圖不能拿去縮放繪製，所以只在原樣輸出時用。
     */
    fun decodeFull(cr: ContentResolver, uri: Uri, unpremultiplied: Boolean = false): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (unpremultiplied) d.isUnpremultipliedRequired = true
        }

    private fun sampleFor(w: Int, h: Int): Int {
        var n = 1
        while ((w / n).toLong() * (h / n) > 2_500_000L || w / n > 1440 || h / n > 8192) n++
        return n
    }

    fun export(ctx: Context, items: List<Item>, o: Options, progress: (Float) -> Unit): ExportResult {
        val lay = layout(items, o)
        require(lay.placements.isNotEmpty()) { ctx.getString(R.string.no_images) }
        val alphaOut = Color.alpha(o.background) < 255
        val bg = if (alphaOut) 0 else (o.background or 0xFF000000.toInt())
        val name = "Seam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".png"
        val cr = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Seam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IllegalStateException(ctx.getString(R.string.err_create_file))
        var bytes = 0L
        try {
            val raw = cr.openOutputStream(uri) ?: throw IllegalStateException(ctx.getString(R.string.err_write_file))
            raw.use {
                val counting = CountingStream(it)
                val out = BufferedOutputStream(counting, 1 shl 20)
                val png = PngStreamWriter(out, lay.width, lay.height, alphaOut)
                if (o.direction == Direction.VERTICAL) writeVertical(cr, items, lay, png, bg, alphaOut, progress)
                else writeHorizontal(cr, items, lay, png, bg, alphaOut, progress)
                png.finish()
                out.flush()
                bytes = counting.count
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(uri, values, null, null)
        } catch (t: Throwable) {
            try { cr.delete(uri, null, null) } catch (_: Throwable) {}
            throw t
        }
        return ExportResult(uri, name, lay.width, lay.height, bytes)
    }

    private class Part(val bmp: Bitmap, val x0: Int, val y0: Int)

    /** 把一張圖準備成最終要貼上去的樣子。不用縮放時直接用原圖像素，一點都不動。 */
    private fun renderPart(cr: ContentResolver, item: Item, p: Placement): Part {
        val dw = p.dst.width()
        val dh = p.dst.height()
        val src = Rect(p.src)
        if (src.width() == dw && src.height() == dh) {
            val raw = decodeFull(cr, item.uri, unpremultiplied = true)
            if (raw.width == item.width && raw.height == item.height) return Part(raw, src.left, src.top)
            raw.recycle()
        }
        val full = decodeFull(cr, item.uri)
        val exact = full.width == item.width && full.height == item.height
        if (!exact) {
            val fx = full.width.toFloat() / item.width
            val fy = full.height.toFloat() / item.height
            src.set((src.left * fx).roundToInt(), (src.top * fy).roundToInt(),
                (src.right * fx).roundToInt(), (src.bottom * fy).roundToInt())
            src.intersect(0, 0, full.width, full.height)
        }
        // 縮小超過一半時先一半一半地縮，避免直接大比例縮出鋸齒
        var cur = full
        var curSrc = src
        while (curSrc.width() / 2 >= dw && curSrc.height() / 2 >= dh && curSrc.width() >= 4 && curSrc.height() >= 4) {
            val half = Bitmap.createBitmap(curSrc.width() / 2, curSrc.height() / 2, Bitmap.Config.ARGB_8888)
            Canvas(half).drawBitmap(cur, curSrc, Rect(0, 0, half.width, half.height), Paint(Paint.FILTER_BITMAP_FLAG))
            cur.recycle()
            cur = half
            curSrc = Rect(0, 0, half.width, half.height)
        }
        val out = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(cur, curSrc, Rect(0, 0, dw, dh), Paint(Paint.FILTER_BITMAP_FLAG))
        cur.recycle()
        return Part(out, 0, 0)
    }

    private fun writeVertical(
        cr: ContentResolver, items: List<Item>, lay: StitchLayout, png: PngStreamWriter,
        bg: Int, alphaOut: Boolean, progress: (Float) -> Unit,
    ) {
        val w = lay.width
        val buf = IntArray(w * BAND)
        val tick = Ticker(progress)
        var y = 0
        fun bgRowsUntil(end: Int) {
            Arrays.fill(buf, 0, w, bg)
            while (y < end) { png.writeRow(buf, 0); y++; tick.set(y.toFloat() / lay.height) }
        }
        for (p in lay.placements) {
            bgRowsUntil(p.dst.top)
            val part = renderPart(cr, items[p.index], p)
            try {
                val dw = p.dst.width()
                val dh = p.dst.height()
                var r = 0
                while (r < dh) {
                    val n = min(BAND, dh - r)
                    if (dw < w) Arrays.fill(buf, 0, w * n, bg)
                    part.bmp.getPixels(buf, p.dst.left, w, part.x0, part.y0 + r, dw, n)
                    if (!alphaOut) flatten(buf, w * n, bg)
                    for (i in 0 until n) png.writeRow(buf, i * w)
                    r += n; y += n
                    tick.set(y.toFloat() / lay.height)
                }
            } finally {
                part.bmp.recycle()
            }
        }
        bgRowsUntil(lay.height)
    }

    private fun writeHorizontal(
        cr: ContentResolver, items: List<Item>, lay: StitchLayout, png: PngStreamWriter,
        bg: Int, alphaOut: Boolean, progress: (Float) -> Unit,
    ) {
        val w = lay.width
        val h = lay.height
        val tick = Ticker(progress)
        val parts = ArrayList<Part>(lay.placements.size)
        try {
            lay.placements.forEachIndexed { k, p ->
                parts += renderPart(cr, items[p.index], p)
                tick.set(0.3f * (k + 1) / lay.placements.size)
            }
            val buf = IntArray(w * BAND)
            var y = 0
            while (y < h) {
                val n = min(BAND, h - y)
                Arrays.fill(buf, 0, w * n, bg)
                lay.placements.forEachIndexed { k, p ->
                    val r0 = max(y, p.dst.top)
                    val r1 = min(y + n, p.dst.bottom)
                    if (r0 < r1) {
                        val part = parts[k]
                        part.bmp.getPixels(buf, (r0 - y) * w + p.dst.left, w,
                            part.x0, part.y0 + (r0 - p.dst.top), p.dst.width(), r1 - r0)
                    }
                }
                if (!alphaOut) flatten(buf, w * n, bg)
                for (i in 0 until n) png.writeRow(buf, i * w)
                y += n
                tick.set(0.3f + 0.7f * y / h)
            }
        } finally {
            parts.forEach { it.bmp.recycle() }
        }
    }

    /** 底色不透明時，把半透明像素疊到底色上。完全不透明的像素原樣保留。 */
    private fun flatten(buf: IntArray, len: Int, bg: Int) {
        val br = (bg shr 16) and 0xFF
        val bgg = (bg shr 8) and 0xFF
        val bb = bg and 0xFF
        for (i in 0 until len) {
            val p = buf[i]
            val a = p ushr 24
            if (a == 255) continue
            if (a == 0) { buf[i] = bg; continue }
            val ia = 255 - a
            val r = (((p shr 16) and 0xFF) * a + br * ia + 127) / 255
            val g = (((p shr 8) and 0xFF) * a + bgg * ia + 127) / 255
            val b = ((p and 0xFF) * a + bb * ia + 127) / 255
            buf[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private class Ticker(private val cb: (Float) -> Unit) {
        private var last = -1
        fun set(f: Float) {
            val pct = (f * 100).toInt().coerceIn(0, 100)
            if (pct != last) { last = pct; cb(pct / 100f) }
        }
    }

    private class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }
}
