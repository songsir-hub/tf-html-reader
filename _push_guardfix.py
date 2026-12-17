#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""推送 verify_legacy_tts.js 断言更新（setVoice 守卫改为匹配新的 !LEGACY && ready 结构）。
铁律：PUT /repos/{o}/{r}/contents/{path}；凭据只读 secrets.json，不打印。"""
import json, os, base64, urllib.request, time

REPO = "songsir-hub/tf-html-reader"
BASE = "https://api.github.com/repos/" + REPO + "/contents/"
TOK = json.load(open(r"C:\Users\Song\.workbuddy\secrets.json", encoding="utf-8"))["github"]["songsir_hub"]["token"]
FILE = "tests/verify_legacy_tts.js"
MSG = "1.6.8d: update legacy TTS guard to match !LEGACY && ready block (auto-voice fallback)"


def api(url, method="GET", data=None):
    h = {"Authorization": "Bearer " + TOK, "User-Agent": "boya-push",
         "Accept": "application/vnd.github+json"}
    body = None
    if data is not None:
        body = json.dumps(data).encode()
        h["Content-Type"] = "application/json"
    return urllib.request.urlopen(urllib.request.Request(url, data=body, headers=h, method=method), timeout=30)


main = json.load(api("https://api.github.com/repos/" + REPO + "/git/ref/heads/main"))
print("PARENT(main):", main["object"]["sha"])
local = os.path.join("D:/tools/tf-html-reader", FILE.replace("/", os.sep))
content = open(local, "rb").read()
url = BASE + FILE
old = json.load(api(url))
sha = old["sha"]
payload = {"message": MSG, "content": base64.b64encode(content).decode(), "branch": "main", "sha": sha}
r = json.load(api(url, "PUT", payload))
print("PUSHED:", FILE, "-> commit", r["commit"]["sha"][:12])
time.sleep(2)
remote = json.load(api(url))
rb = base64.b64decode(remote["content"].replace("\n", ""))
print("VERIFY:", "MATCH" if rb == content else "MISMATCH", len(rb))
print("COMMIT:", r["commit"]["sha"])
