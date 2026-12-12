package com.coco.seam

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity() {

    // 清單和設定放在程序層級的 Session：畫面被系統重建時不會跟著消失
    private val items get() = Session.items
    private val opts get() = Session.opts
    private var selected: Int
        get() = Session.selected
        set(v) { Session.selected = v }
    private val worker get() = Session.worker
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var pal: Palette

    private lateinit var preview: PreviewView
    private lateinit var empty: View
    private lateinit var subtitle: TextView
    private lateinit var thumbs: LinearLayout
    private lateinit var thumbScroll: HorizontalScrollView
    private lateinit var tools: LinearLayout
    private lateinit var editor: LinearLayout
    private lateinit var editorTitle: TextView
    private lateinit var editorSize: TextView
    private lateinit var cropA: CropRow
    private lateinit var cropB: CropRow
    private lateinit var toolDir: Tool
    private lateinit var toolAuto: Tool
    private lateinit var toolFit: Tool
    private lateinit var toolGap: Tool
    private lateinit var toolBg: Tool
    private lateinit var toolRev: Tool
    private lateinit var exportBtn: View
    private lateinit var clearBtn: View

    private val gaps = intArrayOf(0, 4, 8, 16, 24, 40, 64)
    private val bgs = intArrayOf(Color.WHITE, Color.BLACK, Color.TRANSPARENT)
    private val bgNames = intArrayOf(R.string.bg_white, R.string.bg_black, R.string.bg_clear)
    private val bgTool = intArrayOf(R.string.bg_tool_white, R.string.bg_tool_black, R.string.bg_tool_clear)

    companion object {
        private const val REQ_PICK = 7
        private const val TAG = "Seam"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    // ───────────────────────── 生命週期 ─────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Palette(this)
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.bg
        if (!pal.night) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        setContentView(build())
        Session.current = this
        refresh(refit = true)
        if (savedInstanceState == null) handleIntent(intent)
        else if (items.isEmpty()) restore(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        if (Session.current === this) Session.current = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putParcelableArrayList("uris", ArrayList(items.map { it.uri }))
        out.putIntArray("crops", items.flatMap { listOf(it.cropTop, it.cropBottom, it.cropLeft, it.cropRight) }.toIntArray())
        out.putInt("dir", opts.direction.ordinal)
        out.putInt("fit", opts.fit.ordinal)
        out.putInt("gap", opts.gap)
        out.putInt("bg", opts.background)
    }

    /** 程序在背景被系統收掉後回來：照存下的網址重新讀圖並套回裁切，讀不到的略過。 */
    @Suppress("DEPRECATION")
    private fun restore(b: Bundle) {
        opts.direction = Direction.values()[b.getInt("dir")]
        opts.fit = Fit.values()[b.getInt("fit")]
        opts.gap = b.getInt("gap")
        opts.background = b.getInt("bg", Color.WHITE)
        val uris: List<Uri> = (if (Build.VERSION.SDK_INT >= 33) b.getParcelableArrayList("uris", Uri::class.java)
        else b.getParcelableArrayList<Uri>("uris")) ?: return
        val crops = b.getIntArray("crops") ?: IntArray(0)
        val byUri = HashMap<Uri, IntArray>()
        uris.forEachIndexed { k, u -> if (crops.size >= k * 4 + 4) byUri[u] = crops.copyOfRange(k * 4, k * 4 + 4) }
        refresh(refit = true)
        addUris(uris) {
            for (it in Session.items) {
                val c = byUri[it.uri] ?: continue
                if (c[0] + c[1] < it.height && c[2] + c[3] < it.width) {
                    it.cropTop = c[0]; it.cropBottom = c[1]; it.cropLeft = c[2]; it.cropRight = c[3]
                }
            }
            Session.current?.refresh(refit = true)
        }
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<Uri>()
        if (i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE) {
            val clip = i.clipData
            if (clip != null) {
                for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { uris += it }
            }
            if (uris.isEmpty()) uris += streamExtras(i)
        }
        var then: (() -> Unit)? = null
        // 開發測試用：只有 debug 版會理會，讓 adb 能直接丟檔案進來跑一次完整流程
        if (isDebuggable()) {
            i.getStringExtra("seam.debug.paths")?.split('|')?.filter { it.isNotBlank() }?.forEach {
                uris += Uri.fromFile(File(it))
            }
            if (i.hasExtra("seam.debug.paths")) {
                items.clear(); selected = -1
                then = debugSetup(i)
            }
        }
        if (uris.isNotEmpty()) addUris(uris, then)
        setIntent(Intent())
    }

    @Suppress("DEPRECATION")
    private fun streamExtras(i: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        if (i.action == Intent.ACTION_SEND) {
            val u: Uri? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            u?.let { out += it }
        } else {
            val l: List<Uri>? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            l?.let { out += it }
        }
        return out
    }

    private fun isDebuggable() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun debugSetup(i: Intent): () -> Unit {
        when (i.getStringExtra("seam.debug.dir")) { "h" -> opts.direction = Direction.HORIZONTAL; "v" -> opts.direction = Direction.VERTICAL }
        when (i.getStringExtra("seam.debug.fit")) {
            "largest" -> opts.fit = Fit.LARGEST; "original" -> opts.fit = Fit.ORIGINAL; "smallest" -> opts.fit = Fit.SMALLEST
        }
        if (i.hasExtra("seam.debug.gap")) opts.gap = i.getIntExtra("seam.debug.gap", 0)
        when (i.getStringExtra("seam.debug.bg")) {
            "white" -> opts.background = Color.WHITE; "black" -> opts.background = Color.BLACK; "clear" -> opts.background = Color.TRANSPARENT
        }
        val doAuto = i.getBooleanExtra("seam.debug.auto", false)
        val doExport = i.getBooleanExtra("seam.debug.export", false)
        return {
            Session.items.forEach { it.cropTop = 0; it.cropBottom = 0; it.cropLeft = 0; it.cropRight = 0 }
            Session.current?.let { a ->
                a.refresh(refit = true)
                if (doAuto) a.autoTrim { if (doExport) Session.current?.export() } else if (doExport) a.export()
            }
        }
    }

    // ───────────────────────── 選圖 ─────────────────────────

    private fun pick() {
        val intent = if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
                putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
                putExtra("android.provider.extra.PICK_IMAGES_IN_ORDER", true)
            }
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }
        try {
            startActivityForResult(intent, REQ_PICK)
        } catch (e: Exception) {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }, REQ_PICK)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val list = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (k in 0 until clip.itemCount) clip.getItemAt(k).uri?.let { list += it }
        } else {
            data.data?.let { list += it }
        }
        addUris(list, null)
    }

    private fun addUris(uris: List<Uri>, then: (() -> Unit)?) {
        if (uris.isEmpty()) return
        val busy = Busy(getString(R.string.loading), determinate = false)
        worker.execute {
            val loaded = ArrayList<Item>()
            var failed = 0
            for (u in uris) {
                try {
                    loaded += Stitcher.probe(contentResolver, u)
                } catch (t: Throwable) {
                    Log.w(TAG, "讀不到 $u", t)
                    failed++
                }
            }
            ui.post {
                busy.dismiss()
                val wasEmpty = Session.items.isEmpty()
                Session.items += loaded
                Session.current?.let { a ->
                    a.refresh(refit = wasEmpty)
                    if (failed > 0) a.toast(a.resources.getQuantityString(R.plurals.unreadable, failed, failed))
                    if (!wasEmpty) a.thumbScroll.post { a.thumbScroll.fullScroll(View.FOCUS_RIGHT) }
                }
                then?.invoke()
            }
        }
    }

    // ───────────────────────── 操作 ─────────────────────────

    private fun select(i: Int, focus: Boolean) {
        selected = if (i in items.indices) i else -1
        preview.selected = selected
        for (k in 0 until thumbs.childCount) {
            val v = thumbs.getChildAt(k)
            val idx = v.tag as? Int ?: continue
            v.background = if (idx == selected) ring() else null
        }
        bindEditor()
        if (focus && selected >= 0) {
            val s = selected
            preview.post { preview.focusOn(s) }
        }
    }

    private fun toggleDirection() {
        opts.direction = if (opts.direction == Direction.VERTICAL) Direction.HORIZONTAL else Direction.VERTICAL
        refresh(refit = true)
    }

    private fun reverse() {
        if (items.size < 2) { toast(getString(R.string.need_two)); return }
        items.reverse()
        if (selected >= 0) selected = items.size - 1 - selected
        refresh(refit = false)
        if (items.any { it.cropTop + it.cropBottom + it.cropLeft + it.cropRight > 0 }) {
            toast(getString(R.string.reversed_keep_crop))
        }
    }

    private fun move(d: Int) {
        val i = selected
        val j = i + d
        if (i !in items.indices || j !in items.indices) return
        val t = items[i]; items[i] = items[j]; items[j] = t
        selected = j
        refresh(refit = false)
        preview.post { preview.focusOn(j) }
    }

    private fun removeSelected() {
        if (selected !in items.indices) return
        items.removeAt(selected)
        selected = -1
        refresh(refit = items.isEmpty())
    }

    private fun resetCrop() {
        val it = items.getOrNull(selected) ?: return
        it.cropTop = 0; it.cropBottom = 0; it.cropLeft = 0; it.cropRight = 0
        onCropChanged()
    }

    private fun confirmClear() {
        if (items.isEmpty()) return
        card(
            getString(R.string.clear_title), getString(R.string.clear_msg),
            listOf(Btn(getString(R.string.cancel), Btn.GHOST), Btn(getString(R.string.clear), Btn.DANGER) {
                items.clear(); selected = -1; refresh(refit = true)
            }),
        )
    }

    private fun autoTrim(then: (() -> Unit)? = null) {
        if (opts.direction != Direction.VERTICAL) { toast(getString(R.string.dedup_vertical_only)); return }
        if (items.size < 2) { toast(getString(R.string.need_two)); return }
        val busy = Busy(getString(R.string.matching), determinate = true)
        val snap = items.toList()
        worker.execute {
            try {
                val r = Overlap.autoTrim(contentResolver, snap) { f -> ui.post { busy.set(f) } }
                ui.post {
                    busy.dismiss()
                    snap.forEachIndexed { i, it -> it.cropTop = r.tops[i]; it.cropBottom = r.bottoms[i] }
                    val a = Session.current
                    a?.refresh(refit = false)
                    val seams = snap.size - 1
                    val ok = seams - r.failedSeams.size
                    Log.i(TAG, "AUTO ok=$ok/$seams tops=${r.tops.joinToString(",")} bottoms=${r.bottoms.joinToString(",")}")
                    if (r.failedSeams.isEmpty()) {
                        a?.toast(a.resources.getQuantityString(R.plurals.seams_ok, seams, seams))
                    } else {
                        if (a != null) a.card(
                            a.getString(R.string.seams_partial_title, ok, seams),
                            a.getString(
                                R.string.seams_partial_msg,
                                r.failedSeams.joinToString(a.getString(R.string.list_sep)) { a.getString(R.string.seam_pair, it, it + 1) },
                            ),
                            listOf(Btn(a.getString(R.string.ok), Btn.PRIMARY)),
                        )
                    }
                    then?.invoke()
                }
            } catch (e: OutOfMemoryError) {
                ui.post { busy.dismiss(); Session.current?.let { it.alert(it.getString(R.string.oom_title), it.getString(R.string.oom_msg)) } }
            } catch (e: Throwable) {
                Log.e(TAG, "auto", e)
                ui.post { busy.dismiss(); Session.current?.let { it.alert(it.getString(R.string.match_failed), e.message ?: e.javaClass.simpleName) } }
            }
        }
    }

    private fun export() {
        if (items.isEmpty()) { toast(getString(R.string.no_images)); return }
        val busy = Busy(getString(R.string.exporting), determinate = true)
        val snap = items.toList()
        val o = opts.copy()
        worker.execute {
            try {
                val r = Stitcher.export(this, snap, o) { f -> ui.post { busy.set(f) } }
                Log.i(TAG, "EXPORTED ${r.name} ${r.width}x${r.height} ${r.bytes} ${r.uri}")
                ui.post { busy.dismiss(); Session.current?.exported(r) }
            } catch (e: OutOfMemoryError) {
                ui.post {
                    busy.dismiss()
                    Session.current?.let { it.alert(it.getString(R.string.oom_title), it.getString(R.string.oom_export_msg)) }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "export", e)
                ui.post { busy.dismiss(); Session.current?.let { it.alert(it.getString(R.string.export_failed), e.message ?: e.javaClass.simpleName) } }
            }
        }
    }

    private fun exported(r: ExportResult) {
        card(
            getString(R.string.saved),
            getString(R.string.saved_msg, r.width, r.height, sizeText(r.bytes)),
            listOf(Btn(getString(R.string.done), Btn.GHOST), Btn(getString(R.string.share), Btn.PRIMARY) { share(r.uri) }),
            iconRes = R.drawable.ic_check,
        )
    }

    private fun share(uri: Uri) {
        val s = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(s, getString(R.string.share)))
    }

    // ───────────────────────── 畫面更新 ─────────────────────────

    private val vertical get() = opts.direction == Direction.VERTICAL

    private fun refresh(refit: Boolean) {
        if (selected >= items.size) selected = -1
        val lay = Stitcher.layout(items, opts)
        preview.setContent(items, lay, opts.direction, opts.background, refit)
        preview.selected = selected
        val has = items.isNotEmpty()
        empty.visibility = if (has) View.GONE else View.VISIBLE
        thumbScroll.visibility = if (has) View.VISIBLE else View.GONE
        exportBtn.alpha = if (has) 1f else 0.35f
        clearBtn.visibility = if (has) View.VISIBLE else View.INVISIBLE
        updateInfo(lay)
        updateTools()
        rebuildThumbs()
        bindEditor()
    }

    private fun onCropChanged() {
        val lay = Stitcher.layout(items, opts)
        preview.setContent(items, lay, opts.direction, opts.background, refit = false)
        updateInfo(lay)
        cropA.sync()
        cropB.sync()
    }

    private fun updateInfo(lay: StitchLayout) {
        subtitle.text = if (items.isEmpty()) getString(R.string.subtitle_empty) else {
            val big = if (max(lay.width, lay.height) > 32767) " · " + getString(R.string.too_long) else ""
            resources.getQuantityString(R.plurals.images_count, items.size, items.size) + " · ${lay.width} × ${lay.height} px$big"
        }
    }

    private fun updateTools() {
        val v = vertical
        toolDir.set(getString(if (v) R.string.tool_vertical else R.string.tool_horizontal), icon = if (v) R.drawable.ic_vertical else R.drawable.ic_horizontal)
        toolAuto.set(getString(R.string.tool_dedup), tint = pal.accent, enabled = v && items.size >= 2)
        toolFit.set(
            getString(
                when (opts.fit) {
                    Fit.LARGEST -> if (v) R.string.tool_fit_largest_v else R.string.tool_fit_largest_h
                    Fit.ORIGINAL -> R.string.tool_fit_original
                    Fit.SMALLEST -> if (v) R.string.tool_fit_smallest_v else R.string.tool_fit_smallest_h
                },
            ),
        )
        toolFit.icon.rotation = if (v) 0f else 90f
        toolGap.set(if (opts.gap == 0) getString(R.string.gap_none) else getString(R.string.gap_value, opts.gap))
        toolGap.icon.rotation = if (v) 0f else 90f
        toolBg.set(getString(bgTool[bgs.indexOf(opts.background).coerceAtLeast(0)]))
        toolRev.set(getString(R.string.tool_reverse), enabled = items.size >= 2)
    }

    private fun rebuildThumbs() {
        thumbs.removeAllViews()
        items.forEachIndexed { i, item ->
            thumbs.addView(thumbTile(i, item), LinearLayout.LayoutParams(dp(60), dp(78)).apply { rightMargin = dp(4) })
        }
        thumbs.addView(addTile(), LinearLayout.LayoutParams(dp(60), dp(78)))
    }

    private fun thumbTile(i: Int, item: Item): View {
        val f = FrameLayout(this)
        f.tag = i
        f.setPadding(dp(3), dp(3), dp(3), dp(3))
        val img = ImageView(this).apply {
            setImageBitmap(item.preview)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(pal.surface2, dp(10))
            clipToOutline = true
        }
        f.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
        val badge = label("${i + 1}", 10.5f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(0x8C000000.toInt(), dp(8))
            minWidth = dp(16)
            setPadding(dp(4), 0, dp(4), 0)
        }
        f.addView(badge, FrameLayout.LayoutParams(WRAP, dp(16), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(5); topMargin = dp(5)
        })
        if (i == selected) f.background = ring()
        f.setOnClickListener { select(if (selected == i) -1 else i, focus = true) }
        return f
    }

    private fun addTile(): View {
        val f = FrameLayout(this)
        f.setPadding(dp(3), dp(3), dp(3), dp(3))
        val inner = ImageView(this).apply {
            setImageResource(R.drawable.ic_add)
            imageTintList = ColorStateList.valueOf(pal.muted)
            scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(pal.surface)
                setStroke(max(2, dp(1)), pal.outline, dp(5).toFloat(), dp(4).toFloat())
            }
            foreground = RippleDrawable(ColorStateList.valueOf(pal.ripple), null, rounded(Color.WHITE, dp(10)))
            setOnClickListener { pick() }
        }
        f.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
        return f
    }

    private fun ring(): Drawable = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        setStroke(dp(2) + 1, pal.accent)
        cornerRadius = dp(13).toFloat()
    }

    private fun bindEditor() {
        val item = items.getOrNull(selected)
        editor.visibility = if (item == null) View.GONE else View.VISIBLE
        tools.visibility = if (item == null) View.VISIBLE else View.GONE
        if (item == null) return
        editorTitle.text = getString(R.string.editor_title, selected + 1)
        editorSize.text = "${item.width} × ${item.height}"
        if (vertical) {
            cropA.bind(getString(R.string.crop_top), { item.cropTop }, { item.cropTop = it }, { item.height - item.cropBottom - 1 })
            cropB.bind(getString(R.string.crop_bottom), { item.cropBottom }, { item.cropBottom = it }, { item.height - item.cropTop - 1 })
        } else {
            cropA.bind(getString(R.string.crop_left), { item.cropLeft }, { item.cropLeft = it }, { item.width - item.cropRight - 1 })
            cropB.bind(getString(R.string.crop_right), { item.cropRight }, { item.cropRight = it }, { item.width - item.cropLeft - 1 })
        }
    }

    // ───────────────────────── 選項面板 ─────────────────────────

    private fun sheetFit() {
        val v = vertical
        val choices = listOf(
            Triple(Fit.LARGEST, getString(if (v) R.string.fit_largest_v else R.string.fit_largest_h),
                getString(if (v) R.string.fit_desc_largest_v else R.string.fit_desc_largest_h)),
            Triple(Fit.ORIGINAL, getString(R.string.fit_original),
                getString(if (v) R.string.fit_desc_original_v else R.string.fit_desc_original_h)),
            Triple(Fit.SMALLEST, getString(if (v) R.string.fit_smallest_v else R.string.fit_smallest_h),
                getString(if (v) R.string.fit_desc_smallest_v else R.string.fit_desc_smallest_h)),
        )
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var dlg: Dialog? = null
        for ((f, t, d) in choices) {
            list.addView(optionRow(t, d, f == opts.fit) {
                opts.fit = f; refresh(refit = true); dlg?.dismiss()
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
        }
        dlg = sheet(getString(if (v) R.string.sheet_fit_v else R.string.sheet_fit_h), list)
    }

    private fun sheetGap() {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var dlg: Dialog? = null
        var row: LinearLayout? = null
        gaps.forEachIndexed { k, g ->
            if (k % 4 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
            }
            val on = g == opts.gap
            val chip = label(if (g == 0) getString(R.string.gap_chip_none) else getString(R.string.gap_px, g), 14.5f, if (on) pal.onAccentSoft else pal.text, bold = on).apply {
                gravity = Gravity.CENTER
                background = ripple(rounded(if (on) pal.accentSoft else pal.surface2, dp(12)), dp(12))
                setOnClickListener { opts.gap = g; refresh(refit = false); dlg?.dismiss() }
            }
            row!!.addView(chip, LinearLayout.LayoutParams(0, dp(46), 1f).apply { if (k % 4 != 3) rightMargin = dp(8) })
        }
        row!!.addView(View(this), LinearLayout.LayoutParams(0, dp(46), 1f))
        grid.addView(label(getString(R.string.gap_unit), 12.5f, pal.faint).apply { setPadding(dp(2), dp(4), 0, 0) })
        dlg = sheet(getString(R.string.sheet_gap), grid)
    }

    private fun sheetBg() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var dlg: Dialog? = null
        bgs.forEachIndexed { k, c ->
            val on = c == opts.background
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(10), 0, dp(10))
                background = ripple(null, dp(14))
                setOnClickListener { opts.background = c; refresh(refit = false); dlg?.dismiss() }
            }
            val frame = FrameLayout(this).apply {
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = if (on) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(2) + 1, pal.accent)
                } else null
            }
            frame.addView(swatch(c), FrameLayout.LayoutParams(MATCH, MATCH))
            col.addView(frame, LinearLayout.LayoutParams(dp(58), dp(58)))
            col.addView(label(getString(bgNames[k]), 13.5f, if (on) pal.accent else pal.text, bold = on), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        box.addView(row)
        box.addView(label(getString(R.string.bg_note), 12.5f, pal.faint).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        dlg = sheet(getString(R.string.sheet_bg), box)
    }

    private fun swatch(c: Int): View {
        val v = View(this)
        if (Color.alpha(c) < 255) {
            val cell = dp(7)
            val b = Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b)
            cv.drawColor(Color.WHITE)
            val p = Paint().apply { color = 0xFFD5DAE2.toInt() }
            cv.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), p)
            cv.drawRect(cell.toFloat(), cell.toFloat(), cell * 2f, cell * 2f, p)
            v.background = BitmapDrawable(resources, b).apply { setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
            v.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, o: Outline) { o.setOval(0, 0, view.width, view.height) }
            }
            v.clipToOutline = true
        } else {
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(1), pal.outline)
            }
        }
        return v
    }

    private fun optionRow(title: String, desc: String, on: Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
            background = ripple(rounded(if (on) pal.accentSoft else pal.surface2, dp(14)), dp(14))
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(title, 15f, if (on) pal.onAccentSoft else pal.text, bold = true))
        texts.addView(label(desc, 13f, if (on) pal.onAccentSoft else pal.muted).apply {
            setPadding(0, dp(4), 0, 0); alpha = if (on) 0.85f else 1f
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (on) row.addView(icon(R.drawable.ic_check, pal.accent), LinearLayout.LayoutParams(dp(22), dp(22)).apply { leftMargin = dp(10) })
        return row
    }

    // ───────────────────────── 畫面組裝 ─────────────────────────

    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(14), dp(16), dp(14))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("Seam", 26f, pal.text, bold = true).apply { letterSpacing = -0.01f })
        subtitle = label("", 13f, pal.muted).apply { setPadding(0, dp(4), 0, 0); fontFeatureSettings = "tnum" }
        titles.addView(subtitle)
        top.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        clearBtn = iconButton(R.drawable.ic_trash, pal.muted) { confirmClear() }
        top.addView(clearBtn, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(6) })
        exportBtn = pillButton(R.drawable.ic_export, getString(R.string.export)) { export() }
        top.addView(exportBtn, LinearLayout.LayoutParams(WRAP, dp(42)))
        root.addView(top)

        val stage = FrameLayout(this).apply { setBackgroundColor(pal.stage) }
        preview = PreviewView(this).apply {
            accent = pal.accent
            onAccent = pal.onAccent
            shadowColor = pal.shadow
            veil = (pal.stage and 0x00FFFFFF) or 0xA0000000.toInt()
            tickColor = pal.faint
            onTap = { i -> select(if (i == selected) -1 else i, focus = false) }
        }
        stage.addView(preview, FrameLayout.LayoutParams(MATCH, MATCH))
        empty = buildEmpty()
        stage.addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(stage, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
            setPadding(0, dp(12), 0, dp(8))
        }
        thumbs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(13), 0, dp(13), 0)
        }
        thumbScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(thumbs)
        }
        bottom.addView(thumbScroll, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })

        tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        toolDir = Tool(R.drawable.ic_vertical) { toggleDirection() }
        toolAuto = Tool(R.drawable.ic_auto) { autoTrim() }
        toolFit = Tool(R.drawable.ic_align) { sheetFit() }
        toolGap = Tool(R.drawable.ic_gap) { sheetGap() }
        toolBg = Tool(R.drawable.ic_bg) { sheetBg() }
        toolRev = Tool(R.drawable.ic_reverse) { reverse() }
        for (t in listOf(toolDir, toolAuto, toolFit, toolGap, toolBg, toolRev)) {
            tools.addView(t.view, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        bottom.addView(tools)
        editor = buildEditor()
        bottom.addView(editor)
        root.addView(bottom)
        return root
    }

    private fun buildEmpty(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(36), 0, dp(36), dp(20))
            setBackgroundColor(pal.stage)
            isClickable = true
        }
        val art = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.surface) }
            elevation = dp(2).toFloat()
        }
        art.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher_fg) }, FrameLayout.LayoutParams(MATCH, MATCH))
        col.addView(art, LinearLayout.LayoutParams(dp(132), dp(132)))
        col.addView(label(getString(R.string.empty_title), 21f, pal.text, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(26), 0, 0)
        })
        col.addView(label(getString(R.string.empty_body), 14.5f, pal.muted).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0); setLineSpacing(dp(3).toFloat(), 1f)
        })
        col.addView(pillButton(R.drawable.ic_add, getString(R.string.pick)) { pick() }, LinearLayout.LayoutParams(WRAP, dp(50)).apply { topMargin = dp(28) })
        col.addView(label(getString(R.string.empty_hint), 12.5f, pal.faint).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(16), 0, 0)
        })
        return col
    }

    private fun buildEditor(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(16), dp(2))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        editorTitle = label("", 16f, pal.text, bold = true)
        editorSize = label("", 13f, pal.muted).apply { setPadding(dp(8), 0, 0, 0); fontFeatureSettings = "tnum" }
        head.addView(editorTitle)
        head.addView(editorSize, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(textButton(getString(R.string.done), pal.accent) { select(-1, focus = false) }, LinearLayout.LayoutParams(WRAP, dp(36)))
        p.addView(head)
        cropA = CropRow()
        cropB = CropRow()
        p.addView(cropA.view, LinearLayout.LayoutParams(MATCH, dp(46)).apply { topMargin = dp(2) })
        p.addView(cropB.view, LinearLayout.LayoutParams(MATCH, dp(46)))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val specs = listOf(
            Triple(R.drawable.ic_left, getString(R.string.move_earlier)) { move(-1) },
            Triple(R.drawable.ic_right, getString(R.string.move_later)) { move(1) },
            Triple(R.drawable.ic_reset, getString(R.string.reset)) { resetCrop() },
            Triple(R.drawable.ic_trash, getString(R.string.delete)) { removeSelected() },
        )
        specs.forEachIndexed { k, (ic, t, act) ->
            val danger = k == 3
            actions.addView(
                actionButton(ic, t, if (danger) pal.danger else pal.text, if (danger) pal.dangerSoft else pal.surface2, act),
                LinearLayout.LayoutParams(0, dp(42), 1f).apply { if (k < 3) rightMargin = dp(8) },
            )
        }
        p.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8); rightMargin = dp(4) })
        return p
    }

    private inner class Tool(iconRes: Int, onClick: () -> Unit) {
        val icon = this@MainActivity.icon(iconRes, pal.text)
        private val text = label("", 11.5f, pal.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
            background = ripple(null, dp(14))
            addView(icon, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(text, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
            setOnClickListener { onClick() }
        }

        fun set(label: String, icon: Int? = null, tint: Int = pal.text, enabled: Boolean = true) {
            text.text = label
            if (icon != null) this.icon.setImageResource(icon)
            this.icon.imageTintList = ColorStateList.valueOf(tint)
            view.alpha = if (enabled) 1f else 0.35f
        }
    }

    private inner class CropRow {
        private val name = label("", 13.5f, pal.muted)
        private val seek = SeekBar(this@MainActivity)
        private val value = label("", 13.5f, pal.text, bold = true).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            fontFeatureSettings = "tnum"
        }
        private var getter: () -> Int = { 0 }
        private var setter: (Int) -> Unit = {}
        private var maxFn: () -> Int = { 0 }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        init {
            val minus = stepper(R.drawable.ic_minus)
            val plus = stepper(R.drawable.ic_add)
            view.addView(name, LinearLayout.LayoutParams(dp(if (getString(R.string.crop_bottom).length > 2) 58 else 36), WRAP))
            view.addView(minus, LinearLayout.LayoutParams(dp(34), dp(34)))
            view.addView(seek, LinearLayout.LayoutParams(0, dp(40), 1f))
            view.addView(plus, LinearLayout.LayoutParams(dp(34), dp(34)))
            view.addView(value, LinearLayout.LayoutParams(dp(70), WRAP))
            styleSeek(seek)
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { if (fromUser) set(v) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            repeatOnHold(minus) { set(getter() - 1) }
            repeatOnHold(plus) { set(getter() + 1) }
        }

        fun bind(label: String, get: () -> Int, set: (Int) -> Unit, max: () -> Int) {
            name.text = label
            getter = get; setter = set; maxFn = max
            sync()
        }

        private fun set(v: Int) {
            val c = v.coerceIn(0, max(0, maxFn()))
            if (c != getter()) {
                setter(c)
                onCropChanged()
            } else {
                sync()
            }
        }

        fun sync() {
            seek.max = max(0, maxFn())
            seek.progress = getter()
            value.text = "${getter()} px"
        }
    }

    private fun repeatOnHold(v: View, action: () -> Unit) {
        var r: Runnable? = null
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    action()
                    val loop = object : Runnable {
                        override fun run() { action(); ui.postDelayed(this, 40) }
                    }
                    r = loop
                    ui.postDelayed(loop, 380)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    r?.let { ui.removeCallbacks(it) }
                    r = null
                }
            }
            true
        }
    }

    // ───────────────────────── 對話框 ─────────────────────────

    private class Btn(val text: String, val style: Int, val action: (() -> Unit)? = null) {
        companion object { const val PRIMARY = 0; const val GHOST = 1; const val DANGER = 2 }
    }

    private fun showDialog(content: View, bottom: Boolean, cancelable: Boolean): Dialog {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setContentView(content)
        d.setCancelable(cancelable)
        d.setCanceledOnTouchOutside(cancelable)
        d.show()
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (bottom) {
                setGravity(Gravity.BOTTOM)
                setLayout(MATCH, WRAP)
                setWindowAnimations(android.R.style.Animation_InputMethod)
            } else {
                setLayout(min(dp(360), (resources.displayMetrics.widthPixels * 0.88f).toInt()), WRAP)
            }
        }
        return d
    }

    private fun sheet(title: String, body: View): Dialog {
        val r = dp(26).toFloat()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(pal.surface)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(dp(20), dp(10), dp(20), dp(24))
        }
        box.addView(View(this).apply { background = rounded(pal.outline, dp(2)) },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16) })
        box.addView(label(title, 17f, pal.text, bold = true), LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = dp(14); leftMargin = dp(2) })
        box.addView(body)
        return showDialog(box, bottom = true, cancelable = true)
    }

    private fun card(title: String, message: String?, buttons: List<Btn>, iconRes: Int? = null): Dialog? {
        if (isFinishing || isDestroyed) return null
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.surface, dp(26))
            setPadding(dp(24), dp(24), dp(24), dp(20))
        }
        if (iconRes != null) {
            val badge = FrameLayout(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.accentSoft) }
            }
            badge.addView(icon(iconRes, pal.accent), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            box.addView(badge, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(16) })
        }
        box.addView(label(title, 19f, pal.text, bold = true))
        if (message != null) {
            box.addView(label(message, 14.5f, pal.muted).apply {
                setPadding(0, dp(10), 0, 0); setLineSpacing(dp(3).toFloat(), 1f); fontFeatureSettings = "tnum"
            })
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var dlg: Dialog? = null
        buttons.forEachIndexed { k, b ->
            val (bgc, fg) = when (b.style) {
                Btn.PRIMARY -> pal.accent to pal.onAccent
                Btn.DANGER -> pal.danger to (if (pal.night) 0xFF2A0F0C.toInt() else Color.WHITE)
                else -> pal.surface2 to pal.text
            }
            val v = label(b.text, 15f, fg, bold = true).apply {
                gravity = Gravity.CENTER
                background = RippleDrawable(ColorStateList.valueOf(pal.ripple), rounded(bgc, dp(100)), null)
                setOnClickListener { dlg?.dismiss(); b.action?.invoke() }
            }
            row.addView(v, LinearLayout.LayoutParams(0, dp(46), 1f).apply { if (k < buttons.size - 1) rightMargin = dp(10) })
        }
        box.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(24) })
        dlg = showDialog(box, bottom = false, cancelable = true)
        return dlg
    }

    private fun alert(title: String, msg: String) {
        card(title, msg, listOf(Btn(getString(R.string.ok), Btn.PRIMARY)))
    }

    private inner class Busy(title: String, determinate: Boolean) {
        private val bar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = !determinate
            max = 100
            if (determinate) progressDrawable = trackDrawable()
            indeterminateTintList = ColorStateList.valueOf(pal.accent)
            minHeight = dp(6); maxHeight = dp(6)
        }
        private val pct = label(if (determinate) "0%" else "", 13f, pal.muted).apply { fontFeatureSettings = "tnum" }
        private val dlg: Dialog

        init {
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(pal.surface, dp(26))
                setPadding(dp(24), dp(24), dp(24), dp(22))
                addView(label(title, 17f, pal.text, bold = true))
                addView(bar, LinearLayout.LayoutParams(MATCH, dp(6)).apply { topMargin = dp(20) })
                addView(pct, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })
            }
            dlg = showDialog(box, bottom = false, cancelable = false)
        }

        fun set(f: Float) {
            val p = (f * 100).roundToInt()
            bar.progress = p
            pct.text = "$p%"
        }

        fun dismiss() {
            if (!isDestroyed && dlg.isShowing) dlg.dismiss()
        }
    }

    // ───────────────────────── 小元件 ─────────────────────────

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun label(t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
    }

    private fun icon(res: Int, tint: Int) = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
    }

    private fun rounded(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = r.toFloat()
    }

    private fun ripple(content: Drawable?, r: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(pal.ripple), content, rounded(Color.WHITE, r))

    private fun trackDrawable(): Drawable {
        val track = rounded(pal.outline, dp(3))
        val fill = ClipDrawable(rounded(pal.accent, dp(3)), Gravity.START, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(track, fill)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    private fun styleSeek(s: SeekBar) {
        s.progressDrawable = trackDrawable()
        s.minHeight = dp(4)
        s.maxHeight = dp(4)
        s.thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(pal.surface)
            setStroke(dp(3), pal.accent)
            setSize(dp(20), dp(20))
        }
        s.splitTrack = false
        s.background = null
        s.setPadding(dp(14), 0, dp(14), 0)
    }

    private fun pillButton(iconRes: Int, t: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(16), 0, dp(20), 0)
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(pal.accent, dp(100)), null)
        addView(icon(iconRes, pal.onAccent), LinearLayout.LayoutParams(dp(19), dp(19)))
        addView(label(t, 15f, pal.onAccent, bold = true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(7) })
        setOnClickListener { onClick() }
    }

    private fun iconButton(iconRes: Int, tint: Int, onClick: () -> Unit) = icon(iconRes, tint).apply {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = RippleDrawable(ColorStateList.valueOf(pal.ripple), null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) })
        setOnClickListener { onClick() }
    }

    private fun textButton(t: String, color: Int, onClick: () -> Unit) = label(t, 14.5f, color, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        background = ripple(null, dp(100))
        setOnClickListener { onClick() }
    }

    private fun stepper(iconRes: Int) = icon(iconRes, pal.text).apply {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = ripple(rounded(pal.surface2, dp(10)), dp(10))
    }

    private fun actionButton(iconRes: Int, t: String, fg: Int, bgc: Int, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = ripple(rounded(bgc, dp(12)), dp(12))
        addView(icon(iconRes, fg), LinearLayout.LayoutParams(dp(17), dp(17)))
        addView(label(t, 13.5f, fg, bold = true), LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(5) })
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun sizeText(b: Long): String = when {
        b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
}
