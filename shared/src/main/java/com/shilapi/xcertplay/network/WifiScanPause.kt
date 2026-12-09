package com.shilapi.xcertplay.network

import android.content.Context
import android.net.wifi.SupplicantState
import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.network.WifiScanPauseSession
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Pauses the head unit's automatic Wi-Fi network search while a Wi-Fi Direct CarPlay session runs, and
 * during a car hotspot session on units that keep their Wi-Fi client searching beside the hotspot.
 *
 * Wi-Fi Direct needs the car's Wi-Fi client switched on. While that client is not joined to a
 * network, BYD firmware searches every band every 10 s (seen on DiLink 3, 4 and 5). The single radio
 * leaves the CarPlay channel for each search, and the iPhone's audio packets sent meanwhile are lost,
 * so music and voice stutter on a 10 s rhythm. The built-in car hotspot usually runs with the client off
 * and is not affected; where the client stays on beside the hotspot, it is paused there too (see
 * [eligible]). Same LAN needs the search, so it never pauses it.
 *
 * Android offers apps no way to do this. Through the approved local adb shell, [WifiScanPauseMain]
 * runs as the shell user and turns off the framework's automatic joining, which stops these scans:
 * `enableWifiConnectivityManager` on Android 7.1-10 and `allowAutojoinGlobal` on Android 11+. One
 * process-wide worker owns controller leases and restores the search only after the last lease
 * ends. A durable marker precedes every disable; failed restores retry and recover when the app
 * next opens, and the framework resets the setting itself when the car restarts. Nothing happens
 * without adb approval, and this never asks for it.
 */
internal class WifiScanPause(
    context: Context,
    private val log: (String) -> Unit,
    private val control: WifiScanPauseControl = ProcessWifiScanPause,
) {
    private val app = context.applicationContext
    private val owner = Any()
    @Volatile private var closed = false

    /** Asynchronously stops the periodic scans; repeated calls are harmless. */
    @Synchronized
    fun pause() {
        if (closed) return
        control.acquire(app, owner, { !closed }, log)
    }

    /** Ends this lease; shared recovery remains alive after this controller has closed. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        control.release(app, owner, log)
    }

    internal companion object {
        internal const val TAG = "DiPlayWifiScan"
        internal const val HEADER = "DIPLAY_WIFI_SCAN_V1"

        /** app_process start-up on a slow head unit plus the helper's own deadline. */
        internal const val HELPER_TIMEOUT_MS = 15_000

        /**
         * [clientSearchingBesideHotspot]: the car's Wi-Fi client is on and joined to no network while the
         * car hotspot runs, so it keeps searching and leaves the hotspot's channel for each search.
         */
        fun eligible(backend: WirelessHotspotBackend, sdk: Int = Build.VERSION.SDK_INT,
            clientSearchingBesideHotspot: Boolean = false): Boolean =
            (backend == WirelessHotspotBackend.WIFI_P2P ||
                (clientSearchingBesideHotspot && backend == WirelessHotspotBackend.MANUAL_HOTSPOT)) &&
                sdk >= Build.VERSION_CODES.N_MR1

        /**
         * Whether the car's Wi-Fi client is on and joined to no network, so it keeps searching. The
         * supplicant state is read because Android 10+ hides the network ID (as -1) from an app that
         * cannot read scan results. Joined or joining (COMPLETED, associating, handshake) is left alone,
         * and so is any state not listed here.
         */
        fun clientSearching(wifiEnabled: Boolean, state: SupplicantState?): Boolean =
            wifiEnabled && state in SEARCHING_STATES

        private val SEARCHING_STATES = setOf(SupplicantState.DISCONNECTED, SupplicantState.SCANNING,
            SupplicantState.INACTIVE)

        fun restoreIfNeeded(context: Context) = ProcessWifiScanPause.recover(context.applicationContext)

        fun command(apk: String, enabled: Boolean): String {
            val quoted = "'" + apk.replace("'", "'\"'\"'") + "'"
            val action = if (enabled) WifiScanPauseMain.RESTORE else WifiScanPauseMain.PAUSE
            return "CLASSPATH=$quoted app_process /system/bin ${WifiScanPauseMain::class.java.name} $action"
        }

        /** Reads the helper's protocol line; other output, such as runtime warnings, is ignored. */
        fun parse(output: String?): WifiScanSwitchResult {
            val prefix = "$HEADER|"
            val line = output?.lineSequence()?.map(String::trim)?.lastOrNull { it.startsWith(prefix) }
                ?: return WifiScanSwitchResult.UNKNOWN
            return WifiScanSwitchResult.entries.firstOrNull { it.name == line.removePrefix(prefix) }
                ?: WifiScanSwitchResult.UNKNOWN
        }

        /** Why the helper did not answer, from what the adb connection reported. */
        fun unanswered(access: LocalAdb.Access?): WifiScanSwitchResult = when (access) {
            LocalAdb.Access.NOT_APPROVED -> WifiScanSwitchResult.ADB_NOT_APPROVED
            LocalAdb.Access.UNREACHABLE -> WifiScanSwitchResult.ADB_OFF
            LocalAdb.Access.UNSUPPORTED -> WifiScanSwitchResult.ADB_PAIRING_ONLY
            // Connected, so the helper may have run before the link failed.
            LocalAdb.Access.READY, null -> WifiScanSwitchResult.UNKNOWN
        }
    }
}

internal interface WifiScanPauseControl {
    fun acquire(app: Context, owner: Any, current: () -> Boolean, log: (String) -> Unit)
    fun release(app: Context, owner: Any, log: (String) -> Unit)
}

/** The single writer is shared across full controller rebuilds, including delayed restore retries. */
private object ProcessWifiScanPause : WifiScanPauseControl {
    override fun acquire(app: Context, owner: Any, current: () -> Boolean, log: (String) -> Unit) = Unit
    override fun release(app: Context, owner: Any, log: (String) -> Unit) = Unit
    fun recover(app: Context) = Unit
}
