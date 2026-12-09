package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.compat.AudioFocusRequestCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Desay / Ling OS car-audio bridge for Wuling Starlight (`spm8666p2_64_car`).
 *
 * The head unit never attaches the Android `usb_phone_call` BUS for CarPlay. Native Bluetooth
 * phone instead tags [AudioAttributes] with `key_car_audio_type` (`bt_phone` / `bt_ring`) through
 * `SvCarAudioManager`, keeps `MODE_NORMAL`, requests transient focus with those attrs, and lets the
 * vendor volume path (not `STREAM_VOICE_CALL` alone) drive the amp and wheel UI. CarPlay uses the
 * matching `cp_*` types from the same manager.
 */
internal object StarlightCarAudio {
    const val DEVICE = "spm8666p2_64_car"

    const val TYPE_CP_PHONE = "cp_phone"
    const val TYPE_CP_RING = "cp_ring"
    const val TYPE_CP_MEDIA = "cp_media"
    const val TYPE_CP_NAVI = "cp_navi"
    const val TYPE_CP_SIRI = "cp_siri"

    /**
     * Desay OEM legacy stream index for navigation (see `dumpsys audio`: STREAM_NAVIGATION).
     * Public Android APIs stop at ACCESSIBILITY; this ROM extends the table.
     */
    const val STREAM_NAVIGATION = 11

    /**
     * Soft PCM boost for CarPlay telephony on this ROM. Keep at 0 dB so loud far-end speech does
     * not clip digitally (nonlinear clipping breaks linear AEC); use the 0–39 wheel volume instead.
     */
    const val CALL_SOFT_GAIN_DB = 0

    private const val TAG = "xcertplay-usb"
    private const val MANAGER = "com.desaysv.ivi.platformadapter.app.audio.SvCarAudioManager"

    private val phoneSessions = AtomicInteger(0)
    private val navigationSessions = AtomicInteger(0)
    private val focusLock = Any()
    private var phoneFocus: AudioFocusRequestCompat? = null
    private var restoredVoiceVolume: Int? = null
    private var volumeControlForced = false
    /** Legacy stream forced for navigation while [navigationSessions] > 0 (Starlight: 11). */
    private var forcedNavigationStream: Int? = null

    fun isStarlight(device: String = Build.DEVICE): Boolean = device == DEVICE

    /**
     * Vendor car-audio type for a CarPlay **playback** stream, or null for plain Android routing.
     * Telephony uses `cp_phone`. Siri speech is intentionally omitted: tagging `cp_siri` put the
     * reply on `tags=stream=vr` instead of the media speaker; Starlight plays Siri on STREAM_MUSIC
     * and keeps the mic on VOICE_RECOGNITION (see [AndroidMediaSink] AudioRenderer).
     */
    fun typeFor(audioType: String, device: String = Build.DEVICE): String? {
        if (!isStarlight(device)) return null
        return when (audioType.lowercase()) {
            "telephony" -> TYPE_CP_PHONE
            else -> null
        }
    }

    /** True when this CarPlay stream is Siri/assistant speech that should play on the media speaker. */
    fun playSpeechOnMedia(audioType: String, device: String = Build.DEVICE): Boolean =
        isStarlight(device) && audioType.equals("speechrecognition", ignoreCase = true)

    /**
     * Tags attributes the way SGMW BT phone does (`setAttrCarAudioType` / `setCarAttr`).
     * Returns [attributes] unchanged when the platform jar is missing (unit tests, other cars).
     */
    fun tagAttributes(attributes: AudioAttributes, type: String): AudioAttributes {
        if (!isStarlight()) return attributes
        return runCatching {
            val clazz = Class.forName(MANAGER)
            val tagged = runCatching {
                clazz.getMethod("setAttrCarAudioType", AudioAttributes::class.java, String::class.java)
                    .invoke(null, attributes, type) as AudioAttributes
            }.getOrElse {
                val map = hashMapOf<Any, Any>("key_car_audio_type" to type)
                clazz.getMethod("setCarAttr", AudioAttributes::class.java, HashMap::class.java)
                    .invoke(null, attributes, map) as AudioAttributes
            }
            Log.i(TAG, "Audio: starlight tagged type=$type attr=$tagged")
            tagged
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight tag type=$type failed", error)
            attributes
        }
    }

    /** Tell the MCU which car-audio source owns the amp. */
    fun setStreamToMcu(context: Context?, type: String): Boolean {
        val manager = manager(context) ?: return false
        return runCatching {
            val ok = manager.javaClass.getMethod("setStreamToMcu", String::class.java)
                .invoke(manager, type) as Boolean
            Log.i(TAG, "Audio: starlight setStreamToMcu type=$type ok=$ok")
            ok
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight setStreamToMcu type=$type failed", error)
            false
        }
    }

    fun switchEcnr(context: Context?, type: String, enabled: Boolean): Boolean {
        val manager = manager(context) ?: return false
        return runCatching {
            manager.javaClass.getMethod("switchEcnrStatus", String::class.java, Boolean::class.javaPrimitiveType)
                .invoke(manager, type, enabled)
            Log.i(TAG, "Audio: starlight switchEcnr type=$type enabled=$enabled")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight switchEcnr type=$type failed", error)
            false
        }
    }

    /**
     * Enter the Starlight phone amp path without Android MODE_IN_COMMUNICATION (native BT stays NORMAL).
     * Requests transient focus with tagged `cp_phone` attrs (same shape as SGMWBTPhone) and unmutes
     * STREAM_VOICE_CALL when the index is stuck at 0 — otherwise the tagged track plays silence.
     * Also forces the volume-control stream onto voice call: with only `cp_phone` focus the OEM sets
     * volControlStream=0x1000000 and MediaSession throws "Bad stream type", so the wheel shows no bar.
     * Do not also adjust volume from SvKeyPolicy — that would step twice per press.
     */
    fun enterPhone(context: Context?, type: String = TYPE_CP_PHONE, enableEcnr: Boolean = true): Boolean {
        if (!isStarlight()) return false
        val first = phoneSessions.getAndIncrement() == 0
        if (!first) return true
        val mcu = setStreamToMcu(context, type)
        val ecnr = switchEcnr(context, type, enableEcnr)
        val focus = requestPhoneFocus(context, type)
        val volume = ensureVoiceVolume(context)
        val control = forcePhoneVolumeControl(context)
        return mcu || ecnr || focus || volume || control
    }

    fun leavePhone(context: Context?, type: String = TYPE_CP_PHONE) {
        if (!isStarlight()) return
        val remaining = phoneSessions.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        if (remaining != 0) return
        // Phone wins over navigation while active; hand the wheel back to nav if still speaking.
        restoreVolumeControlAfterPhone(context)
        switchEcnr(context, type, false)
        abandonPhoneFocus(context)
        restoreVoiceVolume(context)
        // Native BT abandons focus rather than forcing a media source here; leave MCU idle.
        runCatching {
            val manager = manager(context) ?: return
            manager.javaClass.getMethod("setMediaNoneToMcu").invoke(manager)
        }
    }

    /**
     * While CarPlay navigation guidance is writing PCM, steer OEM wheel volume onto the navigation
     * legacy stream (Starlight: `STREAM_NAVIGATION` / 11). Guidance overlays media without taking
     * shared audio focus, so without this the KeyPolicy/MediaSession path keeps adjusting music.
     * Phone sessions still win; do not also register SvKeyPolicy for volume.
     */
    fun enterNavigation(context: Context?, streamType: Int): Boolean {
        if (!isStarlight()) return false
        if (streamType < 0) return false
        navigationSessions.getAndIncrement()
        forcedNavigationStream = streamType
        if (phoneSessions.get() != 0) {
            Log.i(TAG, "Audio: starlight nav volume deferred to phone streamType=$streamType")
            return true
        }
        return forceVolumeControl(context, streamType, "nav streamType=$streamType")
    }

    fun leaveNavigation(context: Context?) {
        if (!isStarlight()) return
        val remaining = navigationSessions.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        if (remaining != 0) return
        forcedNavigationStream = null
        if (phoneSessions.get() != 0) return
        clearVolumeControl(context)
    }

    /** Mirror SGMWBTPhone `requestPhoneAudio`: GAIN_TRANSIENT + tagged phone attributes. */
    private fun requestPhoneFocus(context: Context?, type: String): Boolean {
        val app = context?.applicationContext ?: return false
        val audio = app.getSystemService(AudioManager::class.java) ?: return false
        val attrs = tagAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
            type,
        )
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            Log.i(TAG, "Audio: starlight phone focus change=$change type=$type")
        }
        val request = AudioFocusRequestCompat(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            attrs,
            listener,
            Handler(Looper.getMainLooper()),
        )
        return synchronized(focusLock) {
            phoneFocus?.abandon(audio)
            phoneFocus = request
            val result = request.request(audio)
            val ok = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            Log.i(TAG, "Audio: starlight phone focus type=$type granted=$result")
            ok
        }
    }

    private fun abandonPhoneFocus(context: Context?) {
        val app = context?.applicationContext ?: return
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        synchronized(focusLock) {
            val held = phoneFocus ?: return
            phoneFocus = null
            runCatching { held.abandon(audio) }
            Log.i(TAG, "Audio: starlight phone focus abandoned")
        }
    }

    /**
     * Tagged `stream=phone` tracks follow STREAM_VOICE_CALL. On this ROM the speaker index is often
     * left at 0 after Bluetooth calls, so CarPlay writes PCM into a muted stream. Raise it once and
     * remember the previous index for restore.
     */
    private fun ensureVoiceVolume(context: Context?): Boolean {
        val app = context?.applicationContext ?: return false
        val audio = app.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            val current = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            if (current > 0) {
                restoredVoiceVolume = null
                Log.i(TAG, "Audio: starlight voice volume already=$current")
                return false
            }
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).coerceAtLeast(1)
            val music = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
            val target = when {
                music > 0 -> music.coerceAtMost(max)
                else -> (max * 2 / 5).coerceIn(1, max)
            }
            restoredVoiceVolume = current
            audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, target, 0)
            val now = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            Log.i(TAG, "Audio: starlight voice volume $current -> $now (target=$target max=$max)")
            now > 0
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight voice volume ensure failed", error)
            false
        }
    }

    private fun restoreVoiceVolume(context: Context?) {
        val previous = restoredVoiceVolume ?: return
        restoredVoiceVolume = null
        val app = context?.applicationContext ?: return
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, previous, 0)
            Log.i(TAG, "Audio: starlight voice volume restored to $previous")
        }
    }

    /**
     * OEM maps active `tags=stream=phone` focus to volControlStream=0x1000000, which
     * AudioService.ensureValidStreamType rejects. Point wheel volume at STREAM_VOICE_CALL instead.
     */
    private fun forcePhoneVolumeControl(context: Context?): Boolean =
        forceVolumeControl(context, AudioManager.STREAM_VOICE_CALL, "STREAM_VOICE_CALL")

    private fun forceVolumeControl(context: Context?, streamType: Int, label: String): Boolean {
        val app = context?.applicationContext ?: return false
        val audio = app.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            audio.javaClass.getMethod("forceVolumeControlStream", Int::class.javaPrimitiveType)
                .invoke(audio, streamType)
            volumeControlForced = true
            Log.i(TAG, "Audio: starlight forceVolumeControlStream $label")
            true
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight forceVolumeControlStream $label failed", error)
            false
        }
    }

    /**
     * After a call (or a bad clear), restore the OEM default volume-control stream.
     * Safe while media is playing: no-op when a phone or navigation session is still open.
     */
    fun ensureDefaultVolumeControl(context: Context?) {
        if (!isStarlight()) return
        if (phoneSessions.get() != 0) return
        if (navigationSessions.get() != 0) {
            val stream = forcedNavigationStream ?: return
            forceVolumeControl(context, stream, "nav streamType=$stream")
            return
        }
        clearVolumeControl(context)
    }

    private fun restoreVolumeControlAfterPhone(context: Context?) {
        val navStream = forcedNavigationStream.takeIf { navigationSessions.get() != 0 }
        if (navStream != null) {
            forceVolumeControl(context, navStream, "nav streamType=$navStream")
        } else {
            clearVolumeControl(context)
        }
    }

    private fun clearVolumeControl(context: Context?) {
        volumeControlForced = false
        val app = context?.applicationContext ?: return
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            // AOSP AudioService clears with -1. USE_DEFAULT_STREAM_TYPE is Integer.MIN_VALUE;
            // storing that as volControlStream makes every MediaSession volume key throw
            // "Bad stream type -2147483648" and show no bar — the post-call media regression.
            audio.javaClass.getMethod("forceVolumeControlStream", Int::class.javaPrimitiveType)
                .invoke(audio, VOLUME_CONTROL_STREAM_DEFAULT)
            Log.i(TAG, "Audio: starlight forceVolumeControlStream cleared")
        }.onFailure { error ->
            Log.w(TAG, "Audio: starlight forceVolumeControlStream clear failed", error)
        }
    }

    /** Matches AudioService's clear sentinel for forceVolumeControlStream, not USE_DEFAULT_STREAM_TYPE. */
    private const val VOLUME_CONTROL_STREAM_DEFAULT = -1

    private fun manager(context: Context?): Any? {
        val app = context?.applicationContext ?: return null
        if (!isStarlight()) return null
        return runCatching {
            val clazz = Class.forName(MANAGER)
            clazz.getMethod("get", Context::class.java).invoke(null, app)
        }.getOrElse { error ->
            Log.w(TAG, "Audio: starlight SvCarAudioManager unavailable", error)
            null
        }
    }
}
