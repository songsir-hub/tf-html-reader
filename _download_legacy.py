#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""仅下载已成功的 Build Legacy APK run 的产物（不重复触发构建）。用法: python _download_legacy.py <run_id>"""
import hashlib, io, json, os, sys, urllib.request, urllib.error, zipfile

RUN = sys.argv[1] if len(sys.argv) > 1 else '49536896318'
TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json'), encoding='utf-8'))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json', 'User-Agent': 'legacy-download'}
BASE = 'https://api.github.com/repos/songsir-hub/tf-html-reader/actions'
OUT_DIR = 'D:/tools/tf-html-reader/_apk168L'


def api(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers=HDR), timeout=60)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def download_zip(url):
    opener = urllib.request.build_opener(NoRedirect)
    try:
        return opener.open(urllib.request.Request(url, headers=HDR), timeout=60).read()
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308):
            return urllib.request.urlopen(urllib.request.Request(e.headers.get('Location')), timeout=180).read()
        raise


arts = json.load(api(BASE + '/runs/%s/artifacts' % RUN))['artifacts']
print('ARTIFACTS:', [(a['name'], a.get('size_in_bytes')) for a in arts], flush=True)
art = next(a for a in arts if a['name'] == 'boya-reader-legacy-apk')
blob = download_zip(art['archive_download_url'])
print('artifact zip bytes:', len(blob), flush=True)

os.makedirs(OUT_DIR, exist_ok=True)
with zipfile.ZipFile(io.BytesIO(blob)) as z:
    names = z.namelist()
    print('zip entries:', names, flush=True)
    apk_name = next(n for n in names if n.endswith('.apk'))
    data = z.read(apk_name)
out = os.path.join(OUT_DIR, 'boya-reader-legacy.apk')
with open(out, 'wb') as f:
    f.write(data)
with zipfile.ZipFile(out) as z:
    bad = z.testzip()
    inner = z.namelist()
print('APK:', out, flush=True)
print('bytes:', len(data), 'sha256:', hashlib.sha256(data).hexdigest(), flush=True)
print('zip test bad entry:', bad, flush=True)
for need in ('classes.dex', 'AndroidManifest.xml', 'assets/tts_bridge.js'):
    print('  contains %s: %s' % (need, need in inner), flush=True)
print('META-INF present:', any(n.startswith('META-INF/') for n in inner), flush=True)
