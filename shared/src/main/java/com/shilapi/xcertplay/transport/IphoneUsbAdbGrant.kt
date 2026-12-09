package com.shilapi.xcertplay.transport

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.util.Log
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

private const val FIRST_APPLICATION_UID = 10_000
private const val MANAGE_USB = "android.permission.MANAGE_USB"
private const val GRANT_LOG_TAG = "DiPlayUsbGrant"

/** Grants iPhone USB access when Android 7.1 through 9 has no permission activity to show. */
internal object IphoneUsbAdbGrant {
    internal const val HEADER = "DIPLAY_USB_GRANT_V1"
    enum class Code { GRANTED, NO_DEVICE, ADB_UNAVAILABLE, UNSUPPORTED, DENIED, ERROR }

    data class Result(
        val code: Code,
        val attached: Int = 0,
        val granted: Int = 0,
        /** How many devices received a successful setDevicePackage (persistent preference). */
        val packageSet: Int = 0,
        val detail: String = "",
    ) {
        val permissionGranted: Boolean get() = granted > 0
    }

    /** AOSP 8-9 shell has MANAGE_USB; Android 7.1 needs a root or vendor-authorized shell. */
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean =
        sdk in Build.VERSION_CODES.N_MR1..Build.VERSION_CODES.P

    fun grant(context: Context, device: UsbDevice): Result {
        if (!supported()) return Result(Code.UNSUPPORTED)
        if (device.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID) return Result(Code.DENIED)
        val app = context.applicationContext

        // Android 9 greylists IUsbManager; without an exemption, in-process MANAGE_USB reflection
        // fails and Starlight falls through to ADB/su that this head unit cannot use.
        IphoneUsbGrantTool.exemptHiddenApis()

        // Priv-app with MANAGE_USB can grant in-process — no wireless ADB required.
        if (hasManageUsb(app)) {
            val managed = grantWithManageUsb(app, device)
            if (managed.permissionGranted) return managed
            // Retry once after exemption (first look-up can race process startup).
            IphoneUsbGrantTool.exemptHiddenApis()
            val retried = grantWithManageUsb(app, device)
            if (retried.permissionGranted) return retried

            val cmd = command(
                app.applicationInfo.sourceDir,
                app.packageName,
                app.applicationInfo.uid,
                device.vendorId,
                device.productId,
            )
            LocalAdb(AdbKeys.load(app)).use { adb ->
                if (adb.connect(mayAsk = false) == LocalAdb.Access.READY) {
                    val viaAdb = parse(adb.shell(cmd, 10_000))
                    if (viaAdb.permissionGranted) return viaAdb
                }
            }
            val viaRoot = grantViaRootShell(cmd)
            if (viaRoot.permissionGranted) return viaRoot
            // Prefer the Manage-USB failure over a misleading ADB_UNAVAILABLE on Starlight.
            return if (retried.code != Code.DENIED) retried else managed
        }

        val cmd = command(
            app.applicationInfo.sourceDir,
            app.packageName,
            app.applicationInfo.uid,
            device.vendorId,
            device.productId,
        )
        LocalAdb(AdbKeys.load(app)).use { adb ->
            if (adb.connect(mayAsk = false) == LocalAdb.Access.READY) {
                return parse(adb.shell(cmd, 10_000))
            }
        }
        return grantViaRootShell(cmd)
    }

    /** True when this package was installed with the privileged MANAGE_USB grant. */
    internal fun hasManageUsb(context: Context): Boolean =
        context.packageManager.checkPermission(MANAGE_USB, context.packageName) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Grants the attached Apple device to this app using [MANAGE_USB]. Used on Starlight priv-app
     * installs so everyday USB CarPlay does not depend on LocalAdb / wireless ADB.
     */
    internal fun grantWithManageUsb(context: Context, device: UsbDevice): Result {
        if (!hasManageUsb(context)) return Result(Code.DENIED)
        if (device.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID) return Result(Code.DENIED)
        IphoneUsbGrantTool.exemptHiddenApis()
        return try {
            IphoneUsbGrantTool.grantAttachedAppleDevices(
                context.applicationContext,
                context.packageName,
                context.applicationInfo.uid,
                device.vendorId,
                device.productId,
            )
        } catch (error: Throwable) {
            Result(
                if (IphoneUsbGrantTool.unwrap(error) is SecurityException) Code.DENIED
                else Code.ERROR,
            )
        }
    }

    internal fun command(
        apk: String,
        packageName: String,
        targetUid: Int,
        vendorId: Int,
        productId: Int,
    ): String {
        require(packageName.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+")))
        require(targetUid >= FIRST_APPLICATION_UID)
        require(vendorId == IphoneUsbMatcher.APPLE_VENDOR_ID && productId in 0..0xffff)
        val quotedApk = "'" + apk.replace("'", "'\"'\"'") + "'"
        return "CLASSPATH=$quotedApk app_process /system/bin ${IphoneUsbGrantTool::class.java.name} " +
            "$packageName $targetUid $vendorId $productId"
    }

    /** AOSP eng `su`, Magisk `su -c`, and Starlight's password-form `su -p`. */
    internal fun rootShellCandidates(command: String): List<Array<String>> = listOf(
        arrayOf("su", "0", "sh", "-c", command),
        arrayOf("su", "root", "sh", "-c", command),
        arrayOf("su", "-c", command),
        arrayOf("/system/xbin/su", "0", "sh", "-c", command),
        arrayOf("/system/bin/su", "-c", command),
        // Wuling Starlight (Ling OS): `su -p [password] [UID] [COMMAND]`.
        arrayOf("/system/xbin/su", "-p", STARLIGHT_SU_PASSWORD, "0", "sh", "-c", command),
        arrayOf("/system/bin/su", "-p", STARLIGHT_SU_PASSWORD, "0", "sh", "-c", command),
        arrayOf("/system/xbin/su", "-p", "", "0", "sh", "-c", command),
        arrayOf("/system/xbin/su", "-p", "0", "0", "sh", "-c", command),
    )

    /** OEM eng `su` on this head unit; without it `su -p` fails and USB grant falls through uselessly. */
    internal const val STARLIGHT_SU_PASSWORD = "sgmw**HK_305"

    private fun grantViaRootShell(command: String): Result {
        for (argv in rootShellCandidates(command)) {
            val output = runCatching { execCapture(argv, timeoutMs = 10_000L) }.getOrNull() ?: continue
            val result = parse(output)
            if (output.contains(HEADER)) return result
        }
        return Result(Code.ADB_UNAVAILABLE)
    }

    private fun execCapture(argv: Array<String>, timeoutMs: Long): String {
        val process = ProcessBuilder(*argv).redirectErrorStream(true).start()
        val collected = AtomicReference("")
        val reader = Thread({
            collected.set(process.inputStream.bufferedReader().use { it.readText() })
        }, "diplay-usb-grant-su").apply { isDaemon = true; start() }
        reader.join(timeoutMs)
        if (reader.isAlive) {
            process.destroyForcibly()
            reader.join(1_000)
            error("root shell timed out")
        }
        process.waitFor()
        return collected.get()
    }

    internal fun execRootShell(command: String, timeoutMs: Long = 5_000L): String? {
        val marker = "__DIPLAY_ROOT_OK__"
        val wrapped = "$command && echo $marker"
        val ordered = listOf(
            arrayOf("/system/xbin/su", "-p", STARLIGHT_SU_PASSWORD, "0", "sh", "-c", wrapped),
            arrayOf("/system/bin/su", "-p", STARLIGHT_SU_PASSWORD, "0", "sh", "-c", wrapped),
        ) + rootShellCandidates(wrapped)
        for (argv in ordered) {
            val out = runCatching { execCapture(argv, timeoutMs) }.getOrNull() ?: continue
            if (out.contains(marker)) return out.replace(marker, "").trim()
        }
        return null
    }

    internal fun parse(output: String?): Result {
        val fields = output?.trim()?.lineSequence()?.lastOrNull()?.split('|') ?: return Result(Code.ERROR)
        if (fields.size != 4 || fields[0] != HEADER) return Result(Code.ERROR)
        val code = Code.entries.firstOrNull { it.name == fields[1] } ?: return Result(Code.ERROR)
        val counts = fields.drop(2).map { it.toIntOrNull() ?: return Result(Code.ERROR) }
        if (counts.any { it !in 0..16 } || counts[1] > counts[0]) return Result(Code.ERROR)
        if (code == Code.GRANTED && counts[1] == 0) return Result(Code.ERROR)
        return Result(code, counts[0], counts[1])
    }

    internal fun packageMatchesUid(
        packageName: String,
        targetUid: Int,
        packagesForUid: Array<String>?,
    ): Boolean = targetUid >= FIRST_APPLICATION_UID && packageName in packagesForUid.orEmpty()

    /**
     * Soft-replug without [android.hardware.usb.UsbDeviceConnection]: deauthorize then reauthorize
     * every attached Apple device. Used when [setDevicePackage] wrote the preference but the current
     * attach still lacks permission (common when the cable was plugged before boot finished).
     */
    fun toggleAppleAuthorizedSysfs(): Boolean {
        val script =
            "ok=0; for d in /sys/bus/usb/devices/*; do " +
                "[ -f \"\$d/idVendor\" ] || continue; " +
                "v=\$(cat \"\$d/idVendor\" 2>/dev/null); " +
                "[ \"\$v\" = \"05ac\" ] || continue; " +
                "[ -w \"\$d/authorized\" ] || continue; " +
                "echo 0 > \"\$d/authorized\"; sleep 0.25; echo 1 > \"\$d/authorized\"; ok=1; " +
                "done; [ \"\$ok\" = 1 ] && echo DIPLAY_USB_SOFT_REPLUG_OK"
        for (argv in rootShellCandidates(script)) {
            val output = runCatching { execCapture(argv, timeoutMs = 5_000L) }.getOrNull() ?: continue
            if (output.contains("DIPLAY_USB_SOFT_REPLUG_OK")) return true
        }
        return false
    }
}

/**
 * Runs under an already-approved adb shell UID, root, or (via [IphoneUsbAdbGrant.grantWithManageUsb])
 * the privileged app process itself. It grants only attached devices with the exact requested Apple
 * VID/PID to the installed DiPlay package and prints no device identifiers.
 */
object IphoneUsbGrantTool {
    private const val ROOT_UID = 0
    private const val SHELL_UID = 2000

    @JvmStatic
    fun main(args: Array<String>) {
        Thread({ Thread.sleep(12_000); exitProcess(2) }, "diplay-usb-grant-deadline")
            .apply { isDaemon = true; start() }
        exemptHiddenApis()
        val result = try {
            execute(args)
        } catch (error: Throwable) {
            IphoneUsbAdbGrant.Result(
                if (unwrap(error) is SecurityException) IphoneUsbAdbGrant.Code.DENIED
                else IphoneUsbAdbGrant.Code.ERROR,
            )
        }
        println("${IphoneUsbAdbGrant.HEADER}|${result.code}|${result.attached}|${result.granted}")
        exitProcess(0)
    }

    /**
     * Android 9 blocks reflective access to greylisted [IUsbManager] members for non-platform
     * processes. Priv-app + MANAGE_USB is not enough without this exemption (or a global
     * `hidden_api_policy_*` setting). Root `app_process` bypasses the restriction, which is why
     * adb-shell grants worked while the LingPlay process logged ADB_UNAVAILABLE.
     */
    @SuppressLint("PrivateApi")
    fun exemptHiddenApis() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            val vmRuntime = Class.forName("dalvik.system.VMRuntime")
            val getRuntime = vmRuntime.getDeclaredMethod("getRuntime").also { it.isAccessible = true }
            val runtime = getRuntime.invoke(null)
            val setExemptions = vmRuntime.getDeclaredMethod(
                "setHiddenApiExemptions",
                Array<String>::class.java,
            ).also { it.isAccessible = true }
            setExemptions.invoke(runtime, arrayOf("L"))
        }
    }

    @SuppressLint("PrivateApi")
    private fun execute(args: Array<String>): IphoneUsbAdbGrant.Result {
        if (Process.myUid() != SHELL_UID && Process.myUid() != ROOT_UID) {
            return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        }
        if (!IphoneUsbAdbGrant.supported() || args.size != 4) {
            return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.UNSUPPORTED)
        }
        val packageName = args[0]
        if (!packageName.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+"))) {
            return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        }
        val targetUid = args[1].toIntOrNull()
            ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        val vendorId = args[2].toIntOrNull()
            ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        val productId = args[3].toIntOrNull()
            ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        if (targetUid < FIRST_APPLICATION_UID ||
            vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID || productId !in 0..0xffff) {
            return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        }

        val context = systemContext()
        val packagesForUid = context.packageManager.getPackagesForUid(targetUid)
        if (!IphoneUsbAdbGrant.packageMatchesUid(
                packageName,
                targetUid,
                packagesForUid,
            )) {
            return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.DENIED)
        }
        return grantAttachedAppleDevices(context, packageName, targetUid, vendorId, productId)
    }

    @SuppressLint("PrivateApi")
    internal fun grantAttachedAppleDevices(
        context: Context,
        packageName: String,
        targetUid: Int,
        vendorId: Int,
        productId: Int,
    ): IphoneUsbAdbGrant.Result {
        exemptHiddenApis()
        val usb = context.getSystemService(UsbManager::class.java)
            ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.UNSUPPORTED)
        val devices = usb.deviceList.values
            .filter { it.vendorId == vendorId && it.productId == productId }
            .take(16)
        if (devices.isEmpty()) return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.NO_DEVICE)

        val service = usbService() ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.UNSUPPORTED)
        val usbManagerClass = Class.forName("android.hardware.usb.IUsbManager")
        val grant = declaredMethod(
            usbManagerClass,
            "grantDevicePermission",
            UsbDevice::class.java,
            Integer.TYPE,
        ) ?: return IphoneUsbAdbGrant.Result(IphoneUsbAdbGrant.Code.ERROR)
        // Starlight (and other head units without UsbPermissionActivity) persist access through
        // setDevicePackage into usb_device_manager.xml. Temporary grantDevicePermission alone is
        // not enough on those builds — and after a preference write, a re-plug may still be needed.
        val setPackageWithUser = declaredMethod(
            usbManagerClass,
            "setDevicePackage",
            UsbDevice::class.java,
            String::class.java,
            Integer.TYPE,
        )
        val setPackageLegacy = if (setPackageWithUser != null) null else declaredMethod(
            usbManagerClass,
            "setDevicePackage",
            UsbDevice::class.java,
            String::class.java,
        )
        val userIds = linkedSetOf(targetUid / 100_000, 0)
        runCatching {
            val uh = Class.forName("android.os.UserHandle")
            val myUser = uh.getMethod("myUserId").invoke(null) as Int
            userIds.add(myUser)
        }
        var granted = 0
        var packageSet = 0
        var denied = false
        var reflectionFailed = false
        val details = mutableListOf<String>()
        for (device in devices) {
            var devicePackageSet = false
            for (userId in userIds) {
                try {
                    when {
                        setPackageWithUser != null -> {
                            invoke(setPackageWithUser, service, device, packageName, userId)
                            devicePackageSet = true
                            break
                        }
                        setPackageLegacy != null -> {
                            invoke(setPackageLegacy, service, device, packageName)
                            devicePackageSet = true
                            break
                        }
                    }
                } catch (error: Throwable) {
                    val cause = unwrap(error)
                    val message = "setDevicePackage userId=$userId ${cause.javaClass.simpleName}:${cause.message}"
                    details.add(message)
                    Log.e(GRANT_LOG_TAG, message, cause)
                    if (cause is SecurityException) denied = true else reflectionFailed = true
                }
            }
            if (devicePackageSet) packageSet++
            else if (setPackageWithUser == null && setPackageLegacy == null) {
                details.add("setDevicePackage method missing")
                reflectionFailed = true
            }
            try {
                invoke(grant, service, device, targetUid)
                granted++
            } catch (error: Throwable) {
                val cause = unwrap(error)
                val message = "grantDevicePermission ${cause.javaClass.simpleName}:${cause.message}"
                details.add(message)
                Log.e(GRANT_LOG_TAG, message, cause)
                if (cause is SecurityException) denied = true else reflectionFailed = true
            }
        }
        val code = when {
            granted > 0 -> IphoneUsbAdbGrant.Code.GRANTED
            denied -> IphoneUsbAdbGrant.Code.DENIED
            reflectionFailed -> IphoneUsbAdbGrant.Code.ERROR
            else -> IphoneUsbAdbGrant.Code.ERROR
        }
        return IphoneUsbAdbGrant.Result(
            code,
            devices.size,
            granted,
            packageSet,
            details.joinToString("; ").take(240),
        )
    }

    @SuppressLint("PrivateApi")
    private fun declaredMethod(type: Class<*>, name: String, vararg args: Class<*>): Method? =
        runCatching {
            type.getDeclaredMethod(name, *args).also { it.isAccessible = true }
        }.recoverCatching {
            type.getMethod(name, *args).also { it.isAccessible = true }
        }.getOrNull()

    @SuppressLint("PrivateApi")
    private fun systemContext(): Context {
        runCatching { android.os.Looper.prepareMainLooper() }
        val activityThread = Class.forName("android.app.ActivityThread")
        val main = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(main) as Context
    }

    @SuppressLint("PrivateApi")
    private fun usbService(): Any? {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, Context.USB_SERVICE) as? IBinder ?: return null
        val stub = Class.forName("android.hardware.usb.IUsbManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }

    private fun invoke(method: Method, target: Any, vararg args: Any?) {
        try {
            method.invoke(target, *args)
        } catch (error: InvocationTargetException) {
            throw error.targetException
        }
    }

    internal fun unwrap(error: Throwable): Throwable =
        if (error is InvocationTargetException && error.targetException != null) error.targetException else error
}

/** Public Starlight helpers for universal iPhone USB auto-grant and one-tap wireless ADB. */
object StarlightRootTools {
    fun grantAnyIphoneUsb(context: Context, device: UsbDevice): Boolean {
        if (device.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID) return false
        val app = context.applicationContext
        val usb = app.getSystemService(UsbManager::class.java)
        if (usb != null && usb.hasPermission(device)) return true
        val res = IphoneUsbAdbGrant.grant(app, device)
        if (usb != null && !usb.hasPermission(device) && res.packageSet > 0) {
            IphoneUsbAdbGrant.toggleAppleAuthorizedSysfs()
        }
        return res.permissionGranted || (usb?.hasPermission(device) == true)
    }

    fun execRoot(command: String, timeoutMs: Long = 5_000L): String? =
        IphoneUsbAdbGrant.execRootShell(command, timeoutMs)
}
