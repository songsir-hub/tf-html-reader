# -*- coding: utf-8 -*-
"""Guard for the 21:2x SAF start-folder change (Books on card/internal).

Usage:
  python tests/verify_books_start.py                 # check current source
  python tests/verify_books_start.py <path>          # check any other copy
  python tests/verify_books_start.py --selftest      # prove it can go RED

The backup MainActivity.java.bak-20261116-2120 MUST fail this test;
the live source MUST pass. A guard that passes both is a false green.
"""
import os
import sys

DEFAULT = os.path.join(os.path.dirname(__file__), '..', 'src', 'song',
                       'tools', 'tfreader', 'MainActivity.java')
BAK = DEFAULT + '.bak-20261116-2120'


def checks(s):
    r = []

    def ck(label, ok):
        r.append((label, bool(ok)))

    ck('有 removableVol() 助手',
       'private String removableVol()' in s)
    ck('用 getExternalFilesDirs(null) 枚举卷（API19+，无需新权限）',
       'getExternalFilesDirs(null)' in s)
    ck('排除 internal emulated 卷',
       '"emulated".equals(vol)' in s)
    ck('挂载可移动卷才认定为 TF 卡',
       'if (d.isDirectory()) return vol;' in s)
    ck('docId 由卷 id 拼出，TF 卡用卷 id、无卡用 primary',
       '(vol == null ? "primary" : vol) + ":Books"' in s)
    ck('EXTRA_INITIAL_URI 用的是拼出的 start',
       'i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, start)' in s)
    ck('起点含 Books 文件夹',
       '":Books"' in s)
    ck('旧的 primary:Documents 起点已去除',
       '"primary:Documents"' not in s)
    ck('仍在 API 26 分支内（老机 API19 不受影响）',
       'if (Build.VERSION.SDK_INT >= 26)' in s)
    return r


def main():
    args = sys.argv[1:]
    selftest = '--selftest' in args
    path = DEFAULT if not args else args[0]
    if selftest:
        src = open(BAK, 'r', encoding='utf-8').read()
        label = 'BACKUP (want RED)'
    else:
        src = open(path, 'r', encoding='utf-8').read()
        label = path
    r = checks(src)
    bad = [l for l, ok in r if not ok]
    for l, ok in r:
        print(('PASS  ' if ok else 'FAIL  ') + l)
    print('\n%s: %d/%d passed' % (label, len(r) - len(bad), len(r)))
    if selftest:
        if not bad:
            print('FAIL selftest: backup should have gone RED')
            return 1
        print('SELFTEST PASS: guard has discriminating power (%d RED)' % len(bad))
        return 0
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
