# hwwatchconnect（华为手表智慧语音与高德 Play 版导航适配）

面向一加 / ColorOS 等非华为 Root 手机（Zygisk + LSPosed）的独立 Xposed 模块，提供两项核心能力：

1. **解锁华为手表「智慧语音（小艺）」**：针对华为运动健康（`com.huawei.health`），消除手表端提示：
   > 智慧语音功能仅支持HarmonyOS2和EMUI10.1及以上版本手机
2. **兼容 Google Play 版高德地图手表导航同步**：针对 Play 版高德地图（`com.autonavi.minimap`），在保持原包官方签名的前提下动态桥接华为 WearEngine，解决手表端高德地图始终显示「暂无信息同步」的问题。

## 实现原理

### 1. 华为运动健康智慧语音适配（`com.huawei.health`）

华为运动健康安装包本身已内置 `PluginHiAiEngine.apk`（`VoiceKitSdk` + `ThirdPartyProxy` + `libopus_voicekit.so`）以及注册在蓝牙 `ServiceID=49` 上的 `HwVoiceKitManager`。若采用全局设备/HarmonyOS 伪装，会同时触发 `CommonUtil.bf()` 分支并强制依赖 HMS Core `silentSignIn` 与专有音频流链路。

本模块采用**非全局精准作用域 Hook**，启动时通过类签名自动探测华为运动健康版本 Profile（优先 `17.0.11.310`，向下兼容 `17.0.11.300`）：

1. **避免触发 HMS Core 强依赖分支**：
   - `17.0.11.310`：保持 `CommonUtil.bg() == false`（该版本中 `bg()` 控制 `oag.u()` 的 HMS `silentSignIn` 分支），仅在作用域内放行 `CommonUtil.bd()` / `CommonUtil.bf()`。
   - `17.0.11.300`：保持 `CommonUtil.bf() == false`，仅在作用域内放行 `CommonUtil.be()` / `CommonUtil.bg()`。
2. **ThreadLocal 精准作用域放行**：仅在 `HandsetInfo` 与 `HwVoiceKitManager` 的方法调用栈内放行上述 `CommonUtil` 检查。
3. **修补 `1.16` 握手信息（`PhoneInfo.c(List)`）**：在序列化前将 `BRAND`、`MANUFACTURER` 修正为 `HUAWEI`，`EMUI_SDK_INT` 设为 `26`（默认 `emui` 模式）。
4. **同步修补插件 `PropertyUtil`**：在 `HiAiEngineProxy.createKit()` 执行前后，自动在宿主或插件 `ClassLoader` 中将 `com.huawei.hiassistant.platform.base.util.PropertyUtil` 的 `BRAND` / `MANUFACTURER` 设为 `HUAWEI`。

#### 版本混淆映射

| 逻辑项 | `17.0.11.310` | `17.0.11.300` |
| --- | --- | --- |
| `CommonUtil` 作用域方法 | `bd()`、`bf()`（不 Hook `bg()`） | `be()`、`bg()`（不 Hook `bf()`） |
| `HexUtils` | `esb`（`e(String)`、`d(int)`） | `esa`（`b(String)`、`d(int)`） |
| `HandsetInfo` | `oec`（`c(byte[], DeviceInfo)`、`b(List, DeviceInfo)`） | `oed`（`b(byte[], DeviceInfo)`、`c(List, DeviceInfo)`） |
| `PhoneInfo`（`c(List)` 前修补） | `oef`（`e` / `m` / `i` / `l` / `k` / `n`） | `oee`（`d` / `k` / `f` / `m` / `o` / `n`） |
| `HwVoiceKitManager` | `oag`（诊断 `getResult`、`e`/`a`、`a(int)`） | `oaj`（诊断 `getResult`、`b`、`a(int)`） |
| `VoiceSender` | `oaf`（`b(String, int)`） | `oag`（`c(String, int)`） |

### 2. Google Play 版高德地图手表导航同步（`com.autonavi.minimap`）

Google Play 版高德地图在打包时裁剪了 `com.huawei.wearengine.*` SDK，并将 `DeviceFactory` 中华为手表相关分支编译为返回 `null`，但保留了高德官方签名、`com.huawei.hms.client.appid`（`1020911`）及华为运动健康 `<queries>` 声明。如果重新打包签名高德 APK，会破坏华为运动健康 `ScopeManager` 的签名校验。

本模块采用**运行时内存 DEX 动态注入**方案，无需修改高德安装包：

1. **动态加载 WearEngine 桥接 DEX**：在 `com.autonavi.minimap` 主进程通过 `InMemoryDexClassLoader` 加载模块内置的 `assets/amap_wear_bridge.dex`（包含华为官方 `wearengine-5.0.3.301`、`tasks-1.5.2.301` 与桥接实现 `HuaweiWatchBridgeDevice`）。
2. **Hook `DeviceFactory` 注入手表设备实例**：当 `DeviceFactory` 创建 `third_sdk_huawei_watch`（Watch GT4 等常规华为手表，对端 `com.autonavi.watch`）或 `third_sdk_huawei_watch_latest_model`（新款手表，对端 `com.amap.app.watch`）返回 `null` 时，自动返回 `HuaweiWatchBridgeDevice` 实例，按国行高德协议扁平化导航 JSON 字段并经 WearEngine P2P 发送。
3. **授权页面运行时重定向**：Play 版高德 `AndroidManifest.xml` 未声明 `com.huawei.wearengine.ClientHubActivity`；模块在 `ContextImpl` / `ContextWrapper` 拦截该启动意图，提取目标授权 Intent 后经当前前台 `Activity.startActivityForResult(..., 19900)` 直接拉起华为运动健康授权页（保留 `callingPackage=com.autonavi.minimap`）。

## 兼容与测试环境

- **实测设备**：一加 Ace 3 Pro（ColorOS / Android 17，SukiSU + Zygisk LSPosed）
- **实测应用**：
  - 华为运动健康 `com.huawei.health` **`17.0.11.310`**（兼容 `17.0.11.300`）
  - Google Play 版高德地图 `com.autonavi.minimap` **`17.06.7.2002`**
- **实测手表**：华为 Watch GT4（`5.0.0.88`，手表端高德地图 `com.autonavi.watch`）
- **说明**：内部混淆类名会随应用版本更新而变化；模块启动时会通过反射对关键方法签名做校验，不匹配时仅记录警告而不会导致进程崩溃。

## 安装与使用

1. 前往本仓库 **Releases** 页面下载最新 APK（如 `gt4-voice-bridge-v1.2.0.apk`）并安装。
2. 打开 LSPosed 管理器，启用「华为手表智慧语音适配」模块，勾选作用域：
   - **`com.huawei.health`**（华为手表智慧语音必选）
   - **`com.autonavi.minimap`**（Google Play 版高德地图手表导航同步必选）
3. 强行停止并重新打开华为运动健康与高德地图。
4. **验证智慧语音**：在 LSPosed 日志中查看 `GT4VoiceBridge`，确认 `Detected Huawei Health profile: 17.0.11.310` 与 `Patched HandsetInfo (1.16)` 输出正常。
5. **验证高德手表导航**：保持华为运动健康后台运行，在手表打开高德地图并在手机发起步行/骑行导航；首次触发 WearEngine 权限请求时点击**允许**，手表端即可实时显示导航信息。

## 进阶调试

### HarmonyOS 握手模式热切换

模块默认以 `emui` 模式（`EMUI_SDK=26`）进行 `1.16` 握手；如需切换为 HarmonyOS 3.0.0（API 8 / `EMUI_SDK=29`）握手模式，可执行：

```bash
adb shell su -c "setprop debug.gt4voice.mode harmony"
```

执行后强行停止并重启华为运动健康即可生效；如需切回默认模式，执行：

```bash
adb shell su -c "setprop debug.gt4voice.mode emui"
```

### 高德同步逐包调试日志

默认仅在每次导航会话首包发送与首包回执 `onSendResult=207` 时打印 `INFO` 日志（发送异常始终打印 `WARN`）。如需排查逐秒报文内容，可临时开启 `DEBUG` 级别：

```bash
adb shell setprop log.tag.GT4AmapBridge DEBUG
adb logcat -s GT4AmapBridge
```

## 本地构建

### 环境依赖

- Windows PowerShell（`pwsh` 或 Windows PowerShell）
- JDK 11 或 JDK 17（`javac`、`jar`、`keytool`）
- Android SDK（需包含 `platforms/android-35` 与 `build-tools/35.x`）
- Python 3（用于以 POSIX 路径打包 `classes.dex`、`assets/amap_wear_bridge.dex`、`assets/xposed_init` 并校验无 stub 泄漏）
- 首次构建时脚本会自动从华为 Maven 仓库下载 `wearengine-5.0.3.301.aar` 与 `tasks-1.5.2.301.jar` 并缓存至 `deps-cache/`（已加入 `.gitignore`）

### 构建命令

若已配置 `JAVA_HOME` 和 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`），直接在仓库根目录执行：

```powershell
.\build.ps1
```

也可显式传入路径参数：

```powershell
.\build.ps1 -JdkHome "C:\path\to\jdk-17" -SdkDir "C:\path\to\android-sdk"
```

构建完成后，已签名的 APK 输出至 `build\gt4-voice-bridge.apk`（支持 V1/V2/V3 签名）。仓库中的 `compile-stubs/` 与 `amap-stubs/` 仅用于编译期引用，构建脚本会自动校验不会打包进任何 DEX。

## 项目结构

```text
.
├── AndroidManifest.xml             # Xposed 模块清单与作用域声明
├── build.ps1                       # 依赖拉取、双 DEX 编译、打包、校验与签名脚本
├── assets/
│   └── xposed_init                 # Xposed 入口类声明
├── res/
│   └── values/arrays.xml           # 默认作用域：com.huawei.health、com.autonavi.minimap
├── src/io/github/gt4voicebridge/
│   ├── VoiceBridgeEntry.java       # 模块统一入口与华为运动健康智慧语音 Hook
│   └── AmapWearBridgeEntry.java    # Play 版高德动态加载、DeviceFactory 与授权重定向 Hook
├── bridge-src/io/github/gt4voicebridge/amapbridge/
│   └── HuaweiWatchBridgeDevice.java # 运行于高德进程内的 WearEngine P2P 桥接实现
├── amap-stubs/                     # 高德内部接口编译期存根（不打入 APK）
└── compile-stubs/                  # Xposed API 编译期存根（不打入 APK）
```
