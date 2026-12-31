# -*- coding: utf-8 -*-
"""APK 身份识别器 —— 只读 manifest 硬判据，分辨老机版/新机版。

背景：博雅阅读器老机版与新机版版本号相同（历史 1.3.9 / 现 1.5.0），且历史上有
「名字带‘老’实为新机包」的误命名，文件名完全不可信。
唯一可靠判据是 AndroidManifest.xml 内的 versionCode 与 minSdkVersion：
  legacy（老机 Android 4.4）: versionCode 25, minSdk 19, targetSdk 19
  main  （新机 Android 7+）  : versionCode 28(1.3.9) / 29(1.5.0) / 30(1.6.0) / 31(1.6.1) / 32(1.6.2) / ... / 49(1.6.19) / 50(1.6.20) / 51(1.6.21), minSdk 24, targetSdk 29

用法：
  python inspect_apk_id.py <apk1> [apk2 ...]
  python inspect_apk_id.py --all      # 扫描 D:/tools 下所有 boya-reader*.apk

不写任何文件，纯只读。AXML 解析逻辑取自 verify_apk_v139.py（已验证）。
"""
from __future__ import annotations

import glob
import hashlib
import os
import struct
import sys
import zipfile


def read_pool(p, data):
    ctype, hsize, size = struct.unpack_from('<HHI', data, p)
    assert ctype == 1, 'first chunk is not a string pool'
    count, styles, flags, str_start, sty_start = struct.unpack_from('<IIIII', data, p + 8)
    utf8 = bool(flags & 0x100)
    offs = struct.unpack_from('<%dI' % count, data, p + hsize)
    base = p + str_start
    out = []
    for o in offs:
        q = base + o
        if utf8:
            n = data[q]; q += 1
            if n & 0x80:
                n = ((n & 0x7F) << 8) | data[q]; q += 1
            n2 = data[q]; q += 1
            if n2 & 0x80:
                n2 = ((n2 & 0x7F) << 8) | data[q]; q += 1
            out.append(data[q:q + n2].decode('utf-8', 'replace'))
        else:
            n = struct.unpack_from('<H', data, q)[0]; q += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from('<H', data, q)[0]; q += 2
            out.append(data[q:q + n * 2].decode('utf-16-le', 'replace'))
    return out, p + size


def axml_tags(data):
    pool, pos = read_pool(8, data)
    tags = []
    end = len(data)
    while pos + 8 <= end:
        ctype, hsize, size = struct.unpack_from('<HHI', data, pos)
        if size < 8:
            break
        if ctype == 0x0102:  # START_TAG
            ns, name = struct.unpack_from('<II', data, pos + 16)
            attr_start, attr_size, attr_count = struct.unpack_from('<HHH', data, pos + 24)
            ap = pos + 16 + attr_start
            attrs = {}
            for i in range(attr_count):
                ns, aname, rawv, vsize, res0, dtype, dval = struct.unpack_from(
                    '<IIIHBBI', data, ap + i * attr_size)
                key = pool[aname] if aname < len(pool) else '?'
                if dtype == 0x03 and rawv < len(pool):
                    val = pool[rawv]
                elif dtype in (0x10, 0x11, 0x12):
                    val = dval
                else:
                    val = 'type0x%02x/%d' % (dtype, dval)
                attrs[key] = val
            tags.append((pool[name] if name < len(pool) else '?', attrs))
        pos += size
    return tags


def inspect(path: str) -> dict:
    raw = open(path, 'rb').read()
    z = zipfile.ZipFile(path)
    tags = axml_tags(z.read('AndroidManifest.xml'))
    manifest = next((a for t, a in tags if t == 'manifest'), {})
    uses = next((a for t, a in tags if t == 'uses-sdk'), {})
    vc = manifest.get('versionCode')
    ms = uses.get('minSdkVersion')
    ts = uses.get('targetSdkVersion')
    if vc == 25 and ms == 19:
        kind = 'LEGACY(老机4.4)'
    elif vc in (28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38) and ms == 24:
        kind = 'MAIN(新机7+)'
    else:
        kind = 'UNKNOWN/其他版本'
    dex_info = ''
    try:
        i = z.getinfo('classes.dex')
        dex_info = f"{i.date_time[0]}-{i.date_time[1]:02d}-{i.date_time[2]:02d}"
    except KeyError:
        pass
    return {
        'path': path,
        'sha': hashlib.sha256(raw).hexdigest()[:12],
        'size': len(raw),
        'vc': vc, 'vn': manifest.get('versionName'),
        'ms': ms, 'ts': ts,
        'bridge': len(z.read('assets/tts_bridge.js')),
        'dex': dex_info,
        'kind': kind,
    }


def main():
    args = sys.argv[1:]
    if not args:
        print(__doc__)
        return 1
    if args == ['--all']:
        paths = set()
        for pat in ['D:/tools/**/boya-reader*.apk', 'D:/tools/**/*boya*reader*.apk']:
            paths.update(glob.glob(pat, recursive=True))
        paths = sorted(paths)
    else:
        paths = args
    print(f"{'判定':<18} {'verCode':>7} {'minSdk':>6} {'tgt':>4} {'bridge':>7} {'dex日期':>11} {'大小':>8}  {'路径'}")
    print('-' * 150)
    seen = {}
    for p in paths:
        if not os.path.isfile(p):
            print(f"[缺失] {p}")
            continue
        try:
            r = inspect(p)
        except Exception as e:
            print(f"[解析失败] {p}: {e}")
            continue
        seen.setdefault(r['sha'], []).append(r['path'])
        print(f"{r['kind']:<18} {str(r['vc']):>7} {str(r['ms']):>6} {str(r['ts']):>4} "
              f"{r['bridge']:>7} {r['dex']:>11} {r['size']:>8}  {r['path']}")
    print('\n=== 按 SHA256 去重后的唯一包 ===')
    for sha, ps in seen.items():
        print(f"  {sha}  ({len(ps)} 份副本)")
        for p in ps:
            print(f"      {p}")
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
