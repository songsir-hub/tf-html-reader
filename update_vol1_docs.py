# -*- coding: utf-8 -*-
"""更新第一卷内的说明书与「先看我」，保留其他全部条目。

源文件：D:/AI/workbuddy/博雅软件/下载说明书-v1.5.0.txt
目标卷：D:/AI/workbuddy/博雅软件/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip

先完整读入内存 → 写临时 zip → 校验（大小/CRC/条目守恒/其他条目逐字节一致）
→ 通过后 os.replace，避免中途损坏。
"""
import os
import sys
import zipfile
import hashlib
from datetime import datetime

ROOT = 'D:/AI/workbuddy/博雅软件'
SRC = ROOT + '/下载说明书-v1.5.0.txt'
VOL = ROOT + '/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip'
TMP = VOL + '.tmp'
BAK = ROOT + '/旧第一卷备份-20261128/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip'
PREFIX = '博雅礼包-v1.5.0/'
README = PREFIX + '00_下载说明书.txt'
SEE = PREFIX + '00_先看我.txt'
HARD = 100_000_000

OLD_SEE = ('请把 4 个 zip 全部下载，并解压到同一个文件夹（例如「博雅礼包-v1.5.0」），\n'
           '解压后即得到完整目录；不要只解压其中一卷。')
NEW_SEE = ('建议把 4 个 zip 下载到目标盘的 Books 文件夹（如 D:\\Books），\n'
           '再一并解压到同一处，得到 D:\\Books\\博雅礼包-v1.5.0\\ 完整目录；\n'
           '不要只解压其中一卷。')


def main():
    if not os.path.isfile(BAK):
        print('FAIL: backup missing:', BAK)
        return 1

    with open(SRC, 'rb') as f:
        raw = f.read()
    readme = b'\xef\xbb\xbf' + raw.decode('utf-8-sig').encode('utf-8')

    with zipfile.ZipFile(VOL, 'r') as z:
        entries = [(i, z.read(i.filename)) for i in z.infolist()]
        old_comment = z.comment
    upd = {}
    for info, data in entries:
        if info.filename == SEE:
            s = data.decode('utf-8-sig')
            if OLD_SEE not in s:
                print('FAIL: old 先看我 paragraph not found; skip to avoid double edit')
                return 1
            s = s.replace(OLD_SEE, NEW_SEE)
            upd[SEE] = ('\ufeff' + s.replace('\ufeff', '')).encode('utf-8')
    if SEE not in upd:
        print('FAIL: 先看我 not found in volume')
        return 1
    if README not in [i.filename for i, _ in entries]:
        print('FAIL: readme not found in volume')
        return 1
    upd[README] = readme

    dt = datetime(2026, 11, 28, 19, 20, 0).timetuple()[:6]
    with zipfile.ZipFile(TMP, 'w') as z:
        z.comment = old_comment
        for info, data in entries:
            if info.filename in upd:
                ni = zipfile.ZipInfo(info.filename, date_time=dt)
                ni.compress_type = zipfile.ZIP_DEFLATED
                ni.external_attr = 0o644 << 16
                z.writestr(ni, upd[info.filename])
            else:
                z.writestr(info, data)

    size = os.path.getsize(TMP)
    if size >= HARD:
        print('FAIL: size %d >= %d' % (size, HARD))
        os.remove(TMP)
        return 1
    with zipfile.ZipFile(TMP, 'r') as z:
        if z.testzip() is not None:
            print('FAIL: CRC')
            os.remove(TMP)
            return 1
        got = z.namelist()
        if len(got) != len(entries) or len(got) != len(set(got)):
            print('FAIL: entries changed')
            os.remove(TMP)
            return 1
        for info, data in entries:
            if info.filename in upd:
                if z.read(info.filename) != upd[info.filename]:
                    print('FAIL: update mismatch:', info.filename)
                    os.remove(TMP)
                    return 1
            elif z.read(info.filename) != data:
                print('FAIL: untouched entry changed:', info.filename)
                os.remove(TMP)
                return 1

    os.replace(TMP, VOL)
    sha = hashlib.sha256(open(VOL, 'rb').read()).hexdigest()
    print('OK')
    print('  size   : %d B (headroom %d B)' % (size, HARD - size))
    print('  entries: %d (unchanged)' % len(entries))
    print('  updated:', README, '|', SEE)
    print('  sha256 :', sha)
    return 0


if __name__ == '__main__':
    sys.exit(main())
