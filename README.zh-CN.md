# Phone Input（手机输入）

[English](README.md)

**把手机当成电脑的触控板和键盘。** 只有一个界面：一块 Windows 精确触控板，外加一个在它上面呼出的键盘，直接打进电脑当前聚焦的窗口。打开就能拖、点、打字。

基于 [NectarLink](https://github.com/thtbee/nectarlink) 的 Rust 核心（`nectarlink-core`，MPL-2.0），走它的加密 QUIC 链路。电脑端既可以用本项目自带的接收端，也可以用**现有的 NectarLink 桌面端**。

设计文档：[`docs/DESIGN.md`](docs/DESIGN.md) · 视觉稿：[`docs/mockups/index.html`](docs/mockups/index.html)

## 功能

| | 怎么用 |
|---|---|
| **触控板**（整屏） | 一指拖动移动 · 点按 = 左键 · 点按后紧接着再触下并停顿一下 = 拖拽 · 双指：滚动 / 同时点按 = 右键 / 张合 = 缩放* · 三指上/下 = 任务视图 / 显示桌面，左/右 = 切换应用*，三指点按 = 搜索* · 四指左/右 = 切换桌面*，四指点按 = 通知* |
| **键盘** | 触控板角落的键盘按钮呼出输入框、两排按键（`Esc Tab ← ↑ ↓ → ⋯` 和 `Ctrl Alt Shift Win ↵`）与手机输入法；中间仍是触控板。**发送**把缓冲的文字发到电脑；输入法自带的收起按钮或左上角返回箭头整体收起。 |
| **返回箭头**（左上角） | 回到电脑列表。系统返回手势同样；系统抢走触控板手势后紧接着的返回会被忽略。 |

\* 需要电脑端支持 `input.gestures`（Phone Input for PC；Windows/Linux 上的 NectarLink）。

设置项：触控板速度、利手（镜像键盘按钮和按键行）、触觉反馈、常亮、**滚动方向**（内容跟随手指，或像鼠标滚轮）、边缘保护边距、**实时上屏**（开：边打边出现在电脑上，电脑按桌面环境选用它自己的输入协议，见 [`pc-client/README.md`](pc-client/README.md)；关：先在手机里打好，「发送」整段发过去——用粘贴或逐字键入）、帮助。

从触控板边缘起手的滑动不会触发系统返回：触控板独占屏幕时隐藏导航栏（Android 只有在这种状态下才取消手势排除区 200 dp 的上限），同时触控板本身也被排除。

**下载：** [Releases](https://github.com/leido/phone-input/releases) 页面有 Android APK 和 Linux / Windows / macOS 的电脑端；每次构建的产物也在 [Actions](https://github.com/leido/phone-input/actions) 页。

## 构建

需要 Android SDK（platform 36、NDK 30）、JDK 17+，以及带 Android 目标和 `cargo-ndk` 的 Rust：

```
rustup target add aarch64-linux-android
cargo install cargo-ndk
git submodule update --init      # NectarLink 核心，版本固定在 .gitmodules
./gradlew assembleDebug          # → app/build/outputs/apk/debug/app-debug.apk
./gradlew :feature:test          # 纯逻辑单元测试
```

Gradle 用 `cargo ndk` 编译核心（`android` profile：release 优化），再用 UniFFI 从编译出的库生成 Kotlin 绑定；两者都是生成源码，不入库。给模拟器构建加 `-Pphoneinput.abis=arm64-v8a,x86_64`。设置了 `PHONEINPUT_KEYSTORE` / `PHONEINPUT_KEYSTORE_PASSWORD` 时 release APK 会正式签名，否则用调试密钥。

安装：`adb install -r app/build/outputs/apk/debug/app-debug.apk`。

## 配对

1. 电脑上启动 **Phone Input for PC**（它会打印二维码），或启动 [NectarLink](https://github.com/thtbee/nectarlink/releases) 并打开它的设置向导。
2. 手机 Phone Input 里点 **添加电脑 › 扫码**，对准屏幕。（也可以直接粘贴配对链接；任何能打开 `nectarlink://pair` 链接的相机 App 都会跳进 Phone Input。）
3. 用 Phone Input for PC 时，**配对即授权**。用 NectarLink 时，第一次要在电脑上点 **允许**（或在它的 设置 › 设备 里打开「远程鼠标、键盘和 Deck」）。

只有一台电脑在线时，App 启动会直接进入它的触控板。

## 目录

```
feature/   纯 Kotlin：触控板手势状态机、输入差分 + 输入法合成过滤、文本分块、按键控制器（修饰键、按住的键）、滚动方向
app/       Compose 界面、NectarLink 核心桥接、设置
pc-client/ 电脑接收端：Rust，链接同一份核心，注入输入；命令行版 + 桌面版（Tauri：窗口与托盘图标）
nectarlink/  子模块：Rust 核心（MPL-2.0）
docs/      设计文档与视觉稿
.github/   构建：Android APK + Linux/Windows/macOS 电脑端安装包
```

## 电脑端

两种让电脑接收输入的方式：

- **Phone Input for PC**（[`pc-client/`](pc-client/)）—— 本项目自带的接收端，有**桌面版**（窗口里显示配对二维码和手机状态，**托盘图标**随连接状态变色）和**命令行版**。它自己注入键鼠输入（Linux 走 `/dev/uinput`，Windows/macOS 走系统 API），不需要 NectarLink 桌面端。Linux（.deb）、Windows（.exe）、macOS（.dmg）的安装包由 GitHub Actions 产出；见 [`pc-client/README.md`](pc-client/README.md)。
- **NectarLink 桌面端** —— 完整的伴侣软件，在那里允许后同样接收本手机的输入。

## 还需要跑别的吗？

- **手机上：** 不需要。核心随 App 启动，没有服务要开；NectarLink 自己的 Android App 也借不上——它导出的 AIDL 服务是给**反方向**（电脑控制手机）用的，不提供手机→电脑的输入。所以 Phone Input 自带一份核心（约 23 MB），作为一台独立设备与电脑配对。
- **电脑上：** Phone Input for PC，或 NectarLink。

Phone Input 退到后台一段时间后，电脑上可能显示它离线（Android 会冻结后台应用）；重新打开 App 立即恢复。

## 隐私

无账号、无云端、无统计。相机只在配对扫码时使用。麦克风、通讯录、短信、存储从不触碰；权限只有本地网络、相机、唤醒锁和振动。输入的文字从不记录（协议禁止），输入框内容只存在于内存。

## 许可

GPL-3.0-or-later，与本项目部分代码所派生的 NectarLink Android App 相同（© Bee / thtbee）。Rust 核心为 MPL-2.0，以库形式链接。许可证全文在 App 的 设置 › 关于与开源许可 中。
