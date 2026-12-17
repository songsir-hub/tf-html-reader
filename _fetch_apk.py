# -*- coding: utf-8 -*-
"""取两条 CI 的 APK artifact（新机+老机）到 dist/1.6.2/。
GitHub artifact zip 端点需 curl -L --ssl-no-revoke + Bearer。"""
import json, os, subprocess, urllib.request, zipfile, re, shutil

TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json')))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json'}
def get(url):
    req = urllib.request.Request(url, headers=HDR)
    return json.load(urllib.request.urlopen(req, timeout=30))

run = get('https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs?per_page=15')
runs = [r for r in run['workflow_runs'] if r['head_sha'].startswith('a2b3ad6')]
out_dir = os.path.abspath('dist/1.6.2')
os.makedirs(out_dir, exist_ok=True)
for r in runs:
    rid = r['id']; name = r['name']
    arts = get(f"https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs/{rid}/artifacts")
    for a in arts.get('artifacts', []):
        an = a['name']
        if not an.endswith('-apk'):
            continue
        tmp = f'/tmp/{an}.zip'
        curl = ['curl','-sL','--ssl-no-revoke','-H',f"Authorization: Bearer {TOK}",
                a['url'] + f'?Authorization=Bearer%20{TOK}','-o',tmp]
        subprocess.run(curl, check=True)
        with zipfile.ZipFile(tmp) as z:
            apk = [n for n in z.namelist() if n.endswith('.apk')]
            if apk:
                data = z.read(apk[0])
                tag = 'legacy' if 'legacy' in an else 'new'
                dest = f"{out_dir}/boya-reader-{tag}-1.6.2.apk"
                with open(dest,'wb') as f: f.write(data)
                import hashlib
                print(f"{tag}: {dest} ({len(data)}B) sha256={hashlib.sha256(data).hexdigest()[:12]}")
print("DONE")
