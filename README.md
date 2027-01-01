# 双卡流量 · DualSim Monitor

> 一个 **LSPosed 模块**：按你填的月额度统计每张 SIM 的已用流量，余量低时自动切到另一张卡，账单日再切回主卡。
>
> 测试环境：一加 15 (PLK110) · ColorOS 17.0.1.201 · Android 17 (SDK 37) · LSPosed 2.1.x（Zygisk）

![Android 17](https://img.shields.io/badge/Android-17%20(API%2037)-3DDC84?logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-2.1.x-6C4CE0)
![License](https://img.shields.io/badge/License-MITNC--1.1-orange)

---

## ✨ 功能

| 功能 | 说明 |
|---|---|
| 双卡流量统计 | 按 IMSI 查询系统 `NetworkStatsManager`，按计费周期统计每张卡的已用 / 剩余 |
| 自动切卡 | 当前数据卡剩余低于阈值时，自动切到另一张有额度的卡 |
| 账单日回切 | 到账单日自动切回主卡 |
| 独立开关 | 启用监控 / 自动切卡 / 账单日回切 / 通知 / 通知保活 / 每卡参与判断 |
| 按 ICCID 认卡 | subId 会随换卡重启变化，配置以 ICCID 为键；新卡插入自动建档，同卡换回自动带出原额度 |
| 通知保活 | 常驻通知实时显示两张卡剩余和当前数据卡，降低被系统回收的概率 |
| 手动刷新 | 点按钮 1.5 秒内重读卡列表 + 用量（`ContentObserver` 唤醒，不等轮询） |
| 事件日志 | 启动 / 换卡 / 切卡 / 预警 / 异常都记一条，App 内可看可清空；不轮询落盘，省电 |
| 低功耗 | 状态写入节流（2 分钟或状态变化才写）；总开关关闭时轮询降到 5 分钟 |
| 纯本地 | 不联网、不采集任何数据 |

### 界面

![主界面](docs/screenshots/main-ui.png)

![保活通知](docs/screenshots/keep-alive.png)

---

## 📱 环境要求

- **已 root**，并安装 **LSPosed**（Zygisk 版）v2.1.x
- Android 12+（`minSdk 31`；在 **Android 17 / ColorOS 17.0.1.201** 上实测）
- LSPosed 作用域：**`system`（系统框架）** + **`com.android.phone`（电话）**
- 需要给 App 授予 `WRITE_SECURE_SETTINGS`（模块通过 `Settings.Global` 在 App 与电话进程之间传递配置；用 adb 或 root 终端授权，见下文）

---

## 📦 安装

1. 下载并安装 APK（任选一种）：
   - 推荐：[Releases 下载页](https://github.com/liuliangl350-dot/dualsim-monitor/releases/latest)，点 `dualsim-4.4.apk`（v4.4 加入了 LSPosed 推荐作用域）
   - 或：[apk/dualsim-4.4.apk](apk/dualsim-4.4.apk)（打开后点页面右侧的 **Download raw file / 下载**）；[raw 直链](https://github.com/liuliangl350-dot/dualsim-monitor/raw/main/apk/dualsim-4.4.apk)
2. 打开 LSPosed 管理器 → 启用「双卡流量」→ 作用域勾选 **系统框架（system）** 和 **电话（com.android.phone）**，保存后**重启手机**
3. 授权（只需一次；卸载 App 或清除应用数据后需重新执行）：
   ```bash
   adb shell pm grant com.dualsim.monitor android.permission.WRITE_SECURE_SETTINGS
   ```
   没有电脑时，可在手机的 root 终端（如 MT 管理器 / Termux）里执行：
   ```bash
   su -c pm grant com.dualsim.monitor android.permission.WRITE_SECURE_SETTINGS
   ```
   > 不需要手动授予 `POST_NOTIFICATIONS`：切卡 / 保活通知由「电话」进程（`com.android.phone`）发出。
4. 打开 App：
   - 首次打开时允许「电话」权限（用于读取 SIM 信息）
   - 填每张卡的**月额度 MB**（填 0 = 不监控该卡）、**账单日**、**切换阈值**
   - 打开需要的开关，点「保存」
5. 重装 / 更新本模块后如果发现不生效：在 LSPosed 管理器里把本模块**停用再启用**一次（或重新勾选一次作用域），然后**重启手机**。

---

## 🔧 工作原理

- **不 hook 任何系统方法**（LSPosed 会混淆 `XposedHelpers`，`findAndHookMethod` 会抛 `NoSuchMethodError`）。只用 `handleLoadPackage` 拿 Context，然后起一个后台线程轮询：
  - `SubscriptionManager.getActiveSubscriptionInfoList()` 或按 IMSI 查用量
  - `NetworkStatsManager.querySummaryForDevice(TYPE_MOBILE, imsi, start, end)`
- **跨进程通信全部走系统设置项**（`Settings.Global`）：
  - `dualsim_cfg`（配置）→ `dualsim_status`（状态 JSON）→ `dualsim_cmd`（指令）→ `dualsim_log`（事件日志）
  - 之所以不用 ContentProvider / SharedPreferences：Android 11+ 包可见性会拦截跨包 authority，SharedPreferences 在本 ROM 的 `com.android.phone` 里 `commit()` 返回 true 但不落盘
- **指令即时响应**：守护进程注册 `ContentObserver` 监听 `dualsim_cmd`，App 写 `refresh` 或 `switchicc:<iccid>` 立刻唤醒，不用等 60 秒轮询
- **切卡**：反射调用 `SubscriptionManager.setDefaultDataSubscriptionId(int)`，没有则回退 `setDefaultDataSubId(int)`
- **通知**：必须用电话进程（`com.android.phone`）的 Context 发，否则 `cannot post for pkg com.dualsim.monitor`
- **配置按 ICCID 认卡**：`{"icc":"8986...","name":"电信","quotaMB":102400,"billDay":1,"enabled":true}`

仓库结构：

```
dualsim-gh/
├── src/           模块源码（Java）
├── res/           图标与主题
├── stubs/         编译期 Xposed API 桩（不进 dex）
├── assets/        xposed_init
├── apk/           已编译的成品 APK
├── docs/          截图与开发记录
├── AndroidManifest.xml
├── packapk.py
└── build.ps1
```

---

## ⚠️ 注意事项（务必阅读）

1. **剩余量是算出来的**：`剩余 = 你填的月额度 − 本计费周期系统已用`。运营商侧的赠量、达量限速、结转流量不参与计算。
2. **不要与 SIM / 设备信息伪装工具同时使用**（anydoor、虚拟定位、机型伪装等）。它们伪造的 `fake_phone` / `fake_imsi` / `fake_iccid` / 屏蔽信号会让模块读到假数据，出现"读不到卡 / 两张卡 IMSI 相同 / 号码错乱 / 切卡异常"。这不是模块的 bug——本项目开发时就踩过这个坑，详见 [docs/开发记录.md](docs/开发记录.md)。
3. **切卡瞬间会断一下数据**，属正常现象。
4. **模块用到的系统项**（仅这些，不修改任何系统文件）：
   - `Settings.Global`：`dualsim_cfg` / `dualsim_status` / `dualsim_cmd` / `dualsim_log`
   - 权限：`WRITE_SECURE_SETTINGS`
   - LSPosed：仅本模块的 `apk_path` 和 scope
5. **通知以「电话」进程的身份发出**（系统限制，无法改成 App 自己的身份）。
6. **仅在 一加 15 / ColorOS 17 实测**，其他 ROM 或版本请自行验证；测试前建议先备份。
7. 模块会在 `system_server` 和 `com.android.phone` 进程内运行，只做只读查询和 `setDefaultDataSubId` 调用，请自行评估风险。
8. 使用前请确认双卡信号 / 运营商显示正常。

---

## 🧹 卸载 / 还原

```bash
# 1. 卸载模块
adb uninstall com.dualsim.monitor

# 2. 清理设置项（可选）
adb shell settings delete global dualsim_cfg
adb shell settings delete global dualsim_status
adb shell settings delete global dualsim_cmd
adb shell settings delete global dualsim_log

# 3. 重启手机
adb reboot
```

LSPosed 管理器里把模块停用也可以（但 LSPosed 会在 system_server 里缓存状态，停用后建议重启；最彻底的是卸载 APK 再重启）。

---

## 🛠 从源码构建

依赖：**JDK 17**、**Android SDK**（`platforms/android-36/android.jar`、`build-tools/36.0.0`）、Python 3。

```powershell
# 设置环境变量后（或直接改 build.ps1 顶部路径）
$env:JAVA_HOME = "C:\path\to\jdk17"
$env:ANDROID_HOME = "C:\path\to\android-sdk"
.\build.ps1
```

构建流程：
1. `javac` 编译 `src/`（classpath 用 `stubs/`）
2. `jar` + `d8` 生成 `classes.dex`
3. `aapt2 compile` + `aapt2 link` 生成带资源的 base APK（含图标）
4. `packapk.py` 注入 `classes.dex` 和 `assets/xposed_init`
5. `zipalign` + `apksigner` 签名（自动生成 debug keystore）

**注意**：`stubs/` 只是编译期桩，绝对不能进 dex。

**Windows 路径要求**：JDK 和 Android SDK 必须放在纯 ASCII 路径下（如 `C:\jdk17`、`C:\android-sdk`）。放在中文路径（例如 `D:\工具\jdk17`）时，JVM 写文件会报 `AccessDeniedException`、`aapt2` 会报“数据无效 (13)”，`build.ps1` 会直接报错拒绝执行。

---

## 👥 制作说明

**本项目由 DeepSeek AI（DSH 编程代理）参与主要设计与实现。**

- **AI 参与的部分**：整体架构设计、全部 Java 代码编写、Android 17 兼容性调试、异常排查、UI/UX 改版与图标绘制、真机测试与验证、文档编写。
- **用户参与的部分**：提出需求与约束、在真机上安装测试并确认结果、反馈问题、提供使用场景与设备环境。

---

## 📄 许可

[MIT + No Capture License (MITNC-1.1)](LICENSE)

在 MIT 宽松条款基础上增加了“Excluded Party”排除条款：对存在不对称研究限制或 VIP 门控的通用 AI 模型厂商（如 Anthropic/Claude 及其关联方）不予授权，并明确保留文本与数据挖掘权利。该许可属于 **source-available**，不是 OSI 认定的开源许可。
