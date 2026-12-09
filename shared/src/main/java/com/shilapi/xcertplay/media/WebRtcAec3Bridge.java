package com.shilapi.xcertplay.media;

import cn.enaium.webrtc.aec3.Jni;
import cn.enaium.webrtc.aec3.NativeLoader;

/**
 * Pure-Java bridge to {@code cn.enaium.webrtc:webrtc-aec3-kmp-android} so Kotlin 2.2
 * compiles without reading Kotlin 2.4 metadata from the prebuilt artifact.
 */
final class WebRtcAec3Bridge {
    private static volatile boolean loaded = false;

    private final int sampleRate;
    private final int frameSamples10Ms;
    private long configPtr;
    private long envPtr;
    private long factoryPtr;
    private long echoPtr;
    private long renderBufPtr;
    private long captureAnalyzeBufPtr;
    private long captureBufPtr;

    private WebRtcAec3Bridge(
            int sampleRate,
            int frameSamples10Ms,
            long configPtr,
            long envPtr,
            long factoryPtr,
            long echoPtr,
            long renderBufPtr,
            long captureAnalyzeBufPtr,
            long captureBufPtr
    ) {
        this.sampleRate = sampleRate;
        this.frameSamples10Ms = frameSamples10Ms;
        this.configPtr = configPtr;
        this.envPtr = envPtr;
        this.factoryPtr = factoryPtr;
        this.echoPtr = echoPtr;
        this.renderBufPtr = renderBufPtr;
        this.captureAnalyzeBufPtr = captureAnalyzeBufPtr;
        this.captureBufPtr = captureBufPtr;
    }

    static boolean ensureLoaded() {
        if (loaded) return true;
        synchronized (WebRtcAec3Bridge.class) {
            if (loaded) return true;
            try {
                NativeLoader.INSTANCE.load();
                loaded = true;
                return true;
            } catch (Throwable ignored) {
                try {
                    System.loadLibrary("webrtc_aec3_jni");
                    loaded = true;
                    return true;
                } catch (Throwable ignored2) {
                    return false;
                }
            }
        }
    }

    static WebRtcAec3Bridge create(int sampleRate, int defaultDelayBlocks) {
        if (sampleRate != 16000 && sampleRate != 32000 && sampleRate != 48000) return null;
        if (!ensureLoaded()) return null;
        Jni jni = Jni.INSTANCE;
        long config = 0L;
        long env = 0L;
        long factory = 0L;
        long echo = 0L;
        long render = 0L;
        long captureAnalyze = 0L;
        long capture = 0L;
        try {
            config = jni.configCreateDefault();
            if (config == 0L) throw new IllegalStateException("configCreateDefault failed");
            if (defaultDelayBlocks > 0) {
                jni.configSetDelayDefaultDelay(config, defaultDelayBlocks);
            }
            // Fast initial convergence for car calls; shadow filter protects double-talk.
            jni.configSetFilterInitialStateSeconds(config, 0.5f);
            jni.configSetFilterConservativeInitialPhase(config, false);
            env = jni.environmentCreate();
            factory = jni.factoryCreateWithConfig(config);
            echo = jni.echoControlCreate(factory, env, sampleRate, 1, 1);
            render = jni.audioBufferCreate(sampleRate, 1);
            captureAnalyze = jni.audioBufferCreate(sampleRate, 1);
            capture = jni.audioBufferCreate(sampleRate, 1);
            if (env == 0L || factory == 0L || echo == 0L || render == 0L || captureAnalyze == 0L || capture == 0L) {
                throw new IllegalStateException("AEC3 native handle creation returned 0");
            }
            return new WebRtcAec3Bridge(sampleRate, sampleRate / 100, config, env, factory, echo, render, captureAnalyze, capture);
        } catch (Throwable error) {
            destroyAll(config, env, factory, echo, render, captureAnalyze, capture);
            return null;
        }
    }

    int getFrameSamples10Ms() {
        return frameSamples10Ms;
    }

    int getSampleRate() {
        return sampleRate;
    }

    synchronized boolean process10Ms(float[] captureInOut, float[] renderIn) {
        if (echoPtr == 0L || captureInOut.length < frameSamples10Ms || renderIn.length < frameSamples10Ms) {
            return false;
        }
        Jni jni = Jni.INSTANCE;
        jni.audioBufferWriteChannel(renderBufPtr, 0, renderIn);
        jni.echoControlAnalyzeRender(echoPtr, renderBufPtr);

        // libwebrtc_aec3_jni calls AudioBuffer::SplitIntoFrequencyBands() inside BOTH
        // echoControlAnalyzeCapture and echoControlProcessCapture. Reusing the same AudioBuffer
        // at 32/48 kHz advances its stateful QMF splitting filter twice per 10 ms frame, causing
        // 100 Hz crackling on near-end speech. Use a dedicated buffer for AnalyzeCapture.
        jni.audioBufferWriteChannel(captureAnalyzeBufPtr, 0, captureInOut);
        jni.echoControlAnalyzeCapture(echoPtr, captureAnalyzeBufPtr);

        jni.audioBufferWriteChannel(captureBufPtr, 0, captureInOut);
        jni.echoControlProcessCapture(echoPtr, captureBufPtr, false);

        float[] out = jni.audioBufferReadChannel(captureBufPtr, 0);
        if (out == null || out.length < frameSamples10Ms) return false;
        System.arraycopy(out, 0, captureInOut, 0, frameSamples10Ms);
        return true;
    }

    synchronized double[] getMetrics() {
        if (echoPtr == 0L) return null;
        return Jni.INSTANCE.echoControlGetMetrics(echoPtr);
    }

    synchronized void setAudioBufferDelay(int delayMs) {
        if (echoPtr == 0L) return;
        Jni.INSTANCE.echoControlSetAudioBufferDelay(echoPtr, delayMs);
    }

    synchronized void close() {
        long c = configPtr;
        long e = envPtr;
        long f = factoryPtr;
        long ec = echoPtr;
        long r = renderBufPtr;
        long capAnalyze = captureAnalyzeBufPtr;
        long cap = captureBufPtr;
        configPtr = 0L;
        envPtr = 0L;
        factoryPtr = 0L;
        echoPtr = 0L;
        renderBufPtr = 0L;
        captureAnalyzeBufPtr = 0L;
        captureBufPtr = 0L;
        destroyAll(c, e, f, ec, r, capAnalyze, cap);
    }

    private static void destroyAll(long config, long env, long factory, long echo, long render, long captureAnalyze, long capture) {
        Jni jni = Jni.INSTANCE;
        if (capture != 0L) try { jni.audioBufferDestroy(capture); } catch (Throwable ignored) {}
        if (captureAnalyze != 0L) try { jni.audioBufferDestroy(captureAnalyze); } catch (Throwable ignored) {}
        if (render != 0L) try { jni.audioBufferDestroy(render); } catch (Throwable ignored) {}
        if (echo != 0L) try { jni.echoControlDestroy(echo); } catch (Throwable ignored) {}
        if (factory != 0L) try { jni.factoryDestroy(factory); } catch (Throwable ignored) {}
        if (env != 0L) try { jni.environmentDestroy(env); } catch (Throwable ignored) {}
        if (config != 0L) try { jni.configDestroy(config); } catch (Throwable ignored) {}
    }
}
