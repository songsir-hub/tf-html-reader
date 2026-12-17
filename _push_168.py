#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一次性：把 1.6.8 的 12 个改动文件通过 GitHub Contents API 推送。
铁律：PUT /repos/{o}/{r}/contents/{path}（git push 本机被掐）；逐文件，带远端 sha；推送后核对条目。
凭据只读 secrets.json，不落盘、不打印。"""
import json, os, base64, urllib.request, urllib.error, time

REPO = "songsir-hub/tf-html-reader"
BASE = "https://api.github.com/repos/" + REPO + "/contents/"
TOK = json.load(open(r"C:\Users\Song\.workbuddy\secrets.json", encoding="utf-8"))["github"]["songsir_hub"]["token"]
ROOT = "D:/tools/tf-html-reader"
FILES = [
    "assets/tts_bridge.js", "assets/about.html",
    "src/song/tools/tfreader/MainActivity.java", "src/song/tools/tfreader/TtsBridge.java",
    "res/values/strings.xml", "res/values-en/strings.xml", "res/values-zh-rTW/strings.xml",
    "AndroidManifest.xml", ".github/workflows/build-apk.yml", "inspect_apk_id.py",
    "tests/verify_voice_lang_fallback.py", "docs/offline-hd-voice-setup.md",
]
MSG = "1.6.8: UI polish (remove red bar, align dropdowns, bg name, WeChat link) + EN voice fix + i18n"

def api(url, method="GET", data=None):
    h = {"Authorization": "Bearer " + TOK, "User-Agent": "boya-push", "Accept": "application/vnd.github+json"}
    body = None
    if data is not None:
        body = json.dumps(data).encode()
        h["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=body, headers=h, method=method)
    return urllib.request.urlopen(req, timeout=30)

# 主分支最新 commit（退路）
main = json.load(api("https://api.github.com/repos/" + REPO + "/git/ref/heads/main"))
print("PARENT(main):", main["object"]["sha"])

done, skip, fail = [], [], []
for f in FILES:
    local = os.path.join(ROOT, f.replace("/", os.sep))
    content = open(local, "rb").read()
    url = BASE + f
    sha = None
    try:
        old = json.load(api(url))
        if old.get("content", "").replace("\n", "") == base64.b64encode(content).decode():
            skip.append(f); print("SKIP (same):", f); continue
        sha = old["sha"]
    except urllib.error.HTTPError as e:
        if e.code != 404: raise
    payload = {"message": MSG, "content": base64.b64encode(content).decode(), "branch": "main"}
    if sha: payload["sha"] = sha
    for attempt in range(3):
        try:
            r = json.load(api(url, "PUT", payload))
            done.append((f, r["commit"]["sha"][:8]))
            print("PUSHED:", f, "->", r["commit"]["sha"][:8])
            break
        except Exception as e:
            print("  retry", attempt + 1, f, e)
            time.sleep(2)
    else:
        fail.append(f)

print("\n=== SUMMARY ===")
print("pushed:", len(done), " skipped:", len(skip), " failed:", len(fail))
for f, s in done: print("  +", f, s)
if fail:
    print("FAILED:")
    for f in fail: print("  !", f)
