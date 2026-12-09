# 五菱星光（LingPlay 专版技术笔记）

这台车是上汽通用五菱星光，车机为 Ling OS，型号 `spm8666p2_64_car`，MediaTek MT8666（ARM64 `arm64-v8a`），Android 9（API 28），固件 `V4.1.36`。无线 ADB 只使用 **5557**。本机构建的 LingPlay 仅连接 `127.0.0.1:5557`，不再连接 5555。车机局域网 IP 随热点/Wi-Fi 变化，不写死进应用。

工程模式是 `com.desaysv.sgmwengmode`。**不要禁用**工程模式、联发科工程模式、车辆设置、安卓设置、桌面、空调、倒车影像，以及蓝牙协议栈。

调试版版本名后缀是 `-starlight`，应用显示名与 CarPlay 识别名统一为 **`LingPlay`**（包名 `com.shihab.diplay.hudtest`）。

## 代码改动与核心机制

- **纯有线 USB CarPlay + 永久裁剪无关代码**：无线 CarPlay 与 BYD/吉利/DiLink 仪表盘、悬浮球、侧边栏、备份、更新器、环境光等无关车型代码已永久删除（净删 9,000+ 行）；运行时强制 `CarPlayTransport.WIRED`（USB NCM），默认 **60 Hz（60 fps）** 刷新率，插线即连。
- **极简双栏主页与屏幕避让**：[DiPlayActivity.kt](../common/src/main/java/com/shilapi/xcertplay/DiPlayActivity.kt) 重写为五菱星光专属双栏界面，通过 `StarlightScreenInset` 避让左侧 `102 px` 原厂导航栏与顶部 `96 px` 状态/通知栏，并实时订阅 `StarlightHeadlights` 同步浅色/深色主题。等待页、首页和桌面图标使用透明背景的五菱全球银标。
- **无线 ADB 5557 与免密码直达工程模式 ADB 页**：
  - `LocalAdb` 默认端口为 **5557**，不尝试 5555。
  - `/system/xbin/su` 权限为 `rwsr-x--- root:shell`，App 进程不能直接执行，但经由 `LocalAdb`（`uid=2000 shell`）调用 `su -p 'sgmw**HK_305' 0 ...` 可直接拿到 `uid=0 root`。
  - [HeadUnitAdbOnBoot.kt](../common/src/main/java/com/shilapi/xcertplay/HeadUnitAdbOnBoot.kt) 在无线 ADB 开启时通过 `su -p 'sgmw**HK_305' 0 am start -n com.desaysv.sgmwengmode/.ui.AdbActivity` 直接跳过密码进入 ADB 设置页，并支持一键切换 5557 无线 ADB；同时内置每日工程密码算法 `F510C + (年百位+月) + (年两位+日)`（例如 2026-12-09 为 `F510C3235`），ADB 关闭时自动显示当天密码并打开工程模式入口。
- **星光通话音频链路**：
  - 强制关闭「CarPlay 通话使用车机电话音频」（车机 `registerPhoneAccount` 报 non-voice capable）。
  - 通话保持 `MODE_NORMAL`，通过 `StarlightCarAudio.enterPhone` 给 `AudioAttributes` 打 `cp_phone` 标签、`setStreamToMcu(cp_phone)`、transient focus、抬起为 0 的 `STREAM_VOICE_CALL` 音量，并 `forceVolumeControlStream(STREAM_VOICE_CALL)`；挂断时 `leavePhone` 必须传 `-1` 清除（不要传 `Integer.MIN_VALUE`）。
  - 下行软增益 `CALL_SOFT_GAIN_DB = 0 dB`（杜绝功放削波爆音）。方向盘音量键由车机 OEM KeyPolicy 处理，**不要**注册 `SvKeyPolicyManager`。
- **通话回声消除与 C++ Native 音频（已验证无回声、无呲啦）**：
  - **C++ AAudio 低延迟采集**：[starlight_aaudio_capture.cpp](../shared/src/main/jni/starlight_aaudio_capture.cpp) 编译为 `libstarlight_audio.so`，低延迟采集 32 kHz 通话麦克风，并在 `CaptureClock` 加入 `150 ms` 时间戳漂移保护，防止 AAudio xrun 后 `EchoReference` 越界失步（`refDbfs=-90`）。
  - **WebRTC AEC3**：通过 [WebRtcAec3Bridge.java](../shared/src/main/java/com/shilapi/xcertplay/media/WebRtcAec3Bridge.java) 接入 `cn.enaium.webrtc:webrtc-aec3-kmp-android`，参考音延后 `180 ms` 对齐车机 200–220 ms ALSA 环路延迟，初始延迟预设 `defaultDelayBlocks=6 / audioBufferDelayMs=24`（匹配实测 `aec3Delay=24ms`），软件 AEC 开启时关闭车机 `switchEcnr`。
  - **修复 32 kHz QMF 呲啦声**：`libwebrtc_aec3_jni.so` 在 `echoControlAnalyzeCapture` 和 `echoControlProcessCapture` 中各自都会调用一次 `AudioBuffer::SplitIntoFrequencyBands()`；在 `WebRtcAec3Bridge` 中拆出独立的 `captureAnalyzeBufPtr` 后，每 10 ms 帧仅分频一次，说话呲啦声彻底消除。
  - **上下行滤波**：上行在 AEC3 后过 C++ 85–7400 Hz 二阶巴特沃斯带通滤波（滤掉低频轰鸣与 16→32 kHz 重采样高频底噪）；下行默认开启 `call_voice_filter=true`（200 Hz 高通去闷）。
- **导航播报与方向盘音量联动**：默认开启 `speech_without_8_16_khz=true`（升至 24 kHz 清晰播报）；播报期间 `StarlightCarAudio.enterNavigation` + `StarlightWheelKey.handleNavigationVolume` 拦截方向盘音量键直调 `STREAM_NAVIGATION (11)`，播报结束后恢复媒体音量。
- **车机 GPS 转发给 iPhone**：默认开启 `location_reporting_enabled=true`，安装脚本自动授予位置权限并配置 `location_mode=3` + `location_providers_allowed=+gps`。
- **Siri 声道**：下行（Siri 回复）走媒体 `STREAM_MUSIC`（`media_audio_channel=3`），**不要**打 `cp_siri`（`tags=stream=vr` 听感失真）；上行用 `VOICE_RECOGNITION`。
- **跟随大灯（VHAL 近光灯 + 拨杆门控）**：
  - [StarlightHeadlights.kt](../common/src/main/java/com/shilapi/xcertplay/StarlightHeadlights.kt) 订阅 VHAL `LOW_BEAM_LIGHTS (0x21705084)` 与 `HEAD_LIGHT_SWITCH_STATE (0x21405174)`（`0=关, 1=近光, 2=示廓灯, 3=自动`）。
  - 仅在拨杆为 `1`（近光）或 `3`（自动）且近光点亮时切换夜间模式；**示廓灯与关灯打闪（超车闪灯）不触发切换**，不使用 `POSITION_LIGHTS (0x23705085)`。
  - 需以 priv-app 安装并具备 `CAR_EXTERIOR_LIGHTS` + `MODIFY_DAY_NIGHT_MODE`，同步切换 LingPlay 主页、CarPlay 画面与车机系统主题。

## 车机实测配置

### 1. 有线稳定：USB 充电电流改为低（500 mA）

默认高电流下，连接 CarPlay 出画面约 10 秒后车机 `xhci-mtk` 会报传输错误并断开 iPhone。`StarlightDefaults` 默认将 `usb_charging_current` 设为 `low`（500 mA），稳定不断线。

### 2. 任意 iPhone 即插即用（`MANAGE_USB` 后台自动授权）

星光删掉了系统的 `UsbPermissionActivity`。以 priv-app 安装并白名单 `MANAGE_USB` 后：

1. 安装脚本写入 `settings put global hidden_api_policy_p_apps 1`（及 `pre_p` / `hidden_api_policy`），代码内同时调用 `VMRuntime.setHiddenApiExemptions(new String[]{"L"})` 解除 Android 9 对 `IUsbManager` 隐藏 API 的限制。
2. [DiPlaySessionService.kt](../common/src/main/java/com/shilapi/xcertplay/DiPlaySessionService.kt) 与 [IphoneUsbAdbGrant.kt](../shared/src/main/java/com/shilapi/xcertplay/transport/IphoneUsbAdbGrant.kt) 在后台监听 `ACTION_USB_DEVICE_ATTACHED`，**插入任意一台 iPhone** 时自动调用 `IUsbManager.grantDevicePermission` + `setDevicePackage` 写入系统授权记录（`/data/system/users/0/usb_device_manager.xml`），并在需要时自动软复位 USB，无需手工改 XML 或拔插。

### 3. 车机声道映射（媒体 / 导航 / 通话）

| 音频用途 | 车机流编号 | 系统名称 | 输出设备 | LingPlay 设置 |
| --- | --- | --- | --- | --- |
| 通话 | `0` | `STREAM_VOICE_CALL` | 厂商 `cp_phone` 功放 | `StarlightCarAudio` 打 `cp_phone` + `forceVolumeControlStream(0)`；`0 dB` 软增益；WebRTC AEC3 + 200 Hz 下行滤波 + 85–7400 Hz 上行带通 |
| 音乐 / 媒体 / Siri 回复 | `3` | `STREAM_MUSIC` | `Speaker`（主输出） | `media_audio_channel=3` |
| 导航播报 | `11` | `STREAM_NAVIGATION` | `Speaker 2`（`navi_tts_out` 独立输出） | `navigation_audio_channel=11`；24 kHz；播报中方向盘音量直控流 `11` |

（备选导航流：`16` 为 `STREAM_EXT_NAVIGATION`，同样走 `navi_tts_out`。）

### 4. 方控适配（347 电话/语音键）

方向盘传到安卓层的按键：音量 `24/25`、切歌 `87/88`、电话/语音键 `347`（`KEYCODE_VOICE_CONTROL`）。`StarlightWheelKey` 对 `347` 的映射：

- 无通话时短按：CarPlay **播放 / 暂停**
- 来电响铃时短按：**接听电话**
- 通话中 / 拨号中短按：**挂断电话**

## 工程模式与无线 ADB 入口

进入方式与标注图见 [README.md](../README.md#如何开启无线-adb-并查看车机-ip)。工程模式动态密码规则：

```text
F510C + (年份前两位 + 月) + (年份后两位 + 日)
示例：2026-12-09 → 20+12=32，26+9=35 → F510C3235
```

## 已禁用冗余软件（一键脚本）

已沉淀为 [scripts/starlight_debloat.sh](../scripts/starlight_debloat.sh)，车机恢复出厂设置后可直接 `./scripts/starlight_debloat.sh <车机IP>:5557` 一键禁用（加 `--restore` 可全部重新启用）。使用 `pm disable-user --user 0`，不卸载系统包：

| 程序 | 中文 |
| --- | --- |
| `com.arcvideo.car.iqy.video` | 爱奇艺 |
| `com.tencent.qqmusiccar` | QQ 音乐 |
| `com.karaoke.assistant` | K 歌助手 |
| `com.sgmw.lingos.sgmwmediamusic` | 车机音乐 |
| `com.desaysv.sgmwmediavideo` | 车机视频 |
| `com.sgmw.lingos.sgmwradio` | 收音机 |
| `com.android.car.media` | 车机媒体中心 |
| `com.android.car.media.localmediaplayer` | 本地播放器 |
| `com.desaysv.psmap` | 车机导航地图 |
| `com.android.car.mapsplaceholder` | 地图占位 |
| `com.baidu.map.location` | 百度定位服务 |
| `com.desaysv.e230.sgmwweather` | 天气 |
| `com.sgmw.themestore` | 主题商店 |
| `com.desaysv.usercenter` | 个人中心 |
| `com.yy.sgmwsmartreminder` | 智能提醒 |
| `com.desay_svautomotive.voice_engine` | 车机语音 |
| `com.android.car.messenger` | 短信 |
| `com.android.nfc` | NFC（出厂已禁用） |

## 禁止禁用清单

| 程序 | 中文 |
| --- | --- |
| `com.desaysv.sgmwengmode` | 五菱工程模式（无线 ADB 入口） |
| `com.mediatek.engineermode` | 联发科工程模式 |
| `com.sgmw.lingos.setting` | 车辆设置 |
| `com.android.settings` | 安卓系统设置 |
| `com.sgmw.lingos.eq100.launcher` | 灵犀桌面 |
| `com.sgmw.lingos.hvac` | 五菱空调 |
| `com.android.car.hvac` | 空调底层界面 |
| `com.desaysv.inneravmservice` | 内置全景和倒车影像 |
| `com.android.bluetooth` | 蓝牙协议栈 |
| `com.nforetek.bt` | 德赛蓝牙 |
| `com.android.server.telecom` | 系统通话底层 |
