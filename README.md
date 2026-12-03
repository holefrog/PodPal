# AirPodsMonitor — AirPods 2 Android 电量监听应用

> 个人自用 Android 原生应用（v1 目标：开盖弹窗显示电量 + 通知栏常驻保留）。

本项目通过纯被动监听 BLE 广播报文，在不主动连接或配对的前提下，实现 **AirPods 2（协议型号 `0x0F20`）** 开盖自动弹出左/右耳与充电盒电量，并在通知栏常驻保留最近一次有效读数。

> **外部硬件资料说明**：若后续整理 AirPods 2 拆机图、公开硬件规格或蓝牙芯片资料，统一归档于 `<工作区根目录>/Documents/Product/` 下相应硬件目录，不放入本仓库 `docs/`。

---

## 核心能力与边界（v1）

- **支持**：
  - 开盖时解析左耳 / 右耳 / 充电盒电量，精度为 `10%` 一档（公开 BLE 广播本身精度，非 `1%`）。
  - 近场信号过滤：仅当 `RSSI ≥ -60 dBm` 时触发开盖底部悬浮弹窗，默认 `5` 秒自动关闭，点击亦可立即关闭。
  - 常驻通知栏：保留最后一次读到的电量，合盖停止广播后不消失。
  - 主界面提供**左右互换开关**，若实测左右耳显示相反可直接切换，无需改代码；同时显示原始 hex 报文供核对。
- **不支持（硬件或协议限制）**：
  - **不支持充电盒发声**：2 代充电盒无扬声器，软件无法实现。
  - **不支持 `1%` 精确电量与充电状态**：`1%` 电量位于加密字段（需配对密钥），充电位状态缺乏可靠公开逆向依据，v1 不作猜测。
  - **不做蓝牙连接与配对**：仅被动扫描 BLE 广播。

---

## 目录结构

```text
AirPodsMonitor/
├── README.md                                        # 本文件：项目定位、能力边界与文档导航
├── .gitignore                                       # Gradle/Android 缓存、签名与敏感配置排除规则
├── build.gradle.kts                                 # 顶层 Gradle 插件版本定义
├── settings.gradle.kts                              # Gradle 仓库与模块配置
├── gradle.properties                                # JVM 与 AndroidX 构建参数
├── .github/workflows/android-debug.yml              # 推送 main 分支自动执行单测与 Debug APK 构建
├── docs/                                            # 深度技术、部署与排错文档
│   ├── 技术架构.md                                   # BLE 协议字节解析、模块职责与 v2 规划
│   ├── 部署指南.md                                   # GitHub Actions 云端编包与手机首次权限配置
│   └── 故障排查.md                                   # 收不到广播、不弹悬浮窗与左右反置排查
└── app/
    ├── build.gradle.kts                             # 应用模块配置（minSdk 31 / compileSdk 35）
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml                  # 蓝牙/定位/通知/悬浮窗权限与前台服务声明
        │   ├── res/                                 # 应用名与矢量图标资源
        │   └── java/com/airpods/monitor/
        │       ├── AirPodsParser.kt                 # BLE 厂商帧解析、型号表与 RSSI 阈值
        │       ├── AirPodsMonitorService.kt         # 前台服务：BLE 扫描、常驻通知与开盖边沿触发
        │       ├── BatteryPopup.kt                  # 底部悬浮窗（TYPE_APPLICATION_OVERLAY，5 秒自动关）
        │       └── MainActivity.kt                  # 主界面：权限引导、启停控制、测试弹窗与左右互换
        └── test/java/com/airpods/monitor/
            └── AirPodsParserTest.kt                 # Gen2 真实格式广播帧单元测试
```

---

## 快速开始

- **本地无 Android SDK / Java 环境**：将代码推送至 **GitHub 私有仓库** 的 `main` 分支，由 GitHub Actions 自动运行 `testDebugUnitTest` 与 `assembleDebug` 并下载 `app-debug.apk` 安装。
- **本地已安装 Android Studio**：`File → Open` 打开 `<项目根目录>`，直接点击 `Run`。

详细构建步骤与手机端首次权限授权流程，请参阅 [部署指南](docs/部署指南.md)。

---

## 技术文档 (`docs/`)

- [技术架构](docs/技术架构.md)：`0x004C` 厂商广播帧（27 字节）字段定义、各 Kotlin 模块分工及 v2 寻物规划
- [部署指南](docs/部署指南.md)：GitHub Actions 在线编译流程、本地编译方式与 Android 权限开启步骤
- [故障排查](docs/故障排查.md)：无弹窗、收不到 BLE 广播及左右耳显示互换的常见问题定位
