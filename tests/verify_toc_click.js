/* Real-code test for assets/tts_bridge.js TOC navigation.
 * Run: node tests/verify_toc_click.js
 *
 * Mocks only enough DOM to prove what Song asked for:
 *   v1.3.8  in Word a TOC entry needs Ctrl+click, but in the reader ONE plain
 *           tap must jump to the chapter (no Ctrl, no double tap).
 *   v1.3.9  after that jump, Back must return to the table of contents instead
 *           of falling straight through to the library. v1.3.8 used
 *           replaceState(), which adds NO history entry, so canGoBack() was
 *           false and the first Back press skipped the document entirely.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

function el(extra) {
  const o = {
    id: '', textContent: '', innerHTML: '', innerText: '', className: '', value: '',
    style: {}, _attrs: {},
    appendChild: function () {},
    setAttribute: function (k, v) { o._attrs[k] = v; },
    getAttribute: function (k) {
      return o._attrs[k] === undefined ? null : o._attrs[k];
    },
    hasAttribute: function (k) { return o._attrs[k] !== undefined; },
    removeAttribute: function (k) { delete o._attrs[k]; },
    parentElement: null, parentNode: null, nodeType: 1,
    addEventListener: function () {},
    querySelector: function () { return null; },
    querySelectorAll: function () { return []; },
    contains: function () { return false; }
  };
  Object.assign(o, extra || {});
  return o;
}

const jumps = [];
const prevented = { n: 0 };
const pushed = [];       // URLs passed to history.pushState
const scrollTos = [];    // scroll positions restored on popstate
let popHandler = null;

const dest = el({
  id: 'tf-sec-1', textContent: '第一章 绪论',
  scrollIntoView: function () { jumps.push('dest'); }
});
const bodyHeading = el({
  textContent: '第一章 绪论',
  scrollIntoView: function () { jumps.push('fallback'); }
});
const prose = el({
  textContent: '这是一段很长的正文，含有标点，不应该被当成章节标题。',
  scrollIntoView: function () { jumps.push('prose'); }
});

function link(text, href) {
  const a = el({ textContent: text });
  if (href !== null) a._attrs.href = href;
  a.closest = function (sel) { return sel === 'a' ? a : null; };
  return a;
}
const linkHref = link('第一章 绪论 ...... 1', '#tf-sec-1');
const linkPlain = link('第一章 绪论', null);          // unresolved, text fallback
const linkNoMatch = link('毫无关系的条目', null);     // must NOT jump

let navHandler = null;
const nav = el({
  contains: function (x) {
    return x === linkHref || x === linkPlain || x === linkNoMatch;
  },
  addEventListener: function (type, fn) { if (type === 'click') navHandler = fn; }
});

/* body.querySelectorAll returns NO collectable paragraphs on purpose: this is
   the exact condition that used to make init() return before bindTocClicks(). */
const body = el({
  querySelectorAll: function () { return []; },
  getAttribute: function () { return null; }
});

const document = {
  readyState: 'complete',
  head: el(),
  body: body,
  documentElement: el(),
  createElement: function () { return el(); },
  getElementById: function (id) { return id === 'tf-sec-1' ? dest : null; },
  getElementsByTagName: function () { return []; },
  querySelector: function () { return null; },
  querySelectorAll: function (sel) {
    if (sel === '[data-tf-toc]') return [nav];
    if (sel.indexOf('h1,') === 0) return [bodyHeading, prose];
    return [];
  },
  addEventListener: function () {}
};

const AndroidTts = {
  speak: function () {}, cancel: function () {}, pause: function () {},
  resume: function () {}, getVoices: function () { return '[]'; },
  setVoice: function () {}, onState: function () {},
  setScreenLock: function () {}, setBlackout: function () {}
};

const sandbox = {
  document: document, console: console, JSON: JSON, Math: Math,
  setTimeout: setTimeout, clearTimeout: clearTimeout,
  location: { href: 'http://127.0.0.1:38896/nce/doc.html' },
  addEventListener: function (type, fn) { if (type === 'popstate') popHandler = fn; },
  scrollTo: function (x, y) { scrollTos.push(y); },
  AndroidTts: AndroidTts,
  history: {
    /* replaceState only writes the return position; it must NOT create a step. */
    replaceState: function () {},
    pushState: function (state, title, url) { pushed.push(url); }
  }
};
sandbox.window = sandbox;

const src = fs.readFileSync(path.join(__dirname, '..', 'assets', 'tts_bridge.js'), 'utf8');
assert.ok(src.indexOf('e.preventDefault();\n              tfJump(dest, href);') >= 0,
          'bridge must perform the jump in JS on a single tap');
assert.ok(src.indexOf('if (!pageHasOwnTts()) bindTocClicks();') >= 0,
          'TOC binding must happen before the empty-chunks early return');
assert.ok(!/ctrlKey/i.test(src), 'TOC navigation must not require Ctrl');
assert.ok(src.indexOf('history.pushState(') >= 0,
          'TOC jump must create a real history entry so Back returns to the TOC');
assert.ok(src.indexOf('history.replaceState(null') < 0,
          'replaceState(null, ...) was the v1.3.8 Back-key bug');
assert.ok(src.indexOf('__tfTocReturn') >= 0 && src.indexOf('popstate') >= 0,
          'popstate must restore the saved scroll position');
/* 'dblclick' legitimately appears in a comment explaining why double-tap-to-READ
   is timed manually; only the TOC handler itself must be modifier-free. */
const tocStart = src.indexOf('function bindTocClicks()');
const tocEnd = src.indexOf('/* ===================== 4.');
assert.ok(tocStart > 0 && tocEnd > tocStart, 'TOC handler block not found');
const tocBody = src.slice(tocStart, tocEnd);
assert.ok(!/dblclick|ctrlKey/i.test(tocBody),
          'TOC handler must jump on one tap without any modifier');

vm.runInNewContext(src, sandbox, { filename: 'tts_bridge.js' });

function tap(a) {
  return { target: a, preventDefault: function () { prevented.n++; } };
}

setTimeout(function () {
  try {
    assert.strictEqual(typeof navHandler, 'function',
      'TOC clicks were NOT bound when the page has no readable chunks');
    console.log('PASS  TOC clicks bound even with zero readable chunks');

    navHandler(tap(linkHref));
    assert.ok(jumps.indexOf('dest') >= 0, 'single tap on href did not jump to the target');
    assert.strictEqual(prevented.n, 1, 'native navigation was not suppressed exactly once');
    assert.deepStrictEqual(pushed, ['#tf-sec-1'],
      'TOC jump did not push exactly one history entry (Back would leave the book)');
    console.log('PASS  ONE plain tap jumps AND pushes a back entry (no Ctrl, no double tap)');

    assert.strictEqual(typeof popHandler, 'function',
      'popstate handler was not registered -- Back would not scroll back to TOC');
    popHandler({ state: { __tfTocReturn: 432 } });
    assert.deepStrictEqual(scrollTos, [432], 'Back did not restore the TOC scroll position');
    console.log('PASS  Back restores the table-of-contents position');

    jumps.length = 0;
    navHandler(tap(linkPlain));
    assert.ok(jumps.indexOf('fallback') >= 0, 'unresolved TOC entry did not use the text fallback');
    console.log('PASS  unresolved TOC entry falls back to matching paragraph');

    jumps.length = 0;
    navHandler(tap(linkNoMatch));
    assert.strictEqual(jumps.length, 0, 'unrelated entry must not move the page');
    console.log('PASS  unrelated text does not cause a false jump');

    console.log('\nALL PASS');
  } catch (e) {
    console.error('FAIL:', e.message);
    process.exit(1);
  }
}, 700);
