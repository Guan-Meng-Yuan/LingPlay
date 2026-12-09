// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import kotlin.math.roundToInt

/**
 * Minimal Wuling Starlight (`spm8666p2_64_car`) LingPlay home & settings screen.
 * Keeps only Starlight essentials: connect/return to CarPlay, 5 GHz wireless CarPlay,
 * Bluetooth iPhone picker, one-tap wireless ADB (5557), engineering mode, day/night mode,
 * and head-unit GPS forwarding.
 */
class DiPlayActivity : ComponentActivity() {
    private var scrollView: ScrollView? = null
    private var rootLayout: LinearLayout? = null
    private var autoConnectTriggered = false
    private var setupError: String? = null
    private var removeHeadlightListener: (() -> Unit)? = null
    private var nightTheme = true

    private val bgColor get() = if (nightTheme) BG_DARK else BG_LIGHT
    private val cardBgColor get() = if (nightTheme) CARD_BG_DARK else CARD_BG_LIGHT
    private val buttonBgColor get() = if (nightTheme) BUTTON_BG_DARK else BUTTON_BG_LIGHT
    private val textColor get() = if (nightTheme) TEXT_DARK else TEXT_LIGHT
    private val mutedColor get() = if (nightTheme) MUTED_DARK else MUTED_LIGHT
    private val rippleColor get() = if (nightTheme) RIPPLE_DARK else RIPPLE_LIGHT

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        StarlightDefaults.ensure(this)
        StarlightHeadlights.ensure(this)
        setupError = runCatching {
            DiPlayBootstrap.ensure(this, MfiTarget.LOCAL)
            null
        }.getOrElse { it.message ?: "Auth asset error" }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(22), dp(28), dp(28))
        }
        scroll.addView(root, LinearLayout.LayoutParams(-1, -2))
        scrollView = scroll
        rootLayout = root
        setContentView(scroll)
        // Keep LingPlay clear of Starlight's OEM left sidebar (102px) and top status/notification bar (96px).
        if (StarlightScreenInset.active()) {
            scroll.setPadding(StarlightScreenInset.sidePx(), 96, 0, 0)
        } else {
            StarlightScreenInset.apply(this, scroll)
        }

        removeHeadlightListener = StarlightHeadlights.listen {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) render()
            }
        }
        render()
        maybeAutoConnect()
    }

    override fun onDestroy() {
        removeHeadlightListener?.invoke()
        removeHeadlightListener = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        render()
    }

    private fun resolveNightTheme(): Boolean {
        val systemNight = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return when (AirPlayPersistence.loadCarPlayNightMode(this)) {
            CarPlayNightMode.HEADLIGHTS -> StarlightHeadlights.current(this) ?: systemNight
            CarPlayNightMode.NIGHT -> true
            CarPlayNightMode.DAY -> false
            else -> systemNight
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render()
    }

    private fun maybeAutoConnect() {
        if (autoConnectTriggered || setupError != null) return
        // User explicitly tapped the CarPlay car button / Back to return to LingPlay home.
        if (intent?.hasExtra("page") == true) {
            autoConnectTriggered = true
            return
        }
        if (CarPlayBackgroundSession.hasSession()) {
            autoConnectTriggered = true
            return
        }
        if (DiPlayPreferences.autoConnect(this)) {
            autoConnectTriggered = true
            openCarPlay()
        }
    }

    private fun openCarPlay() {
        if (setupError != null) {
            toast(setupError!!)
            return
        }
        val missing = missingRuntimePermissions()
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        startActivity(CarPlayScreen.intent(this))
    }

    private fun missingRuntimePermissions(): List<String> = buildList {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            add(Manifest.permission.RECORD_AUDIO)
        }
        if (AirPlayPersistence.loadLocationReportingEnabled(this@DiPlayActivity) &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun render() {
        val root = rootLayout ?: return
        nightTheme = resolveNightTheme()
        scrollView?.setBackgroundColor(bgColor)
        root.removeAllViews()

        val active = CarPlayBackgroundSession.active
        val running = CarPlayBackgroundSession.hasSession()

        // Top header bar
        val header = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(18))
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_carplay)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(14) })
        val titleCol = col()
        titleCol.addView(text("LingPlay · 五菱星光", 24, textColor, bold = true))
        val subtitle = when {
            setupError != null -> "初始化异常：$setupError"
            active -> "CarPlay 已连接"
            running -> "正在连接 iPhone…"
            else -> "有线 USB 就绪 · 支持任意 iPhone 即插即用"
        }
        titleCol.addView(text(subtitle, 14, if (setupError != null) DANGER else mutedColor))
        header.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        // Two-column layout on Starlight wide screen
        val columns = row().apply { gravity = Gravity.TOP }
        val left = col()
        val right = col()

        // Left: Connection & Actions card
        val actionCard = card()
        actionCard.addView(text("连接控制", 18, textColor, bold = true).apply { setPadding(0, 0, 0, dp(12)) })
        val primaryLabel = when {
            active -> "返回 CarPlay"
            running -> "查看连接进度"
            else -> "连接 CarPlay"
        }
        actionCard.addView(button(primaryLabel, primary = true) { openCarPlay() }, buttonLp())
        if (running) {
            actionCard.addView(button("断开连接", primary = false) {
                CarPlayBackgroundSession.stop()
                render()
            }, buttonLp())
        }
        actionCard.addView(button("日夜模式 · ${nightModeLabel()}", primary = false) {
            chooseNightMode()
        }, buttonLp())
        left.addView(actionCard, cardLp())

        // Left bottom: ADB & Engineering tools
        val adbCard = card()
        adbCard.addView(text("车机调试", 18, textColor, bold = true).apply { setPadding(0, 0, 0, dp(10)) })
        val todayPwd = HeadUnitAdbOnBoot.todayEngModePassword()
        toggleRow(
            adbCard,
            "无线 ADB (5557)",
            "今日工程密码：$todayPwd（ADB 开启时可直接切换并直达设置页）",
            HeadUnitAdbOnBoot.isWifiAdbOn(),
        ) { enabled ->
            HeadUnitAdbOnBoot.save(this, enabled)
            Thread({
                val ok = HeadUnitAdbOnBoot.setWifiAdb(this, enabled)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    toast(if (ok) (if (enabled) "无线 ADB 5557 已开启" else "无线 ADB 已关闭") else "ADB 未开启，请点下方打开设置页（密码 $todayPwd）")
                    render()
                }
            }, "starlight-wifi-adb").start()
        }
        adbCard.addView(button("直达 ADB 设置页 · $todayPwd", primary = false) { openEngineeringMode() }, buttonLp())
        left.addView(adbCard, cardLp())

        // Right: Essential Starlight switches
        val switchCard = card()
        switchCard.addView(text("星光核心设置", 18, textColor, bold = true).apply { setPadding(0, 0, 0, dp(10)) })
        toggleRow(
            switchCard,
            "启动时自动连接",
            "车机开机自动拉起并连接 CarPlay",
            DiPlayPreferences.autoConnect(this),
        ) { enabled ->
            DiPlayPreferences.saveAutoConnect(this, enabled)
            AirPlayPersistence.saveAutoStartOnBoot(this, enabled)
        }
        toggleRow(
            switchCard,
            "车机 GPS 转发给 iPhone",
            "将车机精准定位通过 CarPlay 传给手机导航",
            AirPlayPersistence.loadLocationReportingEnabled(this),
        ) { enabled ->
            AirPlayPersistence.saveLocationReportingEnabled(this, enabled)
            if (enabled && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        toggleRow(
            switchCard,
            "通话回声消除 (WebRTC AEC3)",
            "消除通话时对方听到的车机扬声器回声",
            AirPlayPersistence.loadCallEchoCancellation(this),
        ) { enabled ->
            AirPlayPersistence.saveCallEchoCancellation(this, enabled)
        }
        toggleRow(
            switchCard,
            "通话人声滤波 (200 Hz)",
            "切掉车厢低频轰鸣，让人声更清晰不发闷",
            AirPlayPersistence.loadCallVoiceFilter(this),
        ) { enabled ->
            AirPlayPersistence.saveCallVoiceFilter(this, enabled)
        }
        right.addView(switchCard, cardLp())

        columns.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        columns.addView(View(this), LinearLayout.LayoutParams(dp(18), 1))
        columns.addView(right, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(columns, LinearLayout.LayoutParams(-1, -2))
    }

    private fun nightModeLabel(): String = when (AirPlayPersistence.loadCarPlayNightMode(this)) {
        CarPlayNightMode.HEADLIGHTS -> "跟随大灯"
        CarPlayNightMode.NIGHT -> "始终深色"
        CarPlayNightMode.DAY -> "始终浅色"
        CarPlayNightMode.SYSTEM -> "跟随系统"
        else -> "跟随大灯"
    }

    private fun chooseNightMode() {
        val options = listOf(
            CarPlayNightMode.HEADLIGHTS to "跟随大灯（推荐）",
            CarPlayNightMode.NIGHT to "始终深色",
            CarPlayNightMode.DAY to "始终浅色",
        )
        AlertDialog.Builder(this)
            .setTitle("CarPlay 日夜模式")
            .setItems(options.map { it.second }.toTypedArray()) { _, which ->
                AirPlayPersistence.saveCarPlayNightMode(this, options[which].first)
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun chooseBluetoothPhone() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = runCatching { adapter?.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            toast("请先在车机蓝牙中配对你的 iPhone（F510C-484220）")
            return
        }
        val labels = devices.map { d ->
            val name = runCatching { d.name }.getOrNull().takeUnless { it.isNullOrBlank() } ?: d.address
            "$name (${d.address})"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择无线 CarPlay iPhone")
            .setItems(labels) { _, which ->
                val chosen = devices[which]
                val name = runCatching { chosen.name }.getOrNull().takeUnless { it.isNullOrBlank() } ?: chosen.address
                DiPlayPreferences.savePhone(this, chosen.address, name)
                toast("已选择 $name")
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openEngineeringMode() {
        val todayPwd = HeadUnitAdbOnBoot.todayEngModePassword()
        runCatching {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("engmode_pwd", todayPwd))
        }
        Thread({
            val jumped = HeadUnitAdbOnBoot.openEngModeAdbPage(this)
            if (jumped) return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                toast("今日密码已复制：$todayPwd")
                val pkg = "com.desaysv.sgmwengmode"
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                    ?: Intent(Intent.ACTION_MAIN).setClassName(pkg, "$pkg.MainActivity")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    toast("未找到五菱工程模式")
                }
            }
        }, "starlight-open-adb-page").start()
    }

    private fun toggleRow(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit,
    ) {
        val r = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val labels = col()
        labels.addView(text(title, 16, textColor, bold = true))
        labels.addView(text(subtitle, 13, mutedColor).apply { setPadding(0, dp(2), 0, 0) })
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
        }
        r.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        r.addView(sw, LinearLayout.LayoutParams(-2, -2))
        r.setOnClickListener { sw.toggle() }
        parent.addView(r, LinearLayout.LayoutParams(-1, -2))
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 16f
        setTextColor(if (primary) Color.WHITE else textColor)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(14), dp(18), dp(14))
        val bg = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (primary) ACCENT else buttonBgColor)
        }
        background = RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null)
        setOnClickListener { onClick() }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(18))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cardBgColor)
        }
    }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(value: String, sizeSp: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = sizeSp.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun cardLp() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) }
    private fun buttonLp() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val BG_DARK = 0xFF101318.toInt()
        const val CARD_BG_DARK = 0xFF1A2029.toInt()
        const val BUTTON_BG_DARK = 0xFF262F3D.toInt()
        const val TEXT_DARK = 0xFFF3F6FA.toInt()
        const val MUTED_DARK = 0xFF9AA5B4.toInt()
        const val RIPPLE_DARK = 0x33FFFFFF

        const val BG_LIGHT = 0xFFF2F4F8.toInt()
        const val CARD_BG_LIGHT = 0xFFFFFFFF.toInt()
        const val BUTTON_BG_LIGHT = 0xFFE5E9F0.toInt()
        const val TEXT_LIGHT = 0xFF111827.toInt()
        const val MUTED_LIGHT = 0xFF5B6472.toInt()
        const val RIPPLE_LIGHT = 0x22000000

        const val ACCENT = 0xFF2B7FFF.toInt()
        const val DANGER = 0xFFFF6B6B.toInt()
    }
}
