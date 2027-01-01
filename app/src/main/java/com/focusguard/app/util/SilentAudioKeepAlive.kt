package com.focusguard.app.util

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * 守护期间循环播放 1 秒静音（USAGE_MEDIA，STATIC 循环）。
 *
 * 思路同 DSH Go 的「静音音频保护」（AndroidBackgroundResources.kt）：
 * 部分国产 ROM（华为/荣耀等）会把正在播放音频的进程当成活跃进程，从而减少
 * 划掉最近任务 / 一键清理时被杀的概率。不需要麦克风、不申请音频焦点，
 * 也不影响其他 App 的录音/通话/朗读；只略增耗电。
 */
object SilentAudioKeepAlive {

    private const val TAG = "SilentAudioKeepAlive"

    private var audio: AudioTrack? = null

    val isPlaying: Boolean
        @Synchronized get() = audio?.playState == AudioTrack.PLAYSTATE_PLAYING

    @Synchronized
    fun setActive(active: Boolean) {
        if (active) start() else stop()
    }

    @Synchronized
    private fun start() {
        if (audio != null) return
        val rate = 16_000
        var candidate: AudioTrack? = null
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(rate * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            candidate = track
            if (track.write(ShortArray(rate), 0, rate) != rate) {
                runCatching { track.release() }
                Log.w(TAG, "写入静音缓冲失败")
                return
            }
            if (track.setLoopPoints(0, rate, -1) != AudioTrack.SUCCESS) {
                runCatching { track.release() }
                Log.w(TAG, "设置循环播放失败")
                return
            }
            track.play()
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.release() }
                Log.w(TAG, "静音音频未进入播放态")
                return
            }
            audio = track
            Log.d(TAG, "静音音频保活已启动")
        } catch (t: Throwable) {
            runCatching { candidate?.release() }
            Log.w(TAG, "启动静音音频保活失败：${t.message}")
        }
    }

    @Synchronized
    private fun stop() {
        val track = audio ?: return
        audio = null
        runCatching { track.stop() }
        runCatching { track.release() }
        Log.d(TAG, "静音音频保活已停止")
    }
}
