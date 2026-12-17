#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""主线 CI 绿后：触发 Build Legacy APK，等待完成并下载 APK 到 _apk168L/。
凭据只读 secrets.json，不落盘、不打印。"""
import hashlib, io, json, os, time, urllib.request, urllib.error, zipfile

TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json'), encoding='utf-8'))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json', 'User-Agent': 'legacy-dispatch'}
REPO = 'songsir-hub/tf-html-reader'
BASE = 'https://api.github.com/repos/' + REPO + '/actions'
WF_ID = 418302496
SHA = '0670d3f8'
OUT_DIR = 'D:/tools/tf-html-reader/_apk168L'


def api(url, method='GET', data=None):
    body = json.dumps(data).encode() if data is not None else None
    h = dict(HDR)
    if body:
        h['Content-Type'] = 'application/json'
    return urllib.request.urlopen(urllib.request.Request(url, data=body, headers=h, method=method), timeout=60)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def download_zip(url):
    opener = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, headers=HDR)
    try:
        return opener.open(req, timeout=60).read()
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308):
            return urllib.request.urlopen(urllib.request.Request(e.headers.get('Location')), timeout=120).read()
        raise


# 1) dispatch
r = api(BASE + '/workflows/%d/dispatches' % WF_ID, 'POST', {'ref': 'main'})
print('DISPATCH HTTP:', r.status, flush=True)

# 2) wait
start = time.time()
run = None
while time.time() - start < 12 * 60:
    runs = [x for x in json.load(api(BASE + '/runs?per_page=15'))['workflow_runs']
            if x['head_sha'].startswith(SHA) and x['name'] == 'Build Legacy APK (Android 4.4 / API 19)']
    if runs:
        run = runs[0]
        print('run=%s status=%s conclusion=%s' % (run['id'], run['status'], run.get('conclusion')), flush=True)
        if run['status'] == 'completed':
            break
    else:
        print('waiting for legacy run...', flush=True)
    time.sleep(25)
if not run or run['status'] != 'completed':
    raise SystemExit('TIMEOUT or NO RUN')
if run.get('conclusion') != 'success':
    raise SystemExit('LEGACY CI FAILED: %s' % run.get('conclusion'))
print('LEGACY CI SUCCESS run=%s' % run['id'], flush=True)

# 3) artifacts
arts = json.load(api(BASE + '/runs/%d/artifacts' % run['id']))['artifacts']
print('ARTIFACTS:', [(a['name'], a.get('size_in_bytes')) for a in arts], flush=True)
art = next(a for a in arts if a['name'] == 'boya-reader-legacy-apk')
blob = download_zip(art['archive_download_url'])
print('artifact zip bytes:', len(blob), flush=True)

# 4) extract + verify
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
