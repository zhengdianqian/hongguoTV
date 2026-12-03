#!/usr/bin/env python3
"""对比 aston314/hongguo-tv-releases 的播放协议基线与本地快照。

只读、只比对，不修改任何源码：发现差异时以非零退出码结束，由 GitHub Actions
开 issue 提醒人工核对，避免远程数据直接改动播放链路。
"""

import base64
import json
import sys
import urllib.request
from pathlib import Path

MANIFEST = (
    "https://raw.githubusercontent.com/aston314/hongguo-tv-releases/main/"
    "resolver-profile/manifest.json"
)
SNAPSHOT = Path(__file__).with_name("playback-baseline.json")

# 只比对会直接影响取源的字段；外观、说明等噪声不参与。
TRACKED = (
    "revision",
    "updatedAt",
    "magic",
    "license",
    "signKey",
    "tabPath",
    "tabHosts",
    "tabUserAgent",
    "modelPath",
    "modelHost",
    "modelUserAgent",
    "versionCode",
    "versionName",
)


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "hongguoTV-baseline-check"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.read()


def extract(profile: dict) -> dict:
    """把签名档案压成一组可比较的取源字段。"""
    v5 = profile["v5"]
    fields = {row["key"]: row["value"] for row in v5["deviceProfile"]["fields"]}
    gates = v5["gates"]
    return {
        "revision": profile.get("revision"),
        "updatedAt": profile.get("updatedAt"),
        "magic": v5.get("magic"),
        "license": v5.get("license"),
        "signKey": v5.get("signKey"),
        "tabPath": gates["tab"]["path"],
        "tabHosts": gates["tab"]["hosts"],
        "tabUserAgent": gates["tab"]["userAgent"],
        "modelPath": gates["model"]["path"],
        "modelHost": gates["model"]["host"],
        "modelUserAgent": gates["model"]["userAgent"],
        "versionCode": fields.get("version_code"),
        "versionName": fields.get("version_name"),
    }


def remote_baseline() -> tuple[dict, dict]:
    manifest = json.loads(fetch(MANIFEST))
    payload = json.loads(base64.b64decode(manifest["payload"]))
    profile = json.loads(fetch(payload["module"]["url"]))
    return extract(profile), payload


def compare(local: dict, remote: dict) -> dict:
    return {key: (local.get(key), remote.get(key)) for key in TRACKED if local.get(key) != remote.get(key)}


def format_report(changes: dict, payload: dict) -> str:
    lines = [f"检测到 aston314 播放协议基线变化（控制版本 revision={payload.get('revision')}）：", ""]
    for key, (old, new) in changes.items():
        lines.append(f"- `{key}`: `{old}` → `{new}`")
    lines += [
        "",
        "请人工核对是否需要调整 kotlin-tv 的播放协议常量；确认后更新 "
        "`kotlin-tv/tools/playback-baseline.json` 并关闭本 Issue。",
        "本检查不会自动修改代码，也不会自动发布。",
    ]
    return "\n".join(lines)


def main() -> int:
    local = json.loads(SNAPSHOT.read_text(encoding="utf-8"))
    remote, payload = remote_baseline()
    changes = compare(local, remote)
    if not changes:
        print("播放协议基线与 aston314 一致")
        return 0
    print(format_report(changes, payload))
    return 1


if __name__ == "__main__":
    sys.exit(main())
