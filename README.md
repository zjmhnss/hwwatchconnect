# hwwatchconnect（华为手表智慧语音适配）

面向一加 / ColorOS 等非华为 Root 手机（Zygisk + LSPosed）的独立 Xposed 模块，用于解锁华为运动健康（`com.huawei.health`）与华为 Watch GT4 等手表的「智慧语音（小艺）」功能，消除手表端提示：

> 智慧语音功能仅支持HarmonyOS2和EMUI10.1及以上版本手机

## 实现原理

华为运动健康安装包本身已内置 `PluginHiAiEngine.apk`（`VoiceKitSdk` + `ThirdPartyProxy` + `libopus_voicekit.so`）以及注册在蓝牙 `ServiceID=49` 上的 `HwVoiceKitManager`。若采用全局设备/HarmonyOS 伪装，会同时触发 `CommonUtil.bf()` 分支并强制依赖 HMS Core `silentSignIn` 与专有音频流链路。

本模块采用**非全局精准作用域 Hook**，启动时通过类签名自动探测华为运动健康版本 Profile（优先 `17.0.11.310`，向下兼容 `17.0.11.300`）：

1. **避免触发 HMS Core 强依赖分支**：
   - `17.0.11.310`：保持 `CommonUtil.bg() == false`（该版本中 `bg()` 控制 `oag.u()` 的 HMS `silentSignIn` 分支），仅在作用域内放行 `CommonUtil.bd()` / `CommonUtil.bf()`。
   - `17.0.11.300`：保持 `CommonUtil.bf() == false`，仅在作用域内放行 `CommonUtil.be()` / `CommonUtil.bg()`。
2. **ThreadLocal 精准作用域放行**：仅在 `HandsetInfo` 与 `HwVoiceKitManager` 的方法调用栈内放行上述 `CommonUtil` 检查。
3. **修补 `1.16` 握手信息（`PhoneInfo.c(List)`）**：在序列化前将 `BRAND`、`MANUFACTURER` 修正为 `HUAWEI`，`EMUI_SDK_INT` 设为 `26`（默认 `emui` 模式）。
4. **同步修补插件 `PropertyUtil`**：在 `HiAiEngineProxy.createKit()` 执行前后，自动在宿主或插件 `ClassLoader` 中将 `com.huawei.hiassistant.platform.base.util.PropertyUtil` 的 `BRAND` / `MANUFACTURER` 设为 `HUAWEI`。

### 版本混淆映射

| 逻辑项 | `17.0.11.310` | `17.0.11.300` |
| --- | --- | --- |
| `CommonUtil` 作用域方法 | `bd()`、`bf()`（不 Hook `bg()`） | `be()`、`bg()`（不 Hook `bf()`） |
| `HexUtils` | `esb`（`e(String)`、`d(int)`） | `esa`（`b(String)`、`d(int)`） |
| `HandsetInfo` | `oec`（`c(byte[], DeviceInfo)`、`b(List, DeviceInfo)`） | `oed`（`b(byte[], DeviceInfo)`、`c(List, DeviceInfo)`） |
| `PhoneInfo`（`c(List)` 前修补） | `oef`（`e` / `m` / `i` / `l` / `k` / `n`） | `oee`（`d` / `k` / `f` / `m` / `o` / `n`） |
| `HwVoiceKitManager` | `oag`（诊断 `getResult`、`e`/`a`、`a(int)`） | `oaj`（诊断 `getResult`、`b`、`a(int)`） |
| `VoiceSender` | `oaf`（`b(String, int)`） | `oag`（`c(String, int)`） |

## 兼容与测试环境

- **实测设备**：一加 Ace 3 Pro（ColorOS / Android 17，SukiSU + Zygisk LSPosed）
- **实测应用**：华为运动健康 `com.huawei.health` **`17.0.11.310`**（兼容 `17.0.11.300`）
- **实测手表**：华为 Watch GT4
- **说明**：内部混淆类名会随华为运动健康版本更新而变化；模块启动时会通过反射对关键方法签名做校验，不匹配时仅记录警告而不会导致进程崩溃。

## 安装与使用

1. 前往本仓库 **Releases** 页面下载最新 APK（如 `gt4-voice-bridge-v1.1.0.apk`）并安装。
2. 打开 LSPosed 管理器，启用「华为手表智慧语音适配」模块，作用域勾选 **`com.huawei.health`**。
3. 强行停止并重新打开华为运动健康，确保手表重新连接触发握手。
4. 可在 LSPosed 模块日志中查看 `GT4VoiceBridge` 输出，确认 `com.huawei.health`、`:DaemonService`、`:PhoneService` 均已正常加载，且出现 `Detected Huawei Health profile: 17.0.11.310` 与 `Patched HandsetInfo (1.16)` 日志。

## 进阶调试：HarmonyOS 模式热切换

模块默认以 `emui` 模式（`EMUI_SDK=26`）进行 `1.16` 握手；如需切换为 HarmonyOS 3.0.0（API 8 / `EMUI_SDK=29`）握手模式，可执行：

```bash
adb shell su -c "setprop debug.gt4voice.mode harmony"
```

执行后强行停止并重启华为运动健康即可生效；如需切回默认模式，执行：

```bash
adb shell su -c "setprop debug.gt4voice.mode emui"
```

## 本地构建

### 环境依赖

- Windows PowerShell（`pwsh` 或 Windows PowerShell）
- JDK 11 或 JDK 17（`javac`、`jar`、`keytool`）
- Android SDK（需包含 `platforms/android-35` 与 `build-tools/35.0.0`）
- Python 3（用于以 POSIX 路径打包 DEX 与 `assets/xposed_init` 并校验无 stub 泄漏）

### 构建命令

若已配置 `JAVA_HOME` 和 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`），直接在仓库根目录执行：

```powershell
.\build.ps1
```

也可显式传入路径参数：

```powershell
.\build.ps1 -JdkHome "C:\path\to\jdk-17" -SdkDir "C:\path\to\android-sdk"
```

构建完成后，已签名的 APK 输出至 `build\gt4-voice-bridge.apk`（支持 V1/V2/V3 签名）。仓库中的 `compile-stubs/` 仅用于编译期引用，构建脚本会自动校验不会打包进 `classes.dex`。

## 项目结构

```text
.
├── AndroidManifest.xml       # Xposed 模块清单与作用域声明
├── build.ps1                 # 离线构建、打包、DEX 校验与签名脚本
├── assets/
│   └── xposed_init           # Xposed 入口类声明
├── res/
│   └── values/arrays.xml     # 默认作用域：com.huawei.health
├── src/io/github/gt4voicebridge/
│   └── VoiceBridgeEntry.java # 核心 Hook 与诊断日志实现
└── compile-stubs/            # Xposed API 编译期存根（不打入 APK）
```
