#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Split the Boya bundle into eight lanzou-friendly ZIPs (<100 MB each).

Volume 1: app + NCE1 + web shell + gift ebook
Volumes 2-4: NCE2 / NCE3 / NCE4 (1997 edition)
Volumes 5-8: NCE1_85 / NCE2_85 / NCE3_85 / NCE4_85 (1985 edition)
data.json ships the original 8-book catalog; all eight volumes form the full bundle.
"""
import json
import os
import shutil
import time
import zipfile

ROOT = "D:/study/NCE-离线学习"
DIST = "D:/tools/tf-html-reader/dist"
OUT_DIR = "D:/AI/workbuddy/博雅软件/蓝奏云分卷"
GIFT = "D:/books/高性价比人生指南.epub"
ARC_ROOT = "博雅礼包-v1.5.0"
STORED_EXT = {".mp3", ".jpg", ".jpeg", ".png"}

VOLUMES = [
    ("1of8-主程序+NCE1", ["NCE1"]),
    ("2of8-NCE2", ["NCE2"]),
    ("3of8-NCE3", ["NCE3"]),
    ("4of8-NCE4", ["NCE4"]),
    ("5of8-NCE1_85", ["NCE1_85"]),
    ("6of8-NCE2_85", ["NCE2_85"]),
    ("7of8-NCE3_85", ["NCE3_85"]),
    ("8of8-NCE4_85", ["NCE4_85"]),
]

NCE_FILES = [
    "index.html", "index.legacy.html", "新概念英语点读.html", "data.json",
    "manifest.webmanifest", "boya-shengyin-C.svg", "apple-touch-icon.png",
    "icon-192.png", "icon-512.png", "favicon.ico", "LICENSE",
    "使用说明.txt", "使用说明-卡.txt",
    "legacy-entry.js", "legacy-fetch-shim.js", "legacy-symbol-guard.js",
]
NCE_DIRS = ["css", "js"]

README = """博雅礼包 v1.5.0 · 分卷 1/8
============================

因蓝奏云单文件不足 100MB，本礼包拆成 8 个 zip。
请把 8 个 zip 全部解压到同一个文件夹（例如「博雅礼包-v1.5.0」），
解压后即得到完整目录；不要只解压其中一卷。

卷 1：主程序 + 点读网页 + NCE1 音频 + 赠书（本卷）
卷 2：NCE2 音频        卷 3：NCE3 音频        卷 4：NCE4 音频
卷 5：NCE1_85 音频     卷 6：NCE2_85 音频     卷 7：NCE3_85 音频
卷 8：NCE4_85 音频
（卷 1–4 为 1997 版，卷 5–8 为 1985 版，共 8 册 559 课）

本卷内容
--------
01_博雅阅读器/  新机版 + 老机版 APK、安装与设置说明、SHA256SUMS
02_新概念英语点读/  网页、css/js、完整 data.json（8 册）、NCE1 音频
03_赠书/  高性价比人生指南.epub

用法
----
1. 先装 APK：新机用 boya-reader-1.5.0.apk；Android 4.4/5.0 老设备用
   boya-reader-legacy-1.5.0.apk。微软神经语音配置见「安装与设置说明.md」。
2. 把整个「02_新概念英语点读」文件夹拷到手机/平板存储或 TF 卡，
   用 Chrome / Edge 打开 index.html；网页与 audio 必须同级，不能拆开。
3. 赠书用博雅阅读器或任意 EPUB 阅读器打开。

说明
----
八卷合并后即完整礼包，data.json 保持原始 8 册目录，不会缺册。
MP3 已压缩，ZIP 中基本不再缩小，属正常现象。

松朗制 · 博雅小筑
"""


def add_file(zf, src, arc):
    zi = zipfile.ZipInfo.from_file(src, arc)
    ext = os.path.splitext(src)[1].lower()
    zi.compress_type = zipfile.ZIP_STORED if ext in STORED_EXT else zipfile.ZIP_DEFLATED
    if zi.compress_type == zipfile.ZIP_DEFLATED:
        zi.compress_level = 6
    with open(src, "rb") as fin, zf.open(zi, "w") as fout:
        shutil.copyfileobj(fin, fout, 1024 * 1024)


def make_data_json():
    """Ship the original 8-book catalog: all eight volumes are present."""
    with open(os.path.join(ROOT, "data.json"), encoding="utf-8") as f:
        data = json.load(f)
    assert len(data["books"]) == 8, data
    return json.dumps(data, ensure_ascii=False, indent=2) + "\n"


def build():
    os.makedirs(OUT_DIR, exist_ok=True)
    data_json = make_data_json()
    results = []
    for idx, (label, books) in enumerate(VOLUMES):
        out = os.path.join(OUT_DIR, "博雅礼包-v1.5.0-%s.zip" % label)
        tmp = out + ".tmp"
        count = 0
        t0 = time.time()
        with zipfile.ZipFile(tmp, "w", allowZip64=True) as zf:
            def put(src, arc):
                nonlocal count
                add_file(zf, src, arc)
                count += 1

            if idx == 0:
                zf.writestr(ARC_ROOT + "/00_先看我.txt", README.encode("utf-8"))
                count += 1
                for name in ("boya-reader-1.5.0.apk", "boya-reader-legacy-1.5.0.apk",
                             "安装与设置说明.md", "SHA256SUMS.txt"):
                    put(os.path.join(DIST, name), ARC_ROOT + "/01_博雅阅读器/" + name)
                for name in NCE_FILES:
                    p = os.path.join(ROOT, name)
                    if not os.path.isfile(p):
                        raise SystemExit("missing web file: " + name)
                    if name == "data.json":
                        zf.writestr(ARC_ROOT + "/02_新概念英语点读/data.json",
                                    data_json.encode("utf-8"))
                        count += 1
                    else:
                        put(p, ARC_ROOT + "/02_新概念英语点读/" + name)
                for d in NCE_DIRS:
                    base = os.path.join(ROOT, d)
                    for dirpath, _, names in os.walk(base):
                        for fn in sorted(names):
                            src = os.path.join(dirpath, fn)
                            rel = os.path.relpath(src, ROOT).replace("\\", "/")
                            put(src, ARC_ROOT + "/02_新概念英语点读/" + rel)
                put(GIFT, ARC_ROOT + "/03_赠书/高性价比人生指南.epub")
            else:
                zf.writestr(ARC_ROOT + ("/卷%d-说明.txt" % (idx + 1)),
                            ("本卷为 NCE%d 音频，请与卷 1 一并解压到同一文件夹。\n" % (idx + 1)).encode("utf-8"))
                count += 1

            for book in books:
                base = os.path.join(ROOT, "audio", book)
                for dirpath, _, names in os.walk(base):
                    for fn in sorted(names):
                        src = os.path.join(dirpath, fn)
                        rel = os.path.relpath(src, ROOT).replace("\\", "/")
                        put(src, ARC_ROOT + "/02_新概念英语点读/" + rel)

        os.replace(tmp, out)
        size = os.path.getsize(out)
        results.append({"file": os.path.basename(out), "entries": count,
                        "bytes": size, "MiB": round(size / 1048576, 1),
                        "under_100MiB": size < 100 * 1048576,
                        "seconds": round(time.time() - t0, 1)})
    print(json.dumps(results, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    build()
