# guo · 源追踪情报管道

自动发现 GitHub 上第三方短剧客户端（hongguo 系）的更新进度，**重点不是「谁提交了」，
而是「今天谁改了跟 CENC 解密 / 取流接口有关的东西，我该点哪个链接去看」**。

数据产物对接 SourceRadar App 展示。

## SourceRadar App 源码

`sourceradar/` 子目录存放消费本管道快照的 Android App（包名 `io.sourceradar.repo_watch`）
的完整源码。**本仓库只存代码**：SourceRadar 不在云端编译、不发 Release/tag，
安装包一律在本地用 `./gradlew :app:assembleRelease` 构建（详见 `sourceradar/README.md`）。
签名密钥库与口令均不进仓库，只在本地 `sourceradar/signing.properties` 保存。

## 一次 run 的产出（缺一即未完成）

| 产物 | 面向 | 说明 |
|---|---|---|
| `data.json` | 机器 | 结构化全量快照，同时充当下一轮 diff 的基线 |
| `REPORT.md` | 人 | 按「P0 命中 → 新 Release → 其余 → 失联」四档分组的日报 |
| ntfy 推送 | 即时 | 只在 P0 命中 / 复活 / 新 Release 时推，多条合并成一条 |

## 文件结构

```
scanner.py                 核心管道（requests + 标准库，无 PyGithub）
setup_repo.py              幂等上传脚本（Contents API，getpass 取 token）
config.json                种子清单 + 三级关键词 + 阈值 + 准入规则（改这里调行为）
data.json                  全量快照（自动生成，必须提交）
REPORT.md                  人读日报（自动生成，必须提交）
scan_state.json            run_index + Release 基线（自动生成，必须提交）
recheck.json               黑名单复审候选清单（机器读，自动生成，必须提交）
RECHECK.md                 黑名单复审候选清单（人读，自动生成，必须提交）
recheck_state.json         复审轮转游标 + 历史（自动生成，必须提交）
requirements.txt           requests / tzdata 两个
.github/workflows/scan.yml       定时 + 手动触发（主扫描）
.github/workflows/watchdog.yml   新鲜度看门狗 A（:09/:39，陈旧时补触发 Scan）
.github/workflows/watchdog-b.yml 新鲜度看门狗 B（:24/:54，与 A 错峰叠加命中率）
.github/workflows/recheck.yml    黑名单轻量复审（每 2 天，UTC 11:00）
```

## 触发时间

`17 0-16/2 * * *`（UTC）→ 北京时间 **08:17, 10:17, …, 22:17, 24:17**，每天 9 轮。

- 用 `:17` 而非整点：GitHub schedule 在整点高峰会延迟 15~60 分钟、偶发静默丢弃。
- 支持 `workflow_dispatch` 手动触发。
- **没有 `on: push`**：workflow 会 commit `data.json`，加了就是自己触发自己，无限循环烧额度。
- `concurrency: scan / cancel-in-progress: false`：手动与定时撞车时串行，不互相踩。
- 日报写的是「数据截至 HH:mm」= 实际生成时刻，不假装准点。

### 看门狗（纯 GitHub 兜底）

两个独立 workflow 做双重覆盖，检查 `data-lite.json` 的 `generated_at`：

- `watchdog.yml`：每小时 `:09`/`:39`；`watchdog-b.yml`：每小时 `:24`/`:54`。
  两者用独立 concurrency 组、错峰 15 分钟，使命中率叠加。
- 距今 < 3 小时 → 跳过；≥ 3 小时且当前没有 Scan 在跑/排队 → 用 PAT 补触发一次 `scan.yml`。
  各自带「无 Scan 在跑」检查，两个同时命中也只补触发一次，不会重复扫描。
- 高密度错峰点是为了对抗 GitHub schedule 的单点延迟/丢弃：实测单个 watchdog 53 小时仅命中
  3 次、曾出现 5 小时空窗；`GITHUB_TOKEN` 触发的 workflow 不能再触发别的 workflow（防递归），
  故补触发必须用 Secret `DISPATCH_TOKEN`（PAT，加密存放，不落源码）。
- 完全在 GitHub 云端运行，不依赖本地机器或第三方 cron 服务。

### 黑名单轻量复审（每 2 天）

当初不符合要求而被清退的仓库，后期维护后可能又符合了。这套复审只**产出候选清单**，
绝不自动放行——黑名单是逐个判定过的，不能让机器推翻人工结论。

- `.github/workflows/recheck.yml`：`0 11 */2 * *`（UTC）→ 北京 19:00，每 2 天 1 次。
  UTC 11:00 不在 Scan 的扫描小时（0,2,…,16 的 `:17`），和 watchdog 的 `:09/:24/:39/:54`
  也错开 9 分钟以上；`concurrency: recheck` 独立分组，不与主扫描互踩。
- `python scanner.py --recheck`：每轮约 18 次 core（10 个 `admission.recheck.priority`
  全复审 + `normal_per_run=8` 个常规仓库按游标轮转，若干轮覆盖全部 46 个），
  README 走 raw 不耗 core。实测峰值远低于 `GITHUB_TOKEN` 的 1000 次/小时。
- 判定口径：`description` 决定桌面/插件/工具否决（README 里出现的 Windows/module 不算），
  README 前 3000 字符只用来补安卓信号；"免安卓模拟器"这类反话先剔除，所以纯桌面版
  即使 README 里有「安卓」也不会被误判成安卓客户端，只会进「继续观察」。
- 产出 `recheck.json` / `RECHECK.md`，分「建议放回 / 继续观察 / 无技术信号 / 失联 / 异常」五档。
  **不修改白名单**：确认某仓库后要人工从 `config.json` 的 `admission.blacklist`
  移除其 `full_name`，下一轮主扫描才会重新纳入。
- `python scanner.py --recheck --dry-run` 只打印不落盘，也不推进轮转游标。

## 情报提取逻辑（这才是重点）

### 三级关键词

| 级别 | 用途 | 命中后 |
|---|---|---|
| P0 接口/解密层 | `cenc` `widevine` `pssh` `v1_` `video_model` `medusa` `klink_egdi` `sign` `x-bogus` `解密` `取流`… | **推送 urgent** |
| P1 能力层 | `1080p` `hdr` `投屏` `倍速` `缓存` `免广告` `断点续传`… | 只进日报 |
| P2 分发层 | `apk` `arm64` `v7a` `portable` `绿色版`… | 只用于判定 `repo_kind` |

匹配方式：**小写化后子串匹配，不用正则**（`c++`、`v1_` 这类词正则容易误伤）。
`v1_` 后面通常跟 22 位 base64url 的 video id，是最强的取流接口信号。

关键词表在 `config.json` 的 `keywords` 里，改完下一轮就生效，不用动代码。

### repo_kind

| 值 | 判定 | 意义 |
|---|---|---|
| `RELEASE_ONLY` | `language is None`，或近 20 条提交 >70% 只动版本号 | 不抓 commit，只看 assets 变化（省 1 次额度） |
| `MIXED` | 有语言 + 资产 ≥3 个 | 两边都看 |
| `SOURCE` | 其余 | 值得读 commit |

### 每仓库每轮抓什么

| 接口 | 次数 | 读什么 |
|---|---|---|
| `GET /repos/{o}/{r}` | 1（改名时 2） | `pushed_at` `stars` `language` `archived` |
| `GET /repos/{o}/{r}/releases?per_page=3` | 1 | tag / body / assets（名字、大小、下载数、直链） |
| `GET /repos/{o}/{r}/commits?per_page=20` | 1（RELEASE_ONLY 跳过） | 最近 20 条提交标题 |

11 个种子 × 9 轮 ≈ 297 次/天。Actions 内置 `GITHUB_TOKEN` 是 1000 次/小时/仓库，余量充足。
种子超过 50 个时 `config.json` 的 `request.serialize_above` 会触发请求间 `sleep(0.2)`，
避免 secondary rate limit（表现为 403 + "secondary rate limit"，锁 1~5 分钟）。

## 状态机（必须边沿触发）

| 状态 | 判定 |
|---|---|
| `LOST` | API 404 / 私有化 / `archived == true` → 灰卡，不推 |
| `REVIVED` | `gap >= 21 天` 且 `fresh < 24 小时` → 推 urgent |
| `ACTIVE` | `fresh < 21 天` → 不推 |
| `STALE` | 其余 → 不推 |

`gap` = 上一轮 `pushed_at` 距今，`fresh` = 本轮 `pushed_at` 距今。

**复活只发一次**：`data.json` 每个仓库存 `last_notified_pushed_at`，
只有 `pushed_at != last_notified_pushed_at` 才允许推送，推完立刻写回。

反例（电平触发，会连发 12 条）：

```python
if prev_gap > 60 and now_pushed < 24h: notify()   # 错
```

正例：

```python
if prev_gap >= 21d and now_pushed < 24h and pushed_at != last_notified_pushed_at: notify()
```

次级信号：`gap >= 7 天` 且本轮出现新 Release → 也推，优先级降为 default。

**P0 也做边沿触发**：只看 `date > 上一轮 pushed_at` 的新增提交。
否则最近 20 条提交里的老 `v1_` 会每轮复读，把通知变成噪声。

## 增量发现

| 级别 | 查询 | 频率 |
|---|---|---|
| TIER_A | `hongguo in:name,description`（≈416）· `cenc decrypt`（≈15）· `fqnovel in:name,description`（≈17） | 每轮 |
| TIER_B | `短剧 in:name,description&sort=updated`（≈2787，只取前 10） | 每 3 轮 |
| TIER_C | `cenc in:name,description` | **禁止单独使用**（1371 条，绝大多数是 DRM 标准/公司项目） |

注意：search 走的是**独立的 search 额度**（认证 30/min），不占 core 60/h。

新仓库准入（四条全满足）：

1. 不是 fork
2. 90 天内有推送
3. 名称/描述命中 `hongguo|guoapp|短剧|drama`，**或**命中 ≥1 个 P0
4. 单轮最多新增 3 个

不合格的写进 `data.json` 的 `rejected` 数组并附原因——不静默消失，方便回头调规则。
失联仓库（404）也会进 `rejected`，这样「配置里塞错名字」和「仓库真没了」都能在报告里看到。

> ⚠️ **总量闸门**：每轮 3 个 × 9 轮/天 = 27 个/天，不设上限会无限膨胀，
> 而每个仓库每轮要吃 2~3 次 core 请求。`config.json` 的 `admission.max_total`（当前 60）
> 到顶后自动停止收录，想继续扩就调大它。实测首轮就收录了 3 个，第二轮又是 3 个。

## data.json 字段

```jsonc
{
  "generated_at": "2026-11-28T14:20:00+08:00",
  "schema_version": 2,
  "stats": { "total": 11, "active": 11, "revived": 0, "lost": 0, "new_release": 3 },
  "repos": [{
    "id": 123456789,                    // GitHub 数字 id，跨改名稳定，UI 主键用它
    "full_name": "N3urda/hongguoTV",
    "owner": "N3urda",
    "description": "...",
    "stars": 1883, "forks": 120, "language": "Kotlin",
    "repo_kind": "SOURCE",              // RELEASE_ONLY | MIXED | SOURCE
    "source": "seed",                   // seed | discovered
    "pushed_at": "2026-11-28T05:59:00Z",
    "gap_days": 0.3,
    "state": "ACTIVE",                  // ACTIVE | STALE | REVIVED | LOST
    "last_notified_pushed_at": null,
    "latest_release": { "tag": "v1.2.3", "published_at": "...", "is_new": true,
                        "assets": [{ "name": "...", "size": 10485760,
                                     "download_count": 1234, "url": "https://..." }] },
    "commits": [{ "sha": "abc1234", "message": "...", "date": "..." }],
    "hits": { "P0": ["v1_"], "P1": ["1080p"], "P2": [] },
    "error": null
  }],
  "rejected": [{ "full_name": "x/y", "reason": "fork" }]
}
```

约定：时间一律 ISO8601 带 `+08:00`；数组按 `pushed_at` 倒序；
`error` 非 null 时其余字段允许为 null，**UI 侧必须能处理**。

### 两处对 spec 的补充（都是加法，不破坏既有字段）

1. `scan_state.json` 存 `run_index` 与 Release 基线。放这里而不是 `data.json`，
   是为了让连续两次 run 的 `data.json` 除 `generated_at` 外完全一致（幂等验收项）。
2. 每个 repo 多了 `renamed_from` 字段（改名时非 null），日报会标「已改名」。

## 部署

```bash
# 1) 上传（幂等，可反复跑；不需要 git）
python setup_repo.py dong20210702/guo

# 2) 配 Secret（唯一必配项）
#    Settings → Secrets and variables → Actions → New repository secret
#    NTFY_TOPIC = hg-<12 位以上随机串>
python -c "import uuid;print('hg-'+uuid.uuid4().hex[:12])"

# 3) 手动跑一次验证整条链路
#    Actions → Scan → Run workflow
```

> ⚠️ ntfy.sh 公共实例上 topic 可被任意订阅，**不要把 topic 写进代码或 README**，
> 只放 Secret。想更私密就自建 ntfy 实例，改 `config.json` 的 `ntfy.server`。

## 本地验证

```bash
pip install -r requirements.txt

# dry-run：不写文件、不推送、不推进状态，只报「扫了多少 / 命中多少 / 会推几条」
GITHUB_TOKEN=ghp_xxx python scanner.py --dry-run

# 幂等/排障：跳过增量发现（发现阶段每轮都会补新候选，天然不可复现）
GITHUB_TOKEN=ghp_xxx python scanner.py --no-discover

# 真跑（会覆盖 data.json / REPORT.md / scan_state.json）
GITHUB_TOKEN=ghp_xxx NTFY_TOPIC=hg-xxx python scanner.py

# 黑名单复审 dry-run：只打印候选统计，不落盘、不推进游标
GITHUB_TOKEN=ghp_xxx python scanner.py --recheck --dry-run

# 黑名单复审真跑（只写 recheck.json / RECHECK.md / recheck_state.json，不动白名单）
GITHUB_TOKEN=ghp_xxx python scanner.py --recheck
```

本地真跑记得 `git checkout -- data.json REPORT.md scan_state.json` 收回，
免得把本地时间戳的版本提交上去。

## 幂等性实测结论

连续两次 run 的 `data.json` 只有三类差异，都不是逻辑抖动：

| 字段 | 差异原因 |
|---|---|
| `generated_at` | 每轮必然不同（验收时排除） |
| `download_count` | 外部真实变化——几十秒内确实有人在下载 |
| `stars` | 同上，有人点星 |
| `gap_days` | 时间漂移，已从 2 位精度降到 1 位把窗口缩 10 倍 |

排除这三类后两次 run 逐字节相同，说明没有随机字段、没有时间抖动。

## 容错

- 每个仓库独立 `try/except`，单个 404 / 改名 / 私有化只写 `error` 字段，不中断整轮。
- 改名：`/repos/{old}` 返回 301，脚本跟到新名字，写回 `config.json`，日报标「已改名」。
- 原子写：`data.json.tmp` → `os.replace`，run 中途崩了不会污染上一版基线。
- 主配额打空（`X-RateLimit-Remaining: 0`）→ 中断本轮，`exit 1` 让 Actions 变红，数据保持上一版。
- commit 前 `git pull --rebase --autostash`，避免与手动触发的 run 冲突。

## 已知噪声

P0 里的 `sign` / `sig` 是子串匹配，会命中 `design`、`assign`、`signature` 这类词。
这是 spec 里明确要求的关键词表，暂时保留；如果噪声太多，把 `sig` 删掉只留 `sign`
会略有改善。改关键词只需动 `config.json`。

## 许可

个人自用。仅索引 GitHub 公开仓库的元数据，不托管、不分发任何第三方产物。
