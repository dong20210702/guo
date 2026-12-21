# 黑名单轻量复审

生成时间：2026-12-22T04:03:31+08:00 · 模式：light · 本轮 core 请求 18 次（README 走 raw，不耗 core）

> 本清单**不修改白名单**。确认某仓库现在符合要求后，请手动从 `config.json` 的 `admission.blacklist` 移除其 `full_name`，下一轮扫描即会重新纳入。

本轮结果：建议放回 2 · 继续观察 8 · 无技术信号 7 · 失联 1 · 异常 0

## 建议人工确认后放回（2）

技术信号 A/B 且已满足安卓客户端准入。

- **chengxue-official/hongguoA** `[优先复审]` · tier=B · 语言=JavaScript · 最近推送=2026-12-20T06:56:32Z
  - 技术信号：directory
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入
- **xycvip/HongGuoAPI** `[优先复审]` · tier=A · 语言=JavaScript · 最近推送=2026-12-21T17:29:07Z
  - 技术信号：decrypt, 解密
  - 建议：建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入

## 技术相关但暂不符合（8）

仍有 CENC / 解密 / 取流信号，但平台或类型规则未通过；后期维护可能转正。

- **alanbulan/hongguo-shadowrocket** · tier=A · 语言=- · 最近推送=2026-11-29T05:51:27Z
  - 技术信号：解密
  - 描述：红果短剧去广告 Shadowrocket 模块（合并版）：广告接口 + 素材 + 视频本体三层拦截，无需 HTTPS 解密
  - 未通过原因：命中排除词「shadowrocket」（非取流/解密方向）；命中模块/插件信号「模块」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **dddmiku/hongguo-desktop** · tier=A · 语言=Python · 最近推送=2026-12-19T15:14:13Z
  - 技术信号：解密
  - 描述：独立源码架构的红果桌面播放器 · Electron / React / TypeScript
  - 未通过原因：命中桌面版信号「桌面」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **frodobots-org/robocap-decryption-sdk** `[优先复审]` · tier=A · 语言=Python · 最近推送=2026-12-01T06:46:00Z
  - 技术信号：cenc, decrypt
  - 描述：Python and Ruby SDKs for RoboCap customer-side decryption: manage RSA key bundles and vaults, import/delete keys, unwrap CENC content   keys, decrypt MP4/CENC m
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **lingxiaoyiyu-hub/hongguo-duanju-download** `[优先复审]` · tier=A · 语言=- · 最近推送=2026-12-15T06:48:07Z
  - 技术信号：cenc, decrypt, 解密
  - 描述：GuoHe Short Drama Downloader (果核短剧下载) — Hongguo/Hema/Xifan 1080p MP4 Batch Downloader, ByteVC2 Decrypt & Player | 红果/河马/西饭三源短剧下载器
  - 未通过原因：命中排除词「果核」（非取流/解密方向）；命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **m314dev/m314dl** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-19T17:46:40Z
  - 技术信号：aes-ctr, cdm, cenc, decrypt
  - 描述：Fast command-line HLS and DASH downloader (m3u8, mpd) in one Go binary. CLI tool that decrypts CENC and cbcs in process, no mp4decrypt. Live recording, IPTV lis
  - 未通过原因：命中非客户端工具信号「downloader」
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **margbug01/MyDouyin** `[优先复审]` · tier=A · 语言=Go · 最近推送=2026-12-21T18:04:06Z
  - 技术信号：cenc, moov, 解密
  - 描述：开源原生抖音桌面客户端 & 红果短剧电脑版（macOS / Windows）｜Go + MyGo 非 Electron、免安卓模拟器，支持引力场、原生硬解不写盘、流式解密与弹幕评论 · Native Douyin & Hongguo Short Drama desktop client
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **meimingqi222/openhongguo-web** `[优先复审]` · tier=A · 语言=Vue · 最近推送=2026-12-04T00:43:31Z
  - 技术信号：aes-ctr, cenc, decrypt, 解密
  - 描述：Unofficial web client for Hongguo short dramas (Go + Vue 3, login-free, client-side CENC decryption & HEIC decoding)
  - 未通过原因：名称/描述/README 均未命中安卓客户端信号
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察
- **Zhaokangbo/hongguo-rust** `[优先复审]` · tier=A · 语言=Rust · 最近推送=2026-12-06T12:22:24Z
  - 技术信号：cenc, moov, saio, saiz, 解密
  - 描述：红果短剧 Windows 电脑版开源客户端 (Hongguo Short Drama Desktop Player) — Rust + Tauri 2 + libmpv 原生构建，免模拟器，支持 1080P、原站弹幕、扫码登录双向同步、WebDAV/NAS 与本地影院
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：仍有技术信号，但当前未满足准入规则，继续观察

## 无技术信号（7）

README 与描述均无 A/B 级技术信号，维持黑名单。

- **5hux1n/hongguofn** · tier=C · 语言=- · 最近推送=2026-11-29T18:50:29Z
  - 描述：红果短剧 iOS 越狱插件安装包与使用说明
  - 未通过原因：命中排除词「越狱」（非取流/解密方向）；命中模块/插件信号「插件」
  - 建议：无 A/B 级技术信号，维持黑名单
- **it00021hot/hongguo-desktop** · tier=C · 语言=Rust · 最近推送=2026-12-21T11:27:36Z
  - 未通过原因：命中桌面版信号「desktop」（描述中无安卓版本）
  - 建议：无 A/B 级技术信号，维持黑名单
- **Jerryx333/hongguo-oss** `[优先复审]` · tier=C · 语言=Swift · 最近推送=2026-12-10T09:00:39Z
  - 描述：红果短剧非官方开源客户端（iOS，安卓规划中），GPL-3.0，基于 OOIUa/hongguo-ios 独立维护
  - 建议：无 A/B 级技术信号，维持黑名单
- **kennynokoo/hongguo-tv-releases** · tier=C · 语言=- · 最近推送=2026-12-19T03:01:14Z
  - 描述：紅果 Hongguo Windows 桌面/ Android版
  - 建议：无 A/B 级技术信号，维持黑名单
- **kiroswu/hongguo-shortdramabox** · tier=C · 语言=TypeScript · 最近推送=2026-12-21T06:38:50Z
  - 描述：短剧电脑版，聚合红果/喜番/河马/火龙等，非官方，极致小巧、非模拟器、免安装、免登录、无广告、跨平台（支持Windows、MacOS和Linux，兼容x86和ARM）、跨设备。免费使用！QQ群211651420
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：无 A/B 级技术信号，维持黑名单
- **yuchen0x1/HongGuo-PC** · tier=C · 语言=JavaScript · 最近推送=2026-12-21T13:58:43Z
  - 描述：红果短剧 Windows 桌面客户端，支持搜索、播放、追剧、下载管理、断点续看和本地剧库。
  - 未通过原因：命中桌面版信号「windows」（描述中无安卓版本）
  - 建议：无 A/B 级技术信号，维持黑名单
- **yz418748196/hongguo-landscape-lite** · tier=C · 语言=- · 最近推送=2026-11-29T12:42:52Z
  - 描述：红果短剧 Google Play 版 7.3.1.32 的平板横屏轻量模块，基于 KEJIYUNB/hongguo 1.0.1。
  - 未通过原因：命中排除词「轻量模块」（非取流/解密方向）；命中模块/插件信号「模块」
  - 建议：无 A/B 级技术信号，维持黑名单

## 已失联（1）

仓库 404 / 私有化 / 被限制，下一轮仍会重试。

- **smgcd/qiyuan-reader** `[优先复审]` · tier=- · 语言=- · 最近推送=-

## 复审异常（0）

请求失败，下一轮重试。

_无_
