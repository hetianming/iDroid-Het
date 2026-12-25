# AndmiOS 更新日记

AndmiOS 在 **tiann/iDroid** 官方源码基础上叠加 iOS 风格首页、内置鸿蒙空间与导航隔离等定制。本文件按版本倒序记录定制分支的功能与修复。

## 版本基线

| 项目 | 说明 |
|---|---|
| 官方基线 | [tiann/iDroid](https://github.com/tiann/iDroid) `v0.12.0` 系列主线（版本串 `0.12.0-193-gb0020f93`，上游 commit `6071077`）。官方负责在 arm64 上原生运行未修改的 iOS（无 CPU 模拟、无虚拟机管理程序，由 `ikernel` 替代 XNU 内核，固件从 Apple 服务器按需下载）。 |
| iOS 部分 | 完整沿用官方 iDroid 引擎与 iOS 运行能力；定制仅叠加 iOS 风格首页、手势指南、独立音量、应用商店/文件管理/下载管理等外围体验，不改官方 iOS 内核与启动链。 |
| 鸿蒙空间 | 内置官方 OpenHarmony 7.0 / MMSpace 1.7.1 运行时引擎（`classes2.dex`、12 个 `.so`、`guest_apps`、`rootfs.manifest.json` 与完整官方资源表），不合并官方独立 `MainActivity`、不引导安装官方 APK；仅从云端高速下载 `rootfs.tar.xz`（支持本地镜像），默认 1080P（1080×1920 / 480dpi / 90fps），首次安装显示动态进度、阶段、速度、剩余时间与安装位置。 |
| 导航隔离 | 内置 Xposed/LSPosed 模块 `NoNavBar`，进入 iOS / 鸿蒙前台时隐藏宿主机状态栏与导航条，返回首页自动恢复，锁屏保留时钟。 |

---

## v1740 · 鸿蒙空间导航隔离正式集成版（2026-12-25）

本版为正式交付版：导航隔离模块 v6.1 经真机验证通过（进鸿蒙图1连接页即开始隐藏、鸿蒙系统界面保持隐藏、返回首页恢复、首页不锁），正式内置进主包。

### 新增功能
- **鸿蒙空间纳入导航隔离白名单**：导航隔离模块从「仅 iOS 桌面 `MainActivity`」扩展为同时识别鸿蒙启动连接页 `HarmonyActivity`（「正在连接 OpenHarmony 空间」）与鸿蒙系统显示界面 `DisplayActivity`。进入鸿蒙那一刻起即自动隐藏宿主机状态栏与底部导航条/手势，与 iOS 行为完全一致。
- **首页手势指南更新（中/英文）**：写明返回方式——iOS 长按右上角电池图标 1.5 秒返回首页；**鸿蒙空间点桌面 MMSpace 控制中心的「返回桌面」即可返回 AndmiOS 首页**；顶部下滑可唤出被隐藏的宿主机状态栏。「亮点功能 / 更新说明」文案同步。
- **内置导航隔离模块升级至 v6.1**（`versionCode=61 / versionName=6.1`），首页「安装导航隔离模块」可一键静默安装覆盖；安装后需在 LSPosed 启用并重启 SystemUI（或重启手机）生效。

### 修复
- **彻底修复首页误锁、回不了宿主机桌面**：早期 v3.1 把判定放宽为「包名命中即隐藏」，导致首页 `HomeActivity` 与设置页也被判为 iOS 桌面并隐藏宿主机导航；本版回到用户确认正常的 v3.0 隐藏/恢复机制（`applyNavProfile` 等一字未改），仅扩展白名单三个 Activity，首页 `HomeActivity` 不在白名单，不触发任何隐藏，可正常回安卓桌面。
- **修复反复改版导致的隐藏逻辑退化与资源串位**：以界面完好的 v1730 为底，仅精确替换 `resources.arsc` 中两条手势指南字符串与内置 hook，资源条目（803 条）、资源 ID 表、classes.dex / classes2.dex 与 v1730 逐字节一致，杜绝文字/按钮串位。
- **模块版本号高于系统已装版本**：v6.1 的 `versionCode=61` 高于历史各版（v3.1 为 31），保证覆盖安装为正常升级而非降级，LSPosed 能正确加载新 dex。

> 说明：v1731–v1739 为定位导航隔离模块问题期间的中间试错版本，未作为正式发布；相关经验已沉淀进最终 v6.1 模块，请勿使用旧包。

---

## 累积功能（v1713 – v1728）

- **首页 iOS 风格化**：保留 `ic_apple_logo` 不动，仅保留鸿蒙 LOGO + 四字名入口；透明背景蓝色 12 瓣鸿蒙样式 LOGO，去除边框；不出现官方独立任务栏卡片或管理页。
- **完整内置 OpenHarmony 7.0 引擎**：合并官方 `classes2.dex`、12 个 `.so`、`guest_apps`、`rootfs.manifest.json` 与完整官方资源表，重生成 `dev.idroid.panel.R.java`（1797 个资源 ID 全命中）。
- **仅下载 rootfs.tar.xz**：云端固件预发布 + `RootfsAsset` 桥接，支持本地镜像安装；默认 1080P；动态进度、阶段、速度、剩余时间与路径提示。
- **通知栏品牌化**：常驻通知渠道/标题/正文改为 AndmiOS 鸿蒙空间，蓝色 12 瓣鸿蒙 LOGO 图标，点击回 AndmiOS 首页；guest 退出统一回首页而非官方管理页。
- **隐藏宿主机状态栏**：宿主侧 `FLAG_FULLSCREEN` + `SYSTEM_UI_FLAG` + `WindowInsetsController` 全屏隐藏。
- **启动稳定性修复**：provider 双 authority、合法默认实例配置、前台服务超时改 `startService`、全局 Context 空指针保护、`DisplayActivity` 使用 AppCompat 主题、启动失败自动停止并重启一次；去掉进入鸿蒙时的「正在进入鸿蒙系统」Toast。
