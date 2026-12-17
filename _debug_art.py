# -*- coding: utf-8 -*-
import json, os, urllib.request, urllib.error
T = json.load(open(os.path.expanduser('~/.workbuddy/secrets.json'), encoding='utf-8'))['github']['songsir_hub']['token']
H = {'Authorization': 'token ' + T, 'Accept': 'application/vnd.github+json', 'User-Agent': 'dbg'}
B = 'https://api.github.com/repos/songsir-hub/tf-html-reader/actions/runs/49536896318/artifacts'
arts = json.load(urllib.request.urlopen(urllib.request.Request(B, headers=H), timeout=30))['artifacts']
a = next(x for x in arts if x['name'] == 'boya-reader-legacy-apk')
print('url:', a['url'])
print('archive_download_url:', a.get('archive_download_url'))

class N(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

op = urllib.request.build_opener(N)
req = urllib.request.Request(a['url'], headers=H)
try:
    r = op.open(req, timeout=30)
    body = r.read()
    print('DIRECT status', r.status, 'ctype', r.headers.get('Content-Type'), 'len', len(body))
    print('BODY[:400]:', body[:400])
except urllib.error.HTTPError as e:
    loc = e.headers.get('Location')
    print('HTTP', e.code, 'Location host:', (loc or '')[:120])
    body = e.read()
    print('ERR BODY[:200]:', body[:200])
    if loc:
        r2 = urllib.request.urlopen(urllib.request.Request(loc), timeout=60)
        b2 = r2.read()
        print('FOLLOW status', r2.status, 'ctype', r2.headers.get('Content-Type'), 'len', len(b2))
        print('FOLLOW BODY[:200]:', b2[:200])
