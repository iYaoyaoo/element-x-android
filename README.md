# Element X Android（自托管定制版）

基于 [element-hq/element-x-android](https://github.com/element-hq/element-x-android) 的定制 fork，
为自托管 Matrix 中继 **`<your-im-domain>`**（Continuwuity 26.11.1）定制，仅面向该服务器的用户。

## 本 fork 相对上游的改动

| # | 改动 | 位置 | 目的 |
|---|---|---|---|
| 1 | 推送网关指向自建（原硬编码 matrix.org） | `libraries/pushproviders/firebase/FirebaseConfig.kt` | FCM 备用路线走自建 sygnal |
| 2 | **内置 UnifiedPush 分发器** | `libraries/pushproviders/unifiedpush/`（`InternalPushService` / `KeepInternalDistributor`） | App 自带推送引擎：前台 WS 直连自托管 ntfy，不依赖 Google/厂商/第三方，一个 App 覆盖所有安卓品牌 |
| 3 | 移除 Firebase 推送提供者 | `plugins/src/main/kotlin/config/BuildTimeConfig.kt`（`PUSH_CONFIG_INCLUDE_FIREBASE=false`） | UnifiedPush 成为唯一推送路径，用户零配置 |
| 4 | 签名 keystore | `app/signature/debug.keystore` | release 构建直接可安装（签名固定，可覆盖升级） |
| 5 | 构建与发布管线 | `.github/workflows/im-build.yml` | 手动触发 + 每周合并上游 develop + 自动构建 `assembleGplayRelease` 并发布到 Releases；上游自带的其余 workflow 已全部禁用（依赖上游私有密钥必失败，且 sync 类会覆盖本仓库修改） |

上游的其余功能（音视频、加密、UI 等）未改动，跟随上游版本号。

## 下载安装

在 **Releases** 页下载 APK（推荐 `app-gplay-arm64-v8a-release.apk`，其他机型选 `universal`）。

安装后登录：**「使用其他服务器」→ `<your-im-domain>`**。

## 推送如何工作（见通知设置 → 分发器 → 「内置推送（自托管）」）

```
手机 App（内置前台服务，WS 常驻） ←→ 自托管 ntfy ←→ 自托管 homeserver
```

- 收到消息后由 App 内部按 UnifiedPush 协议处理，通知链路与官方一致
- 国产系统请给 App 三件套：自启动 + 省电无限制 + 锁定任务卡；通知栏的常驻「推送连接保持中」条目即引擎状态
- 服务器侧配套：ntfy + pushgw（推送网关）、sygnal + mihomo（FCM 备用）——见自托管部署仓库，不在本仓库

## 构建

- 自动：GitHub Actions（`im-build.yml`）触发即构建并发布 Releases
- 本地：与上游相同 `./gradlew assembleGplayRelease`（需 JDK 21）

## 跟随上游

`im-build.yml` 的定时任务会合并 `element-hq/element-x-android` 的 develop；
与 fork 改动冲突时以本仓库为准（上游的 sync 类 workflow 已禁用，不会覆盖）。

## 许可

同上游：[AGPL-3.0-only OR LicenseRef-Element-Commercial](https://github.com/element-hq/element-x-android?tab=readme-ov-file#license)。
感谢 [Element](https://element.io/) 团队与 Matrix 生态的所有贡献者。
