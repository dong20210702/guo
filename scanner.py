#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""scanner.py — GitHub 第三方短剧客户端「更新情报」扫描器。

一次 run 产出三样东西（缺一即未完成）：
  1. data.json  — 结构化全量快照，同时充当下一轮 diff 的基线
  2. REPORT.md  — 人读日报，按「P0 命中 → 新 Release → 其余」分档
  3. ntfy 推送  — 只在 P0 命中 / 复活 / 新 Release 时推，多条合并成一条

依赖：requests + 标准库（不用 PyGithub，本项目没有用到它的独有能力）。

设计要点（踩过的坑，改代码前先读）：
  · 通知必须边沿触发，不能电平触发（否则复活仓库会连发 12 条）。
  · P0 通知只看「本轮新增」的提交，否则最近 20 条提交里的老 P0 会每轮复读。
  · 增量搜索必须按 TIER 分级，禁止单独使用 `cenc in:name,description`（1371 条，绝大多数无关）。
  · 所有面向人的时间字符串走 Asia/Shanghai，别直接用 UTC 日期（UTC 16:00 已是北京次日 00:00）。
  · data.json 必须原子写（tmp + os.replace），中途崩了不能污染上一版基线。
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Iterable
from zoneinfo import ZoneInfo

import requests

# ---------------------------------------------------------------- 常量

API_ROOT = "https://api.github.com"
TZ = ZoneInfo("Asia/Shanghai")
SCHEMA_VERSION = 2

DAY = 86400.0

# 关键词分级（config.json 里的 keywords 优先，这里是缺省兜底）
P0_DEFAULT = [
    "cenc", "widevine", "drm", "mp4decrypt", "shaka", "pssh", "kid", "key_id",
    "v1_", "video_model", "video_detail", "medusa", "klink_egdi", "bookapi",
    "directory", "100001", "sign", "sig", "x-bogus", "ttwid",
    "签名", "解密", "取流", "接口变更",
]
P1_DEFAULT = [
    "1080p", "4k", "hdr", "倍速", "投屏", "dlna", "下载", "预读", "缓存", "免广告",
    "断点续传", "字幕", "选集", "连播",
]
P2_DEFAULT = [
    "apk", "arm64", "v7a", "x86", "portable", "免安装", "绿色版",
]

# 「只动版本号」的提交标题判定（这里可以用正则，因为它不是关键词匹配）
_VERSIONISH = re.compile(
    r"^(?:v?\d+(?:\.\d+)*[a-z]?|bump(?:ed)? (?:to )?v?\d.*|release v?\d.*|"
    r"update (?:to )?v?\d.*|版本.*|发布.*|re-?release.*)$",
    re.I,
)


# ---------------------------------------------------------------- 基础工具


def now_utc() -> datetime:
    """当前时间（aware UTC）。不花额度。"""
    return datetime.now(timezone.utc)


def parse_ts(ts: Any) -> datetime | None:
    """解析 GitHub 的 ISO8601（`...Z`）；失败返回 None。不花额度。"""
    if not ts or not isinstance(ts, str):
        return None
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00")).astimezone(timezone.utc)
    except ValueError:
        return None


def iso_bj(dt: datetime | None = None) -> str:
    """统一输出成 +08:00 的 ISO8601（写进 data.json 的唯一时间格式）。"""
    return (dt or now_utc()).astimezone(TZ).isoformat(timespec="seconds")


def to_bj(ts: Any, fmt: str = "%Y-%m-%d %H:%M") -> str:
    """把任意时间字符串/对象格式化成北京时间；失败返回「—」。"""
    dt = parse_ts(ts) if not isinstance(ts, datetime) else ts
    if dt is None:
        return "—"
    return dt.astimezone(TZ).strftime(fmt)


def age_days(ts: Any, now: datetime) -> float | None:
    """时间戳距 now 的天数（正数=过去）；失败返回 None。"""
    dt = parse_ts(ts) if not isinstance(ts, datetime) else ts
    if dt is None:
        return None
    return (now - dt).total_seconds() / DAY


def load_json(path: Path) -> dict | None:
    """读 JSON；不存在/坏文件返回 None（不抛，让调用方决定兜底）。不花额度。"""
    try:
        with path.open("r", encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else None
    except (OSError, json.JSONDecodeError):
        return None


def write_json_atomic(path: Path, payload: Any, compact: bool = False) -> None:
    """原子写：先写 .tmp 再 os.replace。中途崩溃不会留下半截文件。

    compact=True 时不缩进 —— 精简快照是给弱网 App 下载的，缩进带来的空格
    能占到三成体积，没必要为「人看着舒服」牺牲传输时间。
    """
    tmp = path.with_suffix(path.suffix + ".tmp")
    with tmp.open("w", encoding="utf-8", newline="\n") as f:
        if compact:
            json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
        else:
            json.dump(payload, f, ensure_ascii=False, indent=2)
        f.write("\n")
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def write_text_atomic(path: Path, text: str) -> None:
    """同上，用于 REPORT.md。"""
    tmp = path.with_suffix(path.suffix + ".tmp")
    with tmp.open("w", encoding="utf-8", newline="\n") as f:
        f.write(text)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def log(msg: str) -> None:
    """stderr 打日志（stdout 留给 --dry-run 的结构化输出）。"""
    print(msg, file=sys.stderr, flush=True)


# ---------------------------------------------------------------- 关键词


class KeywordBook:
    """三级关键词表。匹配方式：小写化后子串匹配，绝不用正则（`c++`/`v1_` 会误伤）。"""

    def __init__(self, cfg: dict):
        kw = cfg.get("keywords") or {}
        self.p0 = [str(k) for k in (kw.get("P0") or P0_DEFAULT)]
        self.p1 = [str(k) for k in (kw.get("P1") or P1_DEFAULT)]
        self.p2 = [str(k) for k in (kw.get("P2") or P2_DEFAULT)]
        # 预小写，避免每条文本重复分配
        self._p0l = [(k, k.lower()) for k in self.p0]
        self._p1l = [(k, k.lower()) for k in self.p1]
        self._p2l = [(k, k.lower()) for k in self.p2]

    @staticmethod
    def _scan(pairs: list[tuple[str, str]], blob: str) -> list[str]:
        return [orig for orig, low in pairs if low in blob]

    def match(self, texts: Iterable[str]) -> dict[str, list[str]]:
        """命中结果按 P0/P1/P2 分组，保留关键词表里的原始顺序（保证两次 run 输出顺序一致）。"""
        blob = "\n".join(t.lower() for t in texts if t)
        return {
            "P0": self._scan(self._p0l, blob),
            "P1": self._scan(self._p1l, blob),
            "P2": self._scan(self._p2l, blob),
        }

    def has_p0(self, text: str) -> bool:
        """名称/描述粗筛用（准入判定），只判断是否存在 P0 词。"""
        low = (text or "").lower()
        return any(low_kw in low for _orig, low_kw in self._p0l)


# ---------------------------------------------------------------- HTTP 层


class RateLimitExceeded(RuntimeError):
    """主配额彻底打空（X-RateLimit-Remaining: 0）。整轮应中断并保留上一版数据。"""


class Guard:
    """请求节流器。目标是 >50 个仓库时在请求之间 sleep，避免 secondary rate limit。

    注意：secondary rate limit 的表现是 403 + body 含 "secondary rate limit"，
    会锁 1~5 分钟；比主动 sleep 0.2s 贵得多。
    """

    def __init__(self, every: int, sleep_sec: float):
        self.every = max(1, every)
        self.sleep_sec = sleep_sec
        self.calls = 0

    def __call__(self) -> None:
        self.calls += 1
        if self.sleep_sec > 0 and self.calls % self.every == 0:
            time.sleep(self.sleep_sec)


def make_session(token: str | None) -> requests.Session:
    """构造会话。token 为空时退化成匿名（core 60/h，只够扫 ≤20 个仓库一轮）。"""
    s = requests.Session()
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "guo-intel-scanner/1.0",
    }
    if token:
        headers["Authorization"] = f"token {token}"
    s.headers.update(headers)
    return s


def api_get(
    session: requests.Session,
    url: str,
    params: dict | None = None,
    *,
    allow_redirects: bool = True,
    guard: Callable[[], None] | None = None,
) -> requests.Response:
    """core 额度 1 次（/search/* 走独立的 search 额度）。

    对 secondary rate limit 做退避重试（最多 3 次），5xx 同理；
    其余状态码原样返回给调用方判断（404/301/409 都是业务信号，不是异常）。
    """
    delay = 0.0
    for attempt in range(4):
        if delay:
            time.sleep(delay)
        if guard:
            guard()
        try:
            r = session.get(url, params=params, timeout=25, allow_redirects=allow_redirects)
        except requests.RequestException as exc:
            delay = 2.0 * (attempt + 1)
            log(f"  ! 网络异常 {url}: {exc}（{delay:.0f}s 后重试）")
            continue

        if r.status_code in (403, 429):
            body = (r.text or "")[:500].lower()
            remaining = r.headers.get("X-RateLimit-Remaining")
            if "secondary rate limit" in body or "abuse detection" in body:
                wait = _retry_after(r, default=60)
                log(f"  ! secondary rate limit，等待 {wait}s 后重试（{url}）")
                delay = min(wait, 65)
                continue
            if remaining == "0":
                raise RateLimitExceeded(
                    f"core 配额耗尽（reset={r.headers.get('X-RateLimit-Reset')}）"
                )
            return r
        if 500 <= r.status_code < 600:
            delay = 2.0 * (attempt + 1)
            log(f"  ! HTTP {r.status_code}，{delay:.0f}s 后重试（{url}）")
            continue
        return r

    raise requests.RequestException(f"重试耗尽: {url}")


def _retry_after(r: requests.Response, default: int = 60) -> int:
    """解析 Retry-After（秒）；拿不到就用缺省值。"""
    raw = r.headers.get("Retry-After")
    if raw and raw.isdigit():
        return max(1, int(raw))
    return default


# ---------------------------------------------------------------- 单仓库抓取


def fetch_repo_meta(
    session: requests.Session, full_name: str, guard: Callable[[], None]
) -> tuple[str, dict | None, str | None]:
    """core 额度 1 次（改名时 2 次）。读 full_name/id/pushed_at/stars/language/archived/default_branch。

    显式 allow_redirects=False：GitHub 对改名仓库返回 301，
    这样才能把「改名」和「真 404」区分开，并把新名字写回配置。
    返回 (status, payload, relocated_from)。
    """
    r = api_get(session, f"{API_ROOT}/repos/{full_name}", allow_redirects=False, guard=guard)

    if r.status_code in (301, 302, 307, 308):
        location = r.headers.get("Location") or ""
        if not location:
            return "error", None, None
        r2 = api_get(session, location, guard=guard)
        if r2.status_code == 200:
            return "ok", r2.json(), full_name
        return ("gone" if r2.status_code == 404 else "error"), None, full_name

    if r.status_code == 200:
        return "ok", r.json(), None
    if r.status_code == 404:
        return "gone", None, None
    if r.status_code in (403, 451):
        # 私有化 / DMCA / 被限制：一律当失联，但不中断整轮
        return "gone", None, None
    return "error", None, None


def fetch_releases(
    session: requests.Session, full_name: str, per_page: int, guard: Callable[[], None]
) -> list[dict] | None:
    """core 额度 1 次。读 tag_name/name/body/published_at/assets。

    404（仓库没有 release 或已删）返回空列表而不是错误——它不是故障。
    """
    r = api_get(
        session,
        f"{API_ROOT}/repos/{full_name}/releases",
        params={"per_page": per_page},
        guard=guard,
    )
    if r.status_code == 200:
        try:
            data = r.json()
        except ValueError:
            return []
        return data if isinstance(data, list) else []
    if r.status_code == 404:
        return []
    return None


def fetch_commits(
    session: requests.Session, full_name: str, per_page: int, guard: Callable[[], None]
) -> list[dict] | None:
    """core 额度 1 次。读 sha / commit.message / commit.author.date。

    空仓库返回 409，当空列表处理，不算失败。
    """
    r = api_get(
        session,
        f"{API_ROOT}/repos/{full_name}/commits",
        params={"per_page": per_page},
        guard=guard,
    )
    if r.status_code == 200:
        try:
            data = r.json()
        except ValueError:
            return []
        return data if isinstance(data, list) else []
    if r.status_code in (409, 404):
        return []
    return None


def fetch_readme(
    session: requests.Session, full_name: str, max_chars: int = 20000
) -> str:
    """读 README 正文做技术分档判定。走 raw.githubusercontent.com，不消耗 core 额度。

    失败（无 README / 网络抖）一律返回空串，绝不让分档判定中断扫描。
    只取开头 max_chars 字符——技术信号（cenc/moov/aes-ctr）几乎都在前段。
    """
    for branch in ("main", "master"):
        try:
            r = session.get(
                f"https://raw.githubusercontent.com/{full_name}/{branch}/README.md",
                timeout=20,
            )
            if r.status_code == 200 and r.text:
                return r.text[:max_chars].lower()
        except requests.RequestException:
            pass
    return ""


def classify_repo_kind(meta: dict, commits: list[dict], asset_total: int) -> str:
    """0 次请求。RELEASE_ONLY 的仓库读 commit 只会得到 "v1.2.3"，别浪费额度。

    判定优先级与设计文档一致：
      language is None                       → RELEASE_ONLY（纯发版仓库）
      近 20 条提交 >70% 只动版本号            → RELEASE_ONLY
      有语言 + 资产较多                       → MIXED
      其余                                    → SOURCE
    """
    if not meta.get("language"):
        return "RELEASE_ONLY"

    msgs = []
    for c in commits:
        msg = ((c.get("commit") or {}).get("message") or "").strip()
        if msg:
            msgs.append(msg.splitlines()[0].strip())

    if len(msgs) >= 3:
        versionish = sum(1 for m in msgs if _VERSIONISH.match(m))
        if versionish / len(msgs) > 0.7:
            return "RELEASE_ONLY"

    if asset_total >= 3:
        return "MIXED"
    return "SOURCE"


def simplify_commits(raw: list[dict], limit: int = 20) -> list[dict]:
    """压成 data.json 需要的形状；顺带过滤掉 GitHub 的合并提交噪声。不花额度。"""
    out: list[dict] = []
    for c in raw[:limit]:
        inner = c.get("commit") or {}
        msg = (inner.get("message") or "").strip()
        if not msg:
            continue
        out.append(
            {
                "sha": (c.get("sha") or "")[:7],
                "message": msg.splitlines()[0].strip(),
                "date": ((inner.get("author") or {}).get("date") or ""),
            }
        )
    return out


def simplify_release(raw: dict | None, baseline_tag: str | None) -> dict | None:
    """压成 data.json 需要的形状，并算出 is_new（相对上一轮基线）。

    is_new 的语义是「本轮相对上轮是不是新 Release」，因此基线存在才判新；
    首次见到某个仓库时 is_new=False，否则第一次 run 会把 11 个仓库全标成新版。
    """
    if not raw:
        return None
    tag = raw.get("tag_name") or ""
    assets = []
    for a in raw.get("assets") or []:
        assets.append(
            {
                "name": a.get("name") or "",
                "size": a.get("size") or 0,
                "download_count": a.get("download_count") or 0,
                "url": a.get("browser_download_url") or "",
            }
        )
    is_new = bool(baseline_tag) and tag != baseline_tag and tag != ""
    return {
        "tag": tag,
        "published_at": raw.get("published_at") or raw.get("created_at") or "",
        "is_new": is_new,
        # GitHub 原生预发布标记。很多 DIY 客户端并不勾这个框，而是把 beta/local
        # 直接写进 tag，所以 App 侧还会按 tag 名推断，这里是权威值优先。
        "prerelease": bool(raw.get("prerelease")),
        "draft": bool(raw.get("draft")),
        "assets": assets,
        # 以下三项只在内存里用于关键词与报告，落盘前会剥掉
        # （_body 会先截一段转存成 body，供 App 的活动流卡片显示）
        "_body": raw.get("body") or "",
        "_name": raw.get("name") or "",
        "_html_url": raw.get("html_url") or "",
    }


def truncate_notes(text: str, limit: int = 320) -> str:
    """Release 正文只留开头一段。

    卡片上最多显示四五行，而有的仓库 notes 上万字 —— 全量塞进 data.json
    会让文件从 130KB 涨到 1MB 以上，弱网下等于把 App 刷新的成功率砍掉。
    """
    t = (text or "").strip()
    if not t:
        return ""
    if len(t) <= limit:
        return t
    return t[:limit].rstrip() + "…"


# ---------------------------------------------------------------- 状态机


def classify_state(
    prev_repo: dict | None, pushed_at: str | None, archived: bool, gone: bool, now: datetime
) -> str:
    """0 次请求。4 态判定：LOST / REVIVED / ACTIVE / STALE。

    gap  = 上一轮看到的 pushed_at 距今
    fresh= 本轮 pushed_at 距今

    阈值用 21 天而不是 60 天：这类仓库极度活跃（种子全部 3 天内有推送），
    60 天等于永远不触发复活。
    """
    if gone or archived:
        return "LOST"

    fresh = age_days(pushed_at, now)
    if fresh is None:
        return "STALE"

    prev_pushed = (prev_repo or {}).get("pushed_at")
    gap = age_days(prev_pushed, now) if prev_pushed else fresh

    if gap is not None and gap >= 21 and fresh < 1.0:
        return "REVIVED"
    if fresh < 21:
        return "ACTIVE"
    return "STALE"


# ---------------------------------------------------------------- 单仓库扫描


def scan_repo(
    session: requests.Session,
    entry: dict,
    prev_repo: dict | None,
    book: KeywordBook,
    cfg: dict,
    guard: Callable[[], None],
    release_baseline: dict,
) -> tuple[dict, list[dict]]:
    """扫描单个仓库，返回 (record, alerts)。额度：2~3 次 core。

    record 严格按 schema；alerts 是这轮需要推送的条目（可能为空）。
    """
    req = cfg.get("request") or {}
    per_page_commits = int(req.get("commits_per_page", 20))
    per_page_releases = int(req.get("releases_per_page", 3))

    full_name = entry["full_name"]
    now = now_utc()

    record: dict[str, Any] = {
        "id": None,
        "full_name": full_name,
        "owner": full_name.split("/")[0] if "/" in full_name else "",
        "description": "",
        "stars": 0,
        "forks": 0,
        "language": None,
        "repo_kind": "SOURCE",
        "source": entry.get("source", "seed"),
        "pushed_at": None,
        "gap_days": None,
        "state": "STALE",
        "last_notified_pushed_at": (prev_repo or {}).get("last_notified_pushed_at"),
        "latest_release": None,
        "commits": [],
        "hits": {"P0": [], "P1": [], "P2": []},
        "tier": "C",
        "tier_signals": [],
        "error": None,
        "renamed_from": None,
    }

    # --- 1) 元数据（core 1 次）
    status, meta, relocated_from = fetch_repo_meta(session, full_name, guard)
    if relocated_from:
        record["renamed_from"] = relocated_from
    if status == "gone":
        record["state"] = "LOST"
        record["error"] = "404 已失联（删除 / 私有化 / 被限制）"
        return record, []
    if status != "ok" or not meta:
        record["state"] = "LOST"
        record["error"] = "元数据获取失败"
        return record, []

    record.update(
        {
            "id": meta.get("id"),
            "full_name": meta.get("full_name") or full_name,
            "owner": (meta.get("owner") or {}).get("login") or record["owner"],
            "description": meta.get("description") or "",
            "stars": meta.get("stargazers_count") or 0,
            "forks": meta.get("forks_count") or 0,
            "language": meta.get("language"),
            "pushed_at": meta.get("pushed_at"),
            "archived": bool(meta.get("archived")),
        }
    )
    actual_name = record["full_name"]

    # --- 2) 最新 3 个 Release（core 1 次）
    raw_releases = fetch_releases(session, actual_name, per_page_releases, guard)
    if raw_releases is None:
        record["error"] = "releases 获取失败"
        raw_releases = []
    asset_total = sum(len(r.get("assets") or []) for r in raw_releases)

    # --- 3) 最近提交（core 1 次）；纯发版仓库跳过，省 1 次额度
    kind_preview = classify_repo_kind(meta, [], asset_total)
    if kind_preview == "RELEASE_ONLY":
        raw_commits: list[dict] = []
    else:
        raw_commits = fetch_commits(session, actual_name, per_page_commits, guard) or []

    record["repo_kind"] = classify_repo_kind(meta, raw_commits, asset_total)
    record["commits"] = simplify_commits(raw_commits, per_page_commits)

    # --- 4) Release 归一 + is_new
    baseline_tag = release_baseline.get(str(record["id"])) or release_baseline.get(actual_name)
    latest = simplify_release(raw_releases[0] if raw_releases else None, baseline_tag)
    record["latest_release"] = latest

    # --- 5) 状态机
    gap = age_days(record["pushed_at"], now)
    # 保留 1 位：2 位在两次 run 相隔几十秒时会出现 0.04→0.05 这类无意义抖动
    record["gap_days"] = round(gap, 1) if gap is not None else None
    record["state"] = classify_state(
        prev_repo,
        record["pushed_at"],
        bool(record.get("archived")),
        gone=False,
        now=now,
    )

    # --- 6) 关键词命中（全量，供 REPORT 与 UI 展示）
    texts = [c["message"] for c in record["commits"]]
    if latest:
        texts.append(latest["_name"])
        texts.append(latest["_body"])
        texts.extend(a["name"] for a in latest["assets"])
    record["hits"] = book.match(texts)

    # --- 6b) 技术分档（README 走 raw，不耗 core 额度；失败退化成只用描述+P0）
    tc = cfg.get("tech_tier") or {}
    max_chars = int(tc.get("README_MAX_CHARS", 20000))
    readme = fetch_readme(session, actual_name, max_chars)
    tier, tier_signals = classify_tier(
        record["description"], readme, record["hits"].get("P0") or [], cfg
    )
    record["tier"] = tier
    record["tier_signals"] = tier_signals

    # --- 7) 边沿触发：只认「本轮新增」的动静
    alerts = decide_alerts(record, prev_repo, latest, book, cfg, now)

    # 落盘前剥掉内部字段。但正文要先截一段留下来 —— App 首页「有新版」是
    # GitHub 探索页那种活动流，卡片上要显示 release notes 的前几行。
    # 全量存会让 data.json 膨胀好几倍（有的仓库 notes 上万字），只留开头。
    if latest:
        latest["body"] = truncate_notes(latest["_body"])
        latest["html_url"] = latest.get("_html_url") or (
            f"https://github.com/{record['full_name']}/releases/tag/{latest['tag']}"
            if latest.get("tag") else ""
        )
        latest.pop("_body", None)
        latest.pop("_name", None)
        latest.pop("_html_url", None)
    record.pop("archived", None)
    return record, alerts


def decide_alerts(
    record: dict,
    prev_repo: dict | None,
    latest: dict | None,
    book: KeywordBook,
    cfg: dict,
    now: datetime,
) -> list[dict]:
    """0 次请求。判定本轮要不要推，以及推什么。

    三条边沿触发规则（全部要求「跟上轮不一样」）：
      A. REVIVED 且 pushed_at != last_notified_pushed_at  → urgent，推完立刻写回
      B. 本轮新增提交里命中 P0                            → urgent
      C. 出现新 Release                                    → high（gap>=7d 时降为 default）

    §7 的坑：P0 如果看全部 20 条提交，老提交里的 `v1_` 会每轮复读，
    所以 B 只看 date > 上轮 pushed_at 的提交。
    """
    thresholds = cfg.get("thresholds") or {}
    revived_gap = float(thresholds.get("revived_gap_days", 21))
    release_gap = float(thresholds.get("release_gap_days", 7))

    alerts: list[dict] = []
    prev_pushed = parse_ts((prev_repo or {}).get("pushed_at"))
    cur_pushed = parse_ts(record.get("pushed_at"))

    # A. 复活
    if record["state"] == "REVIVED" and record.get("pushed_at"):
        if record["pushed_at"] != (prev_repo or {}).get("last_notified_pushed_at"):
            alerts.append(
                {
                    "kind": "REVIVED",
                    "priority": "urgent",
                    "reason": f"停更 {age_days((prev_repo or {}).get('pushed_at'), now) or 0:.1f} 天后复活",
                    "hits": [],
                }
            )
            record["last_notified_pushed_at"] = record["pushed_at"]

    # B. 本轮新增提交的 P0 命中
    fresh_msgs = []
    for c in record["commits"]:
        cdt = parse_ts(c.get("date"))
        if cdt is None:
            continue
        if prev_pushed is None or cdt > prev_pushed:
            fresh_msgs.append(c["message"])
    fresh_p0 = book.match(fresh_msgs)["P0"] if fresh_msgs else []
    if fresh_p0:
        alerts.append(
            {"kind": "P0", "priority": "urgent", "reason": "新增提交命中 P0 关键词", "hits": fresh_p0}
        )

    # C. 新 Release
    if latest and latest.get("is_new"):
        gap = age_days(record.get("pushed_at"), now)
        priority = "default" if (gap is not None and gap >= release_gap) else "high"
        alerts.append(
            {
                "kind": "RELEASE",
                "priority": priority,
                "reason": f"新版本 {latest.get('tag')}",
                "hits": [],
            }
        )

    # 同一仓库多条命中合并成一条 alert，避免推送里重复出现同一个名字
    if len(alerts) > 1:
        kinds = [a["kind"] for a in alerts]
        hits: list[str] = []
        for a in alerts:
            for h in a["hits"]:
                if h not in hits:
                    hits.append(h)
        priority = "urgent" if any(a["priority"] == "urgent" for a in alerts) else alerts[0]["priority"]
        merged = {
            "kind": "+".join(kinds),
            "priority": priority,
            "reason": " · ".join(a["reason"] for a in alerts),
            "hits": hits,
        }
        alerts = [merged]

    return alerts


# ---------------------------------------------------------------- 增量发现


def discover(
    session: requests.Session,
    cfg: dict,
    book: KeywordBook,
    guard: Callable[[], None],
    known: set[str],
    run_index: int,
    now: datetime,
) -> tuple[list[dict], list[dict]]:
    """search 额度：TIER_A 每轮 3 次，TIER_B 每 3 轮 1 次（共 3~4 次）。

    TIER_C（`cenc in:name,description`）禁止单独使用：实测 1371 条，
    绝大多数是 DRM 标准/公司项目，必须与 hongguo 组合或带 decrypt。
    返回 (accepted_entries, rejected)。
    """
    scfg = cfg.get("search") or {}
    tier_a = scfg.get("tier_a") or ["hongguo in:name,description", "cenc decrypt", "fqnovel in:name,description"]
    tier_b = scfg.get("tier_b") or ["短剧 in:name,description"]
    per_page = int(scfg.get("per_page", 10))
    every_n = int(scfg.get("tier_b_every_n_runs", 3))

    queries = list(tier_a)
    if every_n > 0 and run_index % every_n == 1:
        queries.extend(tier_b)

    adm = cfg.get("admission") or {}
    max_new = int(adm.get("max_new_per_run", 3))
    max_age = int(adm.get("max_pushed_age_days", 90))
    max_total = adm.get("max_total")
    name_kw = [str(k).lower() for k in (adm.get("name_keywords") or ["hongguo", "guoapp", "短剧", "drama"])]
    exclude_kw = [str(k).lower() for k in (adm.get("exclude_keywords") or [])]
    blacklist = {str(k).strip().lower() for k in (adm.get("blacklist") or [])}
    pf = adm.get("platform_filter") or {}

    # 总量闸门：每轮 3 个 × 9 轮/天 = 27 个/天，不设上限会无限膨胀，
    # 而每个仓库每轮要吃 2~3 次 core 请求。max_total 缺省时不做限制。
    if max_total is not None and len(known) >= int(max_total):
        log(f"· 已达总量上限 {max_total} 个，本轮跳过增量发现（想继续扩就把 admission.max_total 调大）")
        return [], []

    accepted: list[dict] = []
    rejected: list[dict] = []

    for q in queries:
        r = api_get(
            session,
            f"{API_ROOT}/search/repositories",
            params={"q": q, "sort": "updated", "order": "desc", "per_page": per_page},
            guard=guard,
        )
        if r.status_code == 403 or r.status_code == 429:
            log(f"  ! search 被限流，跳过本轮剩余查询（{q}）")
            break
        if r.status_code != 200:
            log(f"  ! search 失败 HTTP {r.status_code}: {q}")
            continue
        try:
            items = (r.json() or {}).get("items") or []
        except ValueError:
            continue

        for item in items:
            full = item.get("full_name") or ""
            if not full or full.lower() in known:
                continue
            if full.lower() in blacklist:
                _add_rejected(rejected, full, "精确黑名单（用户判定无关）")
                continue

            reason = _admission_reason(item, book, name_kw, exclude_kw, max_age, now, pf)
            if reason:
                _add_rejected(rejected, full, reason)
                continue
            if len(accepted) >= max_new:
                _add_rejected(rejected, full, f"超出单轮上限 {max_new} 个")
                continue

            known.add(full.lower())
            accepted.append({"full_name": full, "source": "discovered"})

    return accepted, rejected


def _add_rejected(rejected: list[dict], full_name: str, reason: str) -> None:
    """0 次请求。同一个仓库可能被多个查询同时召回，这里去重，避免日报附录重复 3 行。"""
    for item in rejected:
        if item["full_name"].lower() == full_name.lower():
            return
    rejected.append({"full_name": full_name, "reason": reason})


def classify_tier(
    description: str, readme: str, p0_hits: list[str], cfg: dict
) -> tuple[str, list[str]]:
    """0 次请求。技术分档：项目目的是找 CENC/aes-ctr 逐帧解密 + moov 补丁的相同实现。

    A = 有解密/取流实现证据（README 强信号 或 提交 P0 命中核心词）
    B = 仅有接口痕迹（video_model/medusa/bookapi 等 P0 或 m3u8 等协议词）
    C = 纯客户端壳子（无任何技术信号）

    返回 (tier, 命中信号列表)。信号词全部来自 config.json 的 tech_tier 段，
    改判定口径无需改代码。description 也纳入——App 本地兜底只有这两个字段。
    """
    tc = cfg.get("tech_tier") or {}
    if not tc.get("enabled", True):
        return "C", []
    a_signal = [str(k).lower() for k in (tc.get("A_signal") or [])]
    a_p0 = [str(k).lower() for k in (tc.get("A_p0") or [])]
    b_p0 = [str(k).lower() for k in (tc.get("B_p0") or [])]
    b_signal = [str(k).lower() for k in (tc.get("B_signal") or [])]

    # 描述 + README 合并成技术文本；提交 P0 单独判定
    blob = f"{description or ''} {readme or ''}".lower()
    p0 = [str(k).lower() for k in (p0_hits or [])]

    hits_a = [k for k in a_signal if k in blob] + [k for k in a_p0 if k in p0]
    if hits_a:
        return "A", sorted(set(hits_a))
    hits_b = [k for k in b_p0 if k in p0] + [k for k in b_signal if k in blob]
    if hits_b:
        return "B", sorted(set(hits_b))
    return "C", []


def platform_reason(blob: str, pf: dict) -> str | None:
    """0 次请求。平台过滤：严格只留安卓客户端（含多端但带安卓的也算）。

    判定顺序（2026-12-04 用户确认）：
      1. 命中桌面版信号（windows/desktop/电脑版/免安卓模拟器…）→ 拒收，除非同串含安卓信号；
      2. 命中模块/插件/工具信号 → 一律拒收（这类即使写成「安卓模块」也不要）；
      3. 命中安卓信号（android/安卓/apk/Android TV…）→ 通过；
      4. 其余（纯 iOS/Web/数据源/描述含糊）→ 拒收（严格模式，宁可漏不可错收）。

    存量仓库不走这里：它们由 admission.blacklist 精确控制并经 build_targets 清退。
    本函数只作用于「新发现」的仓库，避免误伤用户逐个确认过的存量白名单。
    """
    if not pf or not pf.get("enabled"):
        return None
    android = [str(k).lower() for k in (pf.get("android_signals") or [])]
    desktop = [str(k).lower() for k in (pf.get("desktop_signals") or [])]
    plugin = [str(k).lower() for k in (pf.get("plugin_signals") or [])]
    tool = [str(k).lower() for k in (pf.get("tool_signals") or [])]
    has_android = any(k in blob for k in android)
    for bad in desktop:
        if bad in blob and not has_android:
            return f"命中桌面版信号「{bad}」（无安卓版本）"
    for bad in plugin:
        if bad in blob:
            return f"命中模块/插件信号「{bad}」"
    for bad in tool:
        if bad in blob:
            return f"命中非客户端工具信号「{bad}」"
    if not has_android:
        return "未命中安卓客户端信号（严格只留安卓）"
    return None


def _admission_reason(
    item: dict, book: KeywordBook, name_kw: list[str], exclude_kw: list[str], max_age: int,
    now: datetime, pf: dict | None = None,
) -> str | None:
    """0 次请求。准入判定，返回拒绝原因（None 表示通过）。pf=平台过滤规则。"""
    if item.get("fork"):
        return "fork"
    if item.get("archived"):
        return "archived"
    age = age_days(item.get("pushed_at"), now)
    if age is None:
        return "缺 pushed_at"
    if age > max_age:
        return f"超过 {max_age} 天无推送（{age:.0f} 天）"

    blob = f"{item.get('name') or ''} {item.get('description') or ''}".lower()
    # 负向词优先级最高：AI 视频生成 / 资源索引 / Xposed 改包助手这类项目
    # 描述里带「短剧/hongguo」就会被 name_keywords 放行，但它们不碰取流解密。
    for bad in exclude_kw:
        if bad in blob:
            return f"命中排除词「{bad}」（非取流/解密方向）"
    if not (any(k in blob for k in name_kw) or book.has_p0(blob)):
        return "名称/描述未命中主题词，也未命中 P0"
    # 平台过滤：严格只留安卓客户端（桌面版 / 模块插件 / 非客户端工具一律拒收）
    if pf:
        reason = platform_reason(blob, pf)
        if reason:
            return reason
    return None


# ---------------------------------------------------------------- 报告


def build_release_events(records: list[dict], limit: int = 24) -> list[dict]:
    """把每个仓库的最新 Release 摊平成一条活动流，供 App 首页「有新版」渲染。

    形状抄的是 GitHub 探索页：谁在什么时候发了哪个版本、notes 说了什么。
    排序依据必须是 published_at 而不是 pushed_at —— 推代码不等于发版，
    混在一起就变成「提交流」了，那个首页已经有。

    只保留当前能拉到的「最新一个」版本，不做历史回溯：App 那边是按
    时间倒序刷一遍，用户真正关心的是「最近谁发了新版」。
    """
    events: list[dict] = []
    for r in records:
        rel = r.get("latest_release") or {}
        tag = rel.get("tag") or ""
        if not tag or r.get("error"):
            continue
        full = r.get("full_name") or ""
        owner = r.get("owner") or (full.split("/")[0] if "/" in full else "")
        events.append(
            {
                # App 点击卡片要跳详情页，而详情页按 databaseId 索引
                "id": r.get("id") or 0,
                "full_name": full,
                "owner": owner,
                "avatar": f"https://github.com/{owner}.png?size=96" if owner else "",
                "tag": tag,
                "published_at": rel.get("published_at") or "",
                "body": rel.get("body") or "",
                "html_url": rel.get("html_url")
                or f"https://github.com/{full}/releases/tag/{tag}",
                "is_new": bool(rel.get("is_new")),
                # prerelease 由 GitHub 标记；tag 名里的 beta/alpha/rc 也一并暴露，
                # App 侧两者取或，兼容没勾 prerelease 框的仓库。
                "prerelease": bool(rel.get("prerelease")),
            }
        )
    events.sort(key=lambda e: e["published_at"] or "", reverse=True)
    return events[:limit]


def build_lite(data: dict) -> dict:
    """精简快照：只留 App 列表 / 徽章 / 发布事件要用的字段。

    为什么要单独一份：全量 data.json 已到 170KB，而 GitHub raw 和 jsDelivr
    **都不返回 gzip**（实测没有 content-encoding），也就是要原样传 170KB。
    用户实测链路 0.8~1.7 K/s，那是三分多钟 —— 超时怎么调都不可能成功。

    精简版只砍量、不改语义：commits 从 10 条降到 2 条、message 截 60 字；
    releases 从 24 条降到 8 条、body 截 120 字。全量里这些都还在，
    详情页需要更多内容时再拉 data.json。
    """
    repos = []
    for r in data.get("repos") or []:
        rel = r.get("latest_release") or {}
        repos.append(
            {
                "id": r.get("id") or 0,
                "full_name": r.get("full_name") or "",
                "description": r.get("description"),
                "stars": r.get("stars") or 0,
                "language": r.get("language"),
                "pushed_at": r.get("pushed_at"),
                "gap_days": r.get("gap_days"),
                "state": r.get("state") or "ACTIVE",
                "latest_release": (
                    {
                        "tag": rel.get("tag"),
                        "published_at": rel.get("published_at"),
                        "is_new": bool(rel.get("is_new")),
                        "prerelease": bool(rel.get("prerelease")),
                    }
                    if rel.get("tag")
                    else None
                ),
                "commits": [
                    {
                        "sha": c.get("sha") or "",
                        "message": (c.get("message") or "")[:60],
                        "date": c.get("date"),
                    }
                    for c in (r.get("commits") or [])[:2]
                ],
                "hits": r.get("hits") or {},
                "tier": r.get("tier") or "C",
                "error": r.get("error"),
                "renamed_from": r.get("renamed_from"),
            }
        )

    releases = []
    for e in (data.get("releases") or [])[:8]:
        item = dict(e)
        item["body"] = (e.get("body") or "")[:120]
        releases.append(item)

    return {
        "schema_version": data.get("schema_version", SCHEMA_VERSION),
        "generated_at": data.get("generated_at"),
        "stats": data.get("stats") or {},
        "repos": repos,
        "releases": releases,
    }


def build_report(data: dict) -> str:
    """0 次请求。按「P0 → 新 Release → 其余 → 失联」四档生成人读日报。

    核心价值：每条都给 commits / releases 直达链接，让你少点两次。
    """
    stats = data.get("stats") or {}
    repos = data.get("repos") or []
    stamp = to_bj(data.get("generated_at"), "%Y-%m-%d %H:%M")

    out: list[str] = []
    out.append(f"# 源追踪日报 · {stamp}")
    out.append("")
    out.append(
        f"> 数据截至 {stamp}（北京时间）｜ {stats.get('total', 0)} 个仓库 · "
        f"{stats.get('new_release', 0)} 个有新 Release"
    )
    out.append("")
    if data.get("_notes"):
        for note in data["_notes"]:
            out.append(f"> ⚠️ {note}")
        out.append("")

    # ---- 🔴 P0 命中 / 复活
    urgent = [
        r
        for r in repos
        if r.get("state") == "REVIVED" or (r.get("hits") or {}).get("P0")
    ]
    out.append("## 🔴 需要立刻看（P0 命中 / 复活）")
    out.append("")
    if not urgent:
        out.append("今日无接口层面改动。")
        out.append("")
    else:
        for r in urgent:
            out.extend(_report_urgent_block(r))
            out.append("")

    # ---- 🟡 新版本
    fresh_releases = [r for r in repos if (r.get("latest_release") or {}).get("is_new")]
    out.append("## 🟡 有新版本")
    out.append("")
    if not fresh_releases:
        out.append("本轮没有新 Release。")
        out.append("")
    else:
        out.append("| 仓库 | 新 tag | 产物 | 时间 |")
        out.append("|---|---|---|---|")
        for r in fresh_releases:
            rel = r["latest_release"] or {}
            assets = rel.get("assets") or []
            if assets:
                names = [a["name"] for a in assets[:2]]
                prod = ", ".join(f"`{n}`" for n in names)
                if len(assets) > 2:
                    prod += f" 等 {len(assets)} 个"
            else:
                prod = "—"
            out.append(
                f"| [{r['full_name']}](https://github.com/{r['full_name']}/releases) "
                f"| `{rel.get('tag') or '—'}` | {prod} | {to_bj(rel.get('published_at'), '%m-%d %H:%M')} |"
            )
        out.append("")

    # ---- ⚪ 其余动态（24h 内有推送，且没在上面出现过）
    shown = {id(r) for r in urgent} | {id(r) for r in fresh_releases}
    recent = [
        r
        for r in repos
        if id(r) not in shown
        and r.get("state") not in ("LOST",)
        and (r.get("gap_days") is not None and r["gap_days"] < 1.0)
    ]
    out.append("## ⚪ 其余动态")
    out.append("")
    if not recent:
        out.append("24 小时内无其它推送。")
        out.append("")
    else:
        # 以「生成日」为基准判断是不是今天，避免跨天时只显示 23:00 看不出是昨天
        gen_day = (parse_ts(data.get("generated_at")) or now_utc()).astimezone(TZ).date()
        for r in recent:
            last_msg = (r.get("commits") or [{}])[0].get("message") or ""
            tail = f" · 最近：`{_truncate(last_msg, 60)}`" if last_msg else ""
            pushed = parse_ts(r.get("pushed_at"))
            fmt = "%H:%M" if pushed and pushed.astimezone(TZ).date() == gen_day else "%m-%d %H:%M"
            out.append(
                f"- {to_bj(r.get('pushed_at'), fmt)} · "
                f"[{r['full_name']}](https://github.com/{r['full_name']}) · "
                f"{r.get('stars', 0)}★ · {r.get('language') or r.get('repo_kind')}{tail}"
            )
        out.append("")

    # ---- 🚫 已失联
    lost = [r for r in repos if r.get("state") == "LOST"]
    out.append("## 🚫 已失联")
    out.append("")
    if not lost:
        out.append("全部仓库可访问。")
    else:
        for r in lost:
            out.append(f"- `{r['full_name']}` — {r.get('error') or '不可达'}")
    out.append("")

    # ---- 附录：被拒绝的候选（安静消失最难调规则，所以显式列出来）
    rejected = data.get("rejected") or []
    if rejected:
        out.append("<details><summary>本轮被拒绝的新候选（{0}）</summary>".format(len(rejected)))
        out.append("")
        for item in rejected[:30]:
            out.append(f"- `{item.get('full_name')}` — {item.get('reason')}")
        if len(rejected) > 30:
            out.append(f"- …其余 {len(rejected) - 30} 条见 data.json")
        out.append("")
        out.append("</details>")
        out.append("")

    return "\n".join(out).rstrip() + "\n"


def _report_urgent_block(r: dict) -> list[str]:
    """单个「必须立刻看」条目：状态行 + 命中词 + 直达链接。"""
    rel = r.get("latest_release") or {}
    hits = (r.get("hits") or {}).get("P0") or []
    lines = [
        f"### {r['full_name']}  ★{r.get('stars', 0)}  {r.get('language') or r.get('repo_kind')}",
    ]
    if r.get("state") == "REVIVED":
        lines.append(f"- 🟢 **复活**：{r.get('gap_days')} 天前最后一次推送后重新活跃")
    if r.get("renamed_from"):
        lines.append(f"- 🔁 已改名：`{r['renamed_from']}` → `{r['full_name']}`")

    last = (r.get("commits") or [{}])[0]
    if last.get("message"):
        lines.append(
            f"- {to_bj(last.get('date') or r.get('pushed_at'), '%m-%d %H:%M')} 更新 · "
            f"最近提交：`{_truncate(last['message'], 70)}`"
        )
    else:
        lines.append(f"- 最近推送：{to_bj(r.get('pushed_at'), '%m-%d %H:%M')}")

    if rel.get("tag"):
        extra = "（新）" if rel.get("is_new") else ""
        lines.append(f"- 最新版本：`{rel['tag']}`{extra} · {to_bj(rel.get('published_at'), '%m-%d %H:%M')}")

    if hits:
        lines.append("- 🎯 命中：" + " ".join(f"`{h}`" for h in hits))
    p1 = (r.get("hits") or {}).get("P1") or []
    if p1:
        lines.append("- 能力相关：" + " ".join(f"`{h}`" for h in p1))

    lines.append(f"- 去看：https://github.com/{r['full_name']}/commits")
    if rel.get("tag"):
        lines.append(f"- 产物：https://github.com/{r['full_name']}/releases")
    return lines


def _truncate(text: str, limit: int) -> str:
    """截断并补省略号；不花额度。"""
    text = (text or "").replace("\n", " ").strip()
    return text if len(text) <= limit else text[: limit - 1] + "…"


# ---------------------------------------------------------------- 通知


def compose_alert(alerts: list[dict]) -> tuple[str, str, str] | None:
    """0 次请求。多条命中合并成一条通知，返回 (title, body, priority)。

    等级取最高：urgent > high > default。body 只写仓库名 + 命中词 + 链接，
    因为 ntfy 是公开中继，不放代码片段。
    """
    if not alerts:
        return None

    order = {"urgent": 3, "high": 2, "default": 1, "low": 0}
    priority = "default"
    for a in alerts:
        if order.get(a["priority"], 0) > order.get(priority, 0):
            priority = a["priority"]

    if len(alerts) == 1:
        title = f"{alerts[0]['repo']['full_name']} 有动静"
    else:
        title = f"{len(alerts)} 个项目有动静 · {alerts[0]['repo']['full_name']} 等"

    labels = {"REVIVED": "复活", "P0": "P0", "RELEASE": "新版本"}
    lines = []
    for a in alerts:
        name = a["repo"]["full_name"]
        parts = [labels.get(k, k) for k in a["kind"].split("+")]
        line = f"- {name} · {'/'.join(parts)}"
        if a.get("hits"):
            line += " · " + ", ".join(a["hits"][:6])
        line += f" · https://github.com/{name}/commits"
        lines.append(line)
    return title, "\n".join(lines), priority


def push_ntfy(server: str, topic: str, title: str, body: str, priority: str) -> bool:
    """1 次外网请求（不消耗 GitHub 额度）。

    用 JSON 发布模式而不是 header：ntfy 的 header 必须是 ASCII，
    中文标题走 header 会 400 或被截断。
    """
    payload = {
        "topic": topic,
        "title": title,
        "message": body,
        "priority": {"urgent": 5, "high": 4, "default": 3}.get(priority, 3),
        "tags": {"urgent": ["rotating_light"], "high": ["package"], "default": ["eyes"]}.get(
            priority, ["eyes"]
        ),
    }
    try:
        r = requests.post(server.rstrip("/"), json=payload, timeout=20)
        if r.status_code >= 300:
            log(f"  ! ntfy 推送失败 HTTP {r.status_code}: {r.text[:200]}")
            return False
        return True
    except requests.RequestException as exc:
        log(f"  ! ntfy 推送异常: {exc}")
        return False


# ---------------------------------------------------------------- 主流程


def build_targets(cfg: dict) -> list[dict]:
    """0 次请求。种子与自动发现合并成待扫列表（去重，种子优先）。

    精确黑名单在这里也生效：即使 config 里还残留（手滑加回、改名前的旧记录），
    也绝不再扫、不再写进 data.json。用户逐个判定为无关的仓库不能被泛词漏网。
    """
    blacklist = {str(n).strip().lower() for n in (cfg.get("admission") or {}).get("blacklist") or []}
    targets: list[dict] = []
    seen: set[str] = set()
    for source in ("seed_repos", "discovered_repos"):
        for name in cfg.get(source) or []:
            low = str(name).strip().lower()
            if not low or low in seen or low in blacklist:
                continue
            seen.add(low)
            targets.append({"full_name": str(name).strip(), "source": source[:-6]})
    return targets


def run(args: argparse.Namespace) -> int:
    """一次完整扫描。返回进程退出码（0 成功 / 1 失败且保留上一版数据）。"""
    root = Path(args.root).resolve()
    config_path = Path(args.config).resolve() if args.config else root / "config.json"
    data_path = root / "data.json"
    lite_path = root / "data-lite.json"
    report_path = root / "REPORT.md"
    state_path = root / "scan_state.json"

    cfg = load_json(config_path) or {}
    if not cfg.get("seed_repos"):
        log(f"! 配置为空或缺少 seed_repos: {config_path}")
        return 1

    state = load_json(state_path) or {}
    run_index = int(state.get("run_index") or 0) + 1
    release_baseline: dict = state.get("release_baseline") or {}

    prev_data = load_json(data_path) or {}
    prev_repos = prev_data.get("repos") or []
    prev_by_name = {(r.get("full_name") or "").lower(): r for r in prev_repos if r.get("full_name")}

    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if not token:
        log("! 未检测到 GITHUB_TOKEN：匿名模式下 core 只有 60/h，11 个仓库约需 33 次，能跑但没余量")

    session = make_session(token)
    book = KeywordBook(cfg)

    targets = build_targets(cfg)
    guard_cfg = cfg.get("request") or {}
    guard = Guard(
        every=max(1, int(guard_cfg.get("serialize_above", 50))),
        sleep_sec=float(guard_cfg.get("per_repo_sleep_sec", 0.2)),
    )

    log(f"· 开始扫描 {len(targets)} 个仓库（run #{run_index}）")
    records: list[dict] = []
    all_alerts: list[dict] = []
    notes: list[str] = []
    renamed: list[tuple[str, str]] = []

    for entry in targets:
        name = entry["full_name"]
        # 按名字对齐上一轮；种子改名的情况交给 301 处理，不在这里猜
        prev = prev_by_name.get(name.lower())

        try:
            rec, alerts = scan_repo(session, entry, prev, book, cfg, guard, release_baseline)
        except RateLimitExceeded as exc:
            log(f"! {exc} → 中断本轮，保留上一版 data.json")
            return 1
        except Exception as exc:  # 单仓库失败绝不中断整轮
            log(f"  ! {name} 扫描异常: {exc}")
            rec = {
                "id": (prev or {}).get("id"),
                "full_name": name,
                "owner": name.split("/")[0] if "/" in name else "",
                "description": (prev or {}).get("description", ""),
                "stars": (prev or {}).get("stars", 0),
                "forks": (prev or {}).get("forks", 0),
                "language": (prev or {}).get("language"),
                "repo_kind": (prev or {}).get("repo_kind", "SOURCE"),
                "source": entry.get("source", "seed"),
                "pushed_at": (prev or {}).get("pushed_at"),
                "gap_days": (prev or {}).get("gap_days"),
                "state": (prev or {}).get("state", "STALE"),
                "last_notified_pushed_at": (prev or {}).get("last_notified_pushed_at"),
                "latest_release": (prev or {}).get("latest_release"),
                "commits": (prev or {}).get("commits", []),
                "hits": (prev or {}).get("hits", {"P0": [], "P1": [], "P2": []}),
                "tier": (prev or {}).get("tier", "C"),
                "tier_signals": (prev or {}).get("tier_signals", []),
                "error": f"扫描异常: {exc}",
                "renamed_from": None,
            }
            alerts = []

        if rec.get("renamed_from"):
            renamed.append((rec["renamed_from"], rec["full_name"]))
        records.append(rec)
        for a in alerts:
            a["repo"] = {"full_name": rec["full_name"], "id": rec.get("id")}
            all_alerts.append(a)
        log(
            f"  · {rec['full_name']}: {rec['state']}"
            f"{' P0=' + ','.join(rec['hits']['P0']) if rec['hits']['P0'] else ''}"
            f"{' 新版本' if (rec.get('latest_release') or {}).get('is_new') else ''}"
        )

    # ---- 增量发现
    known = {t["full_name"].lower() for t in targets}
    if args.no_discover:
        discovered, rejected = [], []
        log("· --no-discover：跳过增量发现（用于幂等验证 / 排障）")
    else:
        discovered, rejected = discover(session, cfg, book, guard, known, run_index, now_utc())

    for entry in discovered:
        try:
            rec, alerts = scan_repo(session, entry, None, book, cfg, guard, release_baseline)
        except RateLimitExceeded:
            log("! 发现阶段触发配额上限 → 中断本轮")
            return 1
        except Exception as exc:
            log(f"  ! {entry['full_name']} 扫描异常: {exc}")
            continue
        records.append(rec)
        for a in alerts:
            a["repo"] = {"full_name": rec["full_name"], "id": rec.get("id")}
            all_alerts.append(a)
        log(f"  + 新发现 {rec['full_name']}（{rec['state']}）")

    if renamed:
        notes.extend(f"检测到改名：`{old}` → `{new}`" for old, new in renamed)
        cfg["discovered_repos"] = _apply_renames(cfg.get("discovered_repos") or [], renamed)
        cfg["seed_repos"] = _apply_renames(cfg.get("seed_repos") or [], renamed)

    # 不可用条目也进 rejected：配置里塞了不存在的 foo/bar 时，
    # 除了 record.error 之外还要在这里留痕，否则它会静默变成一个灰条
    for rec in records:
        if rec.get("state") == "LOST":
            _add_rejected(rejected, rec["full_name"], rec.get("error") or "不可达")

    if discovered:
        cfg.setdefault("discovered_repos", [])
        cfg["discovered_repos"].extend(e["full_name"] for e in discovered)
        notes.append(f"自动收录 {len(discovered)} 个新仓库")

    records.sort(key=lambda r: (r.get("pushed_at") or "", ), reverse=True)

    stats = {
        "total": len(records),
        "active": sum(1 for r in records if r.get("state") == "ACTIVE"),
        "revived": sum(1 for r in records if r.get("state") == "REVIVED"),
        "lost": sum(1 for r in records if r.get("state") == "LOST"),
        "new_release": sum(1 for r in records if (r.get("latest_release") or {}).get("is_new")),
    }

    data = {
        "generated_at": iso_bj(),
        "schema_version": SCHEMA_VERSION,
        "stats": stats,
        "repos": records,
        "releases": build_release_events(records),
        "rejected": rejected,
    }
    # _notes 只在生成报告时用，落盘前剔除
    data_with_notes = dict(data, _notes=notes)
    report = build_report(data_with_notes)

    alert = compose_alert(all_alerts)
    topic = os.environ.get((cfg.get("ntfy") or {}).get("topic_env", "NTFY_TOPIC"), "").strip()
    server = (cfg.get("ntfy") or {}).get("server", "https://ntfy.sh")

    if args.dry_run:
        # 不写文件、不推送、不推进状态：只回答「扫了多少、命中多少、会推多少」
        print(
            json.dumps(
                {
                    "targets": len(records),
                    "p0_hit_repos": sum(1 for r in records if r["hits"]["P0"]),
                    "new_release": stats["new_release"],
                    "would_push": 1 if alert else 0,
                    "alert_title": alert[0] if alert else None,
                    "alert_priority": alert[2] if alert else None,
                    "alert_body": alert[1] if alert else None,
                    "stats": stats,
                    "rejected": len(rejected),
                },
                ensure_ascii=False,
                indent=2,
            )
        )
        log("· dry-run：未写入任何文件，未推送，未推进状态")
        return 0

    # ---- 落盘（原子写）
    write_json_atomic(data_path, data)
    write_json_atomic(lite_path, build_lite(data), compact=True)
    write_text_atomic(report_path, report)
    if renamed or discovered:
        write_json_atomic(config_path, cfg)

    # 状态文件：run_index + release 基线（不放进 data.json，否则破坏两次 run 的一致性）
    baseline = dict(release_baseline)
    for r in records:
        rel = r.get("latest_release") or {}
        key = str(r.get("id")) if r.get("id") else r["full_name"]
        if rel.get("tag") and r.get("error") is None:
            baseline[key] = rel["tag"]
    write_json_atomic(
        state_path,
        {"run_index": run_index, "release_baseline": baseline},
    )

    if alert:
        title, body, priority = alert
        if topic:
            ok = push_ntfy(server, topic, title, body, priority)
            log(f"· 通知已{'发送' if ok else '发送失败'}：{title}（{priority}）")
        else:
            log(f"· 未配置 {cfg.get('ntfy', {}).get('topic_env', 'NTFY_TOPIC')}，跳过推送：{title}（{priority}）")
    else:
        log("· 本轮无 P0 / 复活 / 新版本，不推送")

    log(
        f"· 完成：{stats['total']} 个仓库 · active {stats['active']} · "
        f"revived {stats['revived']} · lost {stats['lost']} · 新版本 {stats['new_release']}"
    )
    return 0


# ---------------------------------------------------------------- 黑名单轻量复审


def _recheck_targets(cfg: dict, state: dict) -> tuple[list[str], int, int]:
    """0 次请求。优先组每轮全复审，其余黑名单按游标轮转，避免 46 个全量重扫浪费 core。

    priority 是「技术相关但被平台/类型规则误伤的少数」，由人工从历史技术信号里挑出；
    已不在黑名单里的（用户手工放行过）不再复审——它们已被正常扫描覆盖。
    """
    adm = cfg.get("admission") or {}
    rc = adm.get("recheck") or {}
    blacklist = [str(k).strip() for k in (adm.get("blacklist") or []) if str(k).strip()]
    bl = {n.lower() for n in blacklist}
    priority = [
        p for p in (str(k).strip() for k in (rc.get("priority") or []))
        if p and p.lower() in bl
    ]
    pl = {p.lower() for p in priority}
    normal = [n for n in blacklist if n.lower() not in pl]
    per = max(0, int(rc.get("normal_per_run", 8)))
    n_normal = len(normal)
    cursor = int(state.get("cursor") or 0) % n_normal if n_normal else 0
    picked = list(dict.fromkeys(priority + normal[cursor:cursor + per]))
    next_cursor = (cursor + per) % n_normal if n_normal else 0
    return picked, next_cursor, n_normal


def _recheck_platform(
    name: str, description: str, readme: str, pf: dict
) -> tuple[str | None, bool, bool]:
    """0 次请求。复审专用平台判定：README 只补安卓信号，不拿它的 windows/module 误伤。

    常规 discover() 只看 name+description（严格模式），这是当初清退这批仓库的口径。
    复审要发现「后来加了安卓支持但没改描述」的仓库，所以把 README 前 3000 字符
    也纳入安卓信号；但桌面/插件/工具的否决仍只看 description——README 里随便一个
    "Windows"/"module" 就一票否决的话，几乎全部仓库都会被挡掉，复审就没有意义了。

    两个防误判（2026-12-05 实测踩到）：
      · "免安卓模拟器" / "不用安卓模拟器" 里的「安卓」是反话，剔除后再找安卓信号，
        否则所有纯桌面版都会因为这句常见宣传语被当成安卓客户端。
      · 描述命中桌面版信号但描述本身没有安卓信号时，即便 README 里提到安卓，
        也只标 desktop_conflict=True 降级到 WATCH，绝不进「建议放回」。

    返回 (拒绝原因, 是否命中安卓信号, 描述级桌面版冲突)。
    """
    if not pf or not pf.get("enabled"):
        return None, True, False
    desc_raw = f"{name} {description}".lower()
    desc = desc_raw
    head = (readme or "")[:3000].lower()
    # 反话短语先剔除，否则「免安卓模拟器」会命中 android_signals 里的「安卓」；
    # desktop_hit 仍用原文判定——这句本身就是桌面版信号，不能一起剔掉。
    for negated in ("免安卓模拟器", "不用安卓模拟器", "无需安卓模拟器", "不需要安卓模拟器"):
        desc = desc.replace(negated, "")
        head = head.replace(negated, "")
    android = [str(k).lower() for k in (pf.get("android_signals") or [])]
    has_android_desc = any(k in desc for k in android)
    has_android = has_android_desc or any(k in head for k in android)
    desktop_hit = next(
        (str(b).lower() for b in (pf.get("desktop_signals") or []) if str(b).lower() in desc_raw),
        None,
    )

    # 模块/插件/非客户端工具一票否决，与 platform_reason() 保持一致
    for group, label in (
        ("plugin_signals", "模块/插件信号"),
        ("tool_signals", "非客户端工具信号"),
    ):
        for bad in (str(k).lower() for k in (pf.get(group) or [])):
            if bad in desc:
                return f"命中{label}「{bad}」", has_android, False
    if desktop_hit and not has_android_desc:
        return f"命中桌面版信号「{desktop_hit}」（描述中无安卓版本）", has_android, True
    if not has_android:
        return "名称/描述/README 均未命中安卓客户端信号", has_android, False
    return None, has_android, False


def _recheck_one(
    session: requests.Session,
    full_name: str,
    cfg: dict,
    book: KeywordBook,
    guard: Callable[[], None],
    now: datetime,
) -> dict:
    """core 1 次（meta，改名 2 次）+ raw README 若干次。产出单个仓库的复审结论。

    绝不写 config/data/state——判定与放行是两件事，放行必须人工确认。
    """
    adm = cfg.get("admission") or {}
    rc = adm.get("recheck") or {}
    pf = adm.get("platform_filter") or {}
    max_age = int(adm.get("max_pushed_age_days", 90))
    name_kw = [str(k).lower() for k in (adm.get("name_keywords") or [])]
    exclude_kw = [str(k).lower() for k in (adm.get("exclude_keywords") or [])]
    priority = {str(k).lower() for k in (rc.get("priority") or [])}

    item: dict = {
        "full_name": full_name,
        "priority": full_name.lower() in priority,
        "still_blacklisted": True,
    }
    try:
        status, meta, relocated = fetch_repo_meta(session, full_name, guard)
    except RateLimitExceeded:
        raise
    except Exception as exc:
        item.update(status="ERROR", reason=f"meta 请求异常: {type(exc).__name__}: {exc}")
        return item

    if status != "ok" or not meta:
        item.update(
            status="GONE" if status == "gone" else "ERROR",
            reason="仓库不可达 / 已私有化 / 被限制" if status == "gone" else "meta 请求失败",
        )
        return item

    item["full_name"] = meta.get("full_name") or full_name
    item["description"] = meta.get("description") or ""
    item["language"] = meta.get("language")
    item["pushed_at"] = meta.get("pushed_at")
    item["archived"] = bool(meta.get("archived"))
    item["stars"] = meta.get("stargazers_count") or 0
    if relocated:
        item["renamed_from"] = relocated

    max_chars = int((cfg.get("tech_tier") or {}).get("README_MAX_CHARS", 20000))
    readme = fetch_readme(session, item["full_name"], max_chars)
    p0 = book.match([item["description"], readme])["P0"]
    tier, signals = classify_tier(item["description"], readme, p0, cfg)
    item["tier"] = tier
    item["tier_signals"] = signals

    # 复用既有准入里的 fork / archived / 时效 / 排除词 / 主题词判定，
    # 但 pf=None 跳过平台过滤——平台规则由上面的 _recheck_platform 用 README 补信号后判定。
    base_reason = _admission_reason(
        {
            "name": item["full_name"].split("/")[-1],
            "description": item["description"],
            "fork": bool(meta.get("fork")),
            "archived": bool(meta.get("archived")),
            "pushed_at": meta.get("pushed_at"),
        },
        book, name_kw, exclude_kw, max_age, now, None,
    )
    platform_reason_value, has_android, desktop_conflict = _recheck_platform(
        item["full_name"], item["description"], readme, pf
    )
    item["android_signal"] = has_android
    item["desktop_conflict"] = desktop_conflict
    item["reasons"] = [r for r in (base_reason, platform_reason_value) if r]

    if tier in ("A", "B") and not item["reasons"]:
        item["status"] = "CANDIDATE"
        item["recommendation"] = "建议人工确认后从 blacklist 移除，下一轮扫描即会重新纳入"
    elif tier in ("A", "B"):
        item["status"] = "WATCH"
        item["recommendation"] = "仍有技术信号，但当前未满足准入规则，继续观察"
    else:
        item["status"] = "NO_SIGNAL"
        item["recommendation"] = "无 A/B 级技术信号，维持黑名单"
    return item


def _build_recheck_md(payload: dict) -> str:
    """0 次请求。人读清单，明确写着「不自动放行」。"""
    st = payload["stats"]
    lines = [
        "# 黑名单轻量复审",
        "",
        f"生成时间：{payload['generated_at']} · 模式：light · "
        f"本轮 core 请求 {payload['requests']['core']} 次（README 走 raw，不耗 core）",
        "",
        "> 本清单**不修改白名单**。确认某仓库现在符合要求后，请手动从 `config.json` "
        "的 `admission.blacklist` 移除其 `full_name`，下一轮扫描即会重新纳入。",
        "",
        "本轮结果：建议放回 "
        f"{st.get('CANDIDATE', 0)} · 继续观察 {st.get('WATCH', 0)} · "
        f"无技术信号 {st.get('NO_SIGNAL', 0)} · 失联 {st.get('GONE', 0)} · "
        f"异常 {st.get('ERROR', 0)}",
        "",
    ]
    groups = [
        ("CANDIDATE", "建议人工确认后放回", "技术信号 A/B 且已满足安卓客户端准入。"),
        ("WATCH", "技术相关但暂不符合", "仍有 CENC / 解密 / 取流信号，但平台或类型规则未通过；后期维护可能转正。"),
        ("NO_SIGNAL", "无技术信号", "README 与描述均无 A/B 级技术信号，维持黑名单。"),
        ("GONE", "已失联", "仓库 404 / 私有化 / 被限制，下一轮仍会重试。"),
        ("ERROR", "复审异常", "请求失败，下一轮重试。"),
    ]
    for key, title, desc in groups:
        subset = [i for i in payload["items"] if i.get("status") == key]
        lines += [f"## {title}（{len(subset)}）", "", desc, ""]
        if not subset:
            lines += ["_无_", ""]
            continue
        for i in subset:
            tag = " `[优先复审]`" if i.get("priority") else ""
            lines.append(
                f"- **{i['full_name']}**{tag} · tier={i.get('tier', '-')} · "
                f"语言={i.get('language') or '-'} · 最近推送={i.get('pushed_at') or '-'}"
            )
            if i.get("tier_signals"):
                lines.append(f"  - 技术信号：{', '.join(i['tier_signals'])}")
            if i.get("description"):
                lines.append(f"  - 描述：{i['description'][:160]}")
            if i.get("reasons"):
                lines.append(f"  - 未通过原因：{'；'.join(i['reasons'])}")
            if i.get("recommendation"):
                lines.append(f"  - 建议：{i['recommendation']}")
        lines.append("")
    return "\n".join(lines)


def run_recheck(args: argparse.Namespace) -> int:
    """黑名单轻量复审（--recheck）：每 2 天 1 次，只产出候选清单，不改 config / data。"""
    root = Path(args.root).resolve()
    config_path = Path(args.config).resolve() if args.config else root / "config.json"
    out_path = root / "recheck.json"
    md_path = root / "RECHECK.md"
    state_path = root / "recheck_state.json"

    cfg = load_json(config_path) or {}
    if not cfg.get("seed_repos"):
        log(f"! 配置为空或缺少 seed_repos: {config_path}")
        return 1
    rc = (cfg.get("admission") or {}).get("recheck") or {}
    if rc.get("enabled", True) is False:
        log("· admission.recheck.enabled=false，跳过复审")
        return 0

    state = load_json(state_path) or {}
    targets, next_cursor, n_normal = _recheck_targets(cfg, state)
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if not token:
        log("! 未检测到 GITHUB_TOKEN：匿名 core 只有 60/h，复审约 18 次仍可跑但没余量")
    session = make_session(token)
    guard_cfg = cfg.get("request") or {}
    guard = Guard(
        every=max(1, int(guard_cfg.get("serialize_above", 50))),
        sleep_sec=float(guard_cfg.get("per_repo_sleep_sec", 0.2)),
    )
    book = KeywordBook(cfg)
    now = now_utc()

    n_priority = sum(1 for n in targets if n.lower() in {str(p).lower() for p in (rc.get("priority") or [])})
    log(
        f"· 轻量复审 {len(targets)} 个黑名单仓库"
        f"（优先 {n_priority} + 常规轮转 {len(targets) - n_priority}，常规池 {n_normal} 个）"
    )
    items: list[dict] = []
    for name in targets:
        try:
            item = _recheck_one(session, name, cfg, book, guard, now)
        except RateLimitExceeded as exc:
            log(f"! {exc} → 中断复审，保留上一版清单")
            return 1
        except Exception as exc:
            item = {"full_name": name, "status": "ERROR", "reason": f"{type(exc).__name__}: {exc}"}
        items.append(item)
        log(
            f"  · {item['full_name']}: {item.get('status')} tier={item.get('tier', '-')} "
            f"{','.join(item.get('tier_signals') or [])[:60]}"
        )

    order = {"CANDIDATE": 0, "WATCH": 1, "NO_SIGNAL": 2, "GONE": 3, "ERROR": 4}
    items.sort(key=lambda x: (order.get(x.get("status"), 9), x["full_name"].lower()))
    stats = {k: sum(1 for i in items if i.get("status") == k) for k in order}
    payload = {
        "generated_at": iso_bj(),
        "mode": "light",
        "requests": {"core": len(targets), "readme_raw": len(targets)},
        "stats": stats,
        "cursor": next_cursor,
        "items": items,
        "note": "本清单不修改白名单；确认后请手动从 config.json 的 admission.blacklist 移除对应 full_name",
    }

    if args.dry_run:
        print(json.dumps(
            {k: payload[k] for k in ("generated_at", "mode", "requests", "stats", "cursor")},
            ensure_ascii=False, indent=2,
        ))
        for i in items:
            print(f"  {i.get('status'):10} {i['full_name']}  {','.join(i.get('tier_signals') or [])}")
        log("· dry-run：未写入任何文件，未推进游标")
        return 0

    write_json_atomic(out_path, payload)
    write_text_atomic(md_path, _build_recheck_md(payload))
    write_json_atomic(state_path, {
        "last_run": payload["generated_at"],
        "cursor": next_cursor,
        "history": (state.get("history") or [])[-9:] + [
            {"generated_at": payload["generated_at"], "stats": stats}
        ],
    })
    log(f"· 复审完成：{stats}")
    return 0


def _apply_renames(names: list[str], pairs: list[tuple[str, str]]) -> list[str]:
    """0 次请求。把配置里的旧名字替换成 301 后的新名字，去重保序。"""
    mapping = {old.lower(): new for old, new in pairs}
    out: list[str] = []
    seen: set[str] = set()
    for n in names:
        fixed = mapping.get(str(n).lower(), n)
        low = fixed.lower()
        if low not in seen:
            seen.add(low)
            out.append(fixed)
    return out


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(
        description="GitHub 第三方短剧客户端更新情报扫描器",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=(
            "示例：python scanner.py --dry-run   # 只打印会扫多少、推几条，不落盘\n"
            "      python scanner.py --recheck --dry-run   # 复审黑名单，只打印候选清单，不落盘"
        ),
    )
    ap.add_argument("--dry-run", action="store_true", help="不写文件、不推送、不推进状态")
    ap.add_argument(
        "--no-discover",
        action="store_true",
        help="跳过增量搜索（幂等验证用：发现阶段每轮都会补进新的候选，天然不可复现）",
    )
    ap.add_argument("--config", default=None, help="config.json 路径（默认脚本同目录）")
    ap.add_argument("--root", default=str(Path(__file__).resolve().parent), help="工作目录（测试用）")
    ap.add_argument(
        "--recheck",
        action="store_true",
        help="轻量复审黑名单仓库，产出 recheck.json / RECHECK.md，不改白名单",
    )
    args = ap.parse_args(argv)

    try:
        return run_recheck(args) if args.recheck else run(args)
    except RateLimitExceeded as exc:
        log(f"! {exc}")
        return 1
    except Exception as exc:
        log(f"! 整轮失败：{type(exc).__name__}: {exc}")
        # 让 Actions 变红，但 data.json 保持上一版不动（原子写保证不会写半截）
        return 1


if __name__ == "__main__":
    sys.exit(main())
