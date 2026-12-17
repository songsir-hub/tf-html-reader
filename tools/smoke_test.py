#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
博雅阅读器（安卓）真机自动冒烟测试 —— 2026-12-16 Song 要求。

背景：此前 14 个守卫全是代码层/VM 层，一条 adb 都没用，导致
「新装首句不弹旁白发音人」「升级后 404」「语速档位不生效」这些
真机行为问题全靠人工逐个设备试听，效率极低。本脚本把人工那套
（启动 -> 进书 -> 朗读 -> 抓 logcat）自动化并加断言。

判据（今天反复验证过 tts_speak_success 可靠）：
  1. 点朗读后 N 秒内出现新的 tts_speak_success（真的出声了）
  2. UI dump 里没有「没找到这个页面 / 未设置旁白发音人」
  3. logcat 里没有 TTS 失败/引擎未绑定的报错
  4. （可选）speak 日志的 rate 字段 == 期望档位

用法：
  python tools/smoke_test.py                      # 自动选第一台设备
  python tools/smoke_test.py -s <serial>          # 指定设备
  python tools/smoke_test.py --no-tap             # 只查升级后是否 404（不进书朗读）
  python tools/smoke_test.py --expect-rate 200    # 断言 rate=200（2.0×）
  python tools/smoke_test.py --skip-installed     # 不装 apk，只测已装版本

依赖：adb 在 PATH；Python 3（仅标准库）。无需 root。
"""

import argparse
import os
import re
import subprocess
import sys
import time
from datetime import datetime

BASE = r'D:\tools\tf-html-reader'
APK = r'D:\tools\tf-html-reader\_apk168n\boya-reader.apk'  # 可用 --apk 覆盖
PKG = 'song.tools.tfreader'
ACT = PKG + '/.MainActivity'
LOG_TAG = 'tts_speak_success'


def sh(args, serial, timeout=30):
    cmd = ['adb']
    if serial:
        cmd += ['-s', serial]
    cmd += args
    try:
        return subprocess.run(cmd, capture_output=True, text=True,
                              encoding='utf-8', errors='replace', timeout=timeout)
    except subprocess.TimeoutExpired:
        return subprocess.CompletedProcess(cmd, -1, '', 'TIMEOUT')


def devices():
    out = sh(['devices'], None).stdout
    return [ln.split()[0] for ln in out.splitlines()
            if '\tdevice' in ln and 'authoriz' not in ln]


def timestamp():
    """logcat 起点：只要本次点击之后的新日志，避免旧记录假绿。"""
    return datetime.now().strftime('%m-%d %H:%M:%S.')


def dump_ui(serial):
    sh(['shell', 'uiautomator', 'dump', '/sdcard/window_dump.xml'], serial)
    r = sh(['shell', 'cat', '/sdcard/window_dump.xml'], serial)
    return r.stdout


def find_btn(xml, label):
    """从 uiautomator dump 里按文字找可点击项的 bounds，返回中心坐标。
    写死坐标会在不同分辨率/不同设备上点空，这是今天反复踩的坑。"""
    for node in re.findall(r'<node[^>]*>', xml):
        m = re.search(r'text="([^"]*)"', node)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if not (m and b):
            continue
        if label in m.group(1):
            x1, y1, x2, y2 = map(int, b.groups())
            return (x1 + x2) // 2, (y1 + y2) // 2
    return None


def tap(serial, xy):
    sh(['shell', 'input', 'tap', str(xy[0]), str(xy[1])], serial)


def logcat_since(serial, since, grep_list):
    r = sh(['logcat', '-d', '-b', 'all'], serial, timeout=40)
    hits = []
    for ln in r.stdout.splitlines():
        if ln[:18] < since:          # 只要起点之后的新行
            continue
        if ' I ' + LOG_TAG in ln:
            hits.append(('SPEAK', ln))
        for pat, kind in grep_list:
            if pat in ln:
                hits.append((kind, ln))
    return hits


def check(label, ok, detail=''):
    mark = 'PASS' if ok else 'FAIL'
    print(f'[{mark}] {label}' + (('  -> ' + detail) if detail else ''))
    return ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('-s', '--serial')
    ap.add_argument('--no-tap', action='store_true', help='只验升级后不 404')
    ap.add_argument('--skip-installed', action='store_true', help='不重装 apk')
    ap.add_argument('--apk', help='指定 apk 路径；默认用最新构建')
    ap.add_argument('--expect-rate', type=int, help='断言 speak 日志 rate 字段')
    ap.add_argument('--settle', type=float, default=8, help='点朗读后等待秒数')
    args = ap.parse_args()

    devs = devices()
    if not devs:
        print('[FAIL] 没有已授权的 adb 设备（adb devices 为空）')
        return 2
    serial = args.serial or devs[0]
    print(f'== 设备 {serial} | {len(devs)} 台在线 ==\n')

    if not args.skip_installed:
        apk = args.apk or APK
        if not os.path.isfile(apk):
            print(f'[FAIL] apk 不存在: {apk}（用 --apk 指定，或 --skip-installed 跳过安装）')
            return 2
        r = sh(['install', '-r', apk], serial, timeout=180)
        ok = 'Success' in r.stdout
        if not check('安装 1.6.8m', ok, r.stdout.strip()[-80:]):
            return 1

    # 启动
    sh(['shell', 'am', 'start', '-n', ACT], serial)
    time.sleep(3)
    since = timestamp()

    results = []
    xml = dump_ui(serial)

    # 判据：升级后不 404
    bad404 = ('没找到这个页面' in xml) or ('未设置旁白发音人' in xml)
    results.append(check('启动后无 404 / 无旁白提示', not bad404))

    if not args.no_tap:
        # 找朗读按钮，动态坐标
        play = find_btn(xml, '朗读')
        if not play:
            check('找到「朗读」按钮', False)
            return 1
        tap(serial, play)
        print(f'   点朗读 @ {play}，等待 {args.settle}s ...')
        time.sleep(args.settle)

        hits = logcat_since(serial, since, [
            ('未设置旁白发音人', 'NO_VOICE'),
            ('not bound to TTS engine', 'ENGINE_DOWN'),
            ('unable to synthesize', 'SYNTH_FAIL'),
        ])
        speaks = [ln for k, ln in hits if k == 'SPEAK']
        results.append(check('点朗读后有新的 tts_speak_success', len(speaks) > 0,
                             f'{len(speaks)} 条'))
        for kind, bad in [('NO_VOICE', '未设置旁白发音人'),
                          ('ENGINE_DOWN', '引擎断连'),
                          ('SYNTH_FAIL', '合成失败')]:
            found = [ln for k, ln in hits if k == kind]
            results.append(check(f'无「{bad}」', not found,
                                 (found[0][-70:] if found else '')))

        if args.expect_rate is not None and speaks:
            # 日志形如 [pkg,uid,pid,len,zho-CHN,200,100,...]
            rates = re.findall(r'zho-CHN,\s*(\d+)', speaks[-1])
            got = int(rates[-1]) if rates else -1
            results.append(check(f'rate == {args.expect_rate}', got == args.expect_rate,
                                 f'实际 {got}'))

        stop = find_btn(dump_ui(serial), '停止')
        if stop:
            tap(serial, stop)

    ok = all(results)
    print('\n' + ('=' * 40))
    print('RESULT: ' + ('ALL PASS' if ok else 'FAILED') +
          f'  ({sum(results)}/{len(results)})')
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
