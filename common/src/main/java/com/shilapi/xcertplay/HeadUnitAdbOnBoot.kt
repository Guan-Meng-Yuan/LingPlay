package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.transport.StarlightRootTools
import java.util.Calendar

/**
 * Keeps network ADB on port 5557 across a head-unit restart and leaves the USB OTG port in host
 * mode. On the Starlight that port is the only one: device mode is USB debugging to a computer and
 * hides a plugged-in iPhone. The Desay wireless switch is [WIFI_SWITCH]. Setting it restarts adbd,
 * so it is sent only when that switch is off. Turning the DiPlay option off does not close ADB.
 */
object HeadUnitAdbOnBoot {
    const val PORT = 5557
    private const val PREFS = "diplay_head_unit_adb"
    private const val KEY_ENABLED = "enabled"
    private const val WIFI_SWITCH = "setprop sys.wifiadb.enable true"

    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun save(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    /** Reads `sys.wifiadb.enable` directly without needing an active ADB connection. */
    fun isWifiAdbOn(): Boolean = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        clazz.getMethod("get", String::class.java, String::class.java)
            .invoke(null, "sys.wifiadb.enable", "") as? String == "true"
    }.getOrDefault(false)

    /**
     * Starlight engineering mode daily password:
     * `F510C` + `(century + month)` + `(twoDigitYear + day)`.
     * Example: 2026-12-09 -> 20+12=32, 26+9=35 -> `F510C3235`.
     */
    fun todayEngModePassword(calendar: Calendar = Calendar.getInstance()): String {
        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH) + 1
        val day = calendar.get(Calendar.DAY_OF_MONTH)
        val part1 = (year / 100) + month
        val part2 = (year % 100) + day
        return "F510C$part1$part2"
    }

    /** Jumps directly to SGMWEngMode's AdbActivity via local ADB + eng root (bypassing the password prompt). */
    fun openEngModeAdbPage(context: Context): Boolean {
        val rawCmd = "am start -n com.desaysv.sgmwengmode/.ui.AdbActivity"
        val suCmd = "su -p 'sgmw**HK_305' 0 $rawCmd 2>&1"
        if (StarlightRootTools.execRoot(rawCmd, timeoutMs = 4_000L)?.contains("Starting:") == true) return true
        return runCatching {
            LocalAdb(AdbKeys.load(context.applicationContext)).use { adb ->
                if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) return@use false
                val out = adb.shell(suCmd, 5_000).orEmpty()
                out.contains("Starting:") && !out.contains("Exception") && !out.contains("Error")
            }
        }.getOrDefault(false)
    }

    /** One-tap enable/disable wireless ADB on port 5557 via local ADB + eng root. */
    fun setWifiAdb(context: Context, enabled: Boolean): Boolean {
        val cmd = if (enabled) {
            "settings put global adb_enabled 1 && " +
                "setprop persist.sv.adb_debug 0 && " +
                "setprop persist.adb.tcp.port $PORT && " +
                "setprop service.adb.tcp.port $PORT && " +
                "setprop persist.sys.wifiadb.enable true && " +
                "setprop sys.wifiadb.enable true"
        } else {
            "setprop persist.sys.wifiadb.enable false && setprop sys.wifiadb.enable false"
        }
        if (StarlightRootTools.execRoot(cmd, timeoutMs = 8_000L) != null) return true
        return runCatching {
            LocalAdb(AdbKeys.load(context.applicationContext)).use { adb ->
                if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) return@use false
                adb.shell("su -p 'sgmw**HK_305' 0 sh -c \"$cmd\"", 8_000)
                true
            }
        }.getOrDefault(false)
    }

    internal fun commands(wifiAlreadyEnabled: Boolean): List<String> = buildList {
        add("settings put global adb_enabled 1")
        add("setprop persist.sys.usb.config adb")
        add("setprop persist.sv.adb_debug 0")
        add("setprop persist.adb.tcp.port $PORT")
        add("setprop persist.sys.wifiadb.enable true")
        if (!wifiAlreadyEnabled) add(WIFI_SWITCH)
    }

    /** Writes the switches via eng root first (works even when ADB is currently off), falling back to local ADB. */
    fun apply(context: Context): LocalAdb.Access {
        if (!enabled(context)) return LocalAdb.Access.UNREACHABLE
        if (setWifiAdb(context, true)) return LocalAdb.Access.READY
        return LocalAdb(AdbKeys.load(context.applicationContext)).use { adb ->
            if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) return@use LocalAdb.Access.UNREACHABLE
            val wifi = adb.shell("getprop sys.wifiadb.enable")?.trim() == "true"
            val commands = commands(wifi)
            commands.forEachIndexed { index, command ->
                val output = adb.shell(command, 8_000)
                // The wireless switch restarts adbd, so the last command may drop this connection.
                if (output == null && index != commands.lastIndex) return@use LocalAdb.Access.UNREACHABLE
            }
            LocalAdb.Access.READY
        }
    }

    fun keepTrying(context: Context, attempts: Int = 8, pauseMillis: Long = 3_000) {
        val app = context.applicationContext
        repeat(attempts) { attempt ->
            if (!enabled(app)) return
            if (apply(app) == LocalAdb.Access.READY) return
            if (attempt != attempts - 1) Thread.sleep(pauseMillis)
        }
    }
}
