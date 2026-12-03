# PodPal — AirPods 2 Android 电量监听应用

> 个人自用 Android 原生应用（开盖有声横幅通知显示电量 + 下拉快捷磁贴 + 耳外单耳寻物音 + RSSI 近场雷达）。

本项目通过纯被动监听 BLE 广播报文，在不主动连接或配对的前提下，实现 **AirPods 2（协议型号 `0x0F20`）** 开盖自动弹出系统横幅通知并提示音报电量（同时在系统快捷磁贴与主界面展示）。

> **外部硬件资料说明**：若后续整理 AirPods 2 拆机图、公开硬件规格或蓝牙芯片资料，统一归档于 `<工作区根目录>/Documents/Product/` 下相应硬件目录，不放入本仓库 `docs/`。

---

## 核心能力与边界

- **支持**：
  - 开盖/合盖时解析左耳 / 右耳 / 充电盒电量，精度为 `10%` 一档（公开 BLE 广播本身精度，非 `1%`）。
  - 近场信号过滤：仅当 `RSSI ≥ -68 dBm` 时在开盖边沿发出高优先级提醒（首包缺单耳时最多等 `0.8` 秒凑齐双耳，再带系统提示音与顶部横幅弹出）；收到合盖帧时同步发出「已合盖」提醒，无需额外特殊权限。
  - 双通道通知分离与三端统一：前台保活走 `IMPORTANCE_LOW` 静默常驻（显示 `AirPods 2 · 开盖/合盖`），提醒走 `IMPORTANCE_HIGH` 通道，且与主界面卡片、快捷设置 `PodPal` 磁贴共用同一开/合盖状态。
  - **耳外单耳寻物音**：已连接蓝牙音频时，点击主界面左/右耳图标（二次安全确认后）临时拉满音量播放 `10` 秒 `2200~3800 Hz` 复合脉冲音，未连蓝牙拦截外放；蓝牙仍连接时停止会自动恢复原音量，放回盒内断连时仅停播以免误改手机外放音量。
  - **RSSI 近场雷达**：主界面打开或下拉展开 `PodPal` 磁贴时自动切至低延迟扫描，显示信号强弱分档与 `↑ 正在靠近` / `↓ 正在远离` 趋势。
  - **下拉快捷面板磁贴**：支持将 `PodPal` 磁贴添加到系统快捷设置（Wi-Fi/蓝牙同排），直接显示左/右/盒紧凑电量，点击打开主界面。
  - 主界面提供**左右互换开关**，若实测左右耳显示相反可直接切换，无需改代码；同时显示原始 hex 报文供核对。
- **不支持（硬件或协议限制）**：
  - **不支持充电盒发声**：2 代充电盒无扬声器，软件无法实现。
  - **不支持 `1%` 精确电量与充电状态**：`1%` 电量位于加密字段（需配对密钥），充电位状态缺乏可靠公开逆向依据，v1 不作猜测。
  - **不做蓝牙连接与配对**：仅被动扫描 BLE 广播。

---

## 目录结构

```text
PodPal/
├── README.md                                        # 本文件：项目定位、能力边界与文档导航
├── .gitignore                                       # Gradle/Android 缓存、签名与敏感配置排除规则
├── build.gradle.kts                                 # 顶层 Gradle 插件版本定义
├── settings.gradle.kts                              # Gradle 仓库与模块配置
├── gradle.properties                                # JVM 与 AndroidX 构建参数
├── .github/workflows/android-debug.yml              # 推送 main 分支自动构建 Debug APK
├── docs/                                            # 深度技术、部署与排错文档
│   ├── 技术架构.md                                   # BLE 协议字节解析、模块职责与 v2 规划
│   ├── 部署指南.md                                   # GitHub Actions 云端编包与手机首次权限配置
│   └── 故障排查.md                                   # 收不到广播、不弹通知横幅与左右反置排查
└── app/
    ├── build.gradle.kts                             # 应用模块配置（minSdk 31 / compileSdk 35）
    └── src/main/
        ├── AndroidManifest.xml                      # 蓝牙/定位/通知权限、磁贴与前台服务声明
        ├── res/                                     # 应用名与矢量图标资源
        └── java/com/airpods/monitor/
            ├── AirPodsParser.kt                     # BLE 厂商帧解析、型号表与 RSSI 阈值
            ├── AirPodsMonitorService.kt             # 前台服务：BLE 扫描、RSSI 趋势与开盖通知触发
            ├── BatteryCardView.kt                   # 主界面双耳/充电盒矢量图标卡片
            ├── FinderTonePlayer.kt                  # 耳外单耳 10 秒脉冲寻物音与音量恢复
            ├── PodTileService.kt                    # 系统下拉快捷设置磁贴（TileService）
            └── MainActivity.kt                      # 主界面：权限引导、图标卡片、RSSI 雷达与左右互换
```

---

## 快速开始

- **本地无 Android SDK / Java 环境**：将代码推送至 GitHub 仓库的 `main` 分支，由 GitHub Actions 自动运行 `assembleDebug` 并下载 `podpal-debug`（内含 `app-debug.apk`）安装。
- **本地已安装 Android Studio**：`File → Open` 打开 `<项目根目录>`，直接点击 `Run`。

详细构建步骤与手机端首次权限授权流程，请参阅 [部署指南](docs/部署指南.md)。

---

## 技术文档 (`docs/`)

- [技术架构](docs/技术架构.md)：`0x004C` 厂商广播帧（27 字节）字段定义、各 Kotlin 模块分工、寻物音/雷达设计与后续规划
- [部署指南](docs/部署指南.md)：GitHub Actions 在线编译流程（含固定调试签名）、本地编译方式与 Android 权限开启步骤
- [故障排查](docs/故障排查.md)：收不到广播、不弹通知横幅/无声、签名冲突与左右耳显示互换的常见问题定位
