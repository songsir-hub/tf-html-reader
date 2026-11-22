/* verify_follow.js
 * Run: node tests/verify_follow.js
 * Guards the v1.4.0 follow-along highlight + auto-scroll feature (2026-11-22):
 *   1. markNow must resolve an element via text lookup when chunk.el is null.
 *   2. markNow must call followScroll after applying the highlight.
 *   3. followScroll must only scroll when the block is near/outside viewport.
 *   4. highlight colour must be clearly visible (not the old too-pale #fdf3d8).
 * Executes the REAL extracted functions in a VM with fake DOM objects.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const vm = require('vm');

const js = fs.readFileSync(path.join(__dirname, '..', 'assets/tts_bridge.js'), 'utf8');

/* ---------- static invariants ---------- */
assert.ok(/var followOn = true/.test(js), 'follow-along must default ON');
assert.ok(/var el = ch\.el \|\| findElByText\(ch\)/.test(js),
  'markNow must fall back to text lookup when chunk.el is null');
assert.ok(/function findElByText\(ch\)/.test(js) && /document\.querySelectorAll/.test(js),
  'text-lookup fallback must search the DOM');
assert.ok(/followScroll\(el\);/.test(js), 'markNow must call followScroll after highlighting');
assert.ok(/r\.top < topLimit \|\| r\.top > botLimit/.test(js),
  'followScroll must gate on viewport position');
assert.ok(js.indexOf('#fdf3d8') < 0, 'old too-pale highlight colour must be gone');
assert.ok(/--tf-hl,#ffe9a8/.test(js), 'new visible highlight colour must be present');

/* ---------- extract real functions and run them ---------- */
function slice(startMark, endMark) {
  const a = js.indexOf(startMark);
  const b = js.indexOf(endMark, a);
  assert.ok(a >= 0 && b > a, `cannot locate ${startMark} .. ${endMark}`);
  return js.slice(a, b);
}
const clearSrc = slice('function clearMark(s) {', '/* Fallback pages');
const findSrc = slice('function findElByText(ch) {', '/* Scroll the highlighted');
const scrollSrc = slice('function followScroll(el) {', 'function markNow(s) {');
const markSrc = slice('function markNow(s) {', 'function finish(s) {');

/* ---- findElByText: locate block by sentence text ---- */
{
  const P = { textContent: '第一章 莱夷的起源与早期发展 这里讲了很多内容' };
  const fakeDoc = { querySelectorAll: () => [P] };
  const sb = { document: fakeDoc };
  vm.createContext(sb);
  vm.runInContext(findSrc + '\nthis.find = findElByText;', sb);
  const hit = sb.find({ text: '莱夷的起源与早期发展' });
  assert.strictEqual(hit, P, 'findElByText must return the block containing the probe');
  assert.strictEqual(sb.find({ text: '' }), null, 'empty text must not match');
}

/* ---- followScroll: only scroll when out of the comfort band ---- */
function scrollHappened(top) {
  const el = {
    getBoundingClientRect: () => ({ top: top }),
    scrollIntoView: function () { this.__scrolled = true; }
  };
  const sb = { window: { innerHeight: 1000 }, document: { documentElement: {} }, followOn: true };
  vm.createContext(sb);
  vm.runInContext('var followOn = true;' + scrollSrc + '\nthis.run = followScroll;', sb);
  sb.run(el);
  return !!el.__scrolled;
}
assert.strictEqual(scrollHappened(500), false, 'block mid-screen -> no scroll');
assert.strictEqual(scrollHappened(50), true, 'block near top -> scroll');
assert.strictEqual(scrollHappened(900), true, 'block near bottom -> scroll');

/* ---- markNow: null el + text fallback -> highlight + scroll ---- */
{
  const block = { textContent: '莱人是以部落名自居的东方族群，其后形成莱国。', className: 'para' };
  const fakeDoc = { querySelectorAll: () => [block] };
  let scrolled = false;
  block.scrollIntoView = () => { scrolled = true; };
  block.getBoundingClientRect = () => ({ top: 50 });
  const s = {
    queue: [{ idx: 0 }], idx: 0, chunks: [{ text: '莱人是以部落名自居的东方族群', el: null }],
    lastMarkIdx: -1, lastEls: null
  };
  const sb = { document: fakeDoc, window: { innerHeight: 1000 }, followOn: true,
               document: Object.assign(fakeDoc, { documentElement: {} }) };
  vm.createContext(sb);
  const src = 'var followOn = true;' + clearSrc + findSrc + scrollSrc + markSrc +
    '\nthis.mark = markNow;';
  vm.runInContext(src, sb);
  sb.mark(s);
  assert.ok(/__tf_active/.test(block.className), 'markNow must highlight the resolved block');
  assert.strictEqual(scrolled, true, 'markNow must auto-scroll to the resolved block');
  assert.strictEqual(s.lastEls[0], block, 'lastEls must hold the resolved block for cleanup');
}

console.log('PASS: follow-along highlight + auto-scroll verified (static + VM)');
