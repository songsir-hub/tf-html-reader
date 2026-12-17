#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通用单文件推送：python _push_any.py <repo-relative-path> <commit-message>"""
import json, os, base64, sys, time, urllib.request

REPO = "songsir-hub/tf-html-reader"
BASE = "https://api.github.com/repos/" + REPO + "/contents/"
TOK = json.load(open(r"C:\Users\Song\.workbuddy\secrets.json", encoding="utf-8"))["github"]["songsir_hub"]["token"]
FILE = sys.argv[1]
MSG = sys.argv[2] if len(sys.argv) > 2 else "update " + FILE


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
print("OLD blob:", sha, len(content))
payload = {"message": MSG, "content": base64.b64encode(content).decode(), "branch": "main", "sha": sha}
r = json.load(api(url, "PUT", payload))
print("PUSHED -> commit", r["commit"]["sha"])
time.sleep(2)
rb = base64.b64decode(json.load(api(url))["content"].replace("\n", ""))
print("VERIFY:", "MATCH" if rb == content else "MISMATCH", len(rb))
print("COMMIT:", r["commit"]["sha"])
