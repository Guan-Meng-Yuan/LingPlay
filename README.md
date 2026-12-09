# LingPlay · 五菱星光专版 CarPlay

> **实车完美适配**：**2024款 五菱星光共创版（代号 `F510C`，Ling OS / 德赛西威 `spm8666p2_64_car` / 固件 `V4.1.36` / Android 9）**，有线 CarPlay 60Hz 画面、通话回声消除、24 kHz 导航播报、方向盘控制、车机 GPS 转发与 VHAL 跟随大灯均已实车完整验证。
>
> **其他车型说明**：其余车型**尚未实车测试**。理论上同为五菱星光系列且搭载相同车机平台（Ling OS + 德赛西威 MT8666 / Android 9）的车型核心有线 CarPlay 功能可通用，但不同年款/配置（如星光 S 或新平台车机）的屏幕导航栏像素、VHAL 大灯属性 ID、声道编号及工程模式密码前缀可能存在差异，需自行测试验证。

专为 **五菱星光（Ling OS / `spm8666p2_64_car` / Android 9 / MT8666）** 深度定制的有线 CarPlay 车机端应用，永久裁剪无关车型（BYD / Geely / 仪表投屏等）代码，只保留五菱星光日常驾驶最稳、最好用的核心能力。

![LingPlay 五菱星光主页](docs/images/starlight-lingplay-home.png)

## 功能清单

### 1. 有线 USB CarPlay（任意 iPhone 即插即用）
- **通用免弹窗授权**：以系统特权应用（`priv-app` + `MANAGE_USB`）运行，插入**任意一台 iPhone** 均在后台自动静默授予 USB 权限并拉起 CarPlay，无需每次手动点确认框。
- **开机自启与自动连接**：支持车机启动自动拉起，插线即连；CarPlay 中点击车标可随时返回 LingPlay 主页，后台保持连接不断开。
- **有线 60 Hz 流畅画面**：默认以 60 fps 协商 CarPlay 画面，滑动与地图拖动更顺滑。
- **设备识别名统一为 `LingPlay`**：iPhone 端 CarPlay 授权弹窗与车载列表均显示为 `LingPlay`。

### 2. 通话音质与回声消除（C++ Native + WebRTC AEC3）
- **C++ AAudio 低延迟采集**：原生 NDK（`libstarlight_audio.so`）通过 AAudio 直接采集通话麦克风，并带时间戳漂移保护，避免 `EchoReference` 失步。
- **WebRTC AEC3 回声消除**：针对五菱星光实测 200–220 ms 声学回声链路做 180 ms 参考音对齐、24 ms 初始延迟预设，并修复 32 kHz 下 QMF 双分频导致的说话呲啦声，实测回声衰减（ERLE）达 20 dB，通话清晰无回声、无杂音。
- **上下行频段优化**：上行 C++ 85–7400 Hz 带通滤波滤除车厢低频轰鸣与重采样高频底噪；下行 200 Hz 高通人声滤波消除车机扬声器发闷感。
- **Siri 独立声道**：Siri 回复走 `STREAM_MUSIC`（不走失真的 `vr` 通道），语音识别上行走 `VOICE_RECOGNITION`。

### 3. 导航播报、方向盘控制与 GPS 转发
- **24 kHz 高清导航播报**：禁用低码率 8/16 kHz，音乐与导航同时播放时播报清晰不发糊。
- **方向盘音量智能联动**：导航播报期间自动将方向盘音量键切到车机导航通道（`STREAM_NAVIGATION = 11`），播报结束自动还原媒体音量；支持方向盘按键接听/挂断与播放/暂停。
- **车机 GPS 转发给 iPhone**：通过 iAP2 定位协议将车机高精度 GPS 实时转发给手机导航。

### 4. 跟随大灯自动日夜切换
- **VHAL 近光灯精准判断**：监听五菱星光 VHAL `LOW_BEAM_LIGHTS (0x21705084)` 并结合灯光拨杆状态 `HEAD_LIGHT_SWITCH_STATE (0x21405174)`，仅在近光或自动大灯点亮近光时切夜间模式——**忽略示廓灯与关灯打闪（超车闪灯）**。
- **三端同步切换**：开/关大灯时，**LingPlay 主页界面、CarPlay 画面、车机系统主题**同步实时切换白天/黑夜。

### 5. 五菱星光专属极简 UI 与车机调试工具
- **屏幕安全区精准避让**：LingPlay 主页与 CarPlay 画面统一避让车机左侧 102 px 原厂导航栏与顶部 96 px 状态/通知栏，不被任何系统栏遮挡。
- **无线 ADB (5557) 一键开关**：针对星光专用 5557 端口一键启停无线调试。
- **免密码直达工程模式 ADB 页**：
  - 无线 ADB 开启时，点击 **「直达 ADB 设置页」** 通过本机 ADB + `su -p` 直接拉起 `com.desaysv.sgmwengmode/.ui.AdbActivity`，跳过密码页；
  - 界面实时按五菱规则 `F510C + (年份前两位+月) + (年份后两位+日)` 计算并显示当天工程密码（如 2026-12-09 为 `F510C3235`），ADB 关闭时点击自动打开工程模式并提示当天密码。

## 适配硬件环境

| 项目 | 参数 |
| --- | --- |
| 完美适配车型 | 2024款 五菱星光共创版（代号 `F510C`，Ling OS，`spm8666p2_64_car`，固件 `V4.1.36`） |
| 处理器 / 系统 | MediaTek MT8666（ARM64 `arm64-v8a`），Android 9（API 28） |
| 无线 ADB | `<车机IP>:5557`（固定 5557 端口；IP 随热点/Wi-Fi 变化，需按下方步骤自行查看，例如 `172.20.10.3:5557`） |
| 安装路径 | `/system/priv-app/DiPlayHudTest/DiPlayHudTest.apk`（`com.shihab.diplay.hudtest`） |

## 如何开启无线 ADB 并查看车机 IP

每台车机在不同热点/Wi-Fi 下的 IP 地址都可能不同，首次安装前请先按以下步骤进入五菱星光工程模式开启无线 ADB 并查看当前 IP：

1. 打开车机 **设置** App（左侧快捷栏第 6 个图标）→ **系统** → **系统信息**；
2. 在弹出的系统信息弹窗中，依次点击：**左下角 1 次 → 右下角 1 次 → 连续点击「车机软件版本」**，进入工程模式密码页；
3. 输入当天动态密码：规则为 `F510C` + `(年份前两位 + 月)` + `(年份后两位 + 日)`（例如 2026 年 12 月 9 日为 `20+12=32`、`26+9=35` → **`F510C3235`**）；
4. 进入 **「工程师模式」** 后，底部会显示当前车机 IP（如 `IP地址：172.20.10.3`）。按图中红/黄框顺序依次点击即可进入隐藏的 **ADB 设置页** 开启无线调试：
   - **① 右上角空白处点 1 次**
   - **② 中间 `IP地址` 处点 2 次**
   - **③ 右下角空白处点 3 次**
   - **④ 右上角空白处再点 1 次**

![五菱星光工程模式进入 ADB 设置页图解](docs/images/starlight-engmode-adb-guide.png)

> 装好 LingPlay 后，后续只要无线 ADB 处于开启状态，在 LingPlay 主页直接点 **「直达 ADB 设置页」** 即可跳过密码直达；即使 ADB 关闭，按钮上也会自动算出当天密码供查看。

## 编译与安装

```sh
# 1. 编译带本地认证资源的调试版 APK
DIPLAY_AUTH_ASSETS_DIR=/Users/guanmengyuan/.diplay-runtime-assets \
  ./gradlew :mobile:assembleStandaloneDebug

# 2. 推送为系统特权应用（将 <车机IP> 替换为上方查到的实际 IP，例如 172.20.10.3）
./scripts/install_starlight_privapp.sh <车机IP>:5557

# 3.（可选，车机恢复出厂设置后）一键禁用抢占音视频/语音/导航焦点的 18 个冗余原厂软件
./scripts/starlight_debloat.sh <车机IP>:5557
# 如需全部恢复启用：./scripts/starlight_debloat.sh <车机IP>:5557 --restore
```

### 车机恢复出厂设置后一键还原

如果车机恢复了出厂设置，只要连上热点并按上方步骤重新开启无线 ADB（5557 端口），依次执行：
1. `./scripts/starlight_debloat.sh <车机IP>:5557`：禁用实测安全的 18 个原厂语音/音乐/导航/视频冗余包（绝不动工程模式、系统设置、桌面、空调、360 全景与蓝牙协议栈）。
2. `./scripts/install_starlight_privapp.sh <车机IP>:5557`：自动完成 LingPlay 特权安装、权限白名单、`IUsbManager` 隐藏 API 解锁、桌面固定、免弹窗 VPN、GPS 权限与全部默认配置恢复。

更多星光硬件实测记录见 [docs/STARLIGHT.md](docs/STARLIGHT.md)。

## 免责声明

- **仅供个人学习与技术研究使用**：本项目为个人针对车载 Android 音频链路、USB 通信与系统集成的学习与实验记录，**不面向任何商业用途、公开分发或盈利行为**。
- **非官方授权产品**：本项目并非 Apple、上汽通用五菱（SGMW）或任何整车厂/供应商的官方或授权产品，与上述品牌无任何关联、背书或合作关系；`CarPlay` 及相关商标与图标版权归 Apple Inc. 所有。
- **安全与风险自负**：修改车机系统分区（`priv-app`）、禁用系统应用或开启调试模式存在导致车机异常、失保或影响行车安全的风险。请在驻车安全环境下测试，切勿在驾驶过程中操作调试功能；因使用本项目产生的任何直接或间接损失、法律责任及安全风险均由使用者自行承担。
- **不包含专有密钥**：本仓库仅包含开源代码与文档，不包含任何第三方认证密钥、签名证书或私有固件资产。

## 开源与致谢

本项目基于 [DiPlay](https://github.com/shihabal3amri/DiPlay) / [xcertplay](https://github.com/shilapi/xcertplay)（GPL-3.0）与 [DiAuto](https://github.com/shihabal3amri/DiAuto)（AGPL-3.0）进行五菱星光专版学习与定制，沿用对应开源协议并保留原始版权声明。
