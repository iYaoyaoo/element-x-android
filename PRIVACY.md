# IM-CtPro 隐私与反馈说明

IM-CtPro 是基于 Element X Android 的自用定制客户端，仅为自建 Matrix 服务器（`<your-im-domain>`）的用户使用；不上架应用商店，不面向公众分发。

## 1. 共享分析数据

**本客户端未接入任何第三方统计或崩溃上报服务。** 构建时 `AnalyticsConfig.Disabled` 固定生效，不打包 PostHog / Sentry，设置页的「共享分析数据」开关恒为关闭且不生效；不会向 Element 或任何其他第三方发送使用数据。

## 2. 报告问题

在「设置 → 报告问题」提交的内容，**只会通过 HTTPS 上传到自建服务器的反馈收集服务**：

```
https://<登录的 homeserver 域名>:8443/feedback/api/submit
```

- 上报地址由客户端按当前登录会话的域名动态推导，不经过 Element 的 `rageshakes.element.io`，也不会上传到 matrix.org。
- 提交内容包括：问题描述、应用版本、设备型号与系统版本、账号/设备标识（如有）、以及可选的日志附件、截图、通知规则（是否附带由你在页面上的开关决定）。
- 上传的文件保存在自建服务器 `/opt/im/data/feedback/reports/`，由服务器管理员本人查看；默认最多保留 30 天或 100 份（先到为准），超期自动清理。
- 「GitHub issue」字段可填一个关联 issue 编号（可选），链接指向本仓库的 issues。

## 3. 日志里有什么

- 开启「允许日志」时，日志可能包含消息内容、房间名、联系人等隐私信息；关闭后不包含消息正文。
- 开启「发送通知设置」时会附带通知规则（可能包含显示名称或通知关键词）。
- 所有日志只保存在你的设备与自建服务器上。

## 4. 账户与消息数据

聊天数据由你连接的自建 Matrix homeserver 处理与存储，本客户端本身不运营任何云端服务，也不收集、上传你的消息或通讯录。

## 5. 问题追踪与联系

- 仓库与问题跟踪：<https://github.com/iYaoyaoo/element-x-android/issues>
- 自建反馈服务说明页：`https://<your-im-domain>:8443/feedback/`
- 也可以通过 Matrix 直接联系服务器管理员。
