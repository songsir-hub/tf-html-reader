#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""修复 CI 编译错误：requestFocusNodeHref 参数是 Message 不是 Handler，返回 void。
铁律：PUT /repos/{o}/{r}/contents/{path}（git push 本机被掐）；带远端 sha；推后逐字节核对。
凭据只读 secrets.json，不落盘、不打印。只推 MainActivity.java 一个文件，一次 CI。"""
import json, os, base64, urllib.request, urllib.error, time

REPO = "songsir-hub/tf-html-reader"
BASE = "https://api.github.com/repos/" + REPO + "/contents/"
TOK = json.load(open(r"C:\Users\Song\.workbuddy\secrets.json", encoding="utf-8"))["github"]["songsir_hub"]["token"]
ROOT = "D:/tools/tf-html-reader"
FILE = "src/song/tools/tfreader/MainActivity.java"
MSG = "1.6.8c: fix About long-press link copy (requestFocusNodeHref takes Message, returns void)"


def api(url, method="GET", data=None):
    h = {"Authorization": "Bearer " + TOK, "User-Agent": "boya-push",
         "Accept": "application/vnd.github+json"}
    body = None
    if data is not None:
        body = json.dumps(data).encode()
        h["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=body, headers=h, method=method)
    return urllib.request.urlopen(req, timeout=30)


main = json.load(api("https://api.github.com/repos/" + REPO + "/git/ref/heads/main"))
print("PARENT(main):", main["object"]["sha"])

local = os.path.join(ROOT, FILE.replace("/", os.sep))
content = open(local, "rb").read()
url = BASE + FILE
old = json.load(api(url))
sha = old["sha"]
print("OLD blob sha:", sha, " bytes:", len(content))

payload = {"message": MSG, "content": base64.b64encode(content).decode(), "branch": "main", "sha": sha}
newsha = None
for attempt in range(3):
    try:
        r = json.load(api(url, "PUT", payload))
        newsha = r["commit"]["sha"]
        print("PUSHED:", FILE, "-> commit", newsha[:12])
        break
    except Exception as e:
        print("  retry", attempt + 1, e)
        time.sleep(2)
if not newsha:
    raise SystemExit("PUSH FAILED")

# 逐字节核对远端产物
for attempt in range(5):
    remote = json.load(api(url))
    rb = base64.b64decode(remote["content"].replace("\n", ""))
    if rb == content:
        print("VERIFY: MATCH remote blob", remote["sha"][:12], "bytes", len(rb))
        break
    print("  verify retry", attempt + 1, "remote bytes", len(rb))
    time.sleep(2)
else:
    raise SystemExit("VERIFY FAILED - remote does not match local")

print("COMMIT:", newsha)
