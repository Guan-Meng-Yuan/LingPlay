package com.shilapi.xcertplay.media

import android.util.Log
import java.io.Closeable

/** One active mono call canceller; the uplink owns its processing and teardown. */
internal interface CallEchoCanceller : Closeable {
    val frameSamples: Int
    fun process(frame: ByteArray, reference: ShortArray): Boolean
}

/**
 * SpeexDSP's acoustic echo canceller with residual echo suppression, for 16-bit mono call audio.
 * Apple expects the accessory to cancel echo; head units that play third-party calls as music do
 * not run their own canceller on them, so the far end otherwise hears itself.
 */
internal class SpeexEchoCanceller private constructor(
    private var handle: Long,
    override val frameSamples: Int,
    private val subFrameSamples: Int = frameSamples,
) : CallEchoCanceller {
    private val mic = ShortArray(subFrameSamples)
    private val ref = ShortArray(subFrameSamples)
    private val out = ShortArray(subFrameSamples)

    /** Cancels [reference]'s echo from one PCM16LE [frame] in place; false leaves the frame untouched. */
    @Synchronized
    override fun process(frame: ByteArray, reference: ShortArray): Boolean {
        if (handle == 0L || frame.size < frameSamples * 2 || reference.size < frameSamples) return false
        var base = 0
        while (base + subFrameSamples <= frameSamples) {
            for (i in 0 until subFrameSamples) {
                val sampleIdx = base + i
                mic[i] = ((frame[2 * sampleIdx + 1].toInt() shl 8) or (frame[2 * sampleIdx].toInt() and 0xff)).toShort()
                ref[i] = reference[sampleIdx]
            }
            if (!nativeProcess(handle, mic, ref, out)) return false
            for (i in 0 until subFrameSamples) {
                val sampleIdx = base + i
                frame[2 * sampleIdx] = out[i].toInt().toByte()
                frame[2 * sampleIdx + 1] = (out[i].toInt() shr 8).toByte()
            }
            base += subFrameSamples
        }
        return true
    }

    @Synchronized
    override fun close() {
        val current = handle
        handle = 0L
        if (current != 0L) nativeDestroy(current)
    }

    companion object {
        private const val TAG = "xcertplay-usb"
        private const val ECHO_SUPPRESS_DB = -40
        private const val ECHO_SUPPRESS_ACTIVE_DB = -15
        const val STARLIGHT_ECHO_SUPPRESS_DB = -60
        const val STARLIGHT_ECHO_SUPPRESS_ACTIVE_DB = -35

        val available: Boolean by lazy {
            runCatching { System.loadLibrary("speex_echo"); true }
                .onFailure { Log.w(TAG, "echo canceller library unavailable", it) }
                .getOrDefault(false)
        }

        /** Null when the native library is missing or the canceller cannot start. */
        fun create(
            frameSamples: Int,
            sampleRate: Int,
            tailMillis: Int,
            suppressDb: Int = ECHO_SUPPRESS_DB,
            suppressActiveDb: Int = ECHO_SUPPRESS_ACTIVE_DB,
            subFrames: Int = 1,
        ): SpeexEchoCanceller? {
            if (!available || frameSamples <= 0) return null
            val splits = if (subFrames > 1 && frameSamples % subFrames == 0) subFrames else 1
            val subFrame = frameSamples / splits
            val filter = maxOf(subFrame, sampleRate * tailMillis / 1000)
            val handle = runCatching {
                nativeCreate(subFrame, filter, sampleRate, suppressDb, suppressActiveDb)
            }.getOrDefault(0L)
            return if (handle == 0L) null else SpeexEchoCanceller(handle, frameSamples, subFrame)
        }

        @JvmStatic external fun nativeCreate(frame: Int, filter: Int, rate: Int, suppress: Int, suppressActive: Int): Long
        @JvmStatic external fun nativeProcess(handle: Long, mic: ShortArray, reference: ShortArray, out: ShortArray): Boolean
        @JvmStatic external fun nativeDestroy(handle: Long)
    }
}
