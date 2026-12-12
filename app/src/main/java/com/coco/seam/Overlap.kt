package com.coco.seam

import android.content.ContentResolver
import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 連續截圖自動去重疊。
 *
 * 做法：在下一張圖上挑一些「有內容」而且不是固定在同一位置（狀態列、標題列、導航列）的行當錨點，
 * 到上一張圖裡找同樣的行，再往上下延伸出最長的一段相同區域。
 * 上一張保留到這段的底部，下一張從這段的下一行開始接，接縫兩邊的內容剛好連續。
 */
object Overlap {

    class Sig(val rows: Int, val samples: Int, val gray: ByteArray, val informative: BooleanArray)

    class Match(val aEnd: Int, val bEnd: Int, val length: Int, val score: Int)

    class Result(val tops: IntArray, val bottoms: IntArray, val failedSeams: List<Int>)

    fun signature(bmp: Bitmap): Sig {
        val w = bmp.width
        val h = bmp.height
        val step = max(1, w / 640)
        val s = (w + step - 1) / step
        val gray = ByteArray(h * s)
        val info = BooleanArray(h)
        val row = IntArray(w)
        val need = max(3, s / 200)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            val base = y * s
            var sum = 0
            for (k in 0 until s) {
                val p = row[k * step]
                val g = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                gray[base + k] = g.toByte()
                sum += g
            }
            val mean = sum / s
            var dev = 0
            for (k in 0 until s) if (abs((gray[base + k].toInt() and 0xFF) - mean) > 24) dev++
            info[y] = dev >= need
        }
        return Sig(h, s, gray, info)
    }

    /** 兩行看起來是不是同一行。截圖通常完全相同；JPEG 會有一點雜訊，所以留一點容許值。 */
    private fun same(a: Sig, ra: Int, b: Sig, rb: Int): Boolean {
        val s = a.samples
        val sumLimit = s * 3
        val bigLimit = max(1, s / 40)
        var sum = 0
        var big = 0
        val ia = ra * s
        val ib = rb * s
        val ga = a.gray
        val gb = b.gray
        for (k in 0 until s) {
            val d = abs((ga[ia + k].toInt() and 0xFF) - (gb[ib + k].toInt() and 0xFF))
            sum += d
            if (sum > sumLimit) return false
            if (d > 48 && ++big > bigLimit) return false
        }
        return true
    }

    fun find(a: Sig, b: Sig): Match? {
        if (a.samples != b.samples) return null
        val hA = a.rows
        val hB = b.rows
        val minH = min(hA, hB)
        val fixed = BooleanArray(minH) { same(a, it, b, it) }
        fun isFixed(r: Int) = r < minH && fixed[r]

        val anchors = ArrayList<Int>()
        var last = -100
        val limit = (hB * 0.85).toInt()
        for (r in 0 until limit) {
            if (!b.informative[r] || isFixed(r) || r - last < 4) continue
            anchors += r
            last = r
            if (anchors.size >= 48) break
        }

        var best: Match? = null
        for (rb in anchors) {
            for (p in rb + 1 until hA) {
                if (!a.informative[p] || !same(a, p, b, rb)) continue
                var up = 0
                while (p - up - 1 >= 0 && rb - up - 1 >= 0 && same(a, p - up - 1, b, rb - up - 1)) up++
                var down = 0
                while (p + down + 1 < hA && rb + down + 1 < hB && same(a, p + down + 1, b, rb + down + 1)) down++
                val len = up + down + 1
                var score = 0
                for (k in rb - up..rb + down) if (b.informative[k] && !isFixed(k)) score++
                val cur = best
                if (cur == null || score > cur.score || (score == cur.score && len > cur.length)) {
                    best = Match(p + down, rb + down, len, score)
                }
            }
            val cur = best
            if (cur != null && cur.score >= 60) break
        }
        val m = best ?: return null
        if (m.score < 6 || m.length < 16 || m.bEnd + 1 >= hB) return null
        return m
    }

    /** 只算出每張圖要裁多少，不直接改 items（交給主執行緒套用）。 */
    fun autoTrim(cr: ContentResolver, items: List<Item>, progress: (Float) -> Unit): Result {
        val n = items.size
        val tops = IntArray(n)
        val bottoms = IntArray(n)
        val failed = ArrayList<Int>()
        var prev: Sig? = null
        for (i in 0 until n) {
            val bmp = Stitcher.decodeFull(cr, items[i].uri)
            val sig = try {
                if (bmp.width == items[i].width && bmp.height == items[i].height) signature(bmp) else null
            } finally {
                bmp.recycle()
            }
            if (i > 0) {
                val pa = prev
                val m = if (pa != null && sig != null && items[i - 1].width == items[i].width) find(pa, sig) else null
                val newBottom = if (m != null) items[i - 1].height - 1 - m.aEnd else -1
                if (m != null && items[i - 1].height - tops[i - 1] - newBottom >= 1) {
                    bottoms[i - 1] = newBottom
                    tops[i] = m.bEnd + 1
                } else {
                    failed += i
                }
            }
            prev = sig
            progress((i + 1f) / n)
        }
        return Result(tops, bottoms, failed)
    }
}
