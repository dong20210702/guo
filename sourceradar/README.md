# SourceRadar

一个中立的 GitHub 仓库动态索引工具：当上游接口发生变化时，帮助用户快速确认谁发布了新版本、新版本在哪下载。按 `pushedAt` 与 Release 时间排序，不按 star 排序。

## 定位

- **不是**通用 GitHub 客户端，不做 commit diff、不渲染代码。
- 只索引公开仓库的元数据与 Release 产物直链；不做源可用性验证。
- 仅通过 GitHub Release 侧载分发，不上架任何应用商店。

## 免责声明

**本应用仅索引 GitHub 公开仓库的元数据，不托管、不分发任何受版权保护的内容。**

## 数据源与配额

| 接口 | 用途 | 计费 |
|---|---|---|
| REST `contents/data.json`（外部情报快照） | 一次拿全部被扫描仓库的元数据 + 命中关键词的提交 | core 1 次（304 不计），失败退 CDN |
| REST `/repos/{o}/{r}` | 逐个刷新种子仓库 | 匿名 60/h，token 5000/h，304 不计 |
| REST `/repos/{o}/{r}/releases/latest` | 匿名降级时补 Release 时间与 tag（新版判定） | core 配额，304 不计 |
| REST `/repos/{o}/{r}/releases` | 详情页最近 3 个 Release 产物 | core 配额 |
| REST `/git/trees/HEAD?recursive=1` | 详情页 config.json 探测（含 truncated 标记） | core 配额 |
| REST `/repos/{o}/{r}/commits` | 详情页更新摘要（过滤后取 5 条标题） | core 配额 |
| REST `/search/repositories` | 用户主动搜索 / 后台增量发现 | 独立配额 30/min |
| GraphQL v4 | 批量查收藏仓库状态 | 5000 points/h，按节点数 |

详情页只在用户主动打开时加载，一次 ≤3 次 core 请求；外链一律只复制/展示，App 内不自动打开。

有 token 走 GraphQL 批量查收藏；无 token 自动降级 REST 逐仓库查（每个仓库 `GET /repos` + `GET /releases/latest`，后者只取 tag 与发布时间，让匿名态也能判「新版」）。缓存正确性只压在 REST 路径（OkHttp Cache + ETag）；GraphQL 是 POST，不做缓存依赖。

**首屏自动刷新**：进入首页自动触发一次真实数据刷新（匿名即走上面的 REST 降级），30 分钟内只自动刷一次以免匿名 60/h 被打空；手动下拉不受此窗口限制。填入并验证 token 后会强制刷新一次，立即切到 GraphQL 批量路径。

**匿名配额保护**：无 token 时单轮最多请求 20 个仓库（每仓库 `/repos` + `/releases/latest` 共 2 次 core，20×2=40 次，留 20 次余量给详情页/发现）。用持久化游标轮转，下轮从上次末尾继续，保证超过 20 个的仓库最终都能刷到；窗口外的仓库保持本地快照，不误标离线/失联，首页顶部有「本轮 20/N，下次继续」提示。有 token 走 GraphQL 批量，不受此限制。

### 情报快照通道（v1.0.1）

刷新不再一上来就逐仓库打 GitHub，而是**先拉一份外部定时任务的产物 `data.json`**（1 次请求拿全部被扫描仓库的 `pushed_at` / `latest_release` / 命中关键词的提交），只有快照没覆盖的仓库才走 REST / GraphQL。收益是最直接的：从「几十个仓库 × 2 次 core 请求、要分好几轮才能刷完」降到 **1 次请求一轮全覆盖**。v1.0.3 起扫描列表已覆盖 App 内置种子的全部仓库，REST 兜底实际请求数为 **0**。

- **并入而非替换**：快照只覆盖它自己扫描的仓库，内置种子里那些不在扫描范围的照旧走 GitHub 路径，两边按 `databaseId` 去重（同一仓库以快照为准，因为多带 `hits` / `gap_days`）。
- **多线路池 + 并发竞速**（v1.0.3，详见下节）：`api.github.com` 主链路带 token，其余线路走**无 auth 的独立 client，绝不把用户 token 发给 CDN / 反代**。
- **失败自动让位**：任何异常（404 / 限流 / 解析失败 / 空结果）都静默退回逐仓库刷新，不弹错、不阻塞首屏。
- **离线兜底**：成功结果原子写入 `filesDir/feed_snapshot.json`，冷启动先用它铺满列表，情报字段不会因为进程重启而消失。
- **失联判定收紧**：快照带来的仓库只有 `databaseId`、没有 `nodeId`，进不了 GraphQL，因此它们**不参与** lostIds 判定，避免「没查过」被误判成「已失联」。
- 首页卡片在「有产物」旁多一个徽章：命中 P0 显示红色 `P0 ×N`，只有 P1/P2 显示 `命中 N`；顶部「数据截至」取的是快照 `generated_at`（扫描器产出时间），不是本次刷新时刻。
- 详情页资源区上方新增**「最近命中提交」**：短 SHA + 标题 + 日期，最多 5 条，点击复制 commit 链接。这段回答的是「为什么要盯这个仓库」，所以排在下载链接前面。

### 多线路池与竞速（v1.0.3）

国内网络下 GitHub 的每条路都是「时通时不通」，单链路串行重试只会把首屏拖到超时。`FeedDataSource` 改成**两波并发竞速**：同时向多条线路发请求，第一个**内容够新**的结果立即返回，其余立刻取消（`enqueue` + `invokeOnCancellation`，真正的连接级取消）。

| 波次 | 线路 | 2026-11-28 实测 |
|---|---|---|
| 一 | `api.github.com`（带 token） | 实时，无 CDN 缓存 |
| 一 | `fastly.jsdelivr.net` | 200 / 1.07s / 最新 |
| 一 | `raw.githubusercontent.com` | 200 / 0.81s / 最新 |
| 一 | `ghfast.top` 反代 | 200 / 2.26s / 最新 |
| 二 | `cdn.jsdelivr.net` | 200 / 3.19s / 最新 |
| 二 | `gcore.jsdelivr.net` | 200 / 1.60s / **内容是 34 分钟前的旧版** |
| 二 | `gh-proxy.com` 反代 | 200 / 1.60s / 最新 |

首包超时 12 秒，整轮最坏 24 秒 —— 但正常情况 2 秒内就有线路返回，慢的那几条本来也在等。

- **新鲜度下限**：jsDelivr 的 `@main` 引用有十几小时缓存，会回旧货。所以把本地缓存的 `generated_at` 当门槛，比它旧的结果不直接采用，继续等更新的那条；全部线路都旧时才用其中最新的。`FeedSnapshot.write` 再拦一道，不允许旧快照覆盖新快照。
- **被剔除的线路**：`ghproxy.net`（20 秒超时且返回**截断的 97KB**，解析必失败）、`gh.llkk.cc`（连不上，HTTP 000）。留着只会白占并发和带宽。
- 竞速失败者的 socket 会被真正 cancel —— 弱网下不取消会一直占着 radio，拖累后面所有请求。

### 超时必须分两段（v1.0.4）

v1.0.3 的 `withTimeoutOrNull(8s)` 包住了**整个请求，连 body 下载也算在内**。用户实测网络 0.8 K/s 时，131KB（gzip 后 28KB）的快照要 30 秒以上才传完，于是每条线路都在「已连上、正在传输」时被自己掐断，全灭 —— 这才是装上 v1.0.3 后仍然提示「联网失败」的真正原因。

现在拆成两段：

| 阶段 | 判据 | 超时 |
|---|---|---|
| 首包 | 拿到 HTTP **2xx** 响应头才算这条线路赢 | 20 秒 |
| 传输 | OkHttp `readTimeout`（**两次数据包之间**的间隔） | 30 秒无新数据 |

只要还在吐字节就一直等，不设总时长。赢家确认后其余线路立刻 cancel，把带宽全部让给它 —— 并发下载只会互相拖累。`connectTimeout` 同步放宽到 12 秒：信号边缘时 DNS + TLS 握手本身就可能吃掉 6~8 秒，走代理还要多绕一圈。

### 精简快照 + 止损 + 诊断（v1.0.5）

v1.0.4 之后用户仍然报「网络不可用」，而同一台手机上的 GitHub 官方客户端能正常打开。这说明**不是线路不够多，而是请求压根没成功过**，于是做了三件事：

1. **体积砍到 1/7**。全量 `data.json` 已到 170KB，而 GitHub raw 与 jsDelivr **都不返回 gzip**（实测没有 `content-encoding`），也就是要原样传 170KB。扫描器现在额外产出 `data-lite.json`（约 25KB，只砍量不改语义：commits 前 2 条、releases 前 8 条），App 先拉它、失败才退全量。
2. **整波连不上就止损**。一波线路全灭于 DNS 失败 / 连接超时，说明网络层就不通，再换线路、再换文件都是白等 —— 直接结束，不让用户盯着转圈一分钟。同时只有 **2xx 才算赢家**：以前 api.github.com 的 403（匿名配额耗尽）会赢下竞速再解析失败，同波其它线路却已被取消。
3. **新增网络诊断页**（设置 → 网络）。逐条探测「国内基线 / api.github.com / github.com / jsDelivr / 反代」，记录首包耗时、读出字节数、异常类型，并解析每个域名的 DNS 结果。它存在的唯一理由是「不靠猜」：`UnknownHostException`（解析被污染）、`SocketTimeoutException`（没走代理）、`SSLPeerUnverifiedException`（被中间人拦）三种原因的处理方式完全不同。

**先后顺序也改了**：第一波四条线路错峰 0 / 2.5 / 5 / 7.5 秒启动。用户链路上只有 `api.github.com` 走了代理，其余直连注定超时，四条同时发起会让唯一能通的那条去抢开局带宽，首包被拖到十几秒。


### 真正的元凶：Accept 被拦截器覆盖（v1.0.6）

v1.0.3~v1.0.5 一直在调超时和线路数量，方向是错的。v1.0.6 用诊断页拿到「六条线路全部 206、首包 763ms~3083ms」之后才定位到：**请求发出去拿到的根本不是快照文件**。

`EtagInterceptor` 给所有 GET 无条件补 `header("Accept", "application/vnd.github+json")`，而 `Request.Builder.header()` 是**替换**语义 —— 情报快照线路显式设的 `Accept: application/vnd.github.raw` 被它改回去了。于是 `contents/data.json` 返回的是**文件元数据 JSON**：

```json
{ "name": "data-lite.json", "path": "...", "sha": "...", "size": 25265, "content": "base64…" }
```

而 `FeedDto` 的每个字段都有默认值，这份元数据能被**成功反序列化成 `repos = []` 的空快照**。结果：fetch 报「成功」、一个仓库都没有 → `covered.isEmpty()` → 静默退回逐仓库 REST → 匿名配额被打满 → 首页「联网失败」。

三处修正：

1. `EtagInterceptor` 只在请求**没有** Accept 时才补默认值，绝不覆盖调用方显式设置的头。
2. `readFeed` 增加语义校验：`repos` 为空一律当失败（连同 body 开头 70 字一起写进轨迹），让竞速去试下一条线路 —— 单点拦截器再出问题也不会把整条路径静默打死。
3. 诊断页新增**「整包」探测**（无 Range，一直读到 EOF，45 秒预算）与**「上一轮取数」轨迹**：只读 8KB 只能证明「能连上」，整包能不能下完才是刷新时真正会发生的事；轨迹记录每轮「哪条线路 / 首包多少毫秒 / 拿到多少字节 / 解析出几个仓库 / generated_at」，随报告一键复制。

修好之后：12 个内置种子全部被快照覆盖，REST 兜底请求数为 **0**，一轮刷新只花 1 次请求。

### 让「修没修好」一眼可见（v1.0.7）

v1.0.6 装到手机后，用户贴回诊断报告：两个网络环境（HK 节点 / 直连）下**整包都完整下完了**
（23633B / 300ms、25265B / 2755ms），结论行已经变成「网络没问题，刷新失败要查取数逻辑本身」——
但报告里没有「上一轮取数」那一段，说明装上后**根本还没取过数**：冷启动自动刷新被 30 分钟节流拦住了，
首屏还是上一版留下的旧数据，看起来就像「没修好」。

于是补了三件让状态可见的事：

- **换版本强制刷一次**：`SettingsStore.seededVersionCode` 记录上次运行时的 versionCode，
  与当前不一致就跳过节流直接刷新。装完打开就能看到新数据，不用靠运气判断。
- **诊断页加「刷新现状」**：成功/失败、列表多少个仓库、走哪条路径（feed / feed+rest / graphql / rest）、
  数据截至几点，一行读完后随报告一起复制。
- **被节流也留痕**：本轮没发请求时往轨迹里写「跳过（本轮没有发请求）+ 原因」，
  不再让轨迹文件空着让人误以为 App 连请求都没发。

取数逻辑本身逐项核对过：`Accept: application/vnd.github.raw` 下 api 线路返回真文件；
jsDelivr 两条线路 200 / 23.6KB；29 个仓库的 `id` 与 `full_name` 全部合法；
`RelevanceFilter` 对它们与 12 个内置种子**一个都不误杀**；种子 databaseId 全部被快照覆盖，
因此 REST 兜底为 0 次请求。

### 主线程阻塞：又一个「看起来像网络问题」的代码问题（v1.0.8）

v1.0.7 之后取数正常了，但详情页「资源与下载」还是恒显示「当前网络不可用，下载链接未加载」。
诊断页整包能 236ms 下完，所以不可能是网络。查下来是同一类错误的第二个实例：

`ResourceDataSource` / `RestDataSource` / `SearchDataSource` 都在**调用方线程**上
`client.newCall(request).execute()`，而调用链是 `viewModelScope.launch`（Main）→ 这里，
于是每次都抛 `NetworkOnMainThreadException`，再被 `ApiErrorMapper.fromException` 统一包成
`ApiError.Network` → UI 显示「网络不可用」。

**受害面比想象的大**：详情页资源、发现页搜索、添加自定义仓库、以及所有走 REST 兜底的刷新，
在过去每个版本里都是失败的 —— 只是 feed 通道顶在前面，把后面的问题挡住了。

修法：三个数据源的公开方法统一 `withContext(Dispatchers.IO)`，并把资源加载的错误文案从
硬编码的「网络不可用」改成 `下载链接未加载：${res.error}`（`Network` 会带上具体异常名，
例如 `请求失败（UnknownHostException）`），下次再出问题不用靠猜。

### 点开就能看内容（v1.0.8）

- **命中提交**：以前点一下只是复制直链，弹个 toast「已复制提交链接 直链」——快照里本来就只存了首行，
  等于点了没反应。现在点开是弹窗：先显示首行，同时拉 `/repos/{o}/{r}/commits/{sha}` 补
  **message 全文 + 作者/日期 + `+X −Y` + 改动文件列表**（最多 8 行，拉失败也照样能读首行、能复制链接）。
- **发布详情**：以前「查看发布详情 ›」调 `openUri(htmlUrl)`，手机会弹「打开方式」让人选 GitHub / 浏览器。
  现在进 App 内 `ReleaseDetailScreen`：notes 全文（Markdown 渲染）、下载产物列表（APK 标 ABI、
  可一键下载/复制直链）、右上角「在 GitHub 打开」。快照里的 320 字摘要先铺屏，全文与附件后台补。

### 返回手势与退出确认（v1.0.8）

以前只有一个 `var screen: Screen`，系统返回键没人接管 —— 在详情页/设置里按一下直接退出 App。
现在换成真正的返回栈（`mutableStateListOf<Screen>` + `BackHandler`）：

| 当前页 | 返回行为 |
|---|---|
| 详情 / 发布详情 / 发现 / 订阅管理 / 设置 | 逐级出栈，回到进来时的页面 |
| 诊断 / 额度 / 订阅管理（从设置进） | 回到设置，而不是跳首页 |
| 首页 | 弹「要退出 SourceRadar 吗？」确认框（同 Media Vault：`手误点错` / `确认退出`） |

### 应用更名为「果果动态监测」（v1.0.27）

- 桌面图标名称、首页顶栏标题改为「果果动态监测」；退出确认弹窗、订阅备份校验提示、网络诊断标题与复制标签同步改名。
- 包名（`io.sourceradar.repo_watch`）与签名保持不变，可直接覆盖安装，原有收藏/分组/下载历史不丢。

### 筛选栏新增「最热」（v1.0.26）

- 首页筛选栏（全部 / 有新版 / 活跃 / 已收藏 / 无技术信号）新增「最热」分类，位于「全部」右侧；
  选中后不做筛选，列出全部项目并按 GitHub star 数从多到少排列（star 相同保持原顺序）。
- 筛选栏 chip 增至 6 个后单行放不下，改为横向滚动，避免末尾的「无技术信号」被裁掉。

### Miuix（HyperOS）UI 整改 + 顶栏入口收敛（v1.0.25）

- **顶栏入口**：原右下角「设置」「更新」两个悬浮按钮移到首页顶栏，排在下载图标左侧；
  顶栏只保留 状态文字 / 设置 / 更新 / 下载（红点角标）四项，发现与订阅管理仍可从设置页进入。
- **Miuix 0.9.4 全面替换 Material3 组件**：引入 `miuix-ui` + `miuix-preference`，
  全局 `MiuixTheme`（跟随系统深浅色）；Scaffold / TopAppBar / Card / Button / TextButton /
  TextField / IconButton / Icon / 进度条 / 下拉刷新 / Checkbox / RadioButton 全部换成 Miuix，
  颜色统一走 `MiuixTheme.colorScheme`；Miuix 没有 Chip，筛选 chip 改为自绘 Miuix 风格胶囊 `SrChip`。
- **设置页按 Miuix Preference 重排**：分组卡片（GitHub Token / 后台检查与提醒 / 订阅与监控 /
  网络 / 关于），频率改 `RadioButtonPreference`，Wi-Fi 与更新提醒改 `SwitchPreference`，
  其余入口改 `ArrowPreference` 行。
- **工具链升级**（Miuix 0.9.4 要求）：AGP 8.7.3→9.1.1、Gradle 8.11.1→9.3.1、Kotlin 2.0.21→2.5.0、
  Compose BOM 2024.10.01→2026.12.00、compileSdk 36→37、Room 2.8.5、KSP 2.3.16、Apollo 4.4.4；
  `kotlinOptions` 迁到顶层 `compilerOptions`，补 `android.builtInKotlin=false` / `android.newDsl=false`。
- 退出确认与提交详情弹窗仍用系统 Dialog（Miuix OverlayDialog 需要 Scaffold popupHost）。

### 右上角下载入口与实时进度（v1.0.24）

- 首页 TopAppBar 右上角新增下载图标（有任务运行时带红点角标），统一进入「下载」页；
  右下角下载历史 FAB 与设置页的下载入口已移除，避免入口重复。
- 「下载」页顶部实时显示进行中的下载任务：文件名、百分比、进度条、
  `已下 / 总量（4 线程）`、取消按钮；完成后自动落入下方历史，点击任意记录仍直达对应仓库。
- 进行中任务与历史记录均保留来源仓库信息，点条目即可回跳。

### 下载历史与一键回跳仓库（v1.0.23）

- 内置下载器的每次终态结果（完成/失败/取消）落 Room `download_history` 表（v3→v4 迁移），
  按 url 去重，记录文件名、大小、时间、来源仓库 `databaseId` / `fullName` 与本地文件路径。
- 下载历史页（v1.0.23 入口在首页右下角与设置页，v1.0.24 起统一收敛到右上角下载图标）：
  **点任意记录直接跳到对应仓库详情页**；
  该仓库若已从索引移除，则回退用 `owner/name` 打开 GitHub 仓库页，不让点击落空。
- 已下载且文件仍在的 APK 可直接点「安装」重装；单条删除与一键清空均支持。
- 下载任务流透传仓库归属，历史由 `DownloadHistoryStore` 在终态落库，不额外消耗 API 配额。

### 数据滞后可见 + 外部看门狗（v1.0.22）

- **滞后提示阈值 6h → 3h**：扫库每 2 小时一轮，2026-12-16 上游 GitHub Actions
  整段静默 3 小时（19:45→22:51，Scan 与两个仓库内 watchdog 全部未运行），
  旧阈值下 App 全程无提示。现在超过 3 小时即在首页和**顶栏**（任意 tab 可见）
  标红「⚠ 数据滞后 Nh」，并说明下拉刷新后时间不变即上游未运行、App 取数正常。
- **外部看门狗**（上游 `guo/watchdog-worker/`）：仓库内 watchdog 与 Scan 共用
  GitHub 调度器，整段静默时一起失效。Cloudflare Worker Cron（`:06/:36` UTC，
  与 GitHub 侧错峰）独立唤醒，快照 >3h 且无 Scan 在跑时用 PAT 补触发——
  这是唯一能兜住「GitHub 整段不投递」的方案。PAT 存 Worker Secret，不进源码。
  部署步骤见上游 `watchdog-worker/README.md`（需用户在 Cloudflare 控制台一次性配置）。

### 资源行显示文件大小（v1.0.21）

- 详情页与发布详情页的每个 Release 附件，在文件名前直接显示 GitHub 已下发的文件大小
  （`25.7 MB` / `841 KB`，不额外请求 API）。下载探测拿到更准确的 `Content-Length`
  时用它兜底；两者都没有就不显示，不摆一个误导性的 `0 B`。
- 复用现有的 `formatBytes`，下载进度行仍单独显示「已下/总量」，两者互不覆盖。

### 内置多线程下载器（v1.0.20）

- 弃用系统 `DownloadManager`（单连接、进度不可控、产物散落在系统下载目录），
  详情页「下载」改为 App 内置 **4 线程分段下载**：`Downloader` 先发 `Range: bytes=0-0`
  探测，确认服务端返回 206 + `Content-Range` 后按 4 段并发 GET、`RandomAccessFile`
  定点写入，进度实时下发到卡片（百分比 + 已下/总量 + 取消按钮）。
  - 实测 GitHub Release 直链 302 到 `release-assets.githubusercontent.com` 后仍返回
    `206 Partial Content` + `Accept-Ranges: bytes`，分段成立；小于 2MB 或服务端忽略
    Range 时自动降级单连接，不因不支持分段而失败。
  - 下载到 App 私有 `filesDir/downloads/`，**不申请任何存储权限**；完成后校验实际
    字节数与探测值一致，否则判失败、不给「安装」按钮。
- APK 下载完成出现「安装」按钮：经 `FileProvider`（authority `${applicationId}.fileprovider`）
  生成 content URI + `ACTION_INSTALL_PACKAGE`，适配 targetSdk 35；新增
  `REQUEST_INSTALL_PACKAGES` 权限（用户点击安装时由系统弹授权）。非 APK 产物下载完成
  显示大小提示，保留原「复制直链」。
- 下载器用独立 OkHttpClient，**绝不复用 restClient**——后者带 AuthInterceptor，会把用户
  token 提供给 302 之后的第三方 CDN。下载走 release 域名，不计 GitHub API core 配额。
- 下载状态是应用级单例，跨页面存活；同一链接重复点不重复启动，失败可点图标重试。

### 修正种子分档与 C 档文案（v1.0.19）

- **种子分档改为本地实算**：`seed_repos.json` 没有 `tier` / `hits` 字段，旧版反序列化后
  `tier` 一律落到模型默认值 C，导致描述里明写 `cenc` / `decrypt` 的仓库（如
  `meimingqi222/openhongguo-web`）在断网首屏也被标成 C。`SeedCatalog.load()` 现在加载时
  按与快照兜底相同的口径跑一遍 `TierClassifier`（只有 description，p0 传空），种子分档
  不再依赖默认值。
- **C 档文案「纯客户端」→「无技术信号」**：C 的判定条件是「A/B 技术信号命中数为 0」，
  并不保证仓库是客户端——榜单数据源、监控、DNS、下载器等工具同样落进这一档。
  旧文案把 `AaronHsuu/hongguo-radar-cloud`（榜单数据源）标成「纯客户端」，造成误读。
  新文案精确描述判定结果。卡片徽章、筛选栏、空态文案同步更新；内部枚举
  `HomeFilter.PURE_CLIENT` 改名 `NO_SIGNAL`（无持久化，筛选态不落盘）。
- 本版只改分档显示与文案，不改扫描器准入、白名单或快照数据。

### 技术分档 + 纯客户端筛选栏（v1.0.18）

- 明确项目目的：**找 CENC/aes-ctr 逐帧解密 + moov 补丁的相同实现与修复参考**，
  而非泛泛收集安卓客户端。原先过滤器只看「是不是安卓客户端」，与目的错位。
- guo 扫描器新增 `tech_tier`：读 README（raw，不耗 core 额度）+ description + 提交 P0
  综合分档，写入快照 `tier` 字段。信号词在 `config.json → tech_tier` 可维护：
  - **A 解密实现**（16 个）：命中 cenc/aes-ctr/moov/decrypt/取流/widevine/cdm/pssh 等。
  - **B 接口痕迹**（5 个）：仅 video_model/medusa/bookapi/v1_/m3u8 等接口/协议痕迹。
  - **C 纯客户端**（5 个）：无任何技术信号的纯播放壳子。
- App 卡片新增分档徽章（A 红「解密实现」/ B 紫「接口痕迹」/ C 灰「纯客户端」），
  首页筛选栏末尾新增「纯客户端」项，只显示 C 档——这些壳子的更新日志偶尔仍有参考价值，
  故不删除、单独归类。旧快照/种子由 `TierClassifier` 本地兜底。

### 补漏：清退纯桌面版 jackotom/hongguo-drama（v1.0.17）

- `jackotom/hongguo-drama`（[暂停维护] 红果短剧桌面版）初版被误判为「原 Android 客户端」放行，
  实为 Mac/Windows Electron 桌面客户端，Release 全是 `.dmg`/`.AppImage`，**无任何安卓包**。
- guo `admission.blacklist` 加入该仓库；App `RelevanceFilter.BLOCKED` 同步兜底，
  下一轮扫描与本地快照都会把它清退。

### 严格只留安卓客户端，屏蔽桌面版/模块插件（v1.0.16）

- 按用户判定收紧仓库准入：**屏蔽 Windows/Mac 桌面版、模块插件类、以及非客户端工具**
  （数据源/监控/DNS/下载器/镜像/域名/商业服务等），只保留有安卓版本更新的客户端。
- guo 扫描侧：`admission.blacklist` 从 4 个扩到 45 个（精确列出全部要清退的仓库），
  下一轮扫描自动从 `data.json` 移除；新增 `admission.platform_filter`，对新发现的仓库
  按 android/desktop/plugin/tool 信号判定，含 Android 的多端仓库照常保留，纯 iOS/Web/
  桌面版/描述含糊的一律拒收（严格模式）。另修正 `giuem/ichiwa-hongguo` 的拼写。
- App 侧：`RelevanceFilter.BLOCKED` 同步扩展，历史快照里已带上的仓库立即从列表消失。
  用户手动添加/收藏的仓库不受影响（`isStarred || isCustom` 仍放行）。
- 快照仓库数 64 → 23，保留的全是安卓手机/TV/手表客户端或含 Android 的多端客户端。
  继续保留 `Kopuz-org/cdm-host`（CENC 技术参考）与 `kid941005/hongguo-web`（第三方客户端）。

### 清退去广告规则与越狱净化插件（v1.0.15）

- 新增两个黑名单仓库：`alanbulan/hongguo-shadowrocket`（Shadowrocket 域名拦截去广告，
  明确"无需 HTTPS 解密"，不碰接口）、`5hux1n/hongguofn`（iOS 越狱净化插件安装包，
  界面净化/广告控制，非取流源码）。后者当时还没进快照，提前拦住防止下轮被收录。
- 新增特征词 `shadowrocket`/`去广告`/`越狱`/`净化` 兜底，实测其余 38 个仓库零误伤。
- **保留** `Kopuz-org/cdm-host`（通用 Widevine CDM / CENC 官方接口技术参考）和
  `kid941005/hongguo-web`（第三方红果网页客户端）——两者有一定跟踪价值，不因为
  "看着无关"就一起删；是否剔除由用户逐个判定，不靠泛词一刀切。

### 精确黑名单清退付费/UI 改包仓库（v1.0.14）

- 又发现两个「名字正规但实质无关」的仓库混入：
  `lingxiaoyiyu-hub/hongguo-duanju-download`（果核付费卡密下载器，闭源 exe，P0 为空）、
  `yz418748196/hongguo-landscape-lite`（LSPosed 平板横屏 UI 模块，只改布局不碰接口解密）。
- 这类项目**无法靠泛词安全区分**（名字就是正规的 hongguo 客户端），所以新增
  `admission.blacklist` 精确 full_name 黑名单（优先级最高，扫描侧 `build_targets` 和
  `discover` 双入口生效）+ 7 个描述特征词（`免费试用`/`无水印`/`批量下载`/`果核`/`三源`/
  `轻量模块`/`横屏`）做同类兜底；App `RelevanceFilter` 同样加 `BLOCKED` + 特征词，
  让历史快照里已带上的也立刻消失。实测其余 38 个仓库零误伤。

### 扫库定时错峰与数据新鲜度提示（v1.0.13）

- guo 的 `scan.yml` cron 从整点 `0 0-16/2` 改到 `:17`（`17 0-16/2 * * *`）。
  GitHub Actions 的 `schedule` 在整点高峰会静默丢弃触发——2026-11-29 实测
  16/18/20/22 点全部没跑，只有 14 点那次成功。错峰分钟能显著降低被丢弃的概率。
- 首页「现在显示的是 HH:mm 的抓包数据」超过 6 小时会变红并给出说明，
  避免把「上游定时任务没跑」误读成「App 没联网」；可去网络诊断看取数轨迹确认。
- 顺带修掉误收的三类无关仓库：扫描侧 `admission.exclude_keywords` 直接拒收
  Xposed 改包助手 / AI 视频生成 / 资源索引（优先级高于 `name_keywords` 和 P0），
  App 侧 `RelevanceFilter` 同步兜底，历史快照里已带上的也会立刻消失。
  2026-11-29 清退 `Daniaode/hongguo-module`、`zhaotoday/awesome-ai-video`、
  `richard3153/drama-studio`：它们只是描述里带了「短剧/hongguo/drama」泛词，
  实际不碰取流解密。

### R8 混淆与映射表归档（v1.0.12）

release 包启用与 Media Vault 同款的 R8 全套：`minifyEnabled` + `shrinkResources`，
关闭 `vcsInfo`（APK 里不留 commit SHA 这类溯源线索），并排除 `kotlin/**`、
`META-INF/*.kotlin_module`、`DebugProbesKt.bin` 等运行时无人读取的资源。
`core` 包不设 `-keep` —— 端点拼接、解析逻辑正是最该被混淆的部分。

每次 `assembleRelease` 自动把 `mapping.txt` 归档到 `mapping/<版本>/`（已在 `.gitignore`
排除，**绝不进仓库**）。混淆后线上堆栈只剩 `a.a.a(SourceFile:1)`，需按版本取对应
mapping 还原：`retrace mapping/<版本>/mapping.txt crash.txt`。
JSON 的 serializer 均由编译期生成且代码显式引用；额外保住 `$$serializer` 的
`INSTANCE`/构造方法与 Room 的 Database 子类，其余三方库 consumer rules 照常生效。

### 仓库分组标签与订阅备份（v1.0.11）

借鉴同类工具的**标签分组 + 导入导出**，但不做成通用 GitHub 客户端：

- **分组标签**：设置 →「仓库分组与静音通知」建组，八色调色板任选，给「收藏 + 自定义」
  订阅仓库打标签（一个仓库可属多组）。首页筛选 chip 行下多一排彩色分组 chip，
  仓库卡片与发布活动流卡片都带小色标，按组筛选走 `databaseId`，不发额外请求。
- **按组静音**：每个组一个静音开关。静音只拦**系统通知**——更新事件照常写数据库、
  「更新列表」里照常可见，避免「明明关了却不知道漏看了什么」。一个仓库属于多个组时，
  只要有一个组静音就静音（静音优先）。Room v2→v3 新增 `repo_groups` 与
  `repo_group_members`（多对多 + `groupId` 索引）。
- **订阅导入导出**：订阅管理页按钮走 SAF 文件选择器，不需要存储权限。导出 JSON 含
  收藏/自定义仓库、分组（含颜色与静音）、仓库的分组归属、发现关键词；内置种子不导出。
  **导入是合并不是覆盖**：分组按名称匹配（跨机自增 id 不同），同名组沿用本机现有颜色
  与静音设置；仓库按 `databaseId` 去重；坏条目跳过并计数。JSON 带 `format` 标记和
  prettyPrint，`ignoreUnknownKeys` 保证以后加字段旧版仍可读。

### 预发布版本过滤（v1.0.10）

借鉴同类 release 监控工具（iamspido/github-release-monitor 的 pre-release 粒度选择）
的做法：「有新版」活动流加**稳定版 / 全部 / 预发布**三态切换，默认「稳定版」——
DIY 客户端大量把 beta / local 直接写进 tag，和正式版混排时分不清哪个能用。

判定取或：`guo/scanner.py` 的 `simplify_release` 透传 GitHub 原生 `prerelease` 标记；
旧快照没有这个字段，App 侧再从 tag 名推断，覆盖 `beta / bate（拼错）/ alpha / rc /
pre / dev / nightly / local / test / debug / preview / exp / draft`。
实测当前 8 条发布识别出 6 稳定 + 2 预发布（`hongguotv-bate-v0.0.118`、`v0.7.12-local.33`），
`kotlin-v0.16.21` 这类带前缀正常版本不误伤。预发布卡片打「预发布」标，
切到「预发布」时显示条数；空态提示「另有 N 条测试版，切到全部可看」。

### 数据可见与阅读进度（v1.0.9）

筛选 chip 行下方新增两行提示：

- **「现在显示的是 HH:mm 的抓包数据」**：用快照的 `generated_at`（不是刷新时刻），
  和顶栏那行小字是同一个值，但放在列表正上方、字号更清楚。
- **「本次发现 X 个新仓库」**：guo 管道确实在**主动发现**——`scanner.py` 每轮用
  `/search/repositories` 跑 TIER_A 三条查询，单轮最多收 3 个、总量闸门 60，
  新仓库写进 `config.json` 的 `discovered_repos`（当前 16 个已发现 + 13 个种子）。
  快照 `stats` 里没有这个计数，App 侧用**新旧快照的仓库 id 差集**算，零额外请求；
  首次安装没有旧快照时记 0，避免把整份快照都误报成「本轮新发现」。

**「上次看到哪里」**：滚动停止约 0.7 秒后记下当时可见的第一条，写入 DataStore。
存的是内容标识（发布事件 `fullName#tag` / 仓库 `databaseId`），不是列表下标——
一有新版本进来列表整体前移，存下标会指到别的内容上。下次进首页显示
「上次看到 MM-dd HH:mm · 仓库名 版本号 · 此后新增 N 条」，点「回到上次位置」滚回去。
从详情页返回时列表重建、`firstVisibleItemIndex` 归零不算用户滚动，不会覆盖真进度。

### 「有新版」改成发布活动流（v1.0.4）

这个 tab 原来按 `status() == NEW_VERSION` 筛仓库卡片，问题是：① 用户点进来想知道的是「最近谁发了什么版本」，而卡片上看不到 notes；② 判定条件是 `release.published_at > pushed_at`，绝大多数时候是空列表（推代码的时间本来就晚于发版）。

现在改成 GitHub 探索页那种活动流：一条记录 = 一次版本发布，上面一行「某人 发布了一个版本 + N 小时前」，卡片里是「owner / repo」小字、**版本号大字**、notes 前几行、「查看发布详情 ›」（打开 GitHub release 页），点卡片本身进仓库详情。

数据来自扫描器新增的 `releases` 数组（按 `published_at` 倒序，**不是** `pushed_at` —— 推代码不等于发版）。notes 截断 320 字、事件上限 24 条：带全量 notes 后 data.json 从 131KB 涨到 178KB（gzip 28→46KB），弱网下这 18KB 差值就是 22 秒等待，而卡片最多显示六行，320 字完全够。

快照里没有 `releases` 段时（老缓存 / 本轮只走了 REST），用 `Repo.latestReleaseTag` 就地合成「有版本号、没 notes」的卡片，保证断网也能看到流，而不是一片空白。

### 相关性过滤（v1.0.2）

列表只保留和「修复 cenc 解密 / 取流签名 / Widevine-DRM」有关的仓库，规则在 `RelevanceFilter`：命中 `hongguo / 红果 / fqnovel / 番茄 / 短剧 / cenc / metasec / argus / medusa / klink / widevine / drm / cdm / pssh / mp4decrypt / shaka / 解密 / 取流` 任一即通过。

- **只管内置种子和情报快照**；用户自己添加或收藏的仓库一律保留——用户主动加的东西，不轮到 App 替他判断相关性。
- `Xanerix/guoapp` 描述只写「Flutter 多端独立影视应用」，字符串判不出来，走 `CURATED` 人工白名单。
- 内置种子同步换成 12 个红果相关的（原先混着 TVBox 播放源、IPTV 频道源、通用聚合客户端，和 cenc 解析无关，断网时满屏都是它们）。
- 被隐藏的条数只写日志，不弹提示：这类过滤应该是静默的，反复提示反而像故障。

## 构建

```bash
# 需要 JDK 21 与 Android SDK (compileSdk 36)
export JAVA_HOME=/path/to/jdk-21
./gradlew :app:assembleDebug      # 输出 app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease    # 正式包，输出 app/build/outputs/apk/release/app-release.apk
```

### 正式包签名

release 包用 `app/sourceradar-release.jks`（RSA 2048，有效期 10000 天）签名，证书指纹
SHA256 `40:28:A4:9D:3E:DA:9A:4B:FE:31:42:27:01:6F:A3:CE:03:F4:C3:32:85:3D:CB:9E:F9:2C:1F:2A:F8:D7:D7:5F`。
密码放在根目录 `signing.properties`（gitignore，不进公开仓库），构建脚本按
`signing.properties` → 环境变量 `SR_STORE_PASSWORD` / `SR_KEY_PASSWORD` → `-P` 参数
依次读取。密钥库与 `signing.properties` 都在 `.gitignore` 中排除。
**密钥库和密码必须一同备份**——丢失后老用户无法覆盖升级。

本仓库只存源码（GitHub 上为公开仓库 `dong20210702/guo` 的 `sourceradar/` 子目录）：
**不在云端编译、不发 Release/tag，安装包一律本地 `assembleRelease` 构建**。

## 开发阶段

- Step 1：7 模块骨架 + 内置 18 个种子仓库，离线可见、无网不白屏。
- Step 2：REST 网络层 + ETag/304 + RateGate + sealed 错误分类 + Apollo GraphQL 批量查 + 下拉刷新 + Token 测试。
- **Step 4 + Step 5（当前，v0.3.0）**：
  - 详情页资源区：最近 3 个 Release 产物（APK 标 ABI / 数据包）、每个产物复制直链 + 系统 DownloadManager 下载；config.json 订阅地址三变体（raw / jsDelivr / 镜像）长按展开；更新摘要（release body 安全渲染或过滤后的 commit 标题，禁 HTML/图片）；README 默认折叠。
  - Room 持久化：StarredRepo / RepoSnapshot / UpdateEvent 三表；收藏与快照跨进程重启保留。
  - WorkManager 周期检查（12h/24h，仅 Wi-Fi）+ 前台兜底（回前台 >2h 静默检查）；变化判定 releaseTag > pushedAt > star（star 不通知）；多项目合并成一条通知，点击进「更新列表」。Android 13+ 通知权限在用户点「更新提醒」时才请求。
- **v1.0.0 正式版**：首个签名 release 包（versionCode 10），完成全部 Step 1~6 功能与配额保护。
- **Step 6（v0.4.x）**：
  - 状态呈现：Room 恢复前显示骨架卡片；首页筛选无结果、更新列表为空、详情资源加载/失败都有对应空态或重试入口。
  - 额度用量页：REST core / search / GraphQL 分开记录 limit、remaining、reset 与 GraphQL cost；`X-RateLimit-*` 与 GraphQL `rateLimit` 自动采样，`/rate_limit` 可免费主动刷新，展示最近采样的 core 余量趋势。
  - 自定义仓库：输入 `owner/repo` 后先用 REST 验证并取 `databaseId`，入库后进入首页列表与后台检查；移除自定义仓库会同步取消其收藏。
  - 关键词：本地保存，供「增量发现」一键复用；不额外花配额。
  - topic 增量发现：独立 search 配额 + `pushed:>日期` 水位线；topic / 关键词两种模式，自动排除已监控仓库，结果可一键加入监控。只有请求成功才推进水位线。

### Apollo 构建说明

GraphQL schema 已 vendor 到 `core/network/src/main/graphql/schema.graphqls`（来自 jsdelivr 的
`@octokit/graphql-schema` 公开 SDL）。**首次构建不需要 GITHUB_TOKEN，也不需要联网下 schema** ——
`raw.githubusercontent.com` 在国内不通，构建期不依赖它。查询定义在同目录的 `.graphql` 文件。

Apollo Gradle Plugin 默认从 `src/main/graphql/schema.graphqls` 读取 SDL，`core/network/build.gradle.kts`
的 `apollo { service("github") { ... } }` 没有配置任何 `introspection` / `schemaFile` 远程 URL，
也没有读取环境变量：`GITHUB_TOKEN` 只在运行时由 `CredentialStore`（DataStore）用于 REST/GraphQL
请求头，构建期完全不参与。因此全新 checkout 在离线状态下也能完成 codegen。

可复现验证（无 token、禁用构建缓存、强制重新生成）：

```bash
unset GITHUB_TOKEN
export JAVA_HOME=/path/to/jdk-21
./gradlew :core:network:generateGithubApolloSources --rerun-tasks --no-build-cache --no-daemon
# 期望：generateGithubApolloOptions / generateGithubApolloSources 均 executed，BUILD SUCCESSFUL
```

如需更新 schema，从 jsdelivr 拉一次覆盖本地文件即可，不要把下载地址写进 Gradle 配置：

```bash
curl -L -o core/network/src/main/graphql/schema.graphqls \
  https://cdn.jsdelivr.net/npm/@octokit/graphql-schema/schema.graphql
```
