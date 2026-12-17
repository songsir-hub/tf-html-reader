# -*- coding: utf-8 -*-
"""取最新 Build APK 的 artifact 到 dist/，用于本地核验包内改动。"""
import json, os, subprocess, zipfile, hashlib

TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json')))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json'}


def get(url):
    import urllib.request
    req = urllib.request.Request(url, headers=HDR)
    return json.load(urllib.request.urlopen(req, timeout=30))


run = get('https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs?per_page=20')
ok = [r for r in run['workflow_runs'] if r['conclusion'] == 'success' and r['name'] == 'Build APK']
ok.sort(key=lambda r: r['id'], reverse=True)
rid = ok[0]['id']
print('RUN', rid, ok[0]['head_sha'][:8])

arts = get(f"https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs/{rid}/artifacts")
os.makedirs('dist', exist_ok=True)
for a in arts.get('artifacts', []):
    an = a['name']
    if not an.endswith('-apk'):
        continue
    tmp = os.path.join(os.getcwd(), 'dist', f'{an}-{rid}.zip')
    # 注意：a['url'] 是元数据端点，返回 JSON；真正的 zip 是 archive_download_url
    dl = a.get('archive_download_url') or (a['url'] + '/zip')
    subprocess.run(['curl', '-sL', '--ssl-no-revoke', '-H', f"Authorization: Bearer {TOK}",
                    '-H', 'Accept: application/vnd.github+json', dl, '-o', tmp], check=True)
    with zipfile.ZipFile(tmp) as z:
        apk = [n for n in z.namelist() if n.endswith('.apk')]
        if apk:
            data = z.read(apk[0])
            dest = 'dist/boya-reader-1.6.8c.apk'
            with open(dest, 'wb') as f:
                f.write(data)
            print(f"{an}: {dest} ({len(data)}B) sha256={hashlib.sha256(data).hexdigest()}")
print('DONE')
