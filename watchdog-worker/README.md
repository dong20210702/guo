# SourceRadar 外部看门狗

## 它解决什么

GitHub Actions 的 `schedule` 会**整段静默**。2026-12-16 实测：北京时间
19:45 → 22:51 整整 3 小时，`Scan`、仓库内 `Watchdog`、`Watchdog B` 全部 0 次运行。
根因是它们共用 GitHub 自己的调度器——调度器一旦不投递，连"检查是否该补跑"的
看门狗也不会被唤醒。用 GitHub 兜底 GitHub 是同源失效，兜不住。

本 Worker 跑在 **Cloudflare Cron Trigger** 上，调度器与 GitHub 完全独立。
GitHub 整段静默时它照常每分钟被唤醒，发现快照陈旧就用 PAT 补触发一次 Scan。

## 逻辑（与仓库内 watchdog.yml 一致）

1. `contents` API 直读原始 `data-lite.json`，绕开 raw/jsDelivr 的 CDN 缓存；
2. `generated_at` 距今 < 3 小时 → 数据新鲜，跳过；
3. 已有 Scan 在 `in_progress` / `queued` → 跳过，不重复触发；
4. 用 PAT `POST /actions/workflows/scan.yml/dispatches` 补触发（204 = 成功）。

Cron 为 `6,36 * * * *`（UTC，每小时 :06 / :36 两次），刻意与 GitHub 侧的
`:09/:24/:39/:54` 和偶数小时 `:17` 错峰。

## 部署（一次性，约 3 分钟）

### 前置
- 一个 Cloudflare 账号（免费即可）。
- 一个 GitHub PAT：**repo** + **workflow** 权限（和仓库 Secret `DISPATCH_TOKEN`
  同类；GITHUB_TOKEN 无法触发另一个 workflow，必须用 PAT）。

### 步骤 A：Cloudflare 控制台（推荐，不用装任何工具）

1. 打开 <https://dash.cloudflare.com> → **Workers & Pages** → **Create** → **Worker** → **Start with Hello World!**
2. 名字随意，例如 `sourceradar-external-watchdog` → **Deploy**。
3. 进入该 Worker → **Edit code**，把 `src/index.js` 全文粘贴替换 → **Deploy**。
4. **Settings → Variables and Secrets** 添加两个 Secret：
   - `GH_PAT` = 上面的 GitHub PAT
   - `ADMIN_KEY` = 一个自定义随机串（仅用于手动自测）
5. **Settings → Triggers → Cron Triggers** 添加：`6,36 * * * *`
6. 自测：浏览器打开 `https://<你的worker域名>/?key=<ADMIN_KEY>`。
   当前数据新鲜时应返回：
   ```json
   { "ok": true, "action": "skip", "reason": "数据新鲜", "hours": 0.xx }
   ```
   若返回 `action: dispatch` 且 `ok: true`，说明已成功补触发一次 Scan。

### 步骤 B：本地 wrangler（可选）

```bash
cd watchdog-worker
npx wrangler login
npx wrangler secret put GH_PAT       # 粘贴 PAT
npx wrangler secret put ADMIN_KEY    # 自定义随机串
npx wrangler deploy
```

`wrangler.toml` 已包含 Cron 配置，deploy 时一并生效。

## 安全

- PAT 只作为 Cloudflare Worker Secret 保存，**不进源码、不进日志**。
- 手动测试入口需要 `ADMIN_KEY`，公网无法随意触发扫描。
- 仓库里现有的 `DISPATCH_TOKEN` Secret 保持不变，外部 Worker 用独立 PAT，
  便于单独吊销。

## 验证自动触发是否生效

部署后等下一个 `:06` 或 `:36`（UTC），到仓库 Actions 页面看是否按点出现
`Scan` 的 `workflow_dispatch` 运行记录；或看 `data.json` 的 `generated_at`
是否在 GitHub 静默期间仍被刷新。

本机已用真实 GitHub API 验证过读取、新鲜度判断、运行中 Scan 检查三条路径；
Cloudflare 侧的实际部署与 Cron 投递需用户完成步骤 A/B 后观察。
