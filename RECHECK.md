# 黑名单轻量复审

生成时间：2026-12-10T09:17:30+08:00 · 模式：light · 本轮 core 请求 18 次（README 走 raw，不耗 core）

> 本清单**不修改白名单**。确认某仓库现在符合要求后，请手动从 `config.json` 的 `admission.blacklist` 移除其 `full_name`，下一轮扫描即会重新纳入。

本轮结果：建议放回 1 · 继续观察 9 · 无技术信号 7 · 失联 1 · 异常 0

## 建议人工确认后放回（1）

技术信号 A/B 且已满足安卓客户端准入。

- **chengxue-official/hongguoA** `[优先复审]` · tier=B · 语言=JavaScript · 最近推送=2026-12-05T11:01:55Z
  - 技术信号：directory
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入

## 技术相关但暂不符合（9）

仍有 CENC / 解密 / 取流信号，但平台或类型规则未通过；后期维护可能转正。

- **frodobots-org/robocap-decryption-sdk** `[优先复审]` · tier=A · 语言=Python · 最近推送=2026-12-01T06:46:00Z
  - 技术信号：cenc, decrypt
  - 描述：Python and Ruby SDKs for RoboCap customer-side decryption: manage RSA key bundles and vaults, import/delete keys, unwrap CENC content   keys, decrypt MP4/CENC m
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **lingxiaoyiyu-hub/hongguo-duanju-download** `[优先复审]` · tier=A · 语言=- · 最近推送=2026-12-09T16:43:12Z
  - 技术信号：cenc, decrypt, 解密
  - 描述：GuoHe Short Drama Downloader (果核短剧下载) — Hongguo/Hema/Xifan 1080p MP4 Batch Downloader, ByteVC2 Decrypt & Player | 红果/河马/西饭三源短剧下载器
  - 未通过原因：命中排除词「果核」（非取流/解密方向）；命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **m314dev/m314dl** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-09T21:20:20Z
  - 技术信号：aes-ctr, cdm, cenc, decrypt, saio, saiz, senc, widevine
  - 描述：Fast HLS and DASH (m3u8, mpd) downloader in one Go binary. Decrypts CENC and cbcs in process, no mp4decrypt. Live recording, IPTV lists, subtitles, resume, rest
  - 未通过原因：命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **margbug01/MyDouyin** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-09T17:46:07Z
  - 技术信号：cenc, moov, 解密
  - 描述：开源原生抖音桌面客户端 & 红果短剧电脑版（macOS / Windows）｜Go + MyGo 非 Electron、免安卓模拟器，支持引力场、原生硬解不写盘、流式解密与弹幕评论 · Native Douyin & Hongguo Short Drama desktop client
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **meimingqi222/openhongguo-web** `[优先复审]` · tier=A · 语言=Vue · 最近推送=2026-12-04T00:43:31Z
  - 技术信号：aes-ctr, cenc, decrypt, 解密
  - 描述：Unofficial web client for Hongguo short dramas (Go + Vue 3, login-free, client-side CENC decryption & HEIC decoding)
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **xiuyiwang96-collab/hongguo-manju-dns** · tier=A · 语言=Python · 最近推送=2026-12-04T13:24:07Z
  - 技术信号：解密
  - 描述：实验性 iOS 定向 DNS 配置：尝试减少红果漫剧广告打断。无需额外 App 或根证书；有限实测，不保证全版本有效。
  - 未通过原因：命中非客户端工具信号「dns」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **xiuyiwang96-collab/hongguo-short-drama-dns** · tier=A · 语言=Python · 最近推送=2026-12-04T13:24:15Z
  - 技术信号：解密
  - 描述：红果短剧广告过滤 · iPhone DNS实验候选；未完成真机验证，征集安装与效果反馈；奖励广告/积分任务可能失效。
  - 未通过原因：命中非客户端工具信号「dns」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **xuliang2024/minitv** · tier=B · 语言=Python · 最近推送=2026-11-28T07:41:51Z
  - 技术信号：dash
  - 描述：开源的竖屏微短剧分发平台：短剧系统 / 短剧分销 / 短剧源码全开放，面向短剧出海。Open-source vertical micro-drama distribution platform (drama CMS + H5 + App). 同时提供短剧出海全链路服务：收款通道 / 短剧制作 / 系统定制 / 广告投放
  - 未通过原因：命中非客户端工具信号「出海」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **Zhaokangbo/hongguo-rust** `[优先复审]` · tier=A · 语言=Rust · 最近推送=2026-12-06T12:22:24Z
  - 技术信号：cenc, moov, saio, saiz, 解密
  - 描述：红果短剧 Windows 电脑版开源客户端 (Hongguo Short Drama Desktop Player) — Rust + Tauri 2 + libmpv 原生构建，免模拟器，支持 1080P、原站弹幕、扫码登录双向同步、WebDAV/NAS 与本地影院
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察

## 无技术信号（7）

README 与描述均无 A/B 级技术信号，维持黑名单。

- **gm3087/sf-151-dydj-prod** · tier=C · 语言=- · 最近推送=2026-12-05T08:10:55Z
  - 描述：SF-151 抖阴短剧 GitHub 兜底域名
  - 未通过原因：命中非客户端工具信号「域名」
  - 建议：无 A/B 级技术信号，维持黑名单
- **Jerryx333/hongguo-oss** `[优先复审]` · tier=C · 语言=Swift · 最近推送=2026-12-03T17:00:41Z
  - 描述：红果短剧非官方开源客户端（iOS，安卓规划中），GPL-3.0，基于 OOIUa/hongguo-ios 独立维护
  - 建议：无 A/B 级技术信号，维持黑名单
- **LOVECHEN/hongguo-mirror** · tier=C · 语言=Kotlin · 最近推送=2026-12-01T08:02:03Z
  - 描述：红果短剧项目自动镜像:源码快照 + Release 二进制,GitHub Actions 每6h同步,自带 keepalive 保活
  - 未通过原因：命中非客户端工具信号「镜像」
  - 建议：无 A/B 级技术信号，维持黑名单
- **phu7472-dot/Hongguodown-Loader-** · tier=C · 语言=Kotlin · 最近推送=2026-12-01T08:10:51Z
  - 未通过原因：命中非客户端工具信号「loader」
  - 建议：无 A/B 级技术信号，维持黑名单
- **seyhagit/hongguo-downloader-updates** · tier=C · 语言=- · 最近推送=2026-12-07T04:22:28Z
  - 描述：Public update patches for Soko Dwon (Hongguo Downloader)
  - 未通过原因：命中非客户端工具信号「downloader」
  - 建议：无 A/B 级技术信号，维持黑名单
- **wp995638a/hongguo-monitor** · tier=C · 语言=Python · 最近推送=2026-12-09T03:55:45Z
  - 描述：红果短剧每日数据监控平台，支持500+部短剧追踪、历史趋势分析和Excel导出。
  - 未通过原因：命中非客户端工具信号「监控」
  - 建议：无 A/B 级技术信号，维持黑名单
- **xycvip/HongGuoAPI** `[优先复审]` · tier=C · 语言=- · 最近推送=2026-12-09T09:48:36Z
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：无 A/B 级技术信号，维持黑名单

## 已失联（1）

仓库 404 / 私有化 / 被限制，下一轮仍会重试。

- **smgcd/qiyuan-reader** `[优先复审]` · tier=- · 语言=- · 最近推送=-

## 复审异常（0）

请求失败，下一轮重试。

_无_
