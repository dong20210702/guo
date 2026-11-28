#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""setup_repo.py — 把情报管道推到 GitHub 仓库（幂等，可反复跑）。

Token 获取顺序：环境变量 GITHUB_TOKEN → GH_TOKEN → getpass() 手输。
**绝不用 input()**：明文会留在终端回滚和 shell history 里。

用 requests 直打 Contents API，不引 PyGithub（多一层依赖、多一个版本冲突源）：
  · 先 GET /contents/{path} 拿现有 sha
  · 存在 → PUT 带 sha（更新）；不存在 → PUT 不带 sha（新建）
  · 带错 sha 会 422，这是这个脚本最容易踩的坑

用法：
    python setup_repo.py                      # 提示输入 owner/repo
    python setup_repo.py dong20210702/guo     # 指定仓库
    GITHUB_TOKEN=ghp_xxx python setup_repo.py owner/repo
"""

from __future__ import annotations

import base64
import getpass
import json
import os
import sys
from pathlib import Path
from urllib.parse import quote

import requests

API = "https://api.github.com"
ROOT = Path(__file__).resolve().parent

# 需要上传的文件清单（相对本脚本所在目录，按这个顺序推）
FILES = [
    "config.json",
    "scanner.py",
    "requirements.txt",
    "README.md",
    ".gitignore",
    "REPORT.md",
    ".github/workflows/scan.yml",
]

PLACEHOLDER_REPORT = """# 源追踪日报

> 首次运行 `scanner.py` 后，本文件会被真实数据覆盖。若你看到这行字，说明 workflow 还没跑过。
"""


def resolve_token() -> str:
    """1 次请求前准备。环境变量优先，其次隐藏输入（不回显、不进 history）。"""
    for key in ("GITHUB_TOKEN", "GH_TOKEN"):
        val = os.environ.get(key, "").strip()
        if val:
            print(f"· 使用环境变量 {key} 里的 token")
            return val
    print("· 未找到 GITHUB_TOKEN 环境变量，请手动粘贴（输入不回显）")
    token = getpass.getpass("GitHub token (repo + workflow scope): ").strip()
    if not token:
        sys.exit("! token 为空，退出")
    return token


def resolve_repo(argv: list[str]) -> str:
    """0 次请求。命令行参数优先，其次交互输入，最后校验 owner/repo 形状。"""
    if len(argv) >= 2 and argv[1].strip():
        repo = argv[1].strip()
    else:
        repo = ""  # 用 print 而不是 input 的提示文案，避免误导
        print("· 未指定仓库，请输入 owner/repo（例如 dong20210702/guo）")
        repo = input().strip()
    if repo.count("/") != 1 or not all(part.strip() for part in repo.split("/")):
        sys.exit(f"! 仓库名形状不对：{repo}（应为 owner/repo）")
    return repo


def make_session(token: str) -> requests.Session:
    """构造会话。所有请求都带同一套 header。"""
    s = requests.Session()
    s.headers.update(
        {
            "Authorization": f"token {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "guo-setup/1.0",
        }
    )
    return s


def repo_info(session: requests.Session, repo: str) -> dict:
    """1 次请求。读 default_branch / permissions.push，确认 token 能不能写。"""
    r = session.get(f"{API}/repos/{repo}", timeout=20)
    if r.status_code == 404:
        sys.exit(f"! 仓库不存在或 token 无权访问：{repo}")
    if r.status_code != 200:
        sys.exit(f"! 读取仓库失败 HTTP {r.status_code}: {r.text[:200]}")
    return r.json()


def get_sha(session: requests.Session, repo: str, path: str, branch: str) -> str | None:
    """1 次请求。存在返回 sha，不存在返回 None（空仓库会是 404，属正常）。"""
    url = f"{API}/repos/{repo}/contents/{quote(path)}"
    r = session.get(url, params={"ref": branch}, timeout=20)
    if r.status_code == 200:
        data = r.json()
        if isinstance(data, dict):
            return data.get("sha")
    elif r.status_code not in (404,):
        print(f"  ! 读取 {path} 失败 HTTP {r.status_code}")
    return None


def put_file(
    session: requests.Session,
    repo: str,
    path: str,
    content: str,
    branch: str,
    message: str,
) -> str:
    """1~2 次请求（先查 sha 再 PUT）。返回 'created' / 'updated' / 'unchanged'。"""
    sha = get_sha(session, repo, path, branch)
    payload: dict = {
        "message": message,
        "content": base64.b64encode(content.encode("utf-8")).decode("ascii"),
        "branch": branch,
    }
    if sha:
        payload["sha"] = sha
    r = session.put(
        f"{API}/repos/{repo}/contents/{quote(path)}",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        timeout=30,
    )
    if r.status_code in (200, 201):
        return "updated" if sha else "created"
    # 422 通常是 sha 不匹配（并发提交）或路径非法
    print(f"  ! 上传 {path} 失败 HTTP {r.status_code}: {r.text[:300]}")
    return "failed"


def main(argv: list[str]) -> int:
    token = resolve_token()
    repo = resolve_repo(argv)
    session = make_session(token)

    info = repo_info(session, repo)
    branch = info.get("default_branch") or "main"
    perms = info.get("permissions") or {}
    print(f"· 目标：{repo}（默认分支 {branch}，push={perms.get('push')}）")
    if perms and not perms.get("push"):
        sys.exit("! token 对该仓库没有 push 权限")

    ok = failed = 0
    for rel in FILES:
        src = ROOT / rel
        if rel == "REPORT.md" and not src.exists():
            content = PLACEHOLDER_REPORT
        elif src.exists():
            content = src.read_text(encoding="utf-8")
        else:
            print(f"  - 跳过缺失文件 {rel}")
            continue
        action = put_file(session, repo, rel, content, branch, f"chore: sync {rel}")
        if action == "failed":
            failed += 1
        else:
            ok += 1
            print(f"  ✓ {rel} → {action}")

    owner, name = repo.split("/")
    actions_url = f"https://github.com/{repo}/actions"
    secrets_url = f"https://github.com/{repo}/settings/secrets/actions"

    print()
    print("=" * 62)
    print(f"上传完成：成功 {ok} 个，失败 {failed} 个")
    print()
    print("① 必配 Secret（否则扫描能跑但不会推送）：")
    print(f"   {secrets_url}")
    print("   NTFY_TOPIC = hg-<12 位以上随机串>")
    print("   生成：python -c \"import uuid;print('hg-'+uuid.uuid4().hex[:12])\"")
    print("   注意：ntfy.sh 公共实例上 topic 可被任意订阅，别用可猜的名字。")
    print()
    print("② 首次手动触发（验证整条链路，不必等定时）：")
    print(f"   {actions_url}")
    print("   选 Scan workflow → Run workflow → 选 main 分支")
    print()
    print("③ 本地先验证（不花 Actions 额度）：")
    print("   GITHUB_TOKEN=... python scanner.py --dry-run")
    print("=" * 62)
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
