# 五菱星光（本 fork）

这台车是上汽通用五菱星光，车机为 Ling OS，型号 `spm8666p2_64_car`，Android 9，固件 `V4.1.36`。无线 ADB 只使用 **5557**。本机构建的 DiPlay 连接 `127.0.0.1:5557`，不再连接 5555。电脑访问车机时用过的地址是 `172.20.10.3:5557`，该地址不写进应用。

工程模式是 `com.desaysv.sgmwengmode`。不要禁用工程模式、联发科工程模式、车辆设置、安卓设置、桌面、空调、倒车影像，以及蓝牙协议。

调试版版本名后缀是 `-starlight`。

## 代码改动

- **只做五菱星光有线 USB CarPlay**：无线（热点 / P2P / Bonjour / RFCOMM）与 BYD/吉利/DiLink 仪表盘等其它车型路径已从主链路拿掉；品牌固定五菱；运行时只走 USB NCM。插上数据线即可连接。
- `LocalAdb` 默认端口改为 5557，不再尝试 5555。
- 各语言里原来写着 `adb tcpip 5555` 的提示改成 5557。
- 调试版 `versionNameSuffix` 为 `-starlight`。
- 连接设置里有「打开工程模式」，打开 `com.desaysv.sgmwengmode.MainActivity`。无线 ADB 仍要在那个界面里手动打开。
- 等待页、首页和桌面图标用的 `ic_carplay` 换成五菱全球银标（菱形双翼，不含 WULING 文字），背景透明，深色和浅色界面都能看清。
- 星光 **不要**开「CarPlay 通话使用车机电话音频」：车机 `registerPhoneAccount` 报 non-voice capable，`placeCall` 还要 `CALL_PHONE`，Telecom 起不来。代码里该开关在星光上强制为关。
- 星光通话不走 Android `usb_phone_call` BUS，也不切 `MODE_IN_COMMUNICATION`。车机原生蓝牙电话保持 `MODE_NORMAL`，靠 `SvCarAudioManager` 给 `AudioAttributes` 打 `key_car_audio_type`（`bt_phone` / `cp_phone`）并走厂商功放。CarPlay 走同一套：`StarlightCarAudio.enterPhone` → 打 `cp_phone` 标签、`setStreamToMcu(cp_phone)`、开 ECNR、transient focus（`USAGE_MEDIA` + tags）、若 `STREAM_VOICE_CALL` 音量为 0 则抬起、以及 `forceVolumeControlStream(STREAM_VOICE_CALL)`。挂断时 `leavePhone` 必须用 `-1` 清掉 force stream（AOSP 哨兵值）；**不要**传 `USE_DEFAULT_STREAM_TYPE`（`Integer.MIN_VALUE`），否则 `volControlStream` 卡成 `-2147483648`，挂断后媒体键全部报 `Bad stream type`、没有音量条。媒体开始播放时也会 `ensureDefaultVolumeControl` 自愈。方向盘音量条跟 `STREAM_VOICE_CALL`（最大 39）；中档听感偏小，所以通话 PCM 额外加 `CALL_SOFT_GAIN_DB`（当前 +9 dB）软增益，不改系统音量档位。
- 方向盘音量键由车机 OEM KeyPolicy（SGMWBTPhone / MediaSession）处理，**不要**再注册 `SvKeyPolicyManager` 自己调音量——和 `forceVolumeControlStream` 叠在一起会一按两级。WheelKey Accessibility 在这台车上不必开。
- 导航播报时 CarPlay 不抢共享音频焦点（叠在媒体上），OEM 仍把方控指到媒体，且德赛 `AudioService` 在 `isMusicActive=true` 时会忽略 `forceVolumeControlStream(11)` 抢回 `STREAM_MUSIC`。`StarlightCarAudio.enterNavigation` 在导航 PCM 写出时 `forceVolumeControlStream(11)`，同时 `StarlightWheelKey.handleNavigationVolume` 在 `CarPlayHostActivity` 导航播报期间拦截方向盘音量键直接调 `adjustStreamVolume(11)`，播报结束后恢复媒体音量。另默认开启 `speech_without_8_16_khz=true`，避免导航流协商成 8 kHz 座机音质（实测升至 24 kHz 清晰立体声）。
- **通话回声消除与人声滤波**：星光默认开启 `call_echo_cancellation=true`（使用 **WebRTC AEC3** `cn.enaium.webrtc:webrtc-aec3-kmp-android`，参考信号延后 `180 ms` 对齐车机 200～220 ms ALSA 环路延迟，参考相位锁 `slewMillis=25 / resyncMillis=80`，软件 AEC 开启时关闭车机 `switchEcnr`，下行软增益改为 `0 dB` 杜绝削波）并默认开启 `call_voice_filter=true`（200 Hz 高通滤波消除扬声器低频发闷）。
- **车机 GPS 转发给 iPhone**：默认开启 `location_reporting_enabled=true`，安装脚本自动授予 `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` 并写入 `location_mode=3` + `location_providers_allowed=+gps`，通过 iAP2 NMEA 把车机 GPS 喂给 CarPlay。
- Siri：下行（她说话）走媒体 `STREAM_MUSIC`（`media_audio_channel=3`），**不要**再打 `cp_siri`（会变成 `tags=stream=vr`，听感不对）。上行（你说话）仍用 `VOICE_RECOGNITION` 麦克风源。
- 测通话音量时：**不要**把 iPhone 蓝牙电话连上车机（保持 BT 协议栈开着即可，无线 CarPlay 发现还要用）。只测 CarPlay 通话；方控音量键是 `24/25`。
- 日志：`xcertplay-usb` 的 `Audio: starlight tagged type=cp_phone` / `phone focus` / `forceVolumeControlStream STREAM_VOICE_CALL`。`setStreamToMcu` 若报 “No external power amplifier” 仍可出声，以有声音 + 电话音量条为准。
- **跟随大灯**：这台固件不发 `HEADLAMP_ON/OFF` 广播。SGMWSetting 跟的是 VHAL 位置灯 `ID_POSITION_LIGHTS`（`0x23705085`，area 1/2，值为 `byte[]`，首字节非 0 = 开）。自动大灯也是翻同一属性。DiPlay 用反射订该属性，并把 `UiModeManager` 夜色同步给车机主题（需已授予 `WRITE_SECURE_SETTINGS`）。读属性需要特权权限 `android.car.permission.CAR_EXTERIOR_LIGHTS`，调试包请用 `./scripts/install_starlight_privapp.sh` 装成 `/system/priv-app/DiPlayHudTest`，不要用普通 `adb install`。

## 车机实测配置（已生效）

### 1. 有线稳定：USB 充电电流改为低（500 mA）

默认高电流下，连接 CarPlay 出画面约 10 秒后车机 `xhci-mtk` 会报传输错误并断开 iPhone。在 `xcertplay_airplay.xml` 中将 `usb_charging_current` 设为 `low`（500 mA）后连接稳定不断线。

### 2. 重启免 ADB 授权：`usb_device_manager.xml`

星光删掉了系统的 `UsbPermissionActivity`，重启后无线 ADB 5557 也会关闭。以 priv-app 安装并白名单 `MANAGE_USB` 后，LingPlay 会在连接时自己调用 `IUsbManager.setDevicePackage` + `grantDevicePermission`，把当前 iPhone 永久绑到 `com.shihab.diplay.hudtest`（写入 `/data/system/users/0/usb_device_manager.xml`；iPhone 序列号 40 字节，尾部 16 个 `\0` 会序列化成 `&#0;`）。

**Android 9 隐藏 API：** 仅有 priv-app + `MANAGE_USB` 不够。进程内反射 `IUsbManager` 会被 greylist 拦住（日志里常变成 `ADB_UNAVAILABLE`，其实是反射失败）。这台车的 eng `su` 是 `su -p <密码> 0 sh -c …`，密码为 `sgmw**HK_305`，已写进 `IphoneUsbAdbGrant.STARLIGHT_SU_PASSWORD`，反射失败时应用内可以走这条 root 授权。仍应同时：

1. 安装脚本写入 `settings put global hidden_api_policy_p_apps 1`（以及 `hidden_api_policy_pre_p_apps` / `hidden_api_policy`）
2. 代码里在授权前调用 `VMRuntime.setHiddenApiExemptions(new String[]{"L"})`

授权后若当前这次插入仍 `hasPermission=false`（开机就插着线常见），代码会 `resetDevice` / sysfs `authorized` 软复位，不必再手动拔插。

插上即用（不用点图标）：`CarPlayHostActivity` 已声明 `USB_DEVICE_ATTACHED`；写好 `setDevicePackage` 后，系统会在插上 iPhone 时直接打开 CarPlay。另开「车机启动后打开」+「打开时连接」，开车后即使还没插线也会先起来等手机。

没有 priv-app / `MANAGE_USB` 时，仍可临时打开无线 ADB，用 root shell 调同一次 `setDevicePackage` 追加绑定。

### 3. 车机声道映射（媒体 / 导航 / 通话）

实测这台星光车机的系统音频流编号如下：

| 音频用途 | 车机流编号 | 系统名称 | 输出设备 | DiPlay 设置 |
| --- | --- | --- | --- | --- |
| 通话 | `0` | `STREAM_VOICE_CALL` | 厂商 `cp_phone` 功放（非 `usb_phone_call`） | 关「车机电话音频」；`StarlightCarAudio` 打 `cp_phone` + `forceVolumeControlStream(VOICE_CALL)`；PCM `+9 dB` 软增益 |
| 音乐 / 媒体 | `3` | `STREAM_MUSIC` | `Speaker`（主输出） | `media_audio_channel=3` |
| 导航播报 | `11` | `STREAM_NAVIGATION` | `Speaker 2`（`navi_tts_out` 独立导航输出） | `navigation_audio_channel=11`；播报中 `forceVolumeControlStream(11)` 让方控跟导航条 |

（备选导航流：`16` 为 `STREAM_EXT_NAVIGATION`，同样走 `navi_tts_out`。）

### 4. 开机自动连接

星光默认开启「打开 LingPlay 时连接」和「开机自动启动」，并把 CarPlay 放在 LingPlay 同一任务里（切到其他应用可保活）。开机时不要用 `CLEAR_TOP` 再拉一次 LingPlay：会把正在连接的同任务 CarPlay 页清掉，看起来像进了连接状态又退回设置页，需要再点一次「连接手机」。USB 重新枚举触发的 `CarPlayHostActivity` 也不要去重启已在连接中的同任务页。

`install_starlight_privapp.sh` 在重启后会先 `am force-stop`（好写 hidden API 与 USB 偏好），若不停干净就启动，会把正在配对的会话取消（日志：`Lockdown pairing was cancelled` + `Activity destroyed`）。脚本必须在 seed / soft-replug **之后**再 `am start` 一次 LingPlay。

### 5. 方控适配（347 电话/语音键）

实测这台星光方向盘传到安卓层的按键：音量 `24/25`、切歌 `87/88`、电话/语音键 `347`（`KEYCODE_VOICE_CONTROL`，不被系统拦截）。已在 `StarlightWheelKey` 中适配 `347`（不触发 Siri）：

- 无通话时短按：CarPlay **播放 / 暂停**
- 来电响铃时短按：**接听电话**
- 通话中 / 拨号中短按：**挂断电话**

通话相位来自 iAP2 `CallStateUpdate`（`0x4155`）。`Iap2ControlMessages.subscriptions()` 会发 `StartCallStateUpdates`；`CarPlayController.onRouteFrame` 把帧喂给 `CarPlayCallTracker`，方控据此在接听 / 挂断 / 播放暂停之间切换。会话结束时清空。

## 已设置的开机 ADB

2026-12-04 在车机上写入，当时没有重启验证。这台车只有 USB ADB 和网络 ADB 两种。`svmtknetlogadb` 不是第三种 ADB，它只在开机后给联发科日志发广播，没有打开。

| 项 | 值 | 作用 |
| --- | --- | --- |
| `persist.sys.usb.config` | `adb` | USB 数据线 ADB，当时 `sys.usb.state` 也是 `adb` |
| `persist.sv.adb_debug` | `1` | 车机 OTG 调试开关，打开后 USB 口才进入 ADB |
| `persist.adb.tcp.port` | `5557` | `adbd` 会读这个持久端口，开机后监听 5557 |
| `settings global adb_enabled` | `1` | 开发者选项里的 USB 调试总开关 |
| `sys.wifiadb.enable` | `true` | 工程模式里的无线 ADB。它不是持久属性，重启后不一定还在 |
| `persist.sys.wifiadb.enable` | `true` | 只是把上面那个开关的意图记下来。启动脚本读的是 `sys.wifiadb.enable`，不读这一条 |

工程模式若在开机时把 `sys.wifiadb.enable` 写成 `false`，系统会把端口改成 0 并重启 `adbd`，从而盖掉 5557。2026-12-04 重启后，`5555` 和 `5557` 都没有自己打开。后来连上，是因为手动打开了工程模式里的 ADB 开关，不是开机设置生效。

## 已禁用

用 `pm disable-user --user 0` 禁用，没有卸载。`com.android.nfc` 是出厂就禁用的，不是这次关的。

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
| `com.sgmw.lingos.btcall` | 蓝牙电话 |
| `com.example` | 电话拨号 |
| `com.android.nfc` | NFC（出厂已禁用） |

电话走 DiPlay 的 CarPlay，不走车机蓝牙电话。车机语音和主题商店是系统里实际获准使用麦克风的程序，二者都已禁用。

## 通话仍保留

| 程序 | 中文 | 原因 |
| --- | --- | --- |
| `com.android.bluetooth` | 蓝牙协议 | 无线 CarPlay 靠它发现 iPhone |
| `com.nforetek.bt` | 德赛蓝牙 | 车机实际使用的蓝牙 |
| `com.android.server.telecom` | 通话管理 | 系统通话底层，不是电话界面 |

蓝牙名称是 `F510C-484220`。

## 不要禁用

| 程序 | 中文 |
| --- | --- |
| `com.desaysv.sgmwengmode` | 五菱工程模式，无线 ADB 的入口 |
| `com.mediatek.engineermode` | 联发科工程模式 |
| `com.sgmw.lingos.setting` | 车辆设置 |
| `com.android.settings` | 安卓系统设置 |
| `com.sgmw.lingos.eq100.launcher` | 灵犀桌面 |
| `com.sgmw.lingos.hvac` | 五菱空调 |
| `com.android.car.hvac` | 空调底层界面 |
| `com.desaysv.inneravmservice` | 内置全景和倒车影像 |
| `com.android.bluetooth` | 蓝牙协议 |
| `com.nforetek.bt` | 德赛蓝牙 |
