# -*- coding: utf-8 -*-
"""把下载说明书插入第一卷 ZIP，保留原有全部条目与元数据。

源文件：D:/AI/workbuddy/博雅软件/下载说明书-v1.5.0.txt
目标卷：D:/AI/workbuddy/博雅软件/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip
写回方式：先写临时文件并校验，通过后才 os.replace 覆盖，避免中途损坏。
"""
import os
import sys
import zipfile
import hashlib

ROOT = 'D:/AI/workbuddy/博雅软件'
SRC = ROOT + '/下载说明书-v1.5.0.txt'
VOL = ROOT + '/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip'
TMP = VOL + '.tmp'
BAK = ROOT + '/旧第一卷备份-20261128/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip'
ARC = '博雅礼包-v1.5.0/00_下载说明书.txt'
HARD = 100_000_000


def main():
    if not os.path.isfile(BAK):
        print('FAIL: backup missing:', BAK)
        return 1
    # 一次性完整读入内存，避免边读边写截断
    with open(SRC, 'rb') as f:
        raw = f.read()
    text = raw.decode('utf-8-sig')
    payload = b'\xef\xbb\xbf' + text.encode('utf-8')  # UTF-8 BOM，方便记事本/安卓打开

    with zipfile.ZipFile(VOL, 'r') as z:
        infos = z.infolist()
        entries = [(i, z.read(i.filename)) for i in infos]
        old_comment = z.comment

    names = [i.filename for i, _ in entries]
    if len(names) != len(set(names)):
        print('FAIL: original zip has duplicate paths')
        return 1
    if ARC in names:
        print('FAIL: readme already present, refusing to duplicate')
        return 1

    from datetime import datetime
    dt = datetime(2026, 11, 28, 19, 10, 0).timetuple()[:6]
    new_info = zipfile.ZipInfo(ARC, date_time=dt)
    new_info.compress_type = zipfile.ZIP_DEFLATED
    new_info.external_attr = 0o644 << 16

    with zipfile.ZipFile(TMP, 'w') as z:
        z.comment = old_comment
        for info, data in entries:
            z.writestr(info, data)
        z.writestr(new_info, payload)

    # 校验：大小、CRC、条目守恒、内容逐字节一致
    size = os.path.getsize(TMP)
    if size >= HARD:
        print('FAIL: new volume too large: %d >= %d' % (size, HARD))
        os.remove(TMP)
        return 1
    with zipfile.ZipFile(TMP, 'r') as z:
        if z.testzip() is not None:
            print('FAIL: CRC check failed')
            os.remove(TMP)
            return 1
        got = z.namelist()
        if len(got) != len(entries) + 1 or len(got) != len(set(got)):
            print('FAIL: entry count / duplicate check failed')
            os.remove(TMP)
            return 1
        if z.read(ARC) != payload:
            print('FAIL: readme content mismatch')
            os.remove(TMP)
            return 1
        for info, data in entries:
            if z.read(info.filename) != data:
                print('FAIL: original entry changed:', info.filename)
                os.remove(TMP)
                return 1

    os.replace(TMP, VOL)
    sha = hashlib.sha256(open(VOL, 'rb').read()).hexdigest()
    print('OK')
    print('  volume    :', VOL)
    print('  size      : %d B (< %d, headroom %d B)' % (size, HARD, HARD - size))
    print('  entries   : %d -> %d' % (len(entries), len(entries) + 1))
    print('  added     :', ARC)
    print('  readme    : %d B (UTF-8 BOM)' % len(payload))
    print('  sha256    :', sha)
    return 0


if __name__ == '__main__':
    sys.exit(main())
