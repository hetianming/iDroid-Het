# AndmiOS 更新日记

AndmiOS 在 tiann/iDroid 官方源码基础上叠加 iOS 风格首页、内置鸿蒙空间与导航隔离等定制。本文件记录定制分支的改动，按版本倒序排列。

## v1728 · 鸿蒙空间完整集成版（2026-12-25）

- **导航隔离模块内置 v3.1**：修正前台判定，去掉写死的 `.MainActivity` 限制；只要前台是 AndmiOS 的任意界面（首页 `HomeActivity`、启动过渡 `HarmonyActivity`、鸿蒙显示 `DisplayActivity`），即自动隐藏宿主机状态栏与导航条，退回桌面自动恢复，锁屏保留时钟。首页「安装导航隔离模块」静默安装的就是此版本。
- **鸿蒙空间支持长按电池图标返回首页**：与 iOS `HomeHoldGesture` 一致，在 `DisplayActivity` 注入 `DisplayHomeHoldGesture`，长按鸿蒙状态栏右上角电池图标 1.5 秒即返回 AndmiOS 首页，不吞掉触摸事件，震动 60ms 反馈。
- **手势指南与亮点说明更新**：中英文 `home_gesture_tip`、`home_navbar_desc` 及「亮点功能 / 更新说明」同步写明：进 iOS / 鸿蒙自动隐藏宿主机状态栏与导航条（顶部下滑可唤出）、长按电池图标返回首页、鸿蒙空间全屏手势。
- **去掉启动气泡提示**：移除进入鸿蒙时的「正在进入鸿蒙系统」Toast。

### 此前累积（v1713 – v1727）

- **首页 iOS 风格化**：首页保留鸿蒙 LOGO + 四字名入口，`ic_apple_logo` 保持不变；不出现官方独立任务栏卡片或管理页。
- **完整内置 OpenHarmony 7.0 引擎**：合并官方 `classes2.dex`、12 个 `.so`、`guest_apps`、`rootfs.manifest.json` 与完整官方资源表，重生成 `dev.idroid.panel.R.java`（1797 个资源 ID 全命中）；不合并官方 `MainActivity`。
- **仅下载 rootfs.tar.xz**：云端固件预发布 + `RootfsAsset` 桥接，支持本地镜像安装；默认 1080P（1080×1920 / 480dpi / 90fps）；安装过程显示动态进度、阶段、速度、剩余时间与镜像路径。
- **通知栏品牌化**：常驻通知渠道/标题/正文改为 AndmiOS 鸿蒙空间，蓝色 12 瓣鸿蒙 LOGO 图标，点击回 AndmiOS 首页；guest 退出统一回首页而非官方管理页。
- **隐藏宿主机状态栏**：宿主侧 `FLAG_FULLSCREEN` + `SYSTEM_UI_FLAG` + `WindowInsetsController` 全屏隐藏。
- **启动稳定性修复**：provider 双 authority、合法默认实例配置、前台服务超时改 `startService`、全局 Context 空指针保护、`DisplayActivity` 使用 AppCompat 主题、启动失败自动停止并重启一次。
- **图 2 启动 LOGO**：透明背景蓝色 12 瓣鸿蒙样式 LOGO，去除边框。

### 已知说明

- guest 鸿蒙内部的手势条与状态栏由 OpenHarmony（SceneBoard / ArkUI）绘制，Android Xposed 模块只作用于宿主机；宿主机侧隐藏由 NoNavBar 模块与本包全屏逻辑共同完成。
