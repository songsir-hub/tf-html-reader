/* verify_bilingual_tap.js — behavioural test for the 2026-12-01 reading changes.
 * Run: node tests/verify_bilingual_tap.js
 *
 * Static greps cannot prove that tapping a paragraph starts reading there.
 * This test drives the real tts_bridge.js in a VM over a bilingual
 * paragraph and asserts on the locale actually handed to the native engine:
 *   1. tap inside the Chinese half -> starts at the paragraph head (zh-CN)
 *   2. tap inside the English half -> also paragraph head (2026-12-16 段首起念)
 *   3. toolbar 朗读                -> document order (zh sentence, then en)
 *   4. a stored position is restored (scrolled to) on the next open
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const SRC = fs.readFileSync(path.join(__dirname, '..', 'assets', 'tts_bridge.js'), 'utf8');
const ZH = '子曰学而时习之。';
const EN = 'The Master said: is it not a pleasure to learn?';
const PARA = ZH + EN;                       /* one bilingual paragraph */

function el(extra) {
  const o = {
    id: '', textContent: '', innerHTML: '', className: '', value: '',
    style: {}, _attrs: {}, _ev: {}, scrollTop: 0, _scrolled: 0,
    appendChild: function () {},
    setAttribute: function (k, v) { o._attrs[k] = v; },
    getAttribute: function (k) { return o._attrs[k] === undefined ? null : o._attrs[k]; },
    hasAttribute: function (k) { return o._attrs[k] !== undefined; },
    removeAttribute: function (k) { delete o._attrs[k]; },
    parentElement: null,
    addEventListener: function (t, fn) { o._ev[t] = fn; },
    querySelector: function () { return null; },
    querySelectorAll: function () { return []; },
    closest: function () { return null; },
    getBoundingClientRect: function () { return { top: 100, bottom: 140, left: 0, right: 300 }; },
    scrollIntoView: function () { o._scrolled++; }
  };
  Object.assign(o, extra || {});
  return o;
}

function makeHost(lang) {
  const play = el(), stopBtn = el(), prog = el(), now = el();
  return el({
    _attrs: { 'data-lang': lang },
    querySelector: function (s) {
      if (s === '.__tf_play') return play;
      if (s === '.__tf_stop') return stopBtn;
      if (s === '.__tf_prog i') return prog;
      if (s === '.__tf_now') return now;
      return el();
    }
  });
}

function boot(opts) {
  opts = opts || {};
  const hosts = [makeHost('zh'), makeHost('en'), makeHost('seq')];
  const bar = el({
    querySelector: function (s) {
      if (s === '#__tf_speed') return el({ value: '1' });
      if (s === '#__tf_voice') return el({ value: '' });
      return el();
    },
    querySelectorAll: function (s) { return s === '.__tf_sess' ? hosts : []; }
  });

  const para = el({ textContent: PARA, className: 'p1' });
  const root = el({ querySelectorAll: function () { return [para]; } });
  const textNode = { nodeType: 3, nodeValue: PARA, parentElement: para };
  const caret = { offset: 0 };

  const docListeners = {};
  const document = {
    readyState: 'complete',
    head: el(),
    body: el({
      getAttribute: function () { return null; },
      setAttribute: function () {},
      querySelector: function () { return null; },
      querySelectorAll: function () { return []; },
      appendChild: function () {}
    }),
    documentElement: { clientHeight: 800 },
    createElement: function (t) { return t === 'div' ? bar : el(); },
    createTextNode: function (t) { return { textContent: t }; },
    getElementById: function (id) { return id === '__tf_tts_bar' ? null : null; },
    getElementsByTagName: function () { return []; },
    querySelector: function (s) { return (s === 'main') ? root : null; },
    querySelectorAll: function () { return []; },
    addEventListener: function (t, fn) { docListeners[t] = fn; },
    caretRangeFromPoint: function () {
      return { startContainer: textNode, startOffset: caret.offset };
    },
    createTreeWalker: function () {
      let done = false;
      return { nextNode: function () { if (done) return null; done = true; return textNode; } };
    }
  };

  const calls = { speak: [], cancels: 0, stores: {}, scrolled: 0 };
  const AndroidTts = {
    speak: function (id, text, lang, rate) { calls.speak.push({ id, text, lang, rate }); },
    cancel: function () { calls.cancels++; },
    pause: function () {}, resume: function () {},
    getVoices: function () { return '[]'; },
    setVoice: function () {},
    onState: function () {},
    setScreenLock: function () {}, setBlackout: function () {},
    getUiLanguage: function () { return 'zh-CN'; },
    getStore: function (k) { return (k in (opts.store || {})) ? opts.store[k] : ''; },
    setStore: function (k, v) { calls.stores[k] = v; },
    exportText: function () { return '/tmp/x.txt'; }
  };

  /* Timers are captured, not run: the bridge defers init and arms watchdogs.
     Only the FIRST timer (the boot deferral) is allowed to execute. */
  let bootTimer = null, captureBoot = true;
  const sandbox = {
    document: document, console: console, JSON: JSON, Math: Math,
    Date: Date, String: String, Number: Number, Array: Array, Object: Object,
    setTimeout: function (fn) {
      if (captureBoot) { captureBoot = false; bootTimer = fn; }
      return 0;
    },
    clearTimeout: function () {},
    addEventListener: function () {},
    NodeFilter: { SHOW_TEXT: 4 },
    AndroidTts: AndroidTts
  };
  sandbox.window = sandbox;
  vm.runInNewContext(SRC, sandbox, { filename: 'tts_bridge.js' });
  if (bootTimer) bootTimer();
  calls.scrolled = function () { return para._scrolled; };

  return { sandbox, calls, para, caret, listeners: docListeners, AndroidTts };
}

function doubleTap(ctx, offset) {
  ctx.caret.offset = offset;
  const cb = ctx.listeners.click;
  assert.ok(typeof cb === 'function', 'click listener not registered');
  const ev = { target: { closest: function () { return null; } }, clientX: 10, clientY: 110 };
  cb(ev); cb(ev);           /* first tap arms the double-tap clock */
}

/* ---------- 1. tap in the Chinese half ---------- */
{
  const ctx = boot();
  ctx.calls.speak.length = 0;
  doubleTap(ctx, 2);                       /* inside 子曰学而时习之。 */
  assert.ok(ctx.calls.speak.length > 0, 'tapping Chinese text must start playback');
  assert.strictEqual(ctx.calls.speak[0].lang, 'zh-CN',
    `tapping Chinese must read zh-CN, got ${ctx.calls.speak[0].lang}`);
  assert.ok(ctx.calls.speak[0].text.indexOf('子曰') === 0,
    'Chinese tap must start at the Chinese sentence');
  console.log('PASS  tap in the Chinese half starts zh-CN');
}

/* ---------- 2. tap in the English half -> starts at the PARAGRAPH HEAD ---------- */
{
  const ctx = boot();
  ctx.calls.speak.length = 0;
  doubleTap(ctx, PARA.indexOf('Master') + 2);   /* inside the English sentence */
  assert.ok(ctx.calls.speak.length > 0, 'tapping English text must start playback');
  /* 2026-12-16: 点读语义改为「从被点段落的段首念起」，段落内任意位置都回段首。
     (PARA 把中英合成同一段；真实双语书里英文段是独立 <p>，从该段段首念英文。) */
  assert.strictEqual(ctx.calls.speak[0].lang, 'zh-CN',
    `tapping anywhere in a paragraph must start at its head (zh first), got ${ctx.calls.speak[0].lang}`);
  assert.ok(/^子曰/.test(ctx.calls.speak[0].text),
    `must start at the paragraph head, got "${ctx.calls.speak[0].text}"`);
  console.log('PASS  tap in the English half also starts at the paragraph head');
}

/* ---------- 3. toolbar 朗读 reads in document order ---------- */
/* 2026-12-16 WINDOW=1 串行发段：一次只排 1 句。首句（中）完播后才补第 2 句（英）。
   验证文档序「中先英后」：取首句断言中文，再触发其完播回调让 route() 推进，
   核对补上的第 2 句是英文。旧断言「一次预填 ≥2 句」与并发窗口绑定，已作废。 */
{
  const ctx = boot();
  ctx.calls.speak.length = 0;
  ctx.sandbox.__tfReadAll();
  assert.ok(ctx.calls.speak.length >= 1, 'sequential reading must enqueue a sentence');
  assert.strictEqual(ctx.calls.speak[0].lang, 'zh-CN', 'order: Chinese sentence first');
  assert.ok(/^子曰/.test(ctx.calls.speak[0].text));
  /* 串行发段：首句（中）完播后 route() 才排入第 2 句（英） */
  ctx.sandbox.__ttsEvent(ctx.calls.speak[0].id, 'end');
  assert.ok(ctx.calls.speak.length >= 2, 'the en sentence must be queued after the zh head ends');
  assert.ok(/^en/.test(ctx.calls.speak[1].lang || ''), 'order: English sentence second');
  assert.ok(/^The Master/.test(ctx.calls.speak[1].text));
  console.log('PASS  toolbar read follows document order (zh, then en)');
}

/* ---------- 4. stored position is restored ---------- */
{
  const store = { 'rd_pos_doc': JSON.stringify({ i: 1, t: Date.now() }) };
  const ctx = boot({ store: store });
  assert.ok(ctx.calls.scrolled() > 0,
    'a stored position must scroll the page back on open');
  console.log('PASS  stored position restored on open');
}

console.log('\nALL PASS  bilingual tap + document-order read + resume');
