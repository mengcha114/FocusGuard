package com.focusguard.app.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 截屏结果。同时返回 JPEG 字节与 Bitmap，
 * 让上层既能发给大模型，也能在本地做感知哈希比对而不必二次解码。
 */
data class CaptureResult(
    val jpegBytes: ByteArray,
    val bitmap: Bitmap
) {
    fun recycle() {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

/**
 * 屏幕采集器（MediaProjection）。
 *
 * token 相关的关键设计：
 * 1. VirtualDisplay 与 ImageReader 复用，不每次重建（省电、更稳定）
 * 2. 输出分辨率压到 640 宽 —— 视觉模型按图块计费，
 *    640x1400 左右的竖屏图约占最低档图块数，再小会影响文字识别
 * 3. JPEG 质量 55，肉眼看得清界面文字，体积比质量 90 小一半以上
 *
 * 稳定性（用户反馈「B站看几分钟 / 玩游戏后一直截屏失败」）：
 * - 画面静止时 VirtualDisplay 可能不再产帧 → 重绑 Surface 强制刷新一次再取
 * - 横竖屏切换时按当前屏幕重新计算高度并 resize + 重绑 Surface
 * - 出现异常时重建 reader（setSurface）而不是把坏掉的 VirtualDisplay 一直复用；
 *   Android 14 同一个 MediaProjection 只能 createVirtualDisplay 一次，所以优先重绑 Surface
 */
class ScreenCapturer(context: Context) : Closeable {

    companion object {
        private const val TAG = "ScreenCapturer"
        /** 目标宽度。视觉模型按图块计费，宽度过大会显著抬升单次成本。 */
        private const val TARGET_WIDTH = 640
        private const val JPEG_QUALITY = 55
        private const val ACQUIRE_TIMEOUT_MS = 1500L
    }

    private val appContext = context.applicationContext
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var screenDpi: Int
    private var targetWidth: Int = TARGET_WIDTH
    private var targetHeight: Int
    private var lastScreenW: Int
    private var lastScreenH: Int

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private val handlerThread = HandlerThread("ScreenCapturer").apply { start() }
    private val handler = Handler(handlerThread.looper)
    private var closed = false

    init {
        val metrics = currentMetrics()
        screenDpi = metrics.densityDpi
        lastScreenW = metrics.widthPixels
        lastScreenH = metrics.heightPixels
        targetHeight = computeTargetHeight(metrics)
    }

    private fun currentMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun computeTargetHeight(metrics: DisplayMetrics): Int {
        val scale = TARGET_WIDTH.toFloat() / metrics.widthPixels.coerceAtLeast(1)
        return ((metrics.heightPixels * scale).toInt() / 2 * 2).coerceAtLeast(2)
    }

    /** 屏幕旋转/分辨率变化时更新目标尺寸；返回是否发生变化。 */
    private fun refreshMetrics(): Boolean {
        val m = currentMetrics()
        if (m.widthPixels == lastScreenW && m.heightPixels == lastScreenH) return false
        lastScreenW = m.widthPixels
        lastScreenH = m.heightPixels
        screenDpi = m.densityDpi
        targetHeight = computeTargetHeight(m)
        Log.d(TAG, "屏幕尺寸变化，目标输出 ${targetWidth}x$targetHeight")
        return true
    }

    /**
     * 采集一帧。失败返回 null。
     * 调用方用完必须调 [CaptureResult.recycle]。
     */
    fun capture(projection: MediaProjection): CaptureResult? {
        if (closed) return null
        return try {
            if (refreshMetrics()) rebuildReader(projection)
            ensureDisplay(projection)
            var reader = imageReader ?: return null

            var image = acquireLatest(reader)
            if (image == null) {
                // 静态画面 / Surface 被丢弃时可能没有新帧：重绑一次 Surface 强制刷新
                Log.w(TAG, "未取到有效帧，尝试重绑 Surface 后再取")
                if (rebuildReader(projection)) {
                    reader = imageReader ?: return null
                    image = acquireLatest(reader)
                }
            }
            if (image == null) {
                Log.w(TAG, "未取到有效帧（${targetWidth}x$targetHeight）")
                return null
            }
            return image.use { img -> convert(img) }
        } catch (e: Exception) {
            Log.e(TAG, "截屏失败", e)
            // 失败后重建一次再试（不把坏掉的 reader/display 一直复用）
            return try {
                if (rebuildReader(projection)) {
                    val reader = imageReader ?: return null
                    val image = acquireLatest(reader) ?: return null
                    image.use { img -> convert(img) }
                } else null
            } catch (e2: Exception) {
                Log.e(TAG, "截屏恢复失败", e2)
                null
            }
        }
    }

    private fun convert(image: android.media.Image): CaptureResult {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * targetWidth

        val raw = Bitmap.createBitmap(
            targetWidth + rowPadding / pixelStride,
            targetHeight,
            Bitmap.Config.ARGB_8888
        )
        raw.copyPixelsFromBuffer(buffer)

        val bitmap = if (raw.width != targetWidth) {
            val cropped = Bitmap.createBitmap(raw, 0, 0, targetWidth, targetHeight)
            raw.recycle()
            cropped
        } else raw

        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        return CaptureResult(output.toByteArray(), bitmap)
    }

    /** 兼容旧调用点：只需要字节流时使用。 */
    fun captureScreen(projection: MediaProjection): ByteArray? {
        val result = capture(projection) ?: return null
        return try {
            result.jpegBytes
        } finally {
            result.recycle()
        }
    }

    private fun newReader(): ImageReader =
        ImageReader.newInstance(targetWidth, targetHeight, PixelFormat.RGBA_8888, 2)

    /**
     * 确保 ImageReader + VirtualDisplay 存在。
     * 优先在已有 VirtualDisplay 上更换 Surface（Android 14 一个 token 只能 create 一次）。
     */
    private fun ensureDisplay(projection: MediaProjection) {
        if (imageReader != null && virtualDisplay != null) return

        if (virtualDisplay == null) {
            runCatching { imageReader?.close() }
            imageReader = null
            val reader = newReader()
            val display = runCatching {
                projection.createVirtualDisplay(
                    "FocusGuardCapture",
                    targetWidth, targetHeight, screenDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )
            }.onFailure { Log.e(TAG, "创建虚拟显示失败", it) }.getOrNull()
            if (display == null) {
                runCatching { reader.close() }
                return
            }
            imageReader = reader
            virtualDisplay = display
            Log.d(TAG, "VirtualDisplay 就绪 ${targetWidth}x$targetHeight")
        } else {
            // display 还在但 reader 没了 → 直接换 Surface
            if (!attachNewReader()) Log.w(TAG, "VirtualDisplay 存在但重绑 Surface 失败")
        }
    }

    /** 在已有 VirtualDisplay 上换新的 ImageReader + Surface，并按当前方向 resize。 */
    private fun attachNewReader(): Boolean {
        val display = virtualDisplay ?: return false
        val old = imageReader
        imageReader = null
        runCatching { old?.close() }
        val reader = newReader()
        val ok = runCatching {
            display.resize(targetWidth, targetHeight, screenDpi)
            display.setSurface(reader.surface)
            true
        }.onFailure { Log.w(TAG, "重绑 Surface 失败：${it.message}") }.getOrDefault(false)
        if (ok) {
            imageReader = reader
            return true
        }
        runCatching { reader.close() }
        // Surface 换不上去 → 释放 VirtualDisplay，下次 capture 会尝试重新 create
        runCatching { display.release() }
        virtualDisplay = null
        return false
    }

    /** 重建 reader/surface；Android 14 上不重建 VirtualDisplay。 */
    private fun rebuildReader(projection: MediaProjection): Boolean {
        if (attachNewReader()) return true
        // VirtualDisplay 已被释放：尝试重新创建（低版本可行；Android 14 可能抛异常）
        ensureDisplay(projection)
        return imageReader != null
    }

    /**
     * 等待一帧可用。VirtualDisplay 刚建立时首帧需要一点时间，
     * 用监听器等待而不是固定 sleep，既更快也更可靠。
     */
    private fun acquireLatest(reader: ImageReader): android.media.Image? {
        reader.acquireLatestImage()?.let { return it }

        val latch = CountDownLatch(1)
        reader.setOnImageAvailableListener({ latch.countDown() }, handler)
        try {
            latch.await(ACQUIRE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            reader.setOnImageAvailableListener(null, handler)
        }
        return reader.acquireLatestImage()
    }

    override fun close() {
        closed = true
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        imageReader = null
        handlerThread.quitSafely()
    }
}
