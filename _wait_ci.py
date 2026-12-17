# -*- coding: utf-8 -*-
"""轮询指定 head_sha 前缀的 Build APK run 直到 completed；失败则打印原始报错。
用法: python _wait_ci.py <sha-prefix> [max_minutes]"""
import json, os, re, sys, time, urllib.request, urllib.error

SHA = sys.argv[1] if len(sys.argv) > 1 else '0670d3f8'
MAXMIN = int(sys.argv[2]) if len(sys.argv) > 2 else 12
TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json'), encoding='utf-8'))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json', 'User-Agent': 'wait-ci'}
BASE = 'https://api.github.com/repos/songsir-hub/tf-html-reader/actions'


def get(url):
    return json.load(urllib.request.urlopen(urllib.request.Request(url, headers=HDR), timeout=60))


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def fetch_log(job_id):
    opener = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(BASE + '/jobs/%d/logs' % job_id, headers=HDR)
    try:
        return opener.open(req, timeout=60).read().decode('utf-8', 'replace')
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308):
            return urllib.request.urlopen(urllib.request.Request(e.headers.get('Location')), timeout=90).read().decode('utf-8', 'replace')
        raise


start = time.time()
last = ''
while time.time() - start < MAXMIN * 60:
    runs = [r for r in get(BASE + '/runs?per_page=15')['workflow_runs']
            if r['head_sha'].startswith(SHA) and r['name'] == 'Build APK']
    if not runs:
        msg = 'waiting: no run for sha %s yet' % SHA
    else:
        r = runs[0]
        msg = 'run=%s status=%s conclusion=%s' % (r['id'], r['status'], r.get('conclusion'))
    if msg != last:
        print(msg, flush=True)
        last = msg
    if runs and runs[0]['status'] == 'completed':
        run = runs[0]
        conc = run.get('conclusion')
        print('FINAL_CONCLUSION:', conc, flush=True)
        if conc != 'success':
            for j in get(BASE + '/runs/%d/jobs' % run['id'])['jobs']:
                for s in j.get('steps', []):
                    if s.get('conclusion') == 'failure':
                        print('FAILED STEP #%d %s' % (s['number'], s['name']), flush=True)
                log = fetch_log(j['id']).splitlines()
                hits = [i for i, ln in enumerate(log) if re.search(r'error:|ERROR:|error [A-Z]|incompatible|FAILED|Exception', ln, re.I)]
                shown = set()
                for i in hits[:40]:
                    for k in range(max(0, i - 2), min(len(log), i + 3)):
                        if k not in shown:
                            print('  %5d| %s' % (k + 1, log[k]), flush=True)
                            shown.add(k)
        sys.exit(0 if conc == 'success' else 2)
    time.sleep(30)
print('TIMEOUT', flush=True)
sys.exit(1)
