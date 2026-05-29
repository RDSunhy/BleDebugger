# 🌌 BleDebugger | Bluetooth Low Energy Telemetry & Debugger Tool

<div align="center">

[![Android Build](https://img.shields.io/badge/Platform-Android-10b981?style=for-the-badge&logo=android)](https://developer.android.com)
[![Kotlin First](https://img.shields.io/badge/Kotlin-100%25-8b5cf6?style=for-the-badge&logo=kotlin)](https://kotlinlang.org)
[![AI Generated](https://img.shields.io/badge/AI_Engineered-100%25-06b6d4?style=for-the-badge&logo=openai)](https://github.com/google-deepmind)
[![License](https://img.shields.io/badge/License-MIT-3b82f6?style=for-the-badge)](LICENSE)

An industrial-grade, ultra-survivable, and fully immersive cyberpunk-style Bluetooth Low Energy (BLE) packet sending and multi-dimensional telemetry tool for Android. 

[English Document](#english) | [简体中文文档](#简体中文)

</div>

---

# English

## 🤖 100% AI-Engineered Declaration
> [!IMPORTANT]
> This repository is a **milestone showcase of generative AI engineering in system-level mobile development**. 
> 100% of the architecture design, visual assets (including the 3D glowing launcher icon), custom animations, Gatt connection parameter fallback state-machine, and foreground service system crash mitigation were **autonomously engineered and deployed by Antigravity AI (Google DeepMind Team)**.
> **0 lines of code were hand-written by humans**. Humans only provided high-level requirements and physical validation on Galaxy Fold 6.

---

## 🎨 Hyper-Immersive Cyberpunk Aesthetics

- 🛰️ **3D Radiant Slate-Metal Launcher Icon**: Features a high-precision glowing cyan BLE radar suspended on circular brushed metal plate, aligned with the Slate-Dark theme (`#0F172A`).
- ⚡ **Simulator Terminal Cold-Launch Cabin (`SplashActivity`)**:
  - **Elastic Bounce Animation**: Leverages an `OvershootInterpolator` to combine alpha and scale transitions (0.75f -> 1.0f) for a tactile mechanical feedback.
  - **Typewriter Diagnostic Console**: Simulates high-speed hardware self-checking logs (12ms per char) with a custom blinking block cursor (`█`) pulsing at 180ms.
  - **Seamless Fusion transition**: Executes a soft `fade_in/fade_out` Activity transition to eliminate the harsh white blink during app cold-start.
- 📖 **Glassmorphism WebView Guidance**: Implements a smooth scrolling markdown guide inside a translucent glassmorphism sidebar. Table views are wrapped inside `.table-container` with a `min-width: 460px` safety margin, **completely solving column crushing and line-overflow issues on narrow vertical mobile screens**.

---

## 🛠️ High-Availability Architecture Design

The app uses a modern, reactive, non-blocking asynchronous architecture:

```mermaid
graph TD
    A[ViewBinding / ConstraintLayout] -->|User Interaction| B(DeviceDetailActivity)
    B -->|Async Persistence| C[Jetpack DataStore & Coroutines Flow]
    B -->|Interactive Dashboard| D[Live 3-Way Telemetry Monitor]
    B -->|Connection Maintenance| E[GATT Comm Center]
    E -->|Persistent Foreground Service| F[Anti-Kill Daemon]
    E -->|Closed-Loop parameter update| G[GATT Fallback State-Machine]
```

1. **Jetpack Flow & DataStore**: Full asynchronous telemetry data flows driven by **Kotlin Coroutines** and **Jetpack DataStore** to avoid UI freezes.
2. **Flat UI Hierarchy**: 100% constraint-based rendering with `ConstraintLayout` to sustain high-frequency bulk packet operations.
3. **GATT Adaptive Three-State Fallback State-Machine (`BleManager`)**:
   - **State 0 (Initial)**: Initiates a high-bandwidth `CONNECTION_PRIORITY_HIGH` request to contract communication intervals to `11.25ms - 15ms` for minimal sending delay.
   - **State 1 (Conflict Capture)**: Intercepts connection drops caused by microcontrollers (MCU) with low buffer sizes. Instantly alerts the UI with a custom state `-99` and executes a balanced parameter reconnect within 500ms.
   - **State 2 (Safe Balanced)**: Leverages `CONNECTION_PRIORITY_BALANCED` (`30ms-50ms` interval) on fallback to ensure 100% connectivity and stability for low-tier BLE chips.

---

## 🚀 Key Industrial Features

### 1. 🖥️ Live 3-Way Telemetry Monitor
Deconstructs incoming Byte streams dynamically and performs **real-time, multi-dimensional parallel decoding** on a single card:
- **HEX**: Displays the raw hexadecimal bytes (e.g., `00C8`).
- **TEXT (ASCII)**: Restores readable ASCII text from sensor streams, filtering useless noise.
- **DEC**: Computes values dynamically supporting **Big-Endian (BE)** and **Little-Endian (LE)** integer alignments (e.g., translating `00C8` to `200` instantaneously).

### 2. ⚡ "Connecting" Adaptive State & Teleport Cancel
- During high-priority connection establishing or fallback reconnect phases, the top button immediately locks into a **glowing amber "Connecting"** state.
- Clicking the button while in the `STATE_CONNECTING` phase immediately halts the process, triggering `disconnect()` in the background to free GATT resources.

### 3. 🔄 Dual-Track Autonomic Resend
For characteristics without CCCD notification properties (**pure-write, PROPERTY_WRITE**), the resend daemon automatically wakes up and resumes interval bulk writing immediately after GATT service re-discovery, with no manual interaction required.

### 4. 🛡️ Absolute Mitigation of Foreground Service Crash
Appends `startForeground` with default metadata at the absolute first line of `onCreate` in `BleForegroundService`. This resolves the asynchronous timing race condition between `stopSelf()` and binder threading, **completely immunizing the application against the fatal `ForegroundServiceDidNotStartInTimeException`**.

---

## 💻 Quick Start & Environment

- **IDE**: Android Studio Ladybug+
- **Language**: Kotlin 1.9+ (Kotlin DSL)
- **Compile SDK**: 34 (Android 14)
- **Min SDK**: 26 (Android 8.0)

```bash
# 1. Clone the repository
git clone https://github.com/RDSunhy/BleDebugger.git
cd BleDebugger

# 2. Build Debug APK
./gradlew assembleDebug

# 3. Deploy to your physical Android device
./gradlew installDebug
```

---

# 简体中文

## 🤖 100% AI 完全开发声明
> [!IMPORTANT]
> 本项目是**生成式 AI 在底层系统移动级开发中的里程碑实践**。
> 架构设计、UI/3D发光金属图标设计、启动页协程自检打字机动画、底层 Gatt 自适应降级参数状态机，到前台服务时序防灾强杀机制，**全案均由 Antigravity AI (Google DeepMind 团队) 完全自主编写与物理部署**。
> **人类没有手写任何一行代码**，仅参与了高层交互定义与 Galaxy Fold 6 物理真机验证。

---

## 🎨 极客美学体验

- 🛰️ **3D发光暗黑金属雷达图标**：采用高精度悬浮发光的青蓝色雷达光环及蓝牙标识，完美搭配 Slate-Dark 沉浸式暗黑底色。
- ⚡ **仿真诊断终端冷启动舱 (`SplashActivity`)**：
  - **弹性回弹动效**：通过 `OvershootInterpolator` 将 Logo 缩放与透明度变幻联合驱动，呈现精致的机械吸附回弹质感。
  - **诊断终端跑马灯**：通过后台协程以每 12ms 逐字高速打字机输出硬件与系统就绪日志，末尾带有一个每 180ms 闪烁的极客绿方块光标（`█`）。
- 📖 **毛玻璃本地 WebView 指南舱**：一键开启 Glassmorphism (毛玻璃) 悬浮锚点指南。表格带有独创的 `.table-container` 滑动舱与 `min-width: 460px` 保护，**彻底解决了窄屏手机上由于多列文本长常量导致的排版被捏破的 UI 瑕疵**。

---

## 🛠️ 现代化高可用抗灾架构

项目采用了前沿的响应式、非阻塞式异步数据流开发：

1. **Jetpack Flow & DataStore 现代化迁移**：基于 **Kotlin 协程** 及 **Flow** 异步流，四项核心调试参数使用 **Jetpack DataStore** 原子化写入，绝不造成 UI 卡顿。
2. **UI 渲染扁平化**：全部基于 `ConstraintLayout` 约束布局，极力减少嵌套层级，保障高频发包状态下的界面流畅度。
3. **GATT 智能自反馈三态降级状态机 (`BleManager`)**：
   - **状态 0 (未尝试)**：首次连接成功后，强行请求 `CONNECTION_PRIORITY_HIGH`，将握手时间缩短至 `11.25ms - 15ms` 极速发包带宽。
   - **状态 1 (断链拦截)**：若外设因单片机缓冲区小导致射频溢出死锁断链，状态机捕获掉线信号，向界面回传 `-99` 降级码，在 500ms 内发起自动重连。
   - **状态 2 (降级均衡)**：重连时强制使用常规兼容平衡参数（`CONNECTION_PRIORITY_BALANCED`, `30ms-50ms` 握手），不再发起高带宽更新，确保低配外设 100% 稳固成功握手。

---

## 🚀 独树一帜的工业级功能项

### 1. 🖥️ Live 三维译码数据监视舱
同屏对主动读取（Read）或物理推送（Notify/Indicate）的 Byte 码流实施**实时多维解译展示**：
- **HEX 展示**：底层的 16 进制原始码流（如 `00C8`）。
- **TEXT (ASCII) 展示**：过滤控制噪声，直观还原传感器状态可见英文字符流。
- **DEC (十进制数) 展示**：高精度自动解算十进制正整数！支持 Big-Endian (大端) 与 Little-Endian (小端) 对齐表示。

### 2. ⚡ “连接中”多态自适应按键与一键熔断
- 发起物理连接或处于降级重连阶段时，顶部按键会瞬间响应展示为**橙黄色“连接中”**。
- 如果在连接尝试中用户再次点击此按键，系统立即捕获当前处于 `STATE_CONNECTING`，**原地瞬间切断并调用 `disconnect` 物理撤销，熔断无效等待**。

### 3. 🔄 异常断线双轨自适应发包恢复
对于**不支持通知的“纯写特征 (PROPERTY_WRITE)”**，同样能在重连并服务重新发现定位后，**原地立即自动唤醒并恢复发包数据流**，无需用户进行任何二次手动操作！

### 4. 🛡️ 根治前台服务时序冲突闪退
在 `BleForegroundService` 启动的首行纳秒级直接写入 `startForeground` 默认 Notification 挂载，彻底封杀了蓝牙断链瞬发 `stopSelf` 时由于 Binder 异步延迟触发系统致命强杀 `ForegroundServiceDidNotStartInTimeException` 异常的诱因。

---

## 💻 快速开始

- **IDE**: Android Studio Ladybug+
- **首选语言**: Kotlin 1.9+ (Kotlin DSL)
- **编译版本**: SDK 34 (Android 14)
- **支持基线**: Min SDK 26 (Android 8.0)

```bash
# 1. 克隆项目
git clone https://github.com/RDSunhy/BleDebugger.git
cd BleDebugger

# 2. 静态编译 Debug APK
./gradlew assembleDebug

# 3. 安装到您的物理 Android 设备
./gradlew installDebug
```

---

## 🌌 License

Licensed under the [MIT License](LICENSE).
