#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Build the Boya Reader + NCE offline point-reading + gift ebook bundle.

Reads only the explicitly named source files; never modifies or deletes them.
"""
import os
import shutil
import time
import zipfile

ROOT = "D:/study/NCE-离线学习"
DIST = "D:/tools/tf-html-reader/dist"
GIFT = "D:/books/高性价比人生指南.epub"
OUT = "D:/AI/workbuddy/博雅软件/博雅阅读器-NCE点读-赠书礼包-v1.5.0.zip"
ARC_ROOT = "博雅礼包-v1.5.0"

# Files kept at the NCE root (everything else at that level is skipped).
NCE_FILES = [
    "index.html", "index.legacy.html", "新概念英语点读.html", "data.json",
    "manifest.webmanifest", "boya-shengyin-C.svg", "apple-touch-icon.png",
    "icon-192.png", "icon-512.png", "favicon.ico", "LICENSE",
    "使用说明.txt", "使用说明-卡.txt",
    "legacy-entry.js", "legacy-fetch-shim.js", "legacy-symbol-guard.js",
]
NCE_DIRS = ["css", "js", "audio"]
STORED_EXT = {".mp3", ".m4a", ".aac", ".ogg", ".wav", ".flac", ".jpg", ".jpeg", ".png"}

README = """博雅礼包 v1.5.0
================

内含三样，全部可离线使用：

1. 博雅阅读器 1.5.0
   - boya-reader-1.5.0.apk      新机版（Android 7+），单包内置简体 / English / 繁體三语
   - boya-reader-legacy-1.5.0.apk  老机版（Android 4.4 / 5.0 实测），沿用中文
   - 安装与设置说明.md           含微软神经语音配置步骤
   - SHA256SUMS.txt              两个 APK 的校验值

2. 新概念英语点读系统（博雅书声离线卡包）
   - 8 册 559 课，逐句 MP3 + LRC 中英对照，约 381MB，全程不联网
   - 用 Chrome / Edge 打开 index.html；老设备用 index.legacy.html
   - 网页与 audio 目录必须放在同一个文件夹，不能拆开

3. 赠书：高性价比人生指南.epub
   - 可用博雅阅读器或任意 EPUB 阅读器打开

怎么用
------
手机 / 平板：解压后先装 01_博雅阅读器 里的 APK，再把 02_新概念英语点读
整个文件夹拷到存储或 TF 卡，用 Chrome 打开 index.html。
电脑：直接解压，双击 index.html 即可（建议 Chrome / Edge）。

注意
----
- 安卓 4.4 机没有内置 TTS，老机版只能看书与点读本地音频，不能朗读文字。
- 微软神经语音需另装 TTS Server 并配置微软翻译插件，详见安装说明；云端音色需联网。
- MP3 本身已压缩，ZIP 中基本不再缩小，整包约 380MB，属于正常现象。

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


def main():
    t0 = time.time()
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    tmp = OUT + ".tmp"
    count = 0
    raw = 0
    with zipfile.ZipFile(tmp, "w", allowZip64=True) as zf:
        def put(src, arc):
            nonlocal count, raw
            add_file(zf, src, arc)
            count += 1
            raw += os.path.getsize(src)

        put_text = lambda text, arc: zf.writestr(arc, text.encode("utf-8"))
        put_text(README, ARC_ROOT + "/00_先看我.txt")
        count += 1

        for name in ("boya-reader-1.5.0.apk", "boya-reader-legacy-1.5.0.apk",
                     "安装与设置说明.md", "SHA256SUMS.txt"):
            put(os.path.join(DIST, name), ARC_ROOT + "/01_博雅阅读器/" + name)

        for name in NCE_FILES:
            p = os.path.join(ROOT, name)
            if not os.path.isfile(p):
                raise SystemExit("NCE file missing: " + name)
            put(p, ARC_ROOT + "/02_新概念英语点读/" + name)
        for d in NCE_DIRS:
            base = os.path.join(ROOT, d)
            for dirpath, _, filenames in os.walk(base):
                for fn in sorted(filenames):
                    src = os.path.join(dirpath, fn)
                    rel = os.path.relpath(src, ROOT).replace("\\", "/")
                    put(src, ARC_ROOT + "/02_新概念英语点读/" + rel)

        put(GIFT, ARC_ROOT + "/03_赠书/高性价比人生指南.epub")

    os.replace(tmp, OUT)
    print("OUT      =", OUT)
    print("files    =", count)
    print("raw MiB  =", round(raw / 1048576, 1))
    print("zip MiB  =", round(os.path.getsize(OUT) / 1048576, 1))
    print("seconds  =", round(time.time() - t0, 1))


if __name__ == "__main__":
    main()
