# -*- coding: utf-8 -*-
"""生成三个「主程序」小包，用来体现软件本体小巧。

源：第一卷 ZIP（博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip）
输出：D:/AI/workbuddy/博雅软件/蓝奏云分卷-小巧版/

  博雅阅读器-新机版-1.5.0.zip   新机 APK + 说明 + 专属校验单
  博雅阅读器-老机版-1.5.0.zip   老机 APK + 说明 + 专属校验单
  博雅点读模板-1.5.0.zip        点读网页全部程序文件 + 一课示例 mp3/lrc

校验单只保留各自 APK 的哈希，避免用户校验时因缺另一 APK 而困惑。
"""
import glob
import os
import sys
import zipfile
import hashlib
from datetime import datetime

BASE = 'D:/AI/workbuddy/博雅软件'
SRC_ZIP = BASE + '/蓝奏云分卷/博雅礼包-v1.5.0-1of4-主程序+网页+赠书+音频.zip'
# 示例音频按文件级装箱会被分到不同分卷，故从全部四卷汇总源文件，
# 而不是只依赖第一卷（11-30 曾因此 FAIL sample audio missing）。
VOL_DIR = BASE + '/蓝奏云分卷'
OUTDIR = BASE + '/蓝奏云分卷-小巧版'
PREFIX = '博雅礼包-v1.5.0/'
LIB = PREFIX + '01_博雅阅读器/'
NCE = PREFIX + '02_新概念英语点读/'
DT = datetime(2026, 11, 29, 0, 30, 0).timetuple()[:6]

SAMPLE_MP3 = '029&030.Come In, Amy.mp3'
SAMPLE_LRC = '029&030.Come In, Amy.lrc'

NEW_README = '''博雅阅读器 新机版 v1.5.0 · 主程序包
====================================
本包只有一百多 KB，是博雅阅读器的新机主程序。
若要新概念英语 8 册音频、点读网页与赠书，请下载四卷全功能礼包。

包含：
  boya-reader-1.5.0.apk   新机版，Android 7.0 及以上
  安装与设置说明.md        神经语音配置、音色语速设置
  SHA256SUMS.txt           本包 APK 校验值

安装：把 APK 拷到手机点开安装。
朗读：默认用系统内置 TTS；想要接近真人的声音，按说明配置
      TTS Server + 微软翻译插件（需联网，文本发语音服务方）。
界面：内置简体 / English / 繁体，工具栏「语言」切换并记忆。

反馈：boyaware@qq.com
松朗制 · 博雅小筑
'''

OLD_README = '''博雅阅读器 老机版 v1.5.0 · 主程序包
====================================
本包只有一百多 KB，是博雅阅读器的老机主程序。

包含：
  boya-reader-legacy-1.5.0.apk   老机版，Android 4.4 / 5.0
  安装与设置说明.md
  SHA256SUMS.txt                 本包 APK 校验值

适用：已在 Android 4.4 手机与 Android 5.0 平板验证。
注意：4.4 装讯飞语音引擎 3.0 并设为首选后朗读正常：
      https://wwamk.lanzoum.com/iAUVg4hwhyvg  提取码 ggtw
      未装引擎时可看书与点读本地音频；5.0 平板可用 TTS 朗读。
      新机版与本版 minSdk 不同，不能互换。
      真人声的神经语音需要较新系统，老机不支持，请用新机版。

反馈：boyaware@qq.com
松朗制 · 博雅小筑
'''

NCE_README = '''博雅点读模板 v1.5.0（新旧入口合一，无需分版下载）
====================================
本包是「新概念英语点读」网页模板，不足 1 MB，
含完整网页程序与一课示例音频，可直接打开验证效果。

新旧两个入口放在同一个包里，按设备选一个打开即可：
  新机 / 现代浏览器  →  index.html
  Android 4.4 老机   →  index.legacy.html
两者共用同一套音频与目录，不必分别下载。

包含：
  index.html        新机入口（Chrome / Edge 打开）
  index.legacy.html 老机入口（Android 4.4 用此文件）
  data.json         8 册课程目录
  css/ js/          网页程序（含新旧两套运行时）
  audio/NCE1/       一课示例（029&030.Come In, Amy，mp3 + lrc）

用法：
1. 把整个「博雅点读模板-1.5.0」文件夹拷到手机/平板存储或 TF 卡；
   用 Chrome / Edge 打开 index.html（4.4 老机用 index.legacy.html）。
2. 网页与 audio 必须同级，不能拆开。
3. 完整 8 册 559 课音频在四卷全功能礼包中。把其中 audio 目录
   整个覆盖到本目录的 audio，即可解锁全部课程——data.json 已列全 8 册。

反馈：boyaware@qq.com
松朗制 · 博雅小筑
'''


def add(z, arc, data, stored=False):
    zi = zipfile.ZipInfo(arc, date_time=DT)
    zi.compress_type = zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED
    zi.external_attr = 0o644 << 16
    z.writestr(zi, data)


def verify(path, expect_names, must_have=None, apk_hash=None):
    size = os.path.getsize(path)
    if size >= 100_000_000:
        print('FAIL size', path, size)
        return None
    with zipfile.ZipFile(path) as z:
        if z.testzip() is not None:
            print('FAIL crc', path)
            return None
        names = z.namelist()
        if len(names) != len(set(names)):
            print('FAIL dup', path)
            return None
        for n in expect_names:
            if n not in names:
                print('FAIL missing', n, 'in', path)
                return None
        for n, h in (must_have or []):
            d = z.read(n)
            if hashlib.sha256(d).hexdigest() != h:
                print('FAIL hash', n)
                return None
        if apk_hash:
            sums = z.read([n for n in names if n.endswith('SHA256SUMS.txt')][0]).decode('utf-8')
            lines = [l for l in sums.splitlines() if l.strip()]
            if len(lines) != 1 or apk_hash[1] not in lines[0] or not lines[0].startswith(apk_hash[0]):
                print('FAIL sums content', path, lines)
                return None
        return size, len(names)


def main():
    # 汇总全部四卷：路径在卷间唯一，重复即为打包错误，必须报错而不是覆盖。
    src = {}
    for vol in sorted(glob.glob(VOL_DIR + '/*.zip')):
        with zipfile.ZipFile(vol, 'r') as s:
            for i in s.infolist():
                if i.filename in src:
                    print('FAIL duplicate path across volumes:', i.filename)
                    return 1
                src[i.filename] = s.read(i.filename)

    apk_new = LIB + 'boya-reader-1.5.0.apk'
    apk_old = LIB + 'boya-reader-legacy-1.5.0.apk'
    h_new = hashlib.sha256(src[apk_new]).hexdigest()
    h_old = hashlib.sha256(src[apk_old]).hexdigest()
    sums_all = src[LIB + 'SHA256SUMS.txt'].decode('utf-8')
    sums_new = '\n'.join(l for l in sums_all.splitlines() if 'boya-reader-1.5.0.apk' in l) + '\n'
    sums_old = '\n'.join(l for l in sums_all.splitlines() if 'boya-reader-legacy-1.5.0.apk' in l) + '\n'

    os.makedirs(OUTDIR, exist_ok=True)
    made = []

    # 1. 新机版
    p = OUTDIR + '/博雅阅读器-新机版-1.5.0.zip'
    root = '博雅阅读器-新机版-1.5.0/'
    with zipfile.ZipFile(p, 'w') as z:
        add(z, root + '00_先看我.txt', NEW_README.encode('utf-8'))
        add(z, root + 'boya-reader-1.5.0.apk', src[apk_new], stored=True)
        add(z, root + '安装与设置说明.md', src[LIB + '安装与设置说明.md'])
        add(z, root + 'SHA256SUMS.txt', sums_new.encode('utf-8'))
    r = verify(p, [root + n for n in ['00_先看我.txt', 'boya-reader-1.5.0.apk', '安装与设置说明.md', 'SHA256SUMS.txt']],
               [(root + 'boya-reader-1.5.0.apk', h_new)], (h_new, 'boya-reader-1.5.0.apk'))
    made.append(('新机版', p, r))

    # 2. 老机版
    p = OUTDIR + '/博雅阅读器-老机版-1.5.0.zip'
    root = '博雅阅读器-老机版-1.5.0/'
    with zipfile.ZipFile(p, 'w') as z:
        add(z, root + '00_先看我.txt', OLD_README.encode('utf-8'))
        add(z, root + 'boya-reader-legacy-1.5.0.apk', src[apk_old], stored=True)
        add(z, root + '安装与设置说明.md', src[LIB + '安装与设置说明.md'])
        add(z, root + 'SHA256SUMS.txt', sums_old.encode('utf-8'))
    r = verify(p, [root + n for n in ['00_先看我.txt', 'boya-reader-legacy-1.5.0.apk', '安装与设置说明.md', 'SHA256SUMS.txt']],
               [(root + 'boya-reader-legacy-1.5.0.apk', h_old)], (h_old, 'boya-reader-legacy-1.5.0.apk'))
    made.append(('老机版', p, r))

    # 3. 点读模板：全部网页程序文件 + 一课示例
    p = OUTDIR + '/博雅点读模板-1.5.0.zip'
    root = '博雅点读模板-1.5.0/'
    web = [(n, d) for n, d in src.items() if n.startswith(NCE) and '/audio/' not in n]
    if len(web) != 39:
        print('FAIL web file count', len(web))
        return 1
    smp = NCE + 'audio/NCE1/' + SAMPLE_MP3
    lrc = NCE + 'audio/NCE1/' + SAMPLE_LRC
    if smp not in src or lrc not in src:
        print('FAIL sample audio missing')
        return 1
    with zipfile.ZipFile(p, 'w') as z:
        add(z, root + '00_先看我.txt', NCE_README.encode('utf-8'))
        for n, d in web:
            rel = n[len(NCE):]
            add(z, root + rel, d, stored=rel.lower().endswith(('.png', '.ico', '.svg')))
        add(z, root + 'audio/NCE1/' + SAMPLE_MP3, src[smp], stored=True)
        add(z, root + 'audio/NCE1/' + SAMPLE_LRC, src[lrc])
    need = [root + '00_先看我.txt', root + 'index.html', root + 'index.legacy.html',
            root + 'data.json', root + 'audio/NCE1/' + SAMPLE_MP3, root + 'audio/NCE1/' + SAMPLE_LRC]
    r = verify(p, need, [(root + 'audio/NCE1/' + SAMPLE_MP3, hashlib.sha256(src[smp]).hexdigest())])
    made.append(('点读模板', p, r))

    if any(r is None for _, _, r in made):
        return 1
    print('OK')
    for name, path, r in made:
        print('  %-8s %10d B  %3d entries  %s' % (name, r[0], r[1], os.path.basename(path)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
