# 黑名单轻量复审

生成时间：2026-12-16T12:56:37+08:00 · 模式：light · 本轮 core 请求 18 次（README 走 raw，不耗 core）

> 本清单**不修改白名单**。确认某仓库现在符合要求后，请手动从 `config.json` 的 `admission.blacklist` 移除其 `full_name`，下一轮扫描即会重新纳入。

本轮结果：建议放回 3 · 继续观察 8 · 无技术信号 6 · 失联 1 · 异常 0

## 建议人工确认后放回（3）

技术信号 A/B 且已满足安卓客户端准入。

- **chengxue-official/hongguoA** `[优先复审]` · tier=B · 语言=JavaScript · 最近推送=2026-12-12T14:27:52Z
  - 技术信号：directory
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入
- **owen800q/samsung-hongguo-drama** · tier=A · 语言=JavaScript · 最近推送=2026-12-06T10:57:49Z
  - 技术信号：cenc, 解密
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入
- **xycvip/HongGuoAPI** `[优先复审]` · tier=A · 语言=JavaScript · 最近推送=2026-12-16T03:01:50Z
  - 技术信号：decrypt, 解密
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入

## 技术相关但暂不符合（8）

仍有 CENC / 解密 / 取流信号，但平台或类型规则未通过；后期维护可能转正。

- **frodobots-org/robocap-decryption-sdk** `[优先复审]` · tier=A · 语言=Python · 最近推送=2026-12-01T06:46:00Z
  - 技术信号：cenc, decrypt
  - 描述：Python and Ruby SDKs for RoboCap customer-side decryption: manage RSA key bundles and vaults, import/delete keys, unwrap CENC content   keys, decrypt MP4/CENC m
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **giuem/ichiwa-hongguo** · tier=A · 语言=JavaScript · 最近推送=2026-12-01T16:17:22Z
  - 技术信号：cenc, 解密
  - 描述：一集（Ichiwa）的红果短剧片源插件
  - 未通过原因：命中模块/插件信号「插件」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **lingxiaoyiyu-hub/hongguo-duanju-download** `[优先复审]` · tier=A · 语言=- · 最近推送=2026-12-15T06:48:07Z
  - 技术信号：cenc, decrypt, 解密
  - 描述：GuoHe Short Drama Downloader (果核短剧下载) — Hongguo/Hema/Xifan 1080p MP4 Batch Downloader, ByteVC2 Decrypt & Player | 红果/河马/西饭三源短剧下载器
  - 未通过原因：命中排除词「果核」（非取流/解密方向）；命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **m314dev/m314dl** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-15T13:11:14Z
  - 技术信号：aes-ctr, cdm, cenc, decrypt
  - 描述：Fast command-line HLS and DASH downloader (m3u8, mpd) in one Go binary. CLI tool that decrypts CENC and cbcs in process, no mp4decrypt. Live recording, IPTV lis
  - 未通过原因：命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **margbug01/MyDouyin** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-16T04:50:14Z
  - 技术信号：cenc, moov, 解密
  - 描述：开源原生抖音桌面客户端 & 红果短剧电脑版（macOS / Windows）｜Go + MyGo 非 Electron、免安卓模拟器，支持引力场、原生硬解不写盘、流式解密与弹幕评论 · Native Douyin & Hongguo Short Drama desktop client
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **meimingqi222/openhongguo-web** `[优先复审]` · tier=A · 语言=Vue · 最近推送=2026-12-04T00:43:31Z
  - 技术信号：aes-ctr, cenc, decrypt, 解密
  - 描述：Unofficial web client for Hongguo short dramas (Go + Vue 3, login-free, client-side CENC decryption & HEIC decoding)
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **OOIUa/hongguo-ios** · tier=A · 语言=Swift · 最近推送=2026-12-16T04:25:15Z
  - 技术信号：cenc, 解密
  - 描述：红果短剧 iOS版 · 原生 SwiftUI 客户端 · 支持账号登录、播放历史、收藏、倍速、自动连播、弹幕等，绿色纯净版，去除无用模块，极简安装包
  - 未通过原因：命中模块/插件信号「模块」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **Zhaokangbo/hongguo-rust** `[优先复审]` · tier=A · 语言=Rust · 最近推送=2026-12-06T12:22:24Z
  - 技术信号：cenc, moov, saio, saiz, 解密
  - 描述：红果短剧 Windows 电脑版开源客户端 (Hongguo Short Drama Desktop Player) — Rust + Tauri 2 + libmpv 原生构建，免模拟器，支持 1080P、原站弹幕、扫码登录双向同步、WebDAV/NAS 与本地影院
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察

## 无技术信号（6）

README 与描述均无 A/B 级技术信号，维持黑名单。

- **524176178-debug/hongguo-ios** · tier=C · 语言=JavaScript · 最近推送=2026-12-01T07:09:06Z
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：无 A/B 级技术信号，维持黑名单
- **7tnv8n8nb7-beep/moviepilot-hongguoscraper** · tier=C · 语言=Python · 最近推送=2026-12-01T13:22:27Z
  - 描述：MoviePilot V2 插件：红果短剧刮削器，搜索选剧后生成 NFO 与海报
  - 未通过原因：命中模块/插件信号「插件」
  - 建议：无 A/B 级技术信号，维持黑名单
- **Jerryx333/hongguo-oss** `[优先复审]` · tier=C · 语言=Swift · 最近推送=2026-12-10T09:00:39Z
  - 描述：红果短剧非官方开源客户端（iOS，安卓规划中），GPL-3.0，基于 OOIUa/hongguo-ios 独立维护
  - 建议：无 A/B 级技术信号，维持黑名单
- **KEJIYUNB/hongguo** · tier=C · 语言=Kotlin · 最近推送=2026-12-08T17:00:04Z
  - 描述：红果免费短剧模块
  - 未通过原因：命中模块/插件信号「模块」
  - 建议：无 A/B 级技术信号，维持黑名单
- **liidolidol/fanqie-hongguo-adblock** · tier=C · 语言=- · 最近推送=2026-12-13T08:32:48Z
  - 未通过原因：命中模块/插件信号「adblock」
  - 建议：无 A/B 级技术信号，维持黑名单
- **my-name-is-alan/idj-plugins** · tier=C · 语言=HTML · 最近推送=2026-12-15T13:46:49Z
  - 描述：i短剧 idj1 插件订阅源
  - 未通过原因：命中模块/插件信号「插件」
  - 建议：无 A/B 级技术信号，维持黑名单

## 已失联（1）

仓库 404 / 私有化 / 被限制，下一轮仍会重试。

- **smgcd/qiyuan-reader** `[优先复审]` · tier=- · 语言=- · 最近推送=-

## 复审异常（0）

请求失败，下一轮重试。

_无_
