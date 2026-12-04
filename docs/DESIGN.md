# Phone Input — 设计文档 v0.2

> 从 [NectarLink](https://github.com/thtbee/nectarlink) 的「Control PC」中提取**触控板**与**键盘输入**两项能力，做成一个独立、极简、可盲操作的 Android App。
>
> v0.2 变更：**去掉** 空中鼠标、语音输入、鼠标按键行；**只保留** 触控板模式 + 键盘模式；键盘由右下角 **▼** 呼出；右上角新增**全屏**；新增「系统边缘手势处理」与「键盘模式焦点与事件路由」两章（§7、§8）。
>
> | | |
>---|---|
> 版本 | 0.2（草案，待评审） |
> 日期 | 2026-12-03 |
> 状态 | 设计阶段，未开始实现 |
> 参考 | NectarLink `android/` 源码、`docs/protocol/remote.md`、`docs/guide/input-and-control.md`；[mobile-android-design](https://github.com/wshobson/agents/tree/main/plugins/ui-design/skills/mobile-android-design) 技能（Material 3 / Compose 模式） |

---

## 目录

1. [目标与范围](#1-目标与范围)
2. [现状分析：NectarLink 怎么做的](#2-现状分析nectarlink-怎么做的)
3. [架构设计](#3-架构设计)
4. [信息架构与导航](#4-信息架构与导航)
5. [人体工程学原则](#5-人体工程学原则)
6. [控制页布局](#6-控制页布局)
7. [键盘模式：布局、焦点与事件路由](#7-键盘模式布局焦点与事件路由)
8. [系统边缘手势处理](#8-系统边缘手势处理)
9. [交互规格](#9-交互规格)
10. [视觉设计](#10-视觉设计)
11. [状态、反馈与容错](#11-状态反馈与容错)
12. [技术方案](#12-技术方案)
13. [性能与电量](#13-性能与电量)
14. [权限、隐私与许可](#14-权限隐私与许可)
15. [提取清单](#15-提取清单)
16. [里程碑](#16-里程碑)
17. [开放问题](#17-开放问题)

---

## 1. 目标与范围

### 1.1 一句话

把手机变成电脑的**触控板 + 键盘**，打开即用，不看屏幕也能操作。

### 1.2 设计目标（按优先级）

| # | 目标 | 可度量标准 |
|---|---|---|
| G1 | **打开即控制** | 只有一台已配对电脑时，冷启动到可移动指针 ≤ 1.5 s；热启动 ≤ 0.5 s |
| G2 | **低延迟** | 局域网内端到端（手指 → PC 指针）p95 < 30 ms；本地处理 < 8 ms |
| G3 | **盲操作** | 移动、左右键、滚动、Esc、修饰键全部凭触觉与肌肉记忆完成 |
| G4 | **边缘不误触** | 从 Pad 任意边缘起手的拖动，100% 不触发系统返回手势（§8） |
| G5 | **键盘不打架** | 键盘模式下触摸 Pad 不收起键盘、不丢焦点、不被滚动抢走（§7） |
| G6 | **协议兼容** | 与现有 NectarLink PC 端（`remote_input` 已授权）直接配对使用 |
| G7 | **小而省电** | APK < 30 MB（其中 Rust core 约 23 MB，含 iroh/QUIC/SQLite）；无传感器、无麦克风；控制页静置 10 min 后允许息屏 |

### 1.3 范围内

- ✅ 触控板（Windows 精确触控板手势：单指移动/点按/双击保持拖拽、双指滚动/右键/缩放、三/四指手势）
- ✅ 键盘模式（输入框 + 系统 IME + 特殊键栏 + 修饰键锁存；输入框高度随内容变化；Pad 占满剩余空间）
- ✅ 全屏模式（沉浸，隐藏系统栏与键盘入口，防误触）
- ✅ 系统边缘手势处理（全屏与非全屏均生效）
- ✅ 设备连接（配对、选择、在线/授权状态、唤醒）
- ✅ 设置（触控板速度、利手、触觉、常亮、边缘保护边距）

### 1.4 范围外

| 能力 | 原因 | 备注 |
|---|---|---|
| 空中鼠标 | v0.2 移除 | 陀螺仪代码不进仓库 |
| 语音输入 | v0.2 移除 | 不申请 `RECORD_AUDIO` |
| 鼠标按键行（左/右/中） | v0.2 移除 | 左键 = 点按 Pad；右键 = 双指点按；**中键不提供**（已确认，不设替代手势） |
| 演示 / 激光笔、屏幕镜像、手柄、Deck | 非本次需求 | `slide`/`laser`/`pad` 消息不使用 |

---

## 2. 现状分析：NectarLink 怎么做的

### 2.1 代码地图（Android 侧，只列本次要用的）

```
android/app/src/main/kotlin/app/nectarlink/android/
├── core/Core.kt                      # 远程输入门面：remoteCheck/Move/Scroll/Button/Text/Key/Gesture
│                                     #   - remoteMove() 在锁内合并 120Hz 采样，一帧最多发一个数据报
│                                     #   - remoteCommand() 把 NectarlinkException 映射到 RemoteAccess
├── core/CoreState.kt                 # Device 模型、online、has(capability)
├── ui/KeepAwake.kt                   # 触控后 10 min 内保持常亮
└── ui/remote/
    ├── RemoteScreen.kt               # TouchpadSurface（Canvas 指示器 + pointerInput）、
    │                                 #   TouchpadView（键盘打开时的输入框 + typingDiff 转发）、SpecialKeysBar
    ├── TouchpadGestures.kt   ( 270)  # 触控板手势状态机（纯逻辑，可单测）
    ├── RemoteMath.kt                 #   只取 UtteranceJoiner.chunkUtf8（256 B 分块）与 TouchpadBallistics（加速曲线）
    └── TypingDiff.kt         (  24)  # IME 文本差分 → Backspace 次数 + 新增文本
```

### 2.2 协议（`docs/protocol/remote.md`，本 App 只用这一子集）

| 通道 | 承载 | 内容 |
|---|---|---|
| QUIC 数据报（tag `0x01`） | 可丢失、连续 | `move{dx,dy}`、`scroll{dx,dy}` |
| 控制流 `remote.input` | 必达、需鉴权 | `button(left/right, click/down/up)`、`text`、`key`、`gesture` |
| 控制流 `remote.check` | 鉴权探测 | Allowed / Denied / Unsupported / Offline |

约束：`move` 每轴 ∈ [-4000, 4000]；`scroll` ∈ [-200, 200] 格；`text` 1–256 UTF-8 字节、无控制字符；数据报限速 240/s。**原样复用，不另起协议。**

### 2.3 现有实现里与本设计直接相关的两处

| # | 现状 | 本设计对策 |
|---|---|---|
| P1 | 键盘打开时，输入框/特殊键/修饰键放在一个 `verticalScroll` 列里，Pad 条带放在列外以免被滚动抢手势（#52） | 沿用「Pad 不嵌套在任何滚动容器里」的原则；输入框改为自身内部滚动（§7.2） |
| P2 | `onValueChange` 对 `TextFieldValue.text` 做差分并**立即转发**，中文拼音合成期间 PC 会先收到拼音再被退格替换 | 只转发「已上屏」文本，合成区间不转发（§7.5） |
| P3 | 未处理系统边缘返回手势；Pad 占满宽度时从左/右边缘起手会触发返回 | `systemGestureExclusion` + 分层 `BackHandler` + 边距兜底（§8） |
| P4 | 顶部四段模式切换、常驻语音条、按钮行 | 全部移除；只剩 状态条 + Pad + ▼（§6） |

---

## 3. 架构设计

### 3.1 关键决策 D1：复用 Rust core，保证与现有 PC 端互通

```
┌──────────────────────────────── Android APK ────────────────────────────────┐
│  ┌─────────────────────────── UI (Compose, GPL-3.0-or-later) ─────────────┐  │
│  │  ConnectScreen · ControlScreen(StatusStrip / Pad / KeyboardPanel) ·    │  │
│  │  SettingsScreen · theme · components                                   │  │
│  └──────────────────────────────┬──────────────────────────────────────────┘  │
│                                 │ StateFlow / suspend                        │
│  ┌──────────────────────────────▼──────────────────────────────────────────┐  │
│  │  feature/ (纯 Kotlin，可单测)                                             │  │
│  │   InputController       — 意图 → 协议消息；down/up 配对；修饰键锁存        │  │
│  │   TouchpadGestureLogic  — 触控板手势状态机（原 TouchpadGestures.kt）        │  │
│  │   TypingDiff + CommittedText — IME 差分 + 合成过滤                       │  │
│  │   TextChunker / TouchpadBallistics                                      │  │
│  └──────────────────────────────┬──────────────────────────────────────────┘  │
│  ┌──────────────────────────────▼──────────────────────────────────────────┐  │
│  │  data/RemoteRepository   — 门面：只暴露 remote.* + 配对/设备列表/唤醒     │  │
│  └──────────────────────────────┬──────────────────────────────────────────┘  │
│                                 │ UniFFI (JNI)                              │
│  ┌──────────────────────────────▼──────────────────────────────────────────┐  │
│  │  nectarlink-ffi → nectarlink-core (Rust, MPL-2.0)                        │  │
│  │   身份/配对/iroh QUIC/发现/CBOR/限速/remote.input 服务                    │  │
│  └──────────────────────────────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────────────────────┘
                                   │ QUIC (ALPN nectarlink/0)
                          ┌────────▼─────────┐
                          │  NectarLink PC   │  input.inject / input.gestures
                          │  (现有版本即可)   │  remote_input 开关
                          └──────────────────┘
```

**为什么复用 core**：配对、发现、QUIC + 原始公钥认证、中继、限速、错误码在 core 里已成熟且有测试；协议兼容是 G6 的前提；MPL-2.0 允许以库形式链接进 GPL App（§14.3）。

### 3.2 分层职责

| 层 | 职责 | 不做什么 |
|---|---|---|
| **UI** | 渲染、手势采集（`pointerInput`）、触觉、IME、系统栏与边缘排除 | 不拼协议消息、不判权限 |
| **feature** | 把「意图」翻译成协议消息；所有阈值/滤波/差分/状态机；纯 Kotlin | 不依赖 Android Framework |
| **data** | 设备列表、在线/授权状态、RTT；把 `NectarlinkException` 映射为 `RemoteAccess` | 不含 UI 状态 |
| **core (Rust)** | 一切网络与安全 | — |

### 3.3 与 NectarLink 共存

本 App 与 NectarLink 手机端可以同时安装：不同 `applicationId`、各自独立的设备密钥。PC 端会把它们视为两台设备，各自需要授权一次 `remote_input`。

---

## 4. 信息架构与导航

### 4.1 页面与模式

| 页面/模式 | 作用 | 进入方式 |
|---|---|---|
| **Connect** | 设备列表、添加电脑 | 冷启动且无唯一在线设备时 |
| **Control · 触控板模式**（默认） | 状态条 + Pad + ▼ | 点设备卡片；或冷启动自动进入 |
| **Control · 全屏模式** | 只有 Pad + 半透明退出钮 | 状态条右上角 ⤢ |
| **Control · 键盘模式** | 输入框 + Pad + 特殊键 + IME | **仅**右下角 ▼ |
| **Settings** | 速度、利手、触觉、常亮、边缘保护 | 状态条长按 / Connect 右上角 |

### 4.2 导航规则（类型安全路由，参考技能 `android-navigation.md`）

```kotlin
@Serializable object Connect
@Serializable data class Control(val deviceId: String)
@Serializable object Settings
// 有且仅有一台在线设备 → 启动直接 navigate(Control(id))
```

### 4.3 返回键分层（`BackHandler`，按层级消化，绝不误退出）

```
键盘模式打开        → 关闭键盘（IME 隐藏、修饰键清空、输入框内容保留）
全屏模式            → 退出全屏
否则                → 离开 Control（多设备回 Connect；单设备 moveTaskToBack，下次秒开）
```

这条分层同时是 §8 系统返回手势**万一**触发时的兜底：最坏情况是收起键盘或退出全屏，绝不会把 App 退掉。

### 4.4 预期使用时长

「秒开秒用」的工具：80% 的会话 < 60 秒。导航深度 ≤ 2，无引导页阻塞。

---

## 5. 人体工程学原则

### 5.1 拇指热区

```
┌────────────────────────┐
│  难以触及 (顶部 1/3)     │  ← 只放只读状态 + 低频的全屏切换
├────────────────────────┤
│  伸展可达 (中部)         │  ← Pad 主体
├────────────────────────┤
│  自然热区 (底部 1/3)     │  ← ▼ 键盘按钮（触控板模式）/ 特殊键 + 修饰键（键盘模式）
└────────────────────────┘
```

- **R1** 可点控件距屏幕底边 ≤ 160 dp（全屏切换钮除外，它必须「不易误触」）；
- **R2** 只读信息放顶部，不阻挡 Pad；
- **R3** 键盘打开后，Esc/Tab/方向与修饰键两行**紧贴 IME**，双手打字时左拇指覆盖左半边。

### 5.2 触控目标

| 控件 | 尺寸 | 间距 |
|---|---|---|
| ▼ 键盘按钮 | 56 × 56 dp | 距 Pad 边 16 dp，距屏幕右/下边缘 ≥ 系统手势 inset |
| 特殊键 / 修饰键 | 40 dp 高，≥ 48 dp 宽 | 6 dp |
| 输入框 | ≥ 56 dp，随内容到 ≤ 5 行 | — |
| 全屏切换 / 退出 | 40 × 40 dp | — |

### 5.3 盲操作三要素

1. **形状固定**：Pad 永远是「除状态条外的一切」；▼ 永远在右下（利手可镜像）；
2. **触觉可区分**：点按 / 按下 / 右键 / 修饰键锁存 / 模式切换 各不相同（§9.5）；
3. **边界明确**：Pad 用 1 dp `outlineVariant` 与状态条分隔。

---

## 6. 控制页布局

### 6.1 触控板模式（非全屏，默认）

```
0 dp ┌──────────────────────────────────────────────┐
     │ 9:41                            ▂▄▆  █        │ 系统状态栏
     ├──────────────────────────────────────────────┤
     │ ▏● 工作电脑   ⌁ 12 ms                   ⤢     │ 48 dp  StatusStrip
     ├──────────────────────────────────────────────┤          (点击 → 切换设备；长按 → 设置)
     │                                              │
     │                                              │
     │                                              │
     │                 PAD                          │ flex    systemGestureExclusion
     │      拖动移动 · 点按左键 · 双指右键或滚动        │         surfaceContainerHigh
     │         双击并按住拖拽 · 三/四指手势            │         圆角 28 dp（全屏时 0）
     │                                              │
     │                                              │
     │                              ┌────┐          │
     │                              │ ▼  │          │ 56 dp  KeyboardFab（tonal）
     │                              └────┘          │         右下角，距 Pad 边 16 dp
     ├──────────────────────────────────────────────┤
     │           (navigationBars / 手势 inset)       │
     └──────────────────────────────────────────────┘
```

**只有三个元素**：状态条、Pad、▼。没有 Dock、没有按钮行、没有语音条。

| 区 | 高度 | 内容 | 行为 |
|---|---|---|---|
| StatusStrip | 48 dp | 连接点、设备名、RTT、⤢ | 10 s 无触摸淡出至 20%；**不**从系统手势中排除（见 §8.4，保留一条「正规返回」通道） |
| Pad | 剩余全部 | 指针操作面 | 唯一的灵活区域；边缘排除；首次提示卡成功 3 次后消失 |
| KeyboardFab | 56 dp | `keyboard_arrow_down` | 浮在 Pad 之上右下角；**唯一**的键盘入口；键盘模式下隐藏 |

### 6.2 全屏模式

```
┌──────────────────────────────────────────────┐
│                                    ┌────┐    │
│                                    │ ⤡  │    │ 40 dp  ExitFab（surface α 0.6）
│                                    └────┘    │         3 s 无触摸淡出至 30%
│                                              │
│                 PAD（整屏）                   │ immersive sticky
│                                              │ 系统栏隐藏；边缘滑动临时显示
│                                              │
│                                              │
└──────────────────────────────────────────────┘
```

- 进入全屏：`WindowInsetsControllerCompat.hide(systemBars())` + `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`；`statusBar`/`navigationBar` 隐藏；
- **全屏下不显示 ▼，也不显示键盘**：若键盘已打开，先关闭再进入全屏；
- 退出：右上角 ⤡ 或返回键分层；
- 全屏下 Pad 同样做边缘排除（§8.3）；Android 10 因 200 dp 上限无法整屏排除 → 自动启用「边缘保护边距」（§8.5）。

### 6.3 键盘模式

见 §7.1（布局与动态高度是焦点方案的前提，放在一章讲）。

### 6.4 利手适配

| 元素 | 右手（默认） | 左手 |
|---|---|---|
| KeyboardFab ▼ | 右下 | 左下 |
| ⤢ 全屏 / ⤡ 退出 | 右上（固定） | 右上（固定，低频操作，不镜像） |
| 特殊键 / 修饰键 | Esc 在左 | 镜像：Esc 在右 |

实现：`CompositionLocalProvider(LocalHandedness provides Right|Left)`，用 `Alignment` 显式镜像而非 `LocalLayoutDirection`（避免中文/英文 LTR 下整页反转）。

### 6.5 自适应

- **Compact**（< 600 dp 宽）：如上；
- **Medium**（平板/折叠屏展开）：状态条不变，Pad 居中限宽 720 dp，▼ 仍在右下；
- **字体 1.3×**：键帽 `TextAutoSize` 14→10 sp；输入框 `maxLines` 自动 −1；
- **横屏**：不再做「横屏沉浸」专版——横屏请直接用全屏模式（Pad 整屏、无 ▼）。键盘模式在横屏下 IME 占满高度，布局自动退化为：头 + 输入框 + Pad(≥ 72 dp) + 一行合并键。

---

## 7. 键盘模式：布局、焦点与事件路由

### 7.1 布局（竖屏，IME 可见，纵向占满）

```
0 dp ┌──────────────────────────────────────────────┐
     │ 9:41                                        │ 系统状态栏
     ├──────────────────────────────────────────────┤
     │ ▏● 工作电脑  ⌁ 12 ms                   ✕    │ 40 dp  CompactHeader（✕ 关闭键盘）
     ├──────────────────────────────────────────────┤
     │ ┌──────────────────────────────────────────┐ │
     │ │ 输入框：1 → 5 行随内容增长，超过后内部滚动   │ │ 56 … ~150 dp  TypeField
     │ └──────────────────────────────────────────┘ │
     ├──────────────────────────────────────────────┤
     │                                              │
     │                                              │
     │           PAD  = 剩余全部（≥ 96 dp）           │ weight 1f     systemGestureExclusion
     │                                              │
     │                                              │
     ├──────────────────────────────────────────────┤
     │  Esc  │  Tab  │  ←  │  ↑  │  ↓  │  →         │ 40 dp  SpecialKeys
     ├──────────────────────────────────────────────┤
     │  Ctrl  │  Alt  │  Shift  │  Win              │ 40 dp  Modifiers
     ├──────────────────────────────────────────────┤
     │                 系统 IME                     │ imePadding
     └──────────────────────────────────────────────┘
```

**顺序依据（使用频率）**：IME > Esc/Tab/方向 > 修饰键 > Pad > 输入框。最常用的两行紧贴 IME；输入框在顶部便于阅读已输入内容；Pad 居中吸收全部剩余高度。

### 7.2 输入框：高度随内容动态变化

```kotlin
OutlinedTextField(
    value = typed,
    onValueChange = …,
    minLines = 1,
    maxLines = if (availableHeightDp >= 380) 5 else 3,   // 小屏给 Pad 让位
    modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)                           // 空态高度
        .focusRequester(focusRequester)
        .onFocusChanged { fieldFocused = it.isFocused }
        .onPreviewKeyEvent { /* 空框 Backspace → PC Backspace */ … }
        .imeAction = Send,
)
```

- 1 行 ≈ 56 dp；每多一行 +24 dp；到 `maxLines` 后**在输入框内部滚动**，Pad 不再缩小；
- `heightIn(min)` 保证空态与 1 行态一致；
- 输入框内部滚动是 TextField 自己的行为，范围限于输入框，**不会**与 Pad 的拖动冲突；
- `Send` = 向 PC 发 `Enter` 并清空；内容在会话内跨「关闭/打开」保留（§9.3）。

### 7.3 焦点方案：输入焦点锁定在输入框，指针事件由 Pad 独占

**结论：不是「触摸板焦点优先级更高」，而是「输入框独占输入焦点，触摸板独占指针事件」。** 在 Compose 里这是两条正交通道：

| 通道 | 决定什么 | 谁应该拥有 |
|---|---|---|
| **输入焦点**（`FocusState`） | IME 把字打进哪、硬件按键事件给谁、`onPreviewKeyEvent` 在哪生效 | **输入框**，键盘模式打开期间一直持有 |
| **指针事件**（`pointerInput`） | 触摸落在谁的 bounds 内就派发给谁 | **Pad**，凡落在 Pad 内的触摸只归 Pad |

两者互不影响：Pad 上拖动不会改变焦点；输入框持有焦点也不会拦截 Pad 的触摸。所以**问题被布局消解，而不是靠抢焦点**。落地措施：

**（a）输入框焦点锁**
1. 打开键盘模式时 `focusRequester.requestFocus()` 再 `keyboardController?.show()`；
2. 键盘模式期间，**没有任何控件在触摸模式下可聚焦**：
   - Pad 只用 `pointerInput`，不加 `clickable`/`focusable`；
   - 键帽用 `Modifier.clickable(role = Button)`——Compose 的 `clickable` 默认 `Focusability.SystemDefined`，即只在非触摸模式（D-pad/硬件键盘导航）参与焦点，**点按不抢焦点**；
   - ✕、⤢ 同上；
3. 保险丝：`onFocusChanged` 记录 `fieldFocused`；若 `panel == Keyboard && !fieldFocused && imeVisible`，下一帧重新 `requestFocus()`（针对个别 OEM IME 或未来 Compose 行为变化）；
4. 用一条 Compose UI 测试固化：「输入框聚焦 → 点 Ctrl / 点 Esc / 在 Pad 上拖 → 输入框仍聚焦、IME 仍可见」。若哪天 Compose 改了 `clickable` 的焦点语义，退路是把键帽改为 `pointerInput { detectTapGestures }` + 手动按压态，彻底零焦点交互。

**（b）Pad 指针独占**
1. Pad 是 `Column` 的直接子项（`weight(1f)`），**祖先链上没有任何滚动容器**（`verticalScroll`/`LazyColumn`/`scrollable`），杜绝「拖 Pad 变成拖页面」；
2. `awaitEachGesture { awaitFirstDown(requireUnconsumed = false) … }`，所有 `PointerInputChange` 都 `consume()`，即便祖先有手势也不会被拿走；
3. `pointerInput(pcId, sensitivity, gestures)` 的 key **只**含这三个，不含焦点/IME/面板状态——避免 IME 动画期间协程被重建、拖到一半断掉；
4. Pad 的 `semantics` 只有 `contentDescription`，不带 `onClick` 语义（无障碍的替代操作见 §17 Q3）。

**（c）事件路由表**（实现与测试都以此为准）

| 事件 | 落点 | 唯一接收者 | 副作用 |
|---|---|---|---|
| 触摸落在 Pad | Pad `pointerInput` | Pad | 不改焦点、不收 IME |
| 触摸落在输入框 | TextField | TextField | 光标/选择，正常 |
| 触摸落在键帽 | `clickable` | 该键 | 不取焦点；触发 `onKey` |
| 软键盘输入 | IME → `onValueChange` | TextField | 差分转发（§7.5） |
| 硬件键盘（若接了） | `onPreviewKeyEvent` | TextField | 空框 Backspace 转发 |
| 系统返回 | `BackHandler` | 分层处理 | §4.3 |
| 边缘滑动起手于 Pad | 系统手势排除 | Pad | 不触发返回（§8） |

**（d）三种边界情况**
- 用户用 IME 自带的「收起键盘」按钮隐藏了 IME：输入框仍持有焦点，面板保持打开，Pad 长高吃掉 IME 的空间；点输入框即可再弹出。不主动 `show()`，避免和用户对着干；
- IME 切换到更矮的面板（数字键盘/表情）：`imePadding()` 变小，Pad 自动长高；
- 进程切入后台再回来：`rememberSaveable` 保留 `panel`/`typed`/`latchedMods`；焦点在 `ON_RESUME` 后由保险丝重新请求。

### 7.4 关闭键盘

- ✕ 或返回键 → `keyboardController?.hide()`，清空锁存修饰键，**保留**输入框文字；
- 关闭后回到触控板模式，▼ 重新出现；
- 断线时输入框只读，横幅提示（§11）。

### 7.5 只转发「已上屏」的文本（修正 NectarLink 的中文体验）

**问题**：拼音/注音输入时，IME 通过 `setComposingText` 把 "nihao" 写进输入框并标记为合成区间；若按原文直接差分转发，PC 会先收到 "nihao"，上屏后再收到 5 个 Backspace + "你好"——PC 侧的自动补全/搜索框会被拼音垃圾触发。

**方案**：对差分两端先剥掉合成区间，只对「已提交文本」做差分：

```kotlin
fun TextFieldValue.committedText(): String {
    val range = composition ?: return text
    return text.removeRange(range.min, range.max)       // TextRange: min 含、max 不含
}
// onValueChange(next):
val before = typed.committedText()
val after = next.committedText()
val diff  = typingDiff(before, after)                   // 原 TypingDiff 不变
dispatch(diff)                                          // backspaces → key(backspace)；added → text()
typed = next                                            // 输入框照常显示合成中的拼音
```

| 场景 | 输入框 text | 合成区间 | 转发给 PC |
|---|---|---|---|
| 输入拼音 nih | "nih" | [0,3) | （无） |
| 上屏 你好 | "你好" | null | `text("你好")` |
| 合成中退格 "ni" | "ni" | [0,2) | （无） |
| 删掉已上屏的「好」 | "你" | null | `key(backspace)` |
| 英文无合成输入 | "teh" → "the" | null | 2×`backspace` + `text("he")`（公共前缀 "t" 不动；自动更正照旧） |

不报告合成区间的 IME 自动退化为原行为，无回归。

### 7.6 实时上屏：电脑怎么「打」出这些字（v0.3）

§7.5 的差分默认**立即**发到电脑（设置 › 实时上屏，开），输入框只是回显；关闭后退回 §7.5 原来的缓冲 + 「发送」整段发送。电脑收到 `text` 时按桌面环境能提供的协议键入，而不是一律走剪贴板：

| 电脑的会话 | 电脑键入文字的方式 | 能打的字符 |
|---|---|---|
| Wayland，wlroots 系（Sway / Hyprland / niri / river / Wayfire / labwc） | 合成器的 `zwp_virtual_keyboard_v1`：启动时上传一张**固定不变**的 keymap（导航键 + 全部 ASCII + 139 个最常用汉字），键码 ≤ 255 | 这些字符逐键实时；其余（绝大多数中文）在停顿时粘贴一次 |
| Wayland，GNOME 46+ / KDE Plasma 6 / COSMIC | 经 XDG 桌面门户的 libei（首次弹一次「允许远程控制」授权，之后记住） | 电脑键盘布局里的键（ASCII）；中文等打不出的字在你停顿时粘贴一次 |
| Wayland 两者皆无、X11 | 不作为键盘键入 | 全部在停顿时粘贴一次 |
| Windows / macOS | 系统输入 API 直接收字符 | 任意 |

「停顿时粘贴一次」：电脑把连续到达的 `text` 攒 400 ms 再一次 Ctrl+V，期间若来了按键 / 鼠标事件则先粘贴再处理，保证顺序；粘贴前保存、800 ms 后恢复剪贴板原有内容（除非用户其间又复制了别的东西），手机打字不再冲掉电脑上复制的东西。鼠标和按键在 Linux 仍优先走 `/dev/uinput`（无需授权、延迟最低），没有权限时才落到同一套 Wayland 协议。实现：`pc-client/src/wayland.rs`（探测与选择）、`pc-client/src/virtual_keyboard.rs`（wlroots 的虚拟键盘，自己实现）。

**wlroots 上为什么要自己实现虚拟键盘，且 keymap 固定**（v0.3.1）：借用的 `wdotool` 引擎把每个字符都写成 `U0061` 这种泛 Unicode 键位名，Chromium 系应用（Chrome、Electron）只认 `a`/`exclam` 这类真正的 keysym，于是英文整段被丢。自己实现时先试过「keymap 随会话累积、遇到新字再换」，用 `wev` 直接看 Wayland 事件证实合成器把每个键都完整、有序地送到了客户端，但 **Chromium 在 keymap 变化之后会丢键，且与等待时长无关**（150 ms 照样丢，前几次变化尤甚），GTK/终端则完全正常。通用解法是分层：keymap 一次上传、整个会话不变（键码 ≤ 255，Chromium 对高键码也有问题），其覆盖的字符逐键实时打出；覆盖不到的文字走任何应用都接受的粘贴。keysym 按 `xkb_utf32_to_keysym` 取真名；导航键（回车、Tab、方向、Home/End…）占固定槽位。

#### 7.6.1 手机输入框 = 电脑输入框的镜像

实时上屏时输入框不再是缓冲区，而是**电脑上这次会话所打文字的镜像**（`LiveTyping`）：

- 镜像有**基点**：输入框清空时电脑光标所在处即位置 0；`pcCursor` 记录电脑光标现在在镜像里的位置。
- 每次输入框变化都换算成让电脑发生同样变化的按键（按顺序发）：退格 = `Backspace`×n；删除 = `Delete`×n；点输入框中间 = `←`/`→`×距离；改动 = 公共前缀保留、光标移到改动处、`Delete` 掉旧的中段（若旧中段在末尾则从末尾 `Backspace`）、打上新中段、光标再跟到输入框光标处。所有距离按码点计（一个 emoji 算一个字符）。
- 拼音合成区间不参与（§7.5），合成中的光标视为在合成起点。
- ← → 按键行：镜像内有字时，电脑和输入框的光标一起走一个字符；走到镜像边界外则清空镜像（基点重置到电脑光标）。
- 这些操作后镜像**清空**（电脑的光标或文本去了输入框跟不到的地方）：回车、Esc、Tab、↑↓、Home/End/PgUp/PgDn、复制/粘贴/剪切/撤销/重做/全选、触控板点按、键盘关闭。清空后输入框为空时的退格 = 电脑上的退格（已有逻辑），所以清空总是安全的。

---

## 8. 系统边缘手势处理

### 8.1 问题

Android 手势导航下，从**左/右边缘**（宽约 20–24 dp，由 `WindowInsets.systemGestures` 给出）起手的横向滑动是系统**返回**。Pad 占满宽度，用户想「从左边把指针往右拖」时，起手点落在这个窄条里，手势被系统拿走：

- 触控板模式：返回 → 离开 App（最糟）；
- 键盘模式：返回 → 收起键盘，输入中断；
- 全屏模式：返回 → 退出全屏。

底部「上滑回桌面」属**强制系统手势**，不可排除，只能靠留出 inset 处理。顶部下滑通知栏在沉浸模式下由 `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` 处理。

### 8.2 目标

无论是否全屏：**从 Pad 任意位置（含左右边缘）起手的拖动，全部交给 Pad**。同时保留一条用户**主动**触发返回的通道。

### 8.3 方案分层（全部实现，互为兜底）

| 层 | 手段 | 覆盖 | 局限 |
|---|---|---|---|
| **L1 排除** | Pad（键盘模式下含两行键帽）加 `Modifier.systemGestureExclusion()`，映射到 `View.setSystemGestureExclusionRects` | Android 10+ 手势导航；全屏与非全屏 | Android 10 单窗口排除高度上限 200 dp，整屏排不掉；部分 OEM 边缘手势不遵循 |
| **L2 分层返回** | `BackHandler` 分层（§4.3） | 万一 L1 失效，返回手势触发时只收键盘/退全屏，不退 App | 拖动本身仍会被打断 |
| **L3 边距兜底** | 设置「边缘保护边距」：默认关闭；开启后 Pad 的**触控区**左右各内缩 `systemGestures` inset（视觉不变），起手在窄条内的触摸不响应 | 所有机型 | 边缘 20–24 dp 成为死区，略减可用面积 |
| **L4 自动降级** | Android 10 且全屏 → 自动开启 L3 并在设置里标注原因 | Android 10 | — |
| **L5 保留主动返回通道** | 状态条（非全屏）不做排除：从状态条高度的边缘滑动仍触发系统返回 | 非全屏 | 全屏下靠 ⤡ 退出 |

**实现要点**
- 排除区域 = Pad 的布局矩形；键盘模式下对「Pad + SpecialKeys + Modifiers」整块容器加排除，避免滑到方向键附近被系统截走；
- 排除区域**不包含**底部 `navigationBars` inset（强制手势区），也不包含状态条；
- 用 `WindowInsets.systemGestures` 读取左右 inset 用于 L3；用 `WindowInsets.isImeVisible`/`imePadding()` 决定键盘模式布局；
- 三键导航机型没有边缘返回手势，L1 无事可做，L2 仍生效；
- 不以「把 Pad 内缩 24 dp」作为默认——这会让每次从边缘起手的拖动都丢掉前 24 dp，手感明显；只在 L3 开启时才这么做。

### 8.4 状态条为什么刻意不排除

如果整屏都排除，手势导航用户在非全屏下就**没有任何方式**用返回手势离开。状态条 48 dp 在顶部，日常操作碰不到，从那里边缘滑动只可能是刻意的——所以它是「正规返回」通道。全屏模式没有状态条，退出靠 ⤡（刻意放在右上角、低频）。

### 8.5 设置项

| 键 | 默认 | 说明 |
|---|---|---|
| `edge_protection` | 关 | 开启后 Pad 触控区左右内缩系统手势 inset（L3） |
| `edge_protection_auto` | 开 | Android 10 全屏时自动开启 L3 |

### 8.6 各机型预期

| 环境 | L1 效果 | 用户体验 |
|---|---|---|
| Android 11+ 原生/Pixel，手势导航 | 生效 | 边缘起手拖动 100% 归 Pad；返回靠状态条/⤡ |
| Android 10，非全屏 | 生效（Pad 高度 < 200 dp 时）或部分 | 高度超过 200 dp 的部分边缘仍可能触发返回 → BackHandler 兜底 |
| Android 10，全屏 | 不生效 | 自动 L3 |
| MIUI/HyperOS、ColorOS、OriginOS | 多数生效；「智能侧边栏」类 OEM 手势不受排除影响 | 提示用户在系统设置里对本市 App 关闭侧边栏，或开 L3 |
| 三键导航 | 无边缘手势 | 正常 |
| Android 8–9 | 无手势导航 | 正常 |

---

## 9. 交互规格

### 9.1 触控板手势（与 NectarLink 一致，肌肉记忆可迁移）

| 手势 | 结果 | PC 消息 |
|---|---|---|
| 一指拖动 | 移动指针 | `move` ×N（数据报，按帧合并） |
| 一指点按（≤240 ms，位移 ≤ 1.5×touchSlop） | 左键单击 | `button left click` |
| 双击并按住后拖动 | 左键按住拖拽 | `button left down` … `up` |
| 二指拖动 | 滚动（横/纵） | `scroll` |
| 二指点按 | 右键单击 | `button right click` |
| 二指张合 | 缩放（需 `input.gestures`） | `gesture zoom_in/out` |
| 三指上 / 下 | 任务视图 / 显示桌面 | `gesture task_view / show_desktop` |
| 三指左 / 右（按住） | 应用切换器翻页，抬起确认 | `gesture switcher_next/previous` … `switcher_done` |
| 三指点按 | 搜索 | `gesture search` |
| 四指左 / 右 | 切换虚拟桌面 | `gesture desktop_next/previous` |
| 四指点按 | 通知中心 | `gesture notifications` |

参数（源码默认值）：参考密度 2.625；滚动 18 参考像素/notch；缩放步长 40 px；三/四指滑动阈值 60 px；切换器步长 90 px；加速曲线慢 0.75× / 快 2.6×、平滑 0.35；点按超时 240 ms、双击窗口 260 ms。

增强：触摸点 28 dp 柔光圈 + 6 dp 实心点，抬起淡出 150 ms；拖拽中 Pad 边框 2 dp `primary`；提示卡（移动 / 点按 / 滚动）成功 3 次后消失。

### 9.2 键盘入口与全屏

| 操作 | 行为 |
|---|---|
| 点 ▼ | 打开键盘模式（焦点 → 输入框，`show()` IME） |
| 点 ✕ / 返回 | 关闭键盘模式 |
| 点 ⤢ | 进入全屏（若键盘打开先关闭；隐藏 ▼ 与系统栏） |
| 点 ⤡ / 返回 | 退出全屏 |
| 在 Pad 上任意手势 | **永不**打开键盘 |

### 9.3 键盘模式按键

| 事件 | 行为 |
|---|---|
| IME `Send` | `Enter` + 清空输入框 |
| 空框 Backspace | 向 PC 发 `Backspace`（`onPreviewKeyEvent` 吃掉事件） |
| 修饰键锁存 + 单个字母/数字 | 快捷键 `key(letter, mods)`，**不**进输入框 |
| `复制`/`粘贴` | 以空修饰键发送，不受锁存影响（第二页） |
| 修饰键再点一次 | 取消锁存 |
| 第二页（SpecialKeys 左滑） | `Home End PgUp PgDn Del 复制 粘贴 撤销` |

### 9.4 触觉

| 场景 | API 29+ | 低于 29 |
|---|---|---|
| Pad 点按 / 左键 | `EFFECT_CLICK` | `VIRTUAL_KEY` |
| 拖拽开始 | `EFFECT_HEAVY_CLICK` | `LONG_PRESS` |
| 右键 | `EFFECT_HEAVY_CLICK` | `LONG_PRESS` |
| 修饰键锁存 / 解锁 | `EFFECT_TICK` | `CLOCK_TICK` |
| 打开 / 关闭键盘 | `EFFECT_TICK` | `CLOCK_TICK` |
| 进入 / 退出全屏 | `EFFECT_TICK` | `CLOCK_TICK` |
| 三/四指手势触发 | `EFFECT_TICK` | `CLOCK_TICK` |
| 错误 / 被拒 | `EFFECT_DOUBLE_CLICK` | `LONG_PRESS` ×2 |

设置「触觉反馈」可关；系统「触摸振动」关闭时自动静默。

### 9.5 动效

| 过渡 | 时长 / 曲线 | 减少动态 |
|---|---|---|
| 进入 / 退出全屏 | 跟随系统栏动画（~300 ms）；Pad 圆角 28→0 同步 | 直接切换 |
| 键盘面板进出 | 跟随 IME（`imePadding`） | 同 |
| 状态条 / ⤡ 淡出 | 300 ms；淡入 150 ms | 直接显隐 |
| 触摸点淡出 | 150 ms | 直接消失 |
| 输入框增高 | 跟随内容即时，无动画 | — |

---

## 10. 视觉设计

### 10.1 原则

1. **Pad 是一切**：中性面，无纹理、无渐变；颜色只出现在状态上（拖拽中、锁存的修饰键、聆听等本版已无）。
2. **深色优先**：遥控场景多在暗处。默认跟随系统。
3. **一处主色**：任一时刻最多一个 `primary` 填充元素。
4. **不加装饰**：无插画；Material Symbols 线性图标。

### 10.2 主题

Material 3，`dynamicColorScheme`（Android 12+）；Android 8–11 回退内置 **Honey** 种子（light `#8A5100` / dark `#FFB95F`）。所有颜色经 `MaterialTheme.colorScheme`。

### 10.3 颜色角色

| 元素 | 角色 |
|---|---|
| 页面底 | `surface` |
| Pad 静止 | `surfaceContainerHigh` + 1 dp `outlineVariant` |
| Pad 拖拽中 | 边框 2 dp `primary`（填充不变，避免大面积主色） |
| 触摸点 | `primary` α 0.22 / 0.65 |
| 状态条 | `surface` α 0.85；文字 `onSurfaceVariant`；淡出至 α 0.2 |
| 连接点 | `primary`（在线）/ `outline`（离线） |
| ▼ KeyboardFab | `secondaryContainer` / `onSecondaryContainer`（tonal FAB） |
| ⤡ ExitFab | `surface` α 0.6 / `onSurface` |
| 键帽 | `surface` 填充 + `outlineVariant` 边框 |
| 修饰键锁存 | `secondaryContainer` + 1 dp `primary` |
| 输入框 | `surfaceContainerLow` + `outlineVariant` 边框，焦点态 `primary` 边框 |
| 横幅（信息 / 错误） | `secondaryContainer` / `errorContainer` |

### 10.4 形状

| 元素 | 形状 | 尺寸 |
|---|---|---|
| Pad | `extraLarge`（28 dp），全屏 0 | 全宽 − 16 dp |
| KeyboardFab | `large`（16 dp） | 56 × 56 |
| ExitFab | `full` | 40 × 40 |
| 键帽 | `small`（8 dp） | 40 高 |
| 输入框 | `large`（16 dp） | 56 … 150 高 |
| 状态条 | 无（透明） | 48 高 |

### 10.5 字体

| 用途 | 样式 |
|---|---|
| 设备名 | `titleMedium` |
| RTT | `labelMedium` |
| Pad 提示 | `bodySmall` `onSurfaceVariant` |
| 键帽 | `labelMedium`（`TextAutoSize` 14→10 sp） |
| 输入框 | `bodyLarge` |

### 10.6 图标

键盘 `keyboard_arrow_down` · 全屏 `fullscreen` · 退出全屏 `fullscreen_exit` · 关闭 `close` · 设置 `settings` · 添加 `add` · 唤醒 `power`。

---

## 11. 状态、反馈与容错

### 11.1 连接状态（状态条）

| 状态 | 指示 | 交互 |
|---|---|---|
| 在线 + 已授权 | `primary` 点 + RTT（5 s 更新，> 100 ms 变 `error`） | 点按 → 设备列表 |
| 在线 + 未授权 | `outline` 点 + 「等待授权…」 | 横幅；每 1.5 s 轮询 `remote.check` |
| 在线 + 不支持 | 「请更新 PC 端」 | 横幅 |
| 离线 + 可唤醒 | 「离线」+「唤醒」 | `wake`（WoL），20 s 超时 |
| 离线 | 「离线」 | — |

### 11.2 失败兜底

| 情况 | 处理 |
|---|---|
| `Denied` | 横幅；停止发送直到 `check` 通过 |
| `Offline` | 横幅；Pad 事件丢弃不排队；输入框只读 |
| 页面 `onDispose` | 补发按下的左键 `up`、`switcher_done`；取消所有指针协程 |
| 进程被杀 | PC 侧在会话结束/断链时自动释放（协议保证） |

### 11.3 渐进式引导

- 首次进入 Control：三张提示卡（移动 / 点按 / 滚动），成功 3 次后永久隐藏；
- 首次打开键盘：修饰键上方一次性提示「点按锁定，下一个按键生效」；
- 设置 →「重新显示提示」。

---

## 12. 技术方案

### 12.1 工程结构

```
phone-input/
├── settings.gradle.kts
├── gradle/libs.versions.toml          # AGP 9.x / Kotlin 2.4 / Compose BOM 2026.x（沿用 nectarlink）
├── core/                               # git submodule → nectarlink/core（或 Maven Local AAR）
└── app/src/main/kotlin/dev/phoneinput/
    ├── PhoneInputApp.kt
    ├── MainActivity.kt                 # 单 Activity；NavHost；BackHandler 分层；系统栏控制
    ├── data/   RemoteRepository.kt · RemoteAccess.kt · Preferences.kt(DataStore)
    ├── feature/control/
    │   ├── ControlViewModel.kt         # device/access/fullscreen/panel/latchedMods/typed
    │   ├── InputController.kt          # 意图 → 消息；down/up 配对；断线释放
    │   ├── TouchpadGestureLogic.kt     # ← TouchpadGestures.kt（Core 参数改为 sink 接口）
    │   ├── TypingDiff.kt · CommittedText.kt · TextChunker.kt · TouchpadBallistics.kt
    │   └── BackTier.kt                 # 返回分层（纯函数，可单测）
    └── ui/
        ├── theme/  Theme.kt · Type.kt
        ├── components/  StatusStrip · Pad · KeyboardFab · KeyCap · TypeField · Banner
        ├── connect/ConnectScreen.kt
        ├── control/ControlScreen.kt · KeyboardPanel.kt
        └── settings/SettingsScreen.kt
```

### 12.2 关键依赖

```toml
agp = "9.5.3"; kotlin = "2.4.21"; compose-bom = "2026.11.01"
androidx-navigation-compose · androidx-lifecycle-viewmodel-compose · lifecycle-runtime-compose
androidx-datastore-preferences · kotlinx-coroutines-android
nectarlink-ffi (AAR, MPL-2.0)
```

### 12.3 状态管理

- `ControlViewModel`：`device`、`access`、`fullscreen`、`panel(None|Keyboard)`、`latchedMods`、`typed`；
- UI 只读状态、回调意图；状态提升；
- `fullscreen`/`panel`/`typed`/`latchedMods` 用 `rememberSaveable`；
- 系统栏显示/隐藏在 `DisposableEffect(fullscreen)` 内成对处理。

### 12.4 系统栏与窗口

```kotlin
// 全屏
WindowCompat.getInsetsController(window, view).apply {
    systemBarsBehavior = BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    hide(WindowInsetsCompat.Type.systemBars())
}
// 非全屏：show(systemBars())；状态栏/导航栏透明，edge-to-edge
```

### 12.5 测试策略

| 层 | 测试 |
|---|---|
| feature | `TouchpadGestureLogic`（伪造 PointerEvent 序列：点按/双击保持/二指滚动 vs 张合/三指切换器/取消时释放）、`TypingDiff`（emoji、代理对、纯删除）、`CommittedText`（§7.5 五个场景）、`TextChunker`（256 B 边界、4 字节码点）、`TouchpadBallistics`、`InputController`（down/up 配对、断线释放、修饰键锁存消费）、`BackTier` |
| data | fake `RemoteRepository` 测 ViewModel：授权轮询、离线、全屏切换时关闭键盘 |
| ui（Compose UI Test） | **焦点固化测试**（§7.3 a-4）；键盘模式布局：输入框 1 行 / 5 行 / 超 5 行时 Pad 高度；返回分层三级；利手镜像 |
| 手动 | 手势导航 + 三键导航各一台；Android 10 一台；MIUI/ColorOS 各一台；Windows 11 / Linux(KDE、GNOME) / macOS 各一台 |

---

## 13. 性能与电量

| 指标 | 目标 | 手段 |
|---|---|---|
| 冷启动 → 可移动指针 | ≤ 1.5 s | 跳过 Connect；Core 并行启动 |
| 事件 → 发送 | < 8 ms | 纯 Kotlin 状态机；`remoteMove` 合并 |
| 数据报频率 | ≤ 120/s | 一帧一包 |
| 控制页 CPU（静置） | < 1% | 无动画时无重组 |
| 常亮 | 触摸后 10 min | `rememberTouchedRecently()` + `KeepScreenOn` |
| 传感器 / 麦克风 | 无 | — |
| APK | < 30 MB（实测 release 25 MB，core 23 MB） | 单 ABI；R8 已验证 |

---

## 14. 权限、隐私与许可

### 14.1 权限

| 权限 | 用途 | 时机 |
|---|---|---|
| `INTERNET` / `ACCESS_LOCAL_NETWORK` / `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE` | 发现与 QUIC | 安装即授予 |
| `WAKE_LOCK` | 常亮 | 安装即授予 |
| `VIBRATE` | 触觉 | 安装即授予 |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | 可选：后台保持连接 | 开启可选功能时 |

**不需要**：麦克风、无障碍、通知监听、通讯录、短信、相机、定位、Shizuku。

### 14.2 隐私

- 协议规定 MUST NOT 记录 `text`；日志只记事件类型与字节数；
- 输入框内容仅存内存，不写 DataStore；
- 无账号、无云端、无分析 SDK。

### 14.3 许可

| 部分 | 许可 | 要求 |
|---|---|---|
| UI / feature 代码（派生自 NectarLink `android/`） | **GPL-3.0-or-later** | 本 App 整体 GPL-3.0-or-later；保留 SPDX 头与版权声明；可引用 NectarLink 的 App Store Exception |
| Rust core（依赖） | **MPL-2.0** | 以库形式链接；MPL 文件保持 MPL |
| 协议文档 | CC-BY-4.0 | 引用即可 |

---

## 15. 提取清单

| 来源 | 行数 | 取 | 改 |
|---|---|---|---|
| `ui/remote/TouchpadGestures.kt` | 270 | 全部 | `core: Core` → `sink: TouchpadSink` 接口 |
| `ui/remote/TypingDiff.kt` | 24 | 全部 | 改包名 |
| `ui/remote/RemoteMath.kt` | 231 | `UtteranceJoiner.chunkUtf8`、`TouchpadBallistics` | 前者改名 `TextChunker`；**不取** `AirMouseFilter` |
| `ui/remote/RemoteScreen.kt` | 1800 | `TouchpadSurface` 的 Canvas + pointerInput、输入框 + `typingDiff` 转发、`SpecialKeysBar` | 拆成 `Pad` / `KeyboardPanel`；识别器、空中鼠标、演示、手柄、屏幕镜像**全部不取** |
| `core/Core.kt` §Remote input | ~200 | `remoteCheck/Move/Scroll/Button/Text/Key/Gesture` + `remoteCommand` | 搬进 `RemoteRepository`；不取 `laser`/`slide`/`pad*` |
| `core/CoreState.kt` `Device` | ~60 | `Device`、`has()`、`online` | 精简 |
| `ui/KeepAwake.kt` | 99 | 全部 | 改包名 |
| `ui/theme/Tokens.kt` Honey | 37 | light/dark Palette | 动态色回退 |
| `res/values*/strings.xml` `remote_*` | ~45 键 | 触控板/键盘/状态相关 | 补 ▼、全屏、边缘保护键 |

预计：复用 ~750 行 Kotlin + Rust core；新写 ~1800 行。

---

## 16. 里程碑

| 阶段 | 内容 | 验收 |
|---|---|---|
| **M0 骨架**（2 d） | Gradle、core 依赖、单 Activity、NavHost、主题 | `remote.check` 返回 Allowed |
| **M1 触控板 + 边缘 + 全屏**（3 d） | 手势迁移、Pad、▼、状态条、触觉、常亮、`systemGestureExclusion`、`BackHandler` 分层、沉浸 | 手势导航机型上从左右边缘起手拖动不触发返回；三键机正常 |
| **M2 键盘模式**（4 d） | 布局、动态输入框、焦点锁、`CommittedText`、修饰键、两页特殊键、UI 焦点测试 | 拼音上屏 PC 不见拼音；点键/拖 Pad 键盘不收 |
| **M3 连接与设置**（2 d） | Connect、自动进入、唤醒、Settings | 冷启动 ≤ 1.5 s |
| **M4 打磨**（2 d） | 引导卡、无障碍、减少动态、利手、单测 | §12.5 矩阵 |

约 **13 个工作日**。

---

## 17. 开放问题

已决定（不再讨论）：**不提供中键**。`button` 消息只使用 `left` / `right`。

| # | 问题 | 倾向 |
|---|---|---|
| Q1 | ▼ 是否需要支持「从底边向上滑」也能呼出键盘（设置项）？ | 默认只按钮，避免与底部手势冲突 |
| Q2 | 无障碍：Pad 的 TalkBack 替代操作（左键/右键/滚动的自定义动作） | v1.1 |
| Q3 | 接了蓝牙硬件键盘时，触控板模式下按键是否转发给 PC？ | v1.1（`onPreviewKeyEvent` 挂根节点，仅无焦点时） |
| Q4 | 横屏是否保留专门布局 | 用全屏模式覆盖；M4 看反馈 |

---

## 附录 A · 线框图与视觉稿

- 可交互视觉稿：[`docs/mockups/index.html`](mockups/index.html)（右上角切换 深色/浅色、右手/左手；`?theme=light&hand=left` 可固定状态）。画面：触控板模式、全屏模式、键盘模式（输入框 1 行 / 3 行两态）、Connect、Settings、事件路由图。
- 静态预览：[深色 · 右手](mockups/preview/dark.png) · [浅色 · 左手](mockups/preview/light-left.png)

## 附录 B · 字符串（zh-CN）

| 键 | 值 |
|---|---|
| `fab_keyboard` | 打开键盘 |
| `action_close_keyboard` | 关闭键盘 |
| `action_fullscreen` | 全屏 |
| `action_exit_fullscreen` | 退出全屏 |
| `type_placeholder` | 在 %1$s 上输入… |
| `pad_hint_touchpad` | 拖动移动 · 点按左键 · 双指右键或滚动 · 双击并按住拖拽 |
| `status_waiting_approval` | 等待 PC 允许… |
| `banner_denied_text` | 请在 %1$s 上的 NectarLink 提示中点「允许」，或在 设置 › 设备 中打开「远程鼠标、键盘和 Deck」 |
| `banner_offline` | %1$s 未连接 |
| `banner_unsupported` | 请更新 %1$s 上的 NectarLink |
| `settings_touchpad_speed` | 触控板速度 |
| `settings_handedness` | 利手 |
| `settings_haptics` | 触觉反馈 |
| `settings_keep_awake` | 使用时保持屏幕常亮 |
| `settings_edge_protection` | 边缘保护边距 |
| `settings_edge_protection_desc` | 触控区左右各内缩系统手势宽度，防止某些机型边缘滑动触发返回 |
| `settings_edge_protection_auto` | Android 10 全屏时自动开启 |
| `settings_reset_hints` | 重新显示提示 |
| `a11y_pad` | 触控板。单指拖动移动指针，点按单击，双指右键或滚动。 |
| `a11y_modifier_latched` | %1$s 已锁定，下一个按键生效 |
