# IM-CtPro（Element X Android 自托管定制版）

基于 [element-hq/element-x-android](https://github.com/element-hq/element-x-android) 的定制 fork，
应用名为 **IM-CtPro**，为自托管 Matrix 服务 **`<your-im-domain>`**（Continuwuity）定制，仅面向该服务器的用户。

当前版本：**v1.0.9**（`versionName = 1.0.9`，`versionCode` 基值 `21_000_009`，arm64 APK 实际 `210_000_092`）。

## 本 fork 相对上游的改动

| # | 改动 | 位置 | 目的 |
|---|---|---|---|
| 1 | 应用名 **IM-CtPro** | `plugins/src/main/kotlin/config/BuildTimeConfig.kt`（`APPLICATION_NAME`） | 桌面标签、最近任务、通知与「关于」页显示 IM-CtPro |
| 2 | **自有版本号**（脱钩上游 CalVer） | `plugins/src/main/kotlin/Versions.kt` | `VERSION_NAME` 主.次.修订人工递增；`VERSION_CODE` 从 `21_000_000` 起每次发版 +1（APK 实际 = 基值 × 10 + ABI 码，arm64=2）；保证单调递增可覆盖安装 |
| 3 | **内置 UnifiedPush 分发器** | `libraries/pushproviders/unifiedpush/`（`InternalPushService` / `KeepInternalDistributor` / `PushCursor` / `PushFallbackJobService` / `UnifiedPushConfig` / `UnifiedPushDistributorProvider`） | App 自带推送引擎：前景 WS 直连自托管 ntfy（8443）+ 5s 长轮询回退 + 15min JobScheduler 兜底，消息 id 游标去重；不依赖 Google/厂商/第三方 |
| 4 | 前台服务适配 Android 15+ | `AndroidManifest.xml` / `InternalPushService.kt` | API 34+ 用 `remoteMessaging` 前台类型（`FOREGROUND_SERVICE_REMOTE_MESSAGING`，无 `dataSync` 的 6h/24h 配额），API 29–33 保留 `dataSync`；`onTimeout→stopSelf`、`startForeground` 异常兜底，避免「屡次停止运行」 |
| 5 | 移除 Firebase / sygnal 路线 | `BuildTimeConfig.kt`（`PUSH_CONFIG_INCLUDE_FIREBASE=false`）、`FirebaseConfig.kt` | UnifiedPush 是唯一推送路径，用户零配置 |
| 6 | 消息通知 / 来电修复 | `NotificationChannels.kt` / `DefaultNotifiableEventResolver.kt` / `CallNotificationEventResolver.kt` / `RingingCallNotificationCreator.kt` | 消息统一 `noisy=true`（HIGH 响铃+弹窗）；来电判定去 3s 门，无全屏权限时 CallStyle 降级为高优先级长铃通知 |
| 7 | 签名 keystore | `app/signature/debug.keystore` | release 构建直接可安装（签名固定，同签名覆盖升级保留登录态） |
| 8 | **单 APK 构建** | `app/build.gradle.kts`（ABI splits 仅 `arm64-v8a`，不产 universal/x86/32 位包）+ `.github/workflows/im-build.yml` | 每次构建只产出一个 `app-gplay-arm64-v8a-release.apk`，省构建与上传时间 |
| 9 | 构建与发布管线 | `.github/workflows/im-build.yml` | 手动触发 + 每周合并上游 develop + 自动构建并发布为 **预发布（prerelease）** Release；上游其余 workflow 已禁用 |
| 10 | **反馈/隐私指向自建 + 关闭第三方统计** | `DefaultBugReporterUrlProvider.kt`（默认上报地址按登录域名动态推导 `https://<domain>:8443/feedback/api/submit`）、`BuildTimeConfig.kt`（`URL_POLICY` → 本仓库 `PRIVACY.md`；关于页/官网/隐私政策/使用政策/版权链接也全部指向本仓库）、`appconfig/build.gradle.kts` 与 `features/preferences/impl/build.gradle.kts` 的 element.io 兜底不再生效、`ModulesConfig.kt`（`AnalyticsConfig.Disabled`，不打包 PostHog/Sentry；「分析」设置入口随 provider 为空而隐藏）、`DefaultBugReporter.kt`（issue 链接指向本仓库） | 「报告问题」只上传到自建 feedback 服务；关于页链接与 `PRIVACY.md` 指向自己；不向 Element 或第三方发送数据 |
| 11 | **后台推送可靠性加固（build-32）** | `InternalPushService.kt`（服务存活期持 `PARTIAL_WAKE_LOCK`；`ConnectivityManager.NetworkCallback` 网络恢复立即重连；轮询模式下重复 REGISTER 不再重置回 WS；`healthy` 状态）、`KeepInternalDistributor.kt`（请求忽略电池优化 / Doze 白名单，前台时弹系统确认框，6h 节流；调度看门狗）、`PushFallbackJobService.kt`（`schedule` 去重，`runOnce(context)` 抽出共用）、新增 `PushWatchdog.kt`（AlarmManager `setAndAllowWhileIdle` 每 5 分钟看门狗：不健康时直接补拉 ntfy 缓存并尝试重启服务）、`AndroidManifest.xml`（`WAKE_LOCK`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 权限，注册 `PushWatchdogReceiver`） | 解决息屏/后台一段时间后「服务端连接还在、手机却收不到通知，回前台才补到」：CPU 不睡、网络不挂起、断网快速重连、极端情况看门狗兜底 |
| 12 | **应用内更新（build-33）** | `features/preferences/impl/.../update/AppUpdateManager.kt`、`update/AppUpdateUi.kt`、`about/AboutView.kt`/`AboutPresenter.kt`/`AboutState.kt`、`app/.../MainActivity.kt`、`app/AndroidManifest.xml`（`REQUEST_INSTALL_PACKAGES`）、`res/xml/file_providers.xml`（`update` 路径） | 启动后自动检查更新（6h 节流）+ 「设置 → 关于 → 检查更新」入口；HTTPS 从自建服务器 `https://<domain>:8443/update/` 下载（Range 断点续传 + SHA-256 校验 + FileProvider 安装），不走 GitHub |
| 13 | **通知误取消修复（build-34）** | `libraries/push/impl/.../notifications/DefaultNotificationDrawerManager.kt`：`appNavigationState` 收集器只在 `isInForeground` 时调用 `onAppNavigationStateChange()` | 修复「在房间内按 Home 退后台后 ~0.8s 内来消息，通知弹出约 200ms 被自己取消」：退后台 700ms 后 ProcessLifecycleOwner 发 ON_STOP 使 `isInForeground=false`，原代码仍按 `navigationState=Room` 调 `clearMessagesForRoom()` 把刚弹的通知清掉。build-34 起退后台不再触发房间级清除（回前台时仍会清当前房间通知） |
| 14 | **后台不标已读、通知不被清（build-35）** | `features/messages/impl/.../timeline/TimelinePresenter.kt`（注入 `AppForegroundStateService`，后台时 `OnScrollFinished` 不发已读回执）、`libraries/push/impl/.../notifications/DefaultNotificationDrawerManager.kt`（`clearReadRoomsNotifications` 仅前台生效） | 修复「聊天界面按 Home 后 1 秒内来消息 → 时间线自动滚动触发已读回执 → 未读归零 → 刚弹出的通知 0.2 秒后被 clearReadRoomsNotifications 取消」；复现证据：三星应用日志 12:18:32.703 `mark_as_read room=!TUq…`，32.744 发布通知，32.953 通知被取消 |
| 15 | **OAuth 客户端注册元数据修复（build-36）** | `libraries/matrix/api/build.gradle.kts`（`CLIENT_URI` / `LOGO_URI` / `TOS_URI` / `POLICY_URI` 固定为 `https://element.io[...]`，不再跟随 `BuildTimeConfig.URL_*` 的 GitHub 链接） | 修复「卸载重装后登录报 `client registration failed: ... invalid_client_metadata: All metadata URIs must be subdomains of the client URI.`」：continuwuity 要求 OAuth 动态客户端注册的 logo/policy/tos 域名是 `client_uri` 域名的子域，且 native 回调 scheme `io.element.android` 必须以域名反向 `io.element` 开头；build-31 把 `URL_WEBSITE` 改成 GitHub 后 client_uri=github.com、logo_uri=element.io 不自洽。关于页链接不受影响（仍走 `features/preferences` 的 GitHub 链接） |
| 16 | **品牌应用图标（build-37）** | `appicon/element/src/main/`（`ic_launcher*` 各密度 `webp`、`ic_launcher-playstore.png`）与 `appicon/element/src/{debug,nightly,release}/res/drawable/ic_launcher_background.xml`（`#0B1733`） | 主方案 C3：M 形对话气泡 + 锁孔负空间；深墨蓝满底 + 电光蓝紫渐变 + 青色点缀；自适应前景 / 单色主题图标 / 传统圆角与圆形图标全密度替换（CL-107） |
| 17 | **会话验证 outgoing 队列延迟修复（build-38）** | `libraries/matrix/impl/.../verification/RustSessionVerificationService.kt`（SAS 开始/等待对端确认期间每 1.5s 触发一次同步刷新，强制 SDK 立即 flush 待发 E2EE 队列；终态/取消/重置停止）、`libraries/matrix/impl/.../RustMatrixClient.kt`（注入 `syncService.stopSync()`→`startSync()` 刷新回调） | 修复 Matrix Rust SDK 的 `room-list` 滑动同步处理验证事件后不立即 flush outgoing E2EE 队列、导致 `m.key.verification.key` / `done` / 跨签名上传最多等 `encryption` 连接 30s 长轮询超时才发出的问题（CL-108） |

上游的其余功能（音视频、加密、UI 等）未改动。

## 下载安装

- 在 **Releases** 页下载唯一附件 **`app-gplay-arm64-v8a-release.apk`**（arm64-v8a，Android 7.0+ / minSdk 24）。
- 安装后登录：**「使用其他服务器」→ `<your-im-domain>`**。
- 同签名覆盖安装即可升级，登录态与本地数据保留；每次构建均为预发布（prerelease），版本号见 Release 说明与 App「设置 → 关于」。

## 反馈与隐私

- 「设置 → 帮助与关于 → 报告问题」提交的描述、设备信息与可选日志/截图只上传到自建服务器：地址按当前登录会话域名动态推导为 `https://<登录域名>:8443/feedback/api/submit`（`feedback` 容器，rageshake 兼容），保存在服务器 `/opt/im/data/feedback/reports/`（默认保留 30 天 / 最多 100 份），不经过 Element 的 rageshake 服务。
- 「设置 → 分析」里的「此处」链接指向本仓库 [`PRIVACY.md`](PRIVACY.md)（隐私与反馈说明）；自建页 `https://<登录域名>:8443/feedback/` 亦可直接访问。
- 本 fork 关闭了所有第三方统计/崩溃上报（`AnalyticsConfig.Disabled`，不打包 PostHog/Sentry），开关恒为关闭，无数据外发。
- 详见 [`PRIVACY.md`](PRIVACY.md)。

## 推送如何工作（通知设置 → 分发器 → 「内置推送（自托管）」）

```
手机 App（内置前台服务，WS 常驻 :8443） ←→ 自托管 ntfy ←→ 自托管 homeserver
```

- 收到消息后由 App 内部按 UnifiedPush 协议处理，通知链路与官方一致。
- 国产系统请给 App 三件套：自启动 + 省电无限制 + 锁定任务卡；通知栏常驻「推送已连接」条目即引擎状态。
- 服务器侧只需 **ntfy + pushgw**（推送端点与 LiveKit 信令都走 8443，443 未备案会被 RST）；sygnal / mihomo / FCM 已下线，不再使用。
- 兜底：WS 被系统杀掉时，5s 长轮询、15 分钟 JobScheduler 与 5 分钟 AlarmManager 看门狗会用同一消息 id 游标补拉。
- 首次启动会弹一次系统「忽略电池优化」确认框，点允许后应用进入 Doze 白名单，息屏后 WS 与心跳不再被挂起（build-32）。

## 应用内更新（build-33 起）

- **服务端分发**：`https://<domain>:8443/update/`
  - `latest.json`：`{versionName, versionCode, build, apkUrl, sha256, sizeBytes, publishedAt, notes}`
  - `app-release.apk`：当前最新安装包（上一版保留为 `app-release.prev.apk`）
  - Caddy 8443 静态提供（HTTP/2 + Range/ETag）；`/update/upload` 反代到 `updater` 容器（`deploy/updater/updater.py`）。
- **服务器自动拉取（build-33 起）**：`updater` 容器后台线程每 90 秒轮询 GitHub Releases（`releases?per_page=10`，取最新 `build-N` 预发布），发现比当前更新的 build 就下载 `app-gplay-arm64-v8a-release.apk`，用 Release 说明里的 `版本**：x.y.z（versionCode N）` 解析版本、用 GitHub API 给出的 asset `digest`（sha256）校验完整性，然后原子替换 `app-release.apk` 并写 `latest.json`（手动 `PUT /update/upload` 接口保留备用，需 `UPDATE_UPLOAD_TOKEN` 或具仓库 `contents:write` 的 GitHub token）。
  - 原因：GitHub Actions runner → 腾讯云 8443 实测仅 ~35 KB/s（119 MB 要 1 小时），CI 直接上传不可行；服务器直连 GitHub asset 也只有 ~16 KB/s，故下载走 `GH_MIRRORS`（默认 `https://gh-proxy.com/`，实测 ~170 KB/s，约 12 分钟）并在完成后做 SHA-256 校验。
- **客户端**：
  - 启动后自动检查（`AppUpdateHost`，6 小时节流），发现 `versionCode` 更大 → 弹「发现新版本」对话框（显示版本/大小/更新说明）→「立即更新」。
  - 下载：OkHttp HTTPS GET `/update/app-release.apk`，写 `.part` 文件支持 `Range` 断点续传，进度实时显示；完成后用 `latest.json` 的 `sha256` 校验，再经现有 `FileProvider`（`${applicationId}.fileprovider`，`external-files-path` = `Download/`）调起系统安装（首次需在系统弹窗允许「安装未知应用」）。
  - 「设置 → 关于」新增「检查更新」入口：显示当前版本与状态（已是最新 / 发现新版本 / 下载中 xx% / 已下载可安装 / 失败重试），点击按状态执行对应动作。
  - 服务器地址由内置推送保存的 endpoint 推导（`https://<domain>:8443/update/...`），源码不写死域名；**下载不走 GitHub**。

## 版本规则

- `VERSION_NAME`：主.次.修订（语义化），按开发进度人工递增；当前 **1.0.9**。
- `VERSION_CODE`：`Versions.kt` 中的基值，从 `21_000_000` 起，每次发版 +1（当前 `21_000_009`）；APK 实际 versionCode = 基值 × 10 + ABI 码（arm64-v8a = 2，当前 `210_000_092`）。新版本号必须大于旧版才能覆盖安装。

## 构建

- 自动：GitHub Actions `im-build.yml`，`workflow_dispatch` 触发即构建，只打 arm64-v8a，发布预发布 Release（tag `build-N`，附件 `app-gplay-arm64-v8a-release.apk`）。
- 本地：`./gradlew assembleGplayRelease`（需 JDK 21），产物 `app/build/outputs/apk/gplay/release/app-gplay-arm64-v8a-release.apk`。

## 跟随上游

`im-build.yml` 的定时任务会合并 `element-hq/element-x-android` 的 develop；与 fork 改动冲突时以本仓库为准（上游的 sync 类 workflow 已禁用，不会覆盖）。`Versions.kt`、`BuildTimeConfig.kt`、`app/build.gradle.kts` 已被本 fork 修改，上游若改动这些文件，周一自动合并可能冲突，需手工处理。

## 许可

同上游：[AGPL-3.0-only OR LicenseRef-Element-Commercial](https://github.com/element-hq/element-x-android?tab=readme-ov-file#license)。
感谢 [Element](https://element.io/) 团队与 Matrix 生态的所有贡献者。
