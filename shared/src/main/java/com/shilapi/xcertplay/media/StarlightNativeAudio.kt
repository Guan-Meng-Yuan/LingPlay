package com.shilapi.xcertplay.media

import android.media.AudioRecord
import android.media.AudioTimestamp
import android.os.Build
import android.util.Log

/**
 * Native C++ AAudio low-latency capture & Butterworth voice filter for Wuling Starlight (API 28).
 */
internal object StarlightNativeAudio {
    private const val TAG = "xcertplay-usb"

    val available: Boolean by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            false
        } else {
            runCatching { System.loadLibrary("starlight_audio"); true }
                .onFailure { Log.w(TAG, "starlight_audio native library unavailable", it) }
                .getOrDefault(false)
        }
    }

    fun openCapture(sampleRate: Int, channels: Int): StarlightAAudioRecorder? {
        if (!available) return null
        val handle = runCatching { nativeOpenCapture(sampleRate, channels) }.getOrDefault(0L)
        if (handle == 0L) return null
        return StarlightAAudioRecorder(handle, nativeSessionId(handle))
    }

    @JvmStatic external fun nativeOpenCapture(sampleRate: Int, channels: Int): Long
    @JvmStatic external fun nativeSessionId(handle: Long): Int
    @JvmStatic external fun nativeStartCapture(handle: Long): Boolean
    @JvmStatic external fun nativeStopCapture(handle: Long)
    @JvmStatic external fun nativeReadCapture(handle: Long, buffer: ByteArray, offset: Int, sizeBytes: Int): Int
    @JvmStatic external fun nativeGetTimestamp(handle: Long, outPosAndNs: LongArray): Boolean
    @JvmStatic external fun nativeCloseCapture(handle: Long)

    @JvmStatic external fun nativeCreateVoiceFilter(sampleRate: Int, channels: Int, cutoffHz: Double): Long
    @JvmStatic external fun nativeCreateBandpassFilter(sampleRate: Int, channels: Int, lowCutHz: Double, highCutHz: Double): Long
    @JvmStatic external fun nativeProcessVoiceFilter(handle: Long, pcm: ByteArray, offset: Int, length: Int)
    @JvmStatic external fun nativeDestroyVoiceFilter(handle: Long)
}

internal class StarlightAAudioRecorder(
    private var handle: Long,
    override val audioSessionId: Int,
) : MicrophoneRecorder {
    @Volatile private var recording = false
    private val tsOut = LongArray(2)

    override val state: Int
        get() = if (handle != 0L) AudioRecord.STATE_INITIALIZED else AudioRecord.STATE_UNINITIALIZED

    override val recordingState: Int
        get() = if (recording) AudioRecord.RECORDSTATE_RECORDING else AudioRecord.RECORDSTATE_STOPPED

    override fun routedDeviceType(): Int? = 15 // TYPE_BUILTIN_MIC

    override fun startRecording() {
        val h = handle
        if (h == 0L) return
        recording = StarlightNativeAudio.nativeStartCapture(h)
    }

    override fun stop() {
        recording = false
        val h = handle
        if (h != 0L) StarlightNativeAudio.nativeStopCapture(h)
    }

    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
        val h = handle
        if (h == 0L) return AudioRecord.ERROR_INVALID_OPERATION
        return StarlightNativeAudio.nativeReadCapture(h, buffer, offset, size)
    }

    override fun timestamp(into: AudioTimestamp): Boolean {
        val h = handle
        if (h == 0L) return false
        if (!StarlightNativeAudio.nativeGetTimestamp(h, tsOut)) return false
        into.framePosition = tsOut[0]
        into.nanoTime = tsOut[1]
        return true
    }

    override fun release() {
        recording = false
        val h = handle
        handle = 0L
        if (h != 0L) StarlightNativeAudio.nativeCloseCapture(h)
    }
}
