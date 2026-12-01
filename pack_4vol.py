#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Pack ALL bundle files (8 NCE books + app + web + ebook) into 4 ZIPs <100 MB.

Constraint is byte count per archive, not logical book boundaries. Files are
assigned first-fit-decreasing at FILE granularity; all volumes extract into the
same directory tree. Conservative overhead budget keeps a real headroom.
"""
import json
import os
import shutil
import time
import zipfile

SRC = "D:/study/NCE-离线学习"
DIST = "D:/tools/tf-html-reader/dist"
GIFT = "D:/books/高性价比人生指南.epub"
OUT_DIR = "D:/AI/workbuddy/博雅软件/蓝奏云分卷"
ARC_ROOT = "博雅礼包-v1.5.0"
CAP = 99_750_000          # decimal 100 MB minus ~250 KB headroom per volume
HARD = 100_000_000        # lanzou free single-file limit (conservative decimal)
STORED_EXT = {".mp3", ".jpg", ".jpeg", ".png"}

WEB_FILES = [
    "index.html", "index.legacy.html", "新概念英语点读.html", "data.json",
    "manifest.webmanifest", "boya-shengyin-C.svg", "apple-touch-icon.png",
    "icon-192.png", "icon-512.png", "favicon.ico", "LICENSE",
    "使用说明.txt", "使用说明-卡.txt", "legacy-entry.js",
    "legacy-fetch-shim.js", "legacy-symbol-guard.js",
]
APP_FILES = [
    "boya-reader-1.5.0.apk", "boya-reader-legacy-1.5.0.apk",
    "安装与设置说明.md", "SHA256SUMS.txt",
]

README = """博雅礼包 v1.5.0 · 分卷 1/4
============================

因蓝奏云免费用户单文件上限 100MB，本礼包拆成 4 个 zip。
请把 4 个 zip 全部下载，并解压到同一个文件夹（例如「博雅礼包-v1.5.0」），
解压后即得到完整目录；不要只解压其中一卷。

卷 1：主程序 + 点读网页 + 赠书 + 部分音频
卷 2 / 3 / 4：其余音频

四卷按文件体积装箱，不按册分卷；合并解压后目录完整，
data.json 列出全部 8 册（1997 版 NCE1–4 + 1985 版 NCE1_85–4_85，共 559 课）。

用法
----
1. 装 APK：新机用 boya-reader-1.5.0.apk；Android 4.4/5.0 老设备用
   boya-reader-legacy-1.5.0.apk（朗读版）。4.4 要朗读须先装讯飞语音引擎 3.0
   （https://wwamk.lanzoum.com/iAUVg4hwhyvg 提取码 ggtw）并设为首选 TTS；
   未装仍可看书与点读本地音频。微软神经语音配置见「安装与设置说明.md」。
2. 把整个「02_新概念英语点读」文件夹拷到手机/平板存储或 TF 卡，
   用 Chrome / Edge 打开 index.html；网页与 audio 必须同级，不能拆开。
3. 赠书用博雅阅读器或任意 EPUB 阅读器打开。

说明
----
MP3 已压缩，ZIP 中基本不再缩小，属正常现象。

松朗制 · 博雅小筑
"""


def overhead(name):
    # local header 30 + data descriptor 16 + central entry 46 + UTF-8 name twice
    return 92 + 2 * len(name.encode("utf-8"))


def collect():
    fixed = []
    for name in WEB_FILES:
        p = os.path.join(SRC, name)
        fixed.append((p, ARC_ROOT + "/02_新概念英语点读/" + name))
    for d in ("css", "js"):
        for dp, _, fs in os.walk(os.path.join(SRC, d)):
            for f in sorted(fs):
                p = os.path.join(dp, f)
                rel = os.path.relpath(p, SRC).replace("\\", "/")
                fixed.append((p, ARC_ROOT + "/02_新概念英语点读/" + rel))
    for name in APP_FILES:
        p = os.path.join(DIST, name)
        fixed.append((p, ARC_ROOT + "/01_博雅阅读器/" + name))
    fixed.append((GIFT, ARC_ROOT + "/03_赠书/高性价比人生指南.epub"))

    audio = []
    for dp, _, fs in os.walk(os.path.join(SRC, "audio")):
        for f in sorted(fs):
            p = os.path.join(dp, f)
            rel = os.path.relpath(p, SRC).replace("\\", "/")
            audio.append((p, ARC_ROOT + "/02_新概念英语点读/" + rel))
    return fixed, audio


def add_file(zf, src, arc):
    zi = zipfile.ZipInfo.from_file(src, arc)
    zi.compress_type = (zipfile.ZIP_STORED
                        if os.path.splitext(src)[1].lower() in STORED_EXT
                        else zipfile.ZIP_DEFLATED)
    if zi.compress_type == zipfile.ZIP_DEFLATED:
        zi.compress_level = 6
    with open(src, "rb") as fin, zf.open(zi, "w") as fout:
        shutil.copyfileobj(fin, fout, 1024 * 1024)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    fixed, audio = collect()

    # First-fit-decreasing at file level, vol 1 preloaded with fixed payload.
    loads = [sum(os.path.getsize(p) + overhead(a) for p, a in fixed) + 22, 22, 22, 22]
    assign = [[] for _ in range(4)]
    audio.sort(key=lambda x: -os.path.getsize(x[0]))
    for p, a in audio:
        c = os.path.getsize(p) + overhead(a)
        order = sorted(range(4), key=lambda i: loads[i])
        placed = False
        for i in order:
            if loads[i] + c <= CAP:
                assign[i].append((p, a))
                loads[i] += c
                placed = True
                break
        if not placed:
            raise SystemExit("no bin can hold %s (cost %d)" % (a, c))

    results = []
    for idx in range(4):
        label = "1of4-主程序+网页+赠书+音频" if idx == 0 else "%dof4-音频" % (idx + 1)
        out = os.path.join(OUT_DIR, "博雅礼包-v1.5.0-%s.zip" % label)
        tmp = out + ".tmp"
        t0 = time.time()
        with zipfile.ZipFile(tmp, "w", allowZip64=True) as zf:
            if idx == 0:
                zf.writestr(ARC_ROOT + "/00_先看我.txt", README.encode("utf-8"))
                for p, a in fixed:
                    add_file(zf, p, a)
            else:
                zf.writestr(ARC_ROOT + ("/卷%d-说明.txt" % (idx + 1)),
                            ("本卷为音频分卷，请与卷 1 一并解压到同一文件夹。"
                             "四卷合并后含全部 8 册 559 课。\n").encode("utf-8"))
            for p, a in assign[idx]:
                add_file(zf, p, a)
        size = os.path.getsize(tmp)
        if size >= HARD:
            os.remove(tmp)
            raise SystemExit("volume %d is %d bytes, exceeds %d" % (idx + 1, size, HARD))
        os.replace(tmp, out)
        results.append({"volume": idx + 1, "file": os.path.basename(out),
                        "bytes": size, "MiB": round(size / 1048576, 2),
                        "files": len(assign[idx]) + (len(fixed) if idx == 0 else 1),
                        "headroom_bytes": HARD - size,
                        "seconds": round(time.time() - t0, 1)})
    print(json.dumps(results, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
