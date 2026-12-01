# -*- coding: utf-8 -*-
"""把下载说明书源文件同步进第一卷 ZIP，并校验链接/提取码逐字一致。

源文件：D:/AI/workbuddy/博雅软件/下载说明书-v1.5.0.txt
目标卷：D:/AI/workbuddy/博雅软件/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip

安全流程：完整读入内存 → 写临时包 → 校验（大小/CRC/条目守恒/其他条目逐字节一致/
链接与提取码无缺漏）→ os.replace。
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
ARC = '博雅礼包-v1.5.0/00_下载说明书.txt'
HARD = 100_000_000

EXPECT = [
    ('卷 1', 'https://wwamk.lanzoum.com/i1P4H4hmxjne', '3cke'),
    ('卷 2', 'https://wwamk.lanzoum.com/i6hBy4hmxrla', 'dkmq'),
    ('卷 3', 'https://wwamk.lanzoum.com/iTxWP4hmx40b', '953i'),
    ('卷 4', 'https://wwamk.lanzoum.com/iTCEn4hmxare', 'be1o'),
]


def main():
    if not os.path.isfile(BAK):
        print('FAIL: backup missing')
        return 1

    with open(SRC, 'rb') as f:
        raw = f.read()
    text = raw.decode('utf-8-sig')
    if '【待填】' in text:
        print('FAIL: placeholder still present')
        return 1
    for vol, url, code in EXPECT:
        if url not in text:
            print('FAIL: missing link', vol, url)
            return 1
        if code not in text:
            print('FAIL: missing code', vol, code)
            return 1
    payload = b'\xef\xbb\xbf' + text.encode('utf-8')

    with zipfile.ZipFile(VOL, 'r') as z:
        entries = [(i, z.read(i.filename)) for i in z.infolist()]
        old_comment = z.comment
    if ARC not in [i.filename for i, _ in entries]:
        print('FAIL: readme entry not found')
        return 1

    dt = datetime(2026, 11, 29, 0, 10, 0).timetuple()[:6]
    with zipfile.ZipFile(TMP, 'w') as z:
        z.comment = old_comment
        for info, data in entries:
            if info.filename == ARC:
                ni = zipfile.ZipInfo(ARC, date_time=dt)
                ni.compress_type = zipfile.ZIP_DEFLATED
                ni.external_attr = 0o644 << 16
                z.writestr(ni, payload)
            else:
                z.writestr(info, data)

    size = os.path.getsize(TMP)
    if size >= HARD:
        print('FAIL: size', size)
        os.remove(TMP)
        return 1
    with zipfile.ZipFile(TMP, 'r') as z:
        if z.testzip() is not None:
            print('FAIL: CRC')
            os.remove(TMP)
            return 1
        got = z.namelist()
        if len(got) != len(entries) or len(got) != len(set(got)):
            print('FAIL: entries')
            os.remove(TMP)
            return 1
        zt = z.read(ARC).decode('utf-8-sig')
        if zt != text:
            print('FAIL: readme mismatch')
            os.remove(TMP)
            return 1
        for vol, url, code in EXPECT:
            if url not in zt or code not in zt:
                print('FAIL: in-zip link/code', vol)
                os.remove(TMP)
                return 1
        for info, data in entries:
            if info.filename != ARC and z.read(info.filename) != data:
                print('FAIL: untouched entry changed', info.filename)
                os.remove(TMP)
                return 1

    os.replace(TMP, VOL)
    print('OK')
    print('  size   : %d B (headroom %d B)' % (size, HARD - size))
    print('  entries: %d (unchanged)' % len(entries))
    print('  links  : 4 + 4 codes verified')
    print('  sha256 :', hashlib.sha256(open(VOL, 'rb').read()).hexdigest())
    return 0


if __name__ == '__main__':
    sys.exit(main())
