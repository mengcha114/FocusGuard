package com.focusguard.app.ui.theme

import android.graphics.Bitmap
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Android 12 以下（无 RenderEffect / RuntimeShader）时，backdrop 库的
 * blur / lens / colorControls 会静默跳过，只剩半透明底色 —— 看起来就是"白蒙版"。
 *
 * 这里在背景变化时把整屏背景缩到 1/4 做 CPU 盒式模糊，卡片再按自身位置
 * 裁出对应区域绘制，就能有真正的"磨砂透出背景"效果。
 */
data class GlassBlur(
    val image: ImageBitmap,
    /** 屏幕像素 ÷ 模糊图像素。 */
    val scale: Float
)

val LocalGlassBlur = compositionLocalOf<GlassBlur?> { null }

object GlassBlurFactory {

    /** 背景图层是否还是空的（首帧刚提交时偶发）。 */
    fun isBlank(source: ImageBitmap): Boolean {
        return runCatching {
            val bmp = source.asAndroidBitmap()
            var allTransparent = true
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val px = bmp.getPixel(
                        (bmp.width - 1) * x / 7,
                        (bmp.height - 1) * y / 7
                    )
                    if ((px ushr 24) and 0xFF != 0) { allTransparent = false; break }
                }
                if (!allTransparent) break
            }
            allTransparent
        }.getOrDefault(true)
    }

    /** 生成模糊背景。在主线程调用 `toImageBitmap` 之后，把本函数放到 IO 线程。 */
    fun make(source: ImageBitmap, scale: Int = 4, radius: Int = 5, passes: Int = 2): GlassBlur? {
        return runCatching {
            val src = source.asAndroidBitmap()
            val w = (src.width / scale).coerceAtLeast(1)
            val h = (src.height / scale).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(src, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            val tmp = IntArray(w * h)
            repeat(passes) {
                blurHorizontal(px, tmp, w, h, radius)
                blurVertical(tmp, px, w, h, radius)
            }
            small.setPixels(px, 0, w, 0, 0, w, h)
            GlassBlur(small.asImageBitmap(), scale.toFloat())
        }.getOrNull()
    }

    private fun blurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var rr = 0; var gg = 0; var bb = 0
            for (i in -r..r) {
                val c = src[row + i.coerceIn(0, w - 1)]
                a += (c ushr 24) and 0xFF
                rr += (c shr 16) and 0xFF
                gg += (c shr 8) and 0xFF
                bb += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / window) shl 24) or
                    ((rr / window) shl 16) or
                    ((gg / window) shl 8) or
                    (bb / window)
                val add = src[row + (x + r + 1).coerceAtMost(w - 1)]
                val sub = src[row + (x - r).coerceAtLeast(0)]
                a += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                rr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                gg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                bb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    private fun blurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = 2 * r + 1
        for (x in 0 until w) {
            var a = 0; var rr = 0; var gg = 0; var bb = 0
            for (i in -r..r) {
                val c = src[i.coerceIn(0, h - 1) * w + x]
                a += (c ushr 24) and 0xFF
                rr += (c shr 16) and 0xFF
                gg += (c shr 8) and 0xFF
                bb += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / window) shl 24) or
                    ((rr / window) shl 16) or
                    ((gg / window) shl 8) or
                    (bb / window)
                val add = src[(y + r + 1).coerceAtMost(h - 1) * w + x]
                val sub = src[(y - r).coerceAtLeast(0) * w + x]
                a += ((add ushr 24) and 0xFF) - ((sub ushr 24) and 0xFF)
                rr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                gg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                bb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }
}
