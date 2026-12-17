# -*- coding: utf-8 -*-
"""轮询 tf-html-reader 两条 CI 在 a2b3ad6 上的完成状态，全部 completed 后退出。
本机 github API 走 FastGithub（环境变量已设）。"""
import json, os, time, sys, urllib.request

TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json')))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json'}
BASE = 'https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs?per_page=15'
TARGET = 'a2b3ad6'

def get(url):
    req = urllib.request.Request(url, headers=HDR)
    return json.load(urllib.request.urlopen(req, timeout=30))

def find_runs():
    d = get(BASE)
    return [r for r in d['workflow_runs'] if r['head_sha'].startswith(TARGET)
            and r['name'] in ('Build APK', 'Build Legacy APK (Android 4.4 / API 19)')]

done = {}
start = time.time()
while time.time() - start < 20 * 60:  # 最多 20 分钟
    runs = find_runs()
    if len(runs) >= 2:
        lines = []
        all_done = True
        for r in runs:
            st, conc, aid = r['status'], r.get('conclusion'), r['id']
            lines.append(f"{r['name']}: {st}/{conc} run={aid}")
            if st != 'completed':
                all_done = False
            elif aid not in done:
                done[aid] = conc
        print(' | '.join(lines), flush=True)
        if all_done and len(done) >= 2:
            print('ALL_DONE', json.dumps(done), flush=True)
            sys.exit(0)
    else:
        print(f'waiting runs found={len(runs)}', flush=True)
    time.sleep(45)
print('TIMEOUT', flush=True)
sys.exit(1)
