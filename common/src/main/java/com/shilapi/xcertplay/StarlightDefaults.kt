package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.host.R

/**
 * One-time Starlight car defaults. Reinstalls that wipe prefs seed again; USB charging and
 * automatic-appearance choices the driver changes later are left alone.
 */
internal object StarlightDefaults {
    private const val PREF_FILE = "starlight_defaults"
    private const val KEY_SEEDED = "seeded_v1"
    /** Desay STREAM_NAVIGATION — same index as [com.shilapi.xcertplay.media.StarlightCarAudio.STREAM_NAVIGATION]. */
    private const val STREAM_NAVIGATION = 11

    fun ensure(context: Context) {
        val app = context.applicationContext
        val seed = app.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (!seed.getBoolean(KEY_SEEDED, false)) {
            AirPlayPersistence.saveCarBrand(app, CarBrandBadge.WULING.key)
            AirPlayPersistence.saveOemLabel(app, app.getString(R.string.settings_car_brand_wuling))

            val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
            if (!airplay.contains("declare_automatic_appearance")) {
                AirPlayPersistence.saveDeclareAutomaticAppearance(app, false)
            }
            if (!airplay.contains("auto_start_on_boot")) {
                AirPlayPersistence.saveAutoStartOnBoot(app, true)
            }
            if (!airplay.contains("usb_charging_current")) {
                AirPlayPersistence.saveUsbChargingCurrent(app, UsbChargingCurrent.LOW)
            }
            // Same task: Home / another app leaves CarPlay in DiPlay's process with the FGS.
            if (!airplay.contains("carplay_same_task")) {
                AirPlayPersistence.saveCarPlaySameTask(app, true)
            }
            if (!DiPlayPreferences.autoConnect(app) &&
                !app.getSharedPreferences("diplay", Context.MODE_PRIVATE).contains("auto_connect")) {
                DiPlayPreferences.saveAutoConnect(app, true)
            }

            seed.edit().putBoolean(KEY_SEEDED, true).apply()
        }
        // Starlight is wired-only: always keep wireless and Bluetooth auto-connect disabled, default to 60 fps,
        // and keep OEM top/bottom/left bars visible (never hide system bars by default).
        AirPlayPersistence.saveWirelessEnabled(app, false)
        DiPlayPreferences.saveDefaultConnectionMode(app, DefaultConnectionMode.USB)
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, false)
        AirPlayPersistence.saveFps(app, 60)
        AirPlayPersistence.saveHideTopBar(app, false)
        AirPlayPersistence.saveHideBottomBar(app, false)
        // Separately from v1 seed: channel 0 left guidance on usage routing and the wheel on MUSIC.
        ensureNavigationAudioChannel(app)
        ensureSameTaskCarPlay(app)
        ensureCallEchoCancellation(app)
        ensureSpeechWithoutLowRates(app)
        ensureCallVoiceFilter(app)
        ensureLocationReporting(app)
    }

    private fun ensureNavigationAudioChannel(app: Context) {
        if (AirPlayPersistence.loadNavigationAudioChannel(app) != 0) return
        AirPlayPersistence.saveNavigationAudioChannel(app, STREAM_NAVIGATION)
    }

    private fun ensureSameTaskCarPlay(app: Context) {
        val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        if (airplay.contains("carplay_same_task")) return
        AirPlayPersistence.saveCarPlaySameTask(app, true)
    }

    private fun ensureCallEchoCancellation(app: Context) {
        val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        if (airplay.contains("call_echo_cancellation")) return
        AirPlayPersistence.saveCallEchoCancellation(app, true)
    }

    private fun ensureSpeechWithoutLowRates(app: Context) {
        val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        if (airplay.contains("speech_without_8_16_khz")) return
        AirPlayPersistence.saveSpeechWithout8And16Khz(app, true)
    }

    private fun ensureCallVoiceFilter(app: Context) {
        val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        if (airplay.contains("call_voice_filter")) return
        AirPlayPersistence.saveCallVoiceFilter(app, true)
    }

    private fun ensureLocationReporting(app: Context) {
        val airplay = app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        if (airplay.contains("location_reporting_enabled")) return
        AirPlayPersistence.saveLocationReportingEnabled(app, true)
    }
}