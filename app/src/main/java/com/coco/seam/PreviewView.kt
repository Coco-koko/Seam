package com.coco.seam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** 拼好的樣子。可以拖、可以雙指放大看接縫、點一下選那張圖。 */
class PreviewView(ctx: Context) : View(ctx) {
    private var items: List<Item> = emptyList()
    private var lay: StitchLayout = StitchLayout.EMPTY
    private var dir = Direction.VERTICAL
    private var bgColor = Color.WHITE

    var selected = -1
        set(v) { field = v; invalidate() }
    var onTap: ((Int) -> Unit)? = null
    var accent = 0xFF2E63E6.toInt()
    var onAccent = Color.WHITE
    var shadowColor = 0x260F1A2E
    var veil = 0xA0E7EBF1.toInt()
    var tickColor = 0xFFA3AAB6.toInt()

    private var scale = 1f
    private var tx = 0f
    private var ty = 0f
    private var needFit = true
    private val density = resources.displayMetrics.density
    private val pad = 22 * density

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11.5f * density
        isFakeBoldText = true
    }
    private val badgeRect = RectF()
    private val checker = Paint().apply {
        val cell = (8 * density).toInt().coerceAtLeast(4)
        val b = Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFFFFFFFF.toInt())
        val p = Paint().apply { color = 0xFFDDDDDD.toInt() }
        c.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), p)
        c.drawRect(cell.toFloat(), cell.toFloat(), cell * 2f, cell * 2f, p)
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val dst = RectF()
    private val src = Rect()
    private val scroller = OverScroller(ctx)

    fun setContent(items: List<Item>, lay: StitchLayout, dir: Direction, bg: Int, refit: Boolean) {
        if (dir != this.dir || refit) needFit = true
        this.items = items
        this.lay = lay
        this.dir = dir
        this.bgColor = bg
        if (width > 0) {
            if (needFit) fit() else clamp()
        }
        invalidate()
    }

    /** 讓第 i 張出現在畫面中間（如果它現在看不到）。 */
    fun focusOn(i: Int) {
        val p = lay.placements.getOrNull(i) ?: return
        if (dir == Direction.VERTICAL) {
            val top = ty + p.dst.top * scale
            val bottom = ty + p.dst.bottom * scale
            if (top < pad || bottom > height - pad) {
                ty = height / 2f - (p.dst.top + p.dst.height() / 2f) * scale
                if (p.dst.height() * scale > height - 2 * pad) ty = pad - p.dst.top * scale
            }
        } else {
            val l = tx + p.dst.left * scale
            val r = tx + p.dst.right * scale
            if (l < pad || r > width - pad) {
                tx = width / 2f - (p.dst.left + p.dst.width() / 2f) * scale
                if (p.dst.width() * scale > width - 2 * pad) tx = pad - p.dst.left * scale
            }
        }
        clamp()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (needFit) fit() else clamp()
    }

    private fun fitScale(): Float {
        if (lay.width == 0 || width == 0 || height == 0) return 1f
        val s = if (dir == Direction.VERTICAL) (width - 2 * pad) / lay.width else (height - 2 * pad) / lay.height
        return min(s, 4f)
    }

    private fun minScale(): Float {
        if (lay.width == 0) return 1f
        val whole = min((width - 2 * pad) / lay.width, (height - 2 * pad) / lay.height)
        return min(whole, fitScale())
    }

    private fun maxScale() = max(fitScale() * 6f, 2f)

    private fun fit() {
        if (lay.width == 0 || width == 0) return
        scale = fitScale()
        tx = pad
        ty = pad
        needFit = false
        clamp()
    }

    private fun clamp() {
        val cw = lay.width * scale
        val ch = lay.height * scale
        tx = if (cw + 2 * pad <= width) (width - cw) / 2f else tx.coerceIn(width - pad - cw, pad)
        ty = if (ch + 2 * pad <= height) (height - ch) / 2f else ty.coerceIn(height - pad - ch, pad)
    }

    private fun zoomTo(ns: Float, fx: Float, fy: Float) {
        val f = ns / scale
        tx = fx - (fx - tx) * f
        ty = fy - (fy - ty) * f
        scale = ns
        clamp()
        invalidate()
    }

    private fun hit(x: Float, y: Float): Int {
        val cx = (x - tx) / scale
        val cy = (y - ty) / scale
        for (p in lay.placements) {
            if (cx >= p.dst.left && cx < p.dst.right && cy >= p.dst.top && cy < p.dst.bottom) return p.index
        }
        return -1
    }

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomTo((scale * d.scaleFactor).coerceIn(minScale(), maxScale()), d.focusX, d.focusY)
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaler.isInProgress) return true
            tx -= dx
            ty -= dy
            clamp()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaler.isInProgress) return true
            val cw = lay.width * scale
            val ch = lay.height * scale
            val minX: Int; val maxX: Int; val minY: Int; val maxY: Int
            if (cw + 2 * pad <= width) { minX = tx.toInt(); maxX = tx.toInt() }
            else { minX = (width - pad - cw).toInt(); maxX = pad.toInt() }
            if (ch + 2 * pad <= height) { minY = ty.toInt(); maxY = ty.toInt() }
            else { minY = (height - pad - ch).toInt(); maxY = pad.toInt() }
            scroller.fling(tx.toInt(), ty.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke(hit(e.x, e.y))
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val fit = fitScale()
            val target = if (scale < fit * 1.5f) fit * 2.5f else fit
            zoomTo(target.coerceIn(minScale(), maxScale()), e.x, e.y)
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (lay.placements.isEmpty()) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat()
            ty = scroller.currY.toFloat()
            clamp()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(c: Canvas) {
        if (lay.placements.isEmpty()) return
        val cw = lay.width * scale
        val ch = lay.height * scale
        dst.set(tx, ty, tx + cw, ty + ch)
        val visTop = max(dst.top, -50 * density)
        val visBottom = min(dst.bottom, height + 50 * density)
        val visLeft = max(dst.left, -50 * density)
        val visRight = min(dst.right, width + 50 * density)
        // 柔和的陰影，讓圖浮在舞台上
        shadowPaint.color = if (Color.alpha(bgColor) < 255) Color.WHITE else (bgColor or 0xFF000000.toInt())
        shadowPaint.setShadowLayer(16 * density, 0f, 4 * density, shadowColor)
        c.drawRect(visLeft, visTop, visRight, visBottom, shadowPaint)
        if (Color.alpha(bgColor) < 255) c.drawRect(visLeft, visTop, visRight, visBottom, checker)

        for (p in lay.placements) {
            if (!place(p)) continue
            val it = items[p.index]
            src.set(
                (p.src.left * it.sx).toInt(),
                (p.src.top * it.sy).toInt(),
                min(ceil(p.src.right * it.sx).toInt(), it.preview.width),
                min(ceil(p.src.bottom * it.sy).toInt(), it.preview.height),
            )
            if (src.width() > 0 && src.height() > 0) c.drawBitmap(it.preview, src, dst, bmpPaint)
        }

        // 選了某一張時，其他張蓋一層薄紗，讓選中的那張跳出來
        if (selected >= 0) {
            fill.color = veil
            for (p in lay.placements) {
                if (p.index != selected && place(p)) c.drawRect(dst, fill)
            }
        }

        // 接縫位置：在圖的兩側外面畫小刻度
        tick.color = tickColor
        tick.strokeWidth = 2 * density
        val len = 8 * density
        val off = 5 * density
        for (k in 1 until lay.placements.size) {
            val a = lay.placements[k - 1].dst
            val b = lay.placements[k].dst
            if (dir == Direction.VERTICAL) {
                val y = ty + (a.bottom + b.top) / 2f * scale
                if (y < 0 || y > height) continue
                c.drawLine(tx - off - len, y, tx - off, y, tick)
                c.drawLine(tx + cw + off, y, tx + cw + off + len, y, tick)
            } else {
                val x = tx + (a.right + b.left) / 2f * scale
                if (x < 0 || x > width) continue
                c.drawLine(x, ty - off - len, x, ty - off, tick)
                c.drawLine(x, ty + ch + off, x, ty + ch + off + len, tick)
            }
        }

        val bh = 20 * density
        for (p in lay.placements) {
            if (!place(p)) continue
            val sel = p.index == selected
            if (sel) {
                stroke.color = accent
                stroke.strokeWidth = 2.5f * density
                val h = stroke.strokeWidth / 2
                c.drawRect(dst.left + h, dst.top + h, dst.right - h, dst.bottom - h, stroke)
            }
            val label = "${p.index + 1}"
            val bw = max(bh, badgeText.measureText(label) + 12 * density)
            val left = dst.left + 8 * density
            val top = max(dst.top, 0f) + 8 * density
            if (dst.width() > bw + 16 * density && top + bh < dst.bottom - 4 * density) {
                badgeRect.set(left, top, left + bw, top + bh)
                badge.color = if (sel) accent else 0x8C000000.toInt()
                c.drawRoundRect(badgeRect, bh / 2, bh / 2, badge)
                badgeText.color = if (sel) onAccent else Color.WHITE
                c.drawText(label, badgeRect.centerX(), badgeRect.centerY() - (badgeText.ascent() + badgeText.descent()) / 2, badgeText)
            }
        }
    }

    /** 算出這張在畫面上的位置；完全看不到就回傳 false。 */
    private fun place(p: Placement): Boolean {
        dst.set(tx + p.dst.left * scale, ty + p.dst.top * scale, tx + p.dst.right * scale, ty + p.dst.bottom * scale)
        return !(dst.bottom < 0 || dst.top > height || dst.right < 0 || dst.left > width)
    }
}
