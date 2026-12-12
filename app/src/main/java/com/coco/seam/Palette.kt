package com.coco.seam

import android.content.Context
import android.content.res.Configuration

/** 冷白底、冷灰字，一個鈷藍當重點色。深色模式是偏藍的墨灰。 */
class Palette(ctx: Context) {
    val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    val bg: Int            // 上下工具區
    val stage: Int         // 預覽的舞台
    val surface: Int       // 卡片、對話框
    val surface2: Int      // 按鈕底、縮圖底
    val text: Int
    val muted: Int
    val faint: Int
    val outline: Int
    val accent: Int
    val onAccent: Int
    val accentSoft: Int
    val onAccentSoft: Int
    val danger: Int
    val dangerSoft: Int
    val shadow: Int
    val ripple: Int

    init {
        if (night) {
            bg = 0xFF15181D.toInt(); stage = 0xFF0D0F12.toInt()
            surface = 0xFF1E2228.toInt(); surface2 = 0xFF282D35.toInt()
            text = 0xFFE8ECF2.toInt(); muted = 0xFF9AA3B2.toInt(); faint = 0xFF5F6875.toInt()
            outline = 0xFF2F3540.toInt()
            accent = 0xFF7EA2FF.toInt(); onAccent = 0xFF0B1A40.toInt()
            accentSoft = 0xFF1C2A4D.toInt(); onAccentSoft = 0xFFC9D8FF.toInt()
            danger = 0xFFFF8A80.toInt(); dangerSoft = 0xFF3A1E1E.toInt()
            shadow = 0x80000000.toInt(); ripple = 0x22FFFFFF
        } else {
            bg = 0xFFF5F7FA.toInt(); stage = 0xFFE7EBF1.toInt()
            surface = 0xFFFFFFFF.toInt(); surface2 = 0xFFEDF0F5.toInt()
            text = 0xFF1A1D23.toInt(); muted = 0xFF687080.toInt(); faint = 0xFFA3AAB6.toInt()
            outline = 0xFFD9DEE6.toInt()
            accent = 0xFF2E63E6.toInt(); onAccent = 0xFFFFFFFF.toInt()
            accentSoft = 0xFFE6EDFD.toInt(); onAccentSoft = 0xFF1D3F99.toInt()
            danger = 0xFFD92D20.toInt(); dangerSoft = 0xFFFDECEA.toInt()
            shadow = 0x260F1A2E; ripple = 0x140F1A2E
        }
    }
}
