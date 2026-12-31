package com.focusguard.app.capture

import android.graphics.Bitmap
import com.focusguard.app.access.GuardAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * 无障碍截屏：不建立 MediaProjection 会话。
 *
 * 为什么不用 MediaProjection 做首选：常驻的屏幕捕获会话会让系统/部分 ROM
 * 把通知正文替换成「内容已隐藏」（用户实测「开了守护后看不到微信内容」），
 * 而且每次启动都要用户点「共享屏幕」。无障碍截图两者都没有。
 *
 * 失败一律返回 null（未授权、低版本、被系统限流），调用方回退到投影截屏。
 */
object AccessibilityCapturer {

    /** 与 [ScreenCapturer] 保持同一档输出：宽 640、JPEG 55。 */
    private const val TARGET_WIDTH = 640
    private const val JPEG_QUALITY = 55

    suspend fun capture(): CaptureResult? {
        val bitmap = shot() ?: return null
        return try {
            val scaled = if (bitmap.width > TARGET_WIDTH) {
                val h = (bitmap.height.toFloat() * TARGET_WIDTH / bitmap.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, TARGET_WIDTH, h, true).also {
                    if (it !== bitmap && !bitmap.isRecycled) bitmap.recycle()
                }
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            CaptureResult(out.toByteArray(), scaled)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            null
        }
    }

    private val failureCount = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var warned = false

    private fun resetFailure() {
        failureCount.set(0)
    }

    /** 最近一次截屏失败的错误码（0=成功，3=限流，具体含义见系统常量）。 */
    fun lastCaptureError(): Int = lastErrorCode

    /** 有的机型/ROM 不支持无障碍截图，或当前应用禁止截屏：连续失败就提示用户改用共享屏幕。 */
    private fun noteFailure(context: android.content.Context, code: Int) {
        if (failureCount.incrementAndGet() < 3 || warned) return
        warned = true
        runCatching {
            com.focusguard.app.data.LogStore(context).addLog(
                com.focusguard.app.data.DetectionLog(
                    timestamp = System.currentTimeMillis(),
                    classification = "NEUTRAL",
                    confidence = 0f,
                    reason = "无障碍截图连续失败（错误码 $code）。如当前应用禁止截屏，请改用共享屏幕模式或使用应用管控",
                    action = "NONE",
                    source = "ERROR",
                    appLabel = "无障碍截图"
                )
            )
        }
    }

    /** Android 14 起截屏有 ~333ms 频率限制，被限流时返回这个错误码（不是"不支持"）。 */
    private const val ERROR_INTERVAL_TIME_SHORT = 3
    private const val THROTTLE_RETRY_DELAY_MS = 400L

    /** 最近一次失败的错误码，供 [shot] 判断是否只是被限流。 */
    @Volatile
    private var lastErrorCode = 0

    private suspend fun shot(): Bitmap? {
        val first = shotOnce()
        if (first != null) return first
        // 被限流就等过窗口再试一次：否则这一轮直接变成「屏幕内容不可用」，
        // 用户看到的是"检测漏了一次"，而不是"这次调用太密"。
        if (lastErrorCode != ERROR_INTERVAL_TIME_SHORT) return null
        kotlinx.coroutines.delay(THROTTLE_RETRY_DELAY_MS)
        return shotOnce()
    }

    private suspend fun shotOnce(): Bitmap? = withContext(Dispatchers.Main) {
        val service = GuardAccessibilityService.instance ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            val resumed = java.util.concurrent.atomic.AtomicBoolean(false)
            fun finish(bmp: Bitmap?) {
                if (resumed.compareAndSet(false, true) && cont.isActive) cont.resume(bmp)
            }
            try {
                service.captureScreenshot { bmp, errorCode ->
                    lastErrorCode = if (bmp == null) errorCode else 0
                    if (bmp == null) {
                        // 限流属于正常节流，不计入「连续失败 3 次 ⇒ 提示改用共享屏幕」
                        if (errorCode != ERROR_INTERVAL_TIME_SHORT) noteFailure(service, errorCode)
                    } else {
                        resetFailure()
                    }
                    finish(bmp)
                }
            } catch (t: Throwable) {
                noteFailure(service, -1)
                finish(null)
            }
        }
    }
}
