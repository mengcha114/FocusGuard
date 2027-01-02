package com.focusguard.app.guardian

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/** 静音音频保活：循环播放 1 秒静音（USAGE_MEDIA，STATIC 循环，不抢音频焦点）。 */
object GuardianSilentAudio {

    private const val TAG = "GuardianAudio"
    private var audio: AudioTrack? = null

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
            if (track.write(ShortArray(rate), 0, rate) != rate ||
                track.setLoopPoints(0, rate, -1) != AudioTrack.SUCCESS
            ) {
                runCatching { track.release() }
                return
            }
            track.play()
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.release() }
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
