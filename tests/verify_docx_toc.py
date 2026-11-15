#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Verify the DOCX TOC -> in-page anchor pipeline.

This is a LOGIC MIRROR of FormatConverter.renderDocxParas() plus static
assertions that the Java source really contains the mirrored implementation.
Java syntax/compilation itself is verified by the APK build in CI; this script
verifies the algorithm's behaviour on both synthetic and REAL .docx files.

  python tests/verify_docx_toc.py                     synthetic cases (CI)
  python tests/verify_docx_toc.py --docx a.docx       real document diagnosis

Regression being guarded: WPS/Word documents with hand-formatted headings have
NO w:pStyle, NO outlineLvl, NO hyperlink anchor and NO bookmark. The old
two-pass converter emitted their typed TOC lines as plain <p> with no nav,
no <a> and no id anywhere, so tapping a TOC line could never jump.
"""
import argparse
import io
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

W = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'
HERE = os.path.dirname(os.path.abspath(__file__))
JAVA = os.path.join(HERE, '..', 'src', 'song', 'tools', 'tfreader', 'FormatConverter.java')


# ---------------------------------------------------------------- Java mirror
def toc_key(s):
    t = (s or '').replace('\u00a0', ' ').replace('\u3000', ' ').replace('\t', ' ').strip()
    t = re.sub(r'[.\u2026\u00b7]{2,}\s*\d*\s*$', ' ', t)
    t = re.sub(r'\s+\d+\s*$', ' ', t)
    t = re.sub(r'[.\u2026\u00b7]{2,}', ' ', t)
    return re.sub(r'\s+', ' ', t).strip()


def looks_like_toc_entry(plain):
    t = (plain or '').strip()
    if '....' in t or '\u2026\u2026' in t or '\u00b7\u00b7\u00b7' in t:
        return True
    return re.search(r'\s+\d+\s*$', t, re.S) is not None


def is_toc(d):
    s = (d.get('style') or '').lower().strip()
    if s.startswith('toc') or '\u76ee\u5f55' in s:
        return True
    a = (d.get('anchor') or '').lower()
    if not a:
        return False
    return a.startswith('_toc') or looks_like_toc_entry(d.get('plain'))


def short_toc_line(plain):
    t = toc_key(plain)
    if len(t) < 2 or len(t) > 40:
        return False
    return not any(c in t for c in '\u3002\uff0c\uff1b\uff01\uff1f\uff1a')


def match_title(key, by_title):
    if not key or len(key) < 2:
        return None
    if key in by_title:
        return by_title[key]
    best, best_len = None, 0
    for h, v in by_title.items():
        if len(h) < 2:
            continue
        ok = ((len(key) >= 4 and h.startswith(key)) or
              (len(h) >= 4 and key.startswith(h)) or
              (len(key) >= 6 and h.find(key) >= 0))
        if ok:
            score = min(len(key), len(h))
            if score > best_len:
                best_len, best = score, v
    return best


def find_body_for_toc(paras, is_toc_flags, idx, after):
    key = toc_key(paras[idx]['plain'])
    if len(key) < 2:
        return -1
    for j in range(after + 1, len(paras)):
        if is_toc_flags[j]:
            continue
        h = toc_key(paras[j]['plain'])
        if len(h) < 2 or len(h) > 40 or abs(len(h) - len(key)) > 6:
            continue
        if h == key:
            return j
        if len(key) >= 4 and len(h) >= 4 and (h.startswith(key) or key.startswith(h)
                                              or key in h or h in key):
            return j
    return -1


def render(paras):
    n = len(paras)
    toc = [is_toc(p) for p in paras]
    targets = [None] * n
    by_bookmark, by_title = {}, {}
    seq = 0
    for i, d in enumerate(paras):
        if toc[i]:
            continue
        has_bm = bool(d.get('bookmark'))
        is_head = 1 <= d.get('heading', 0) <= 6
        if not has_bm and not is_head:
            continue
        seq += 1
        id_ = 'tf-sec-%d' % seq
        d['id'] = id_
        if has_bm:
            by_bookmark[d['bookmark']] = id_
        k = toc_key(d['plain'])
        if len(k) >= 2 and k not in by_title:
            by_title[k] = id_

    scan_limit = min(n, 60)
    body_for = []
    for i in range(scan_limit):
        body_for.append(find_body_for_toc(paras, toc, i, i)
                        if short_toc_line(paras[i]['plain']) else -1)
    start = 0
    while start < scan_limit:
        if body_for[start] < 0:
            start += 1
            continue
        end = start
        last_body = body_for[start]
        while end + 1 < scan_limit and body_for[end + 1] > last_body:
            last_body = body_for[end + 1]
            end += 1
        run = end - start + 1
        if run >= 2 and body_for[start] > end:
            for k in range(start, end + 1):
                b = body_for[k]
                id_ = paras[b].get('id')
                if not id_:
                    seq += 1
                    id_ = 'tf-sec-%d' % seq
                    paras[b]['id'] = id_
                toc[k] = True
                targets[k] = id_
        start = end + 1

    out, in_toc = [], False
    for i, d in enumerate(paras):
        if toc[i]:
            if not in_toc:
                out.append('<nav class="__tf_toc" data-tf-toc="1">')
                in_toc = True
            t = targets[i]
            if not t and d.get('anchor'):
                t = by_bookmark.get(d['anchor'])
            if not t:
                t = match_title(toc_key(d['plain']), by_title)
            if t:
                out.append('<a href="#%s">%s</a>' % (t, d['html']))
            else:
                out.append('<a class="__tf_toc_item">%s</a>' % d['html'])
            continue
        if in_toc:
            out.append('</nav>')
            in_toc = False
        lv = d.get('heading', 0)
        tag = 'h%d' % lv if 1 <= lv <= 6 else 'p'
        idattr = ' id="%s"' % d['id'] if d.get('id') else ''
        out.append('<%s%s>%s</%s>' % (tag, idattr, d['html'], tag))
    if in_toc:
        out.append('</nav>')
    return ''.join(out)


# ---------------------------------------------------------------- docx parsing
def paras_from_xml(data):
    root = ET.fromstring(data)
    rows = []
    for p in root.iter(W + 'p'):
        style = anchor = bookmark = None
        outline = None
        for e in p.iter():
            if e.tag == W + 'pStyle':
                style = e.get(W + 'val')
            elif e.tag == W + 'outlineLvl':
                outline = e.get(W + 'val')
            elif e.tag == W + 'hyperlink':
                anchor = e.get(W + 'anchor')
            elif e.tag == W + 'bookmarkStart':
                bookmark = e.get(W + 'name')
        text = ''.join(t.text or '' for t in p.iter(W + 't')).strip()
        if not text:
            continue
        heading = 0
        if style:
            lv = style.lower().strip()
            if lv.startswith('heading'):
                num = lv[7:].strip()
                try:
                    heading = int(num) if num else 1
                except ValueError:
                    heading = 1
        if outline is not None:
            try:
                heading = int(outline.strip()) + 1
            except ValueError:
                pass
        rows.append(dict(html=text, plain=text, style=style, anchor=anchor,
                         bookmark=bookmark, heading=heading, images='', id=None))
    return rows


def paras_from_docx(path):
    with zipfile.ZipFile(path) as z:
        return paras_from_xml(z.read('word/document.xml'))


def doc_xml(paras_xml):
    return ('<w:document xmlns:w="%s"><w:body>%s</w:body></w:document>'
            % (W[1:-1], paras_xml)).encode('utf-8')


def p(text, style=None, anchor=None, bookmark=None):
    pre = ''
    if style:
        pre += '<w:pPr><w:pStyle w:val="%s"/></w:pPr>' % style
    if bookmark:
        pre += '<w:bookmarkStart w:id="1" w:name="%s"/>' % bookmark
    inner = '<w:r><w:t>%s</w:t></w:r>' % text
    if anchor:
        inner = '<w:hyperlink w:anchor="%s">%s</w:hyperlink>' % (anchor, inner)
    return '<w:p>%s%s</w:p>' % (pre, inner)


# ---------------------------------------------------------------- assertions
def check_html(html, want_nav, want_min_links, label):
    hrefs = re.findall(r'<a href="#(tf-sec-\d+)">', html)
    ids = set(re.findall(r'<(?:h[1-6]|p) id="(tf-sec-\d+)"', html))
    missing = [h for h in hrefs if h not in ids]
    print('  %s: nav=%d links=%d ids=%d unresolved=%d'
          % (label, html.count('<nav class="__tf_toc"'), len(hrefs), len(ids),
             html.count('__tf_toc_item')))
    assert (html.count('<nav class="__tf_toc"') > 0) == want_nav, label + ': nav'
    assert len(hrefs) >= want_min_links, label + ': too few real links'
    assert not missing, label + ': href without target id -> %s' % missing
    return hrefs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--docx', help='run the same checks against a real .docx')
    args = ap.parse_args()

    src = io.open(JAVA, encoding='utf-8').read()
    for marker in ['findBodyForToc', 'shortTocLine', '\\u3000', 'hand-typed TOC']:
        assert marker in src, 'Java source missing ' + marker
    print('PASS  Java source contains the v1.3.8 TOC implementation')

    # A: classic Word TOC (TOC1 + Heading1 + bookmark + anchor) must still work.
    x = p('\u76ee\u5f55')
    for i, label in enumerate(['\u7b2c\u4e00\u7ae0 \u7eea\u8bba',
                               '\u7b2c\u4e8c\u7ae0 \u4e24\u83b1\u4e4b\u8fa8',
                               '\u7b2c\u4e09\u7ae0 \u7ed3\u8bba']):
        x += p(label + ' ........ %d' % (i + 1), style='TOC1', anchor='_Toc%d' % (i + 1))
        x += p(label, style='Heading1', bookmark='_Toc%d' % (i + 1))
    x += p('\u6b63\u6587\u7b2c\u4e00\u6bb5\uff0c\u8bb0\u5f55 2026 \u5e74\u7684\u4e8b\u3002')
    check_html(render(paras_from_xml(doc_xml(x))), True, 3, 'A classic Word TOC')
    print('PASS  A classic Word TOC (regression)')

    # B: WPS hand-formatted document -- NO style, NO anchor, NO bookmark.
    y = p('\u83b1\u5937\u4e0e\u83b1\u56fd')
    y += p('\u76ee\u5f55')
    labels = ['\u7b2c\u4e00\u7ae0 \u7eea\u8bba', '\u7b2c\u4e8c\u7ae0 \u4e24\u83b1\u4e4b\u8fa8',
              '\u7b2c\u4e09\u7ae0 \u547d\u8fd0\u4e4b\u7ebf']
    for lb in labels:
        y += p(lb)
    for lb in labels:
        y += p(lb)
        y += p('\u8fd9\u662f\u4e00\u6bb5\u5f88\u957f\u7684\u6b63\u6587\uff0c\u5305\u542b\u6807\u70b9\u548c\u53e5\u53f7\u3002\u4e0d\u5e94\u8be5\u88ab\u5f53\u6210\u76ee\u5f55\u884c\u3002')
    html_b = render(paras_from_xml(doc_xml(y)))
    check_html(html_b, True, 3, 'B WPS hand-typed TOC')
    assert '<p>\u7b2c\u4e00\u7ae0 \u7eea\u8bba</p>' not in html_b, 'TOC line leaked into body'
    assert '<p id="tf-sec-' in html_b, 'body paragraph did not receive an id'
    print('PASS  B WPS hand-typed TOC (the reported bug)')

    # C: ideographic space + trailing page numbers.
    z = p('\u76ee\u5f55')
    for i, lb in enumerate(['\u7b2c\u4e00\u7ae0\u3000\u7eea\u8bba',
                            '\u7b2c\u4e8c\u7ae0\u3000\u4e24\u83b1\u4e4b\u8fa8',
                            '\u7b2c\u4e09\u7ae0\u3000\u7ed3\u8bba']):
        z += p(lb + ' %d' % (i + 1))
    for lb in ['\u7b2c\u4e00\u7ae0 \u7eea\u8bba', '\u7b2c\u4e8c\u7ae0 \u4e24\u83b1\u4e4b\u8fa8',
               '\u7b2c\u4e09\u7ae0 \u7ed3\u8bba']:
        z += p(lb)
        z += p('\u6b63\u6587\u5185\u5bb9\uff0c\u6709\u53e5\u53f7\u3002')
    check_html(render(paras_from_xml(doc_xml(z))), True, 3, 'C U+3000 + page numbers')
    print('PASS  C ideographic space and page numbers')

    # D: negative control -- a title/author/date header must NOT become a TOC.
    d = p('\u83b1\u5937\u4e0e\u83b1\u56fd')
    d += p('\u5b8b\u6770')
    d += p('2026')
    d += p('\u8fd9\u662f\u4e00\u6bb5\u5f88\u957f\u7684\u6b63\u6587\uff0c\u5305\u542b\u6807\u70b9\u548c\u53e5\u53f7\u3002')
    d += p('\u53e6\u4e00\u6bb5\u6b63\u6587\uff0c\u540c\u6837\u5305\u542b\u6807\u70b9\u3002')
    html_d = render(paras_from_xml(doc_xml(d)))
    assert '<nav class="__tf_toc"' not in html_d, 'false positive TOC detection'
    print('PASS  D negative control (no false TOC)')

    # E: the exact case Song reported -- Word's automatic TOC (Ctrl+click in
    # Word, w:hyperlink anchor="_TocN"), but the target headings have NO pStyle,
    # NO outlineLvl and NO bookmark, so byBookmark/byTitle both miss. The reader
    # must still emit plain single-tap <a href="#..."> links.
    e = p('\u76ee\u5f55')
    labels_e = ['\u7b2c\u4e00\u7ae0 \u7eea\u8bba',
                '\u7b2c\u4e8c\u7ae0 \u4e24\u83b1\u4e4b\u8fa8',
                '\u7b2c\u4e09\u7ae0 \u7ed3\u8bba']
    for i, lb in enumerate(labels_e):
        e += p(lb + ' ........ %d' % (i + 1), style='TOC1', anchor='_Toc%d' % (i + 1))
    for lb in labels_e:
        e += p(lb)                       # unstyled, no bookmark
        e += p('\u8fd9\u662f\u6b63\u6587\u6bb5\u843d\uff0c\u5305\u542b\u6807\u70b9\u3002')
    html_e = render(paras_from_xml(doc_xml(e)))
    check_html(html_e, True, 3, 'E Word Ctrl-click TOC, unstyled headings')
    assert '<p id="tf-sec-' in html_e, 'unstyled headings got no anchor id'
    # A plain tap must jump: no Ctrl requirement, no target/JS handler on <a>.
    anchors = re.findall(r'<a [^>]*href="#tf-sec-\d+"[^>]*>', html_e)
    assert anchors and all('target=' not in a and 'onclick' not in a for a in anchors), \
        'links must be plain single-tap anchors'
    print('PASS  E Ctrl-click TOC -> plain single-tap links (the reported case)')

    if args.docx:
        print('\n--- real document: %s ---' % args.docx)
        real = paras_from_docx(args.docx)
        print('  non-empty paragraphs: %d' % len(real))
        print('  with pStyle: %d / with anchor: %d / with bookmark: %d'
              % (sum(1 for r in real if r['style']),
                 sum(1 for r in real if r['anchor']),
                 sum(1 for r in real if r['bookmark'])))
        html = render(real)
        hrefs = re.findall(r'<a href="#(tf-sec-\d+)">', html)
        ids = set(re.findall(r'<(?:h[1-6]|p) id="(tf-sec-\d+)"', html))
        print('  nav: %d, links: %d, ids: %d, unresolved: %d'
              % (html.count('<nav class="__tf_toc"'), len(hrefs), len(ids),
                 html.count('__tf_toc_item')))
        assert all(h in ids for h in hrefs), 'real doc: href without target id'
        print('PASS  real document: every link has a target')

    print('\nALL PASS')


if __name__ == '__main__':
    main()
