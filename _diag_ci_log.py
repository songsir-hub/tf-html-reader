# -*- coding: utf-8 -*-
"""一次性诊断：拉取 tf-html-reader 最近失败 run 的编译日志并打印原始报错行。"""
import json, os, re, urllib.request, urllib.error

TOK = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json'), encoding='utf-8'))['github']['songsir_hub']['token']
HDR = {'Authorization': 'token ' + TOK, 'Accept': 'application/vnd.github+json', 'User-Agent': 'diag-ci'}
BASE = 'https://api.github.com/repos/songsir-hub/tf-html-reader/actions'


def get(url):
    req = urllib.request.Request(url, headers=HDR)
    return json.load(urllib.request.urlopen(req, timeout=60))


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
            loc = e.headers.get('Location')
            return urllib.request.urlopen(urllib.request.Request(loc), timeout=90).read().decode('utf-8', 'replace')
        raise


runs = get(BASE + '/runs?per_page=12')['workflow_runs']
print('=== RECENT RUNS ===')
for r in runs:
    print('%s  %-10s %-9s/%-9s %s  %s' % (
        r['id'], r['event'], r['status'], str(r.get('conclusion')), r['head_sha'][:10], r['name']))

failed = [r for r in runs if r.get('conclusion') == 'failure']
if not failed:
    print('NO FAILED RUN')
    raise SystemExit(0)

run = failed[0]
print('\n=== FAILED RUN %s (%s) ===' % (run['id'], run['head_sha'][:10]))
jobs = get(BASE + '/runs/%d/jobs' % run['id'])['jobs']
for j in jobs:
    print('JOB %s %s %s' % (j['id'], j['status'], j.get('conclusion')))
    for s in j.get('steps', []):
        if s.get('conclusion') == 'failure':
            print('  FAILED STEP #%d %s' % (s['number'], s['name']))
    log = fetch_log(j['id'])
    lines = log.splitlines()
    print('  LOG LINES: %d' % len(lines))
    hits = [i for i, ln in enumerate(lines)
            if re.search(r'error:|error[ A-Z]|invalid|incompatible|FAILED|BUILD FAILED|Exception|cannot find|incompatible types', ln, re.I)]
    print('  --- ERROR LINES (with context) ---')
    shown = set()
    for i in hits[:60]:
        for k in range(max(0, i - 2), min(len(lines), i + 3)):
            if k not in shown:
                print('  %5d| %s' % (k + 1, lines[k]))
                shown.add(k)
    if not hits:
        print('  (no error pattern matched; tail follows)')
        for ln in lines[-40:]:
            print('  | %s' % ln)
