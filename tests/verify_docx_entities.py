#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Regression guard: DOCX text in the Android reader must carry real quote
characters, never literal XML entities.

Background (2026-12-19): the PC reader had its own minimal XML parser that
copied text nodes verbatim, so a WPS/Word document whose word/document.xml
contains <w:t>齐景公&quot;使莱人以兵劫鲁侯&quot;…&quot;</w:t> was displayed as
literal `&quot;`. The Android reader uses XmlPullParser, which decodes XML
entities in the parser; this guard pins that behaviour down so a future
"simplify" of newParser() cannot reintroduce the PC bug.

What is checked:
  1. Java source: all docx XML goes through newParser(), the parser is fed
     decoded text via setInput(new StringReader(...)) (not raw bytes), and the
     TEXT branch appends p.getText() without any hand-rolled entity decoding
     (no double decode / no &quot; literal pass-through).
  2. Behaviour mirror of the XmlPullParser TEXT contract: entity references
     in <w:t> become the real characters, while already-decoded reader text
     (what getText() returns) is escaped exactly once for HTML output.
  3. Optional: --docx real.docx runs the real file's word/document.xml
     through ElementTree and reports whether entity references exist.

  python tests/verify_docx_entities.py                  synthetic (CI)
  python tests/verify_docx_entities.py --docx a.docx    diagnose a real file
"""
import argparse
import html as htmllib
import io
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
JAVA = os.path.join(HERE, '..', 'src', 'song', 'tools', 'tfreader', 'FormatConverter.java')


def escape_html(s):
    """Mirror of FormatConverter.escapeHtml()."""
    out = []
    for c in s:
        if c == '&':
            out.append('&amp;')
        elif c == '<':
            out.append('&lt;')
        elif c == '>':
            out.append('&gt;')
        elif c == '"':
            out.append('&quot;')
        else:
            out.append(c)
    return ''.join(out)


def xml_text(xml_fragment):
    """What XmlPullParser.TEXT returns for a <w:t> body: entities decoded once."""
    # ElementTree implements the same XML 1.0 entity rules as the pull parser:
    # &amp; &lt; &gt; &quot; &apos; and numeric character references.
    root = ET.fromstring('<t xmlns:w="urn:w">' + xml_fragment + '</t>')
    return root.text or ''


def string_reader_feed(data):
    """Mirror of decodeXml(): bytes -> String fed to setInput(StringReader)."""
    if data.startswith(b'\xef\xbb\xbf'):
        return data[3:].decode('utf-8', 'replace')
    return data.decode('utf-8', 'replace')


def check_java(src):
    errs = []

    # 1. docxToHtml must parse via newParser (XmlPullParser), not a hand parser.
    docx_fn = re.search(r'public byte\[\] docxToHtml\(.*?\n    \}\n', src, re.S)
    if not docx_fn:
        errs.append('docxToHtml() not found')
    else:
        body = docx_fn.group(0)
        if 'newParser(xml)' not in body:
            errs.append('docxToHtml() no longer parses via newParser(xml)')
        if 'StringReader' not in src:
            errs.append('newParser() does not feed a StringReader')

    # 2. newParser feeds decoded text, not raw bytes (raw bytes with
    #    hard-coded UTF-8 was the old U+FFFD bug; also bypasses XML decls).
    m = re.search(r'private static XmlPullParser newParser\(byte\[\] data\)\s*\{(.*?)\n    \}', src, re.S)
    if not m:
        errs.append('newParser() not found')
    else:
        np = m.group(1)
        if 'setInput(new StringReader(decodeXml(data)))' not in np:
            errs.append('newParser() must call setInput(new StringReader(decodeXml(data)))')
        if 'XmlPullParserFactory.newInstance()' not in np:
            errs.append('newParser() must create a real XmlPullParserFactory')

    # 3. The TEXT branch must not hand-decode entities: the pull parser has
    #    already decoded them; a second pass would turn a literal "&amp;quot;"
    #    written by the author (i.e. text &quot;) into a false quote.
    tb = re.search(r'\} else if \(ev == XmlPullParser\.TEXT\) \{\s*if \(inText\) \{(.*?)\n                    \}', src, re.S)
    if not tb:
        errs.append('docx TEXT branch not found')
    else:
        branch = tb.group(1)
        if 'p.getText()' not in branch:
            errs.append('docx TEXT branch must use p.getText()')
        if re.search(r'&(amp|lt|gt|quot|apos);|&#\d|replace\(', branch):
            errs.append('docx TEXT branch must not hand-decode XML entities (pull parser already did)')

    # 4. flushInline escapes once. escapeHtml converts " to &quot; for HTML
    #    attributes/serialisation; the WebView decodes it back when rendering,
    #    so the displayed text is the real quote, and there is no "&amp;quot;".
    fi = re.search(r'private static void flushInline\(.*?\n    \}\n', src, re.S)
    if not fi:
        errs.append('flushInline() not found')
    elif 'escapeHtml(inline.toString()' not in fi.group(0):
        errs.append('flushInline() must call escapeHtml() exactly once')

    # 5. decodeXml must NOT touch entity text (it only handles BOM/encoding).
    dx = re.search(r'private static String decodeXml\(byte\[\] data\)\s*\{(.*?)\n    \}', src, re.S)
    if not dx:
        errs.append('decodeXml() not found')
    elif re.search(r'&quot;|&amp;|replace\("&', dx.group(1)):
        errs.append('decodeXml() must only decode bytes/encoding, not XML entities')

    # 6. Legacy cleanLabel() manual replaces run AFTER the parser decoded
    #    entities (firstHeading/NCX labels). That is double decoding for the
    #    rare "text literally contains &quot;" case -- harmless for normal
    #    books, but must stay confined to cleanLabel(), not the body path.
    #    (escapeHtml's `case '"': b.append("&quot;")` is escaping, not decoding.)
    cl = re.search(r'static String cleanLabel\(String s\)\s*\{(.*?)\n    \}', src, re.S)
    outside = src.replace(cl.group(0), '') if cl else src
    # escaping `b.append("&quot;")` is fine; *decoding* looks like
    # `.replace("&quot;", ...)` or `unescape(` or a replacement table.
    for m in re.finditer(r'\.replace(?:All)?\(\s*"(?:&quot;|&apos;|&amp;)"|unescape\w*\(|ENTIT(?:Y|IES)', outside):
        print('  note: outside cleanLabel: %s' % outside[max(0, m.start()-60):m.end()+20].replace('\n', ' '))
        errs.append('manual entity decoding found outside cleanLabel()')
        break
    if cl and not ('replace("&quot;", "\\"")' in cl.group(1) or '.replace("&quot;", "\\"")' in cl.group(1)):
        errs.append('cleanLabel() manual replace changed unexpectedly')
    return errs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--docx', help='optional real .docx to diagnose')
    args = ap.parse_args()

    src = io.open(JAVA, encoding='utf-8').read()
    errs = check_java(src)
    if errs:
        for e in errs:
            print('FAIL  ' + e)
        return 1
    print('PASS  Java: docxToHtml -> newParser -> XmlPullParser, TEXT uses p.getText() untouched')
    print('PASS  Java: newParser feeds decoded StringReader; decodeXml only handles BOM/encoding')
    print('PASS  Java: flushInline escapes exactly once; no manual entity decoding in body path')

    # Behaviour mirror: <w:t>齐景公&quot;使莱人以兵劫鲁侯&quot;</w:t>
    raw_t = '齐景公&quot;使莱人以兵劫鲁侯&quot;'
    text = xml_text(raw_t)                      # XmlPullParser.TEXT
    if text != '齐景公"使莱人以兵劫鲁侯"':
        print('FAIL  TEXT branch mirror: %r' % text)
        return 1
    if '&quot;' in text or '&' in text:
        print('FAIL  TEXT branch mirror still carries entity syntax: %r' % text)
        return 1
    print('PASS  TEXT branch: &quot; -> real quote (no literal entity in reader text)')

    # &amp;quot; (author literally typed &quot;) decodes to the 6 chars &quot;,
    # NOT to a quote -- the pull parser is single-pass.
    text2 = xml_text('&amp;quot;')
    if text2 != '&quot;':
        print('FAIL  single-pass decode broken: %r' % text2)
        return 1
    print('PASS  single-pass decode: &amp;quot; -> &quot; (no double decode)')

    # numeric refs
    text3 = xml_text('&#20013;&#x4E2D;')
    if text3 != '中中':
        print('FAIL  numeric refs: %r' % text3)
        return 1
    print('PASS  numeric refs: &#20013; &#x4E2D; -> 中中')

    # HTML serialisation: escaped once for the page, browser renders " once.
    html_out = escape_html(text)
    if '&quot;' not in html_out or '&amp;quot;' in html_out:
        print('FAIL  escapeHtml output wrong: %r' % html_out)
        return 1
    if htmllib.unescape(html_out) != text:
        print('FAIL  browser unescape does not round-trip: %r' % htmllib.unescape(html_out))
        return 1
    print('PASS  HTML round-trip: escapeHtml once -> browser shows real quote, no &amp;quot;')

    # full fake <w:p><w:r><w:t> ... </w:t></w:r></w:p>
    xml_doc = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
               '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
               '<w:body><w:p><w:r><w:t>' + raw_t + '</w:t></w:r></w:p></w:body></w:document>')
    root = ET.fromstring(xml_doc)
    W = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'
    got = ''.join(t.text or '' for t in root.iter(W + 't'))
    if got != '齐景公"使莱人以兵劫鲁侯"':
        print('FAIL  full doc mirror: %r' % got)
        return 1
    print('PASS  full <w:document> mirror: %s' % got)

    if args.docx:
        print('\n--- real document: %s ---' % args.docx)
        with zipfile.ZipFile(args.docx) as z:
            data = z.read('word/document.xml')
        raw = data.decode('utf-8', 'replace')
        n_q = raw.count('&quot;')
        n_a = raw.count('&apos;')
        n_amp = raw.count('&amp;')
        print('  raw entity refs in word/document.xml: &quot;=%d &apos;=%d &amp;=%d' % (n_q, n_a, n_amp))
        root = ET.fromstring(data)
        texts = [t.text or '' for t in root.iter(W + 't')]
        joined = ''.join(texts)
        print('  decoded w:t text length: %d' % len(joined))
        print('  literal &quot; left after decode: %d' % joined.count('&quot;'))
        print('  literal &apos; left after decode: %d' % joined.count('&apos;'))
        if n_q > 0 and '&quot;' in joined:
            print('FAIL  real document still has literal &quot; after decode')
            return 1
        print('PASS  real document: entities decoded (Android path is clean)')

    print('\nALL PASS')
    return 0


if __name__ == '__main__':
    sys.exit(main())
