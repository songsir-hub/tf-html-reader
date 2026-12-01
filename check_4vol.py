#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""First-fit-decreasing bin-packing check: can ALL bundle files fit in 4 ZIPs?"""
import os

R = "D:/study/NCE-离线学习"
D = "D:/tools/tf-html-reader/dist"
B = "D:/books/高性价比人生指南.epub"

files = []
for dp, _, fs in os.walk(os.path.join(R, "audio")):
    for f in fs:
        p = os.path.join(dp, f)
        files.append((p, os.path.getsize(p)))
for n in ["index.html", "index.legacy.html", "新概念英语点读.html", "data.json",
          "manifest.webmanifest", "boya-shengyin-C.svg", "apple-touch-icon.png",
          "icon-192.png", "icon-512.png", "favicon.ico", "LICENSE",
          "使用说明.txt", "使用说明-卡.txt", "legacy-entry.js",
          "legacy-fetch-shim.js", "legacy-symbol-guard.js"]:
    p = os.path.join(R, n)
    files.append((p, os.path.getsize(p)))
for d in ["css", "js"]:
    for dp, _, fs in os.walk(os.path.join(R, d)):
        for f in fs:
            p = os.path.join(dp, f)
            files.append((p, os.path.getsize(p)))
for n in ["boya-reader-1.5.0.apk", "boya-reader-legacy-1.5.0.apk",
          "安装与设置说明.md", "SHA256SUMS.txt"]:
    p = os.path.join(D, n)
    files.append((p, os.path.getsize(p)))
files.append((B, os.path.getsize(B)))


def cost(p, s):
    # local header + central directory entry, UTF-8 name counted twice
    return s + 76 + 2 * len(os.path.basename(p).encode("utf-8"))


files.sort(key=lambda x: -x[1])
raw = sum(s for _, s in files)
est = sum(cost(p, s) for p, s in files) + 4 * 22
print("files      =", len(files))
print("raw bytes  =", raw, "=", round(raw / 1048576, 1), "MiB")
print("zip est    =", est, "=", round(est / 1048576, 1), "MiB")
print("100MB*4    =", 400000000, "headroom", 400000000 - est)
print("100MiB*4   =", 419430400, "headroom", 419430400 - est)

for cap in (100000000, 104857600):
    bins = [0] * 4
    for p, s in files:
        c = cost(p, s)
        i = min(range(4), key=lambda k: bins[k])
        bins[i] += c
    print("cap", cap, "-> loads", bins,
          "max", max(bins), "OK" if all(b < cap for b in bins) else "FAIL")
