package com.shilapi.xcertplay.media

import android.util.Log

/**
 * WebRTC AEC3 (Acoustic Echo Canceller 3) implementation of [CallEchoCanceller].
 *
 * Processes CarPlay 20 ms mono PCM frames as two 10 ms subframes in WebRTC's native
 * float int16 range (`-32768f..32767f`), using AEC3's built-in delay estimator, shadow filter,
 * double-talk protection, and nonlinear residual echo suppressor.
 */
internal class WebRtcEchoCanceller private constructor(
    private val bridge: WebRtcAec3Bridge,
    override val frameSamples: Int,
) : CallEchoCanceller {
    private val subFrameSamples = bridge.frameSamples10Ms
    private val mic10Ms = FloatArray(subFrameSamples)
    private val ref10Ms = FloatArray(subFrameSamples)

    @Synchronized
    override fun process(frame: ByteArray, reference: ShortArray): Boolean {
        if (frame.size < frameSamples * 2 || reference.size < frameSamples) return false
        var base = 0
        while (base + subFrameSamples <= frameSamples) {
            for (i in 0 until subFrameSamples) {
                val idx = base + i
                mic10Ms[i] = ((frame[2 * idx + 1].toInt() shl 8) or (frame[2 * idx].toInt() and 0xff)).toShort().toFloat()
                ref10Ms[i] = reference[idx].toFloat()
            }
            if (!bridge.process10Ms(mic10Ms, ref10Ms)) return false
            for (i in 0 until subFrameSamples) {
                val idx = base + i
                val sample = mic10Ms[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                frame[2 * idx] = sample.toByte()
                frame[2 * idx + 1] = (sample shr 8).toByte()
            }
            base += subFrameSamples
        }
        return true
    }

    /** Formats WebRTC AEC3's internal ERL/ERLE/delay metrics for diagnostic logging. */
    fun metricsSummary(): String {
        val m = runCatching { bridge.metrics }.getOrNull() ?: return ""
        if (m.size < 3) return ""
        return String.format(
            java.util.Locale.US,
            " aec3Erl=%.1fdB aec3Erle=%.1fdB aec3Delay=%dms",
            m[0],
            m[1],
            m[2].toInt(),
        )
    }

    @Synchronized
    override fun close() {
        bridge.close()
    }

    companion object {
        private const val TAG = "xcertplay-usb"

        /**
         * Creates a WebRTC AEC3 canceller for 16/32/48 kHz mono frames that are whole multiples of 10 ms.
         * [defaultDelayBlocks] is in 4 ms AEC3 blocks (e.g. 5 blocks = 20 ms after reference alignment).
         */
        fun create(
            frameSamples: Int,
            sampleRate: Int,
            defaultDelayBlocks: Int = 5,
            audioBufferDelayMs: Int = 20,
        ): WebRtcEchoCanceller? {
            if (sampleRate != 16_000 && sampleRate != 32_000 && sampleRate != 48_000) return null
            val subFrame = sampleRate / 100
            if (frameSamples <= 0 || frameSamples % subFrame != 0) return null
            val bridge = runCatching { WebRtcAec3Bridge.create(sampleRate, defaultDelayBlocks) }
                .onFailure { Log.w(TAG, "WebRTC AEC3 unavailable", it) }
                .getOrNull() ?: return null
            if (audioBufferDelayMs >= 0) {
                runCatching { bridge.setAudioBufferDelay(audioBufferDelayMs) }
            }
            Log.i(TAG, "Microphone: WebRTC AEC3 initialized rate=$sampleRate frameSamples=$frameSamples")
            return WebRtcEchoCanceller(bridge, frameSamples)
        }
    }
}
