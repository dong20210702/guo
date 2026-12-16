/**
 * SourceRadar 外部看门狗 —— 与 GitHub Actions 调度器不同源。
 *
 * 为什么需要它：GitHub Actions 的 schedule 会整段静默（实测 2026-12-16
 * 北京 19:45→22:51 三小时内 Scan / Watchdog / Watchdog B 全部 0 次运行）。
 * 仓库内的 watchdog 也是 schedule 触发，和 Scan 同一个调度器，整段静默时
 * 一起失效。这个 Worker 跑在 Cloudflare 的 Cron Trigger 上，调度器与 GitHub
 * 完全独立，才能兜住「GitHub 整段不投递」这种故障。
 *
 * 逻辑与仓库内 watchdog.yml 一致：
 *   1. contents API 直读原始 data-lite.json（绕开 raw/jsDelivr CDN 缓存）
 *   2. generated_at 距今 < 3h → 新鲜，跳过
 *   3. 已有 Scan 在 in_progress/queued → 跳过（防重复）
 *   4. 用 PAT dispatch scan.yml（GITHUB_TOKEN 无法触发另一个 workflow）
 *
 * 凭据：PAT 存 Cloudflare Worker 的 secret（GH_PAT），不进源码、不进日志。
 */

const REPO = 'dong20210702/guo';
const STALE_HOURS = 3;
const GH_API = 'https://api.github.com';

function headers(pat, accept = 'application/vnd.github+json') {
  return {
    'Accept': accept,
    'Authorization': `token ${pat}`,
    'User-Agent': 'sr-external-watchdog',
    // contents API 默认可被边缘缓存；加 no-cache 确保拿到最新 generated_at
    'Cache-Control': 'no-cache',
  };
}

async function check(env) {
  const pat = env.GH_PAT;
  if (!pat) return { ok: false, reason: 'GH_PAT secret 未配置' };

  // 1) 直读原始文件（raw accept），绕开 raw/jsDelivr 的 CDN 缓存
  let data;
  try {
    const resp = await fetch(
      `${GH_API}/repos/${REPO}/contents/data-lite.json?ref=main`,
      { headers: headers(pat, 'application/vnd.github.raw+json') },
    );
    if (!resp.ok) return { ok: false, reason: `读取快照 HTTP ${resp.status}` };
    data = await resp.json();
  } catch (e) {
    return { ok: false, reason: `读取快照异常 ${e.message}` };
  }

  const gen = Date.parse(data.generated_at);
  if (!Number.isFinite(gen)) return { ok: false, reason: 'generated_at 解析失败' };
  const hours = (Date.now() - gen) / 3_600_000;
  console.log(`generated_at=${data.generated_at} 距今 ${hours.toFixed(2)}h`);

  if (hours < STALE_HOURS) {
    return { ok: true, action: 'skip', reason: '数据新鲜', hours: +hours.toFixed(2) };
  }

  // 2) 已有 Scan 在跑/排队则不重复 dispatch
  try {
    const resp = await fetch(
      `${GH_API}/repos/${REPO}/actions/runs?status=in_progress&per_page=50`,
      { headers: headers(pat) },
    );
    if (resp.ok) {
      const body = await resp.json();
      if (body.workflow_runs?.some((r) => r.name === 'Scan')) {
        return { ok: true, action: 'skip', reason: '已有 Scan in_progress', hours: +hours.toFixed(2) };
      }
    }
    const resp2 = await fetch(
      `${GH_API}/repos/${REPO}/actions/runs?status=queued&per_page=50`,
      { headers: headers(pat) },
    );
    if (resp2.ok) {
      const body2 = await resp2.json();
      if (body2.workflow_runs?.some((r) => r.name === 'Scan')) {
        return { ok: true, action: 'skip', reason: '已有 Scan queued', hours: +hours.toFixed(2) };
      }
    }
  } catch (e) {
    console.log(`检查运行中 Scan 失败（继续 dispatch）: ${e.message}`);
  }

  // 3) 用 PAT 补触发
  try {
    const resp = await fetch(
      `${GH_API}/repos/${REPO}/actions/workflows/scan.yml/dispatches`,
      {
        method: 'POST',
        headers: { ...headers(pat), 'Content-Type': 'application/json' },
        body: JSON.stringify({ ref: 'main' }),
      },
    );
    // 204 No Content = dispatch 成功
    return {
      ok: resp.status === 204,
      action: 'dispatch',
      status: resp.status,
      hours: +hours.toFixed(2),
    };
  } catch (e) {
    return { ok: false, reason: `dispatch 异常 ${e.message}`, hours: +hours.toFixed(2) };
  }
}

export default {
  // Cron Trigger 入口
  async scheduled(controller, env, ctx) {
    const result = await check(env);
    console.log('scheduled:', JSON.stringify(result));
    ctx.waitUntil(Promise.resolve());
  },

  // 手动触发入口：GET /?key=<ADMIN_KEY> 用于部署后立即自测。
  // ADMIN_KEY 也是 secret，避免公网任何人都能触发扫描。
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (env.ADMIN_KEY && url.searchParams.get('key') === env.ADMIN_KEY) {
      const result = await check(env);
      return new Response(JSON.stringify(result, null, 2), {
        headers: { 'Content-Type': 'application/json; charset=utf-8' },
      });
    }
    return new Response('SourceRadar external watchdog. Add ?key=<ADMIN_KEY> to test.', {
      headers: { 'Content-Type': 'text/plain; charset=utf-8' },
    });
  },
};
