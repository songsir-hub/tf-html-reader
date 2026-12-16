/* verify_follow.js
 * Run: node tests/verify_follow.js
 * Guards the v1.4.0 follow-along highlight + auto-scroll feature (2026-11-22):
 *   1. markNow must resolve an element via text lookup when chunk.el is null.
 *   2. markNow must call followScroll after applying the highlight.
 *   3. followScroll must only scroll when the block is near/outside viewport,
 *      and must subtract the fixed bottom TTS bar so the active line is not
 *      hidden under it (v1.5.0 fix).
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
assert.ok(/r\.top < topLimit \|\| rBottom > trigger/.test(js),
  'followScroll must gate on viewport position using the block bottom edge (early trigger)');
assert.ok(/var trigger = botLimit - warn/.test(js) && /var warn = Math\.max/.test(js),
  'followScroll must pre-scroll before the block reaches the fixed bar (2026-12-16 Huawei pad)');
assert.ok(/getElementById\('__tf_tts_bar'\)/.test(js),
  'followScroll must measure the fixed bottom TTS bar height');
assert.ok(/vh - barH - 6/.test(js) && /vh \* 0\.82/.test(js),
  'followScroll must subtract bar height and fall back to 82% when no bar');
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

/* ---- followScroll: comfort band, bottom bar, and bottom-edge check ---- */
function scrollHappened(top, barH, bottom) {
  bottom = (typeof bottom === 'number') ? bottom : top + 20;
  let moved = false;
  const el = {
    getBoundingClientRect: () => ({ top: top, bottom: bottom, height: bottom - top }),
    scrollIntoView: function () { moved = true; }
  };
  /* A fixed bar of height barH; null means no bar (self-player page). */
  const bar = barH ? { getBoundingClientRect: () => ({ height: barH }) } : null;
  const sb = {
    window: { innerHeight: 1000, pageYOffset: 0,
              scrollTo: function () { moved = true; } },
    document: { documentElement: {}, getElementById: (id) => (id === '__tf_tts_bar' ? bar : null) },
    followOn: true
  };
  vm.createContext(sb);
  vm.runInContext('var followOn = true;' + scrollSrc + '\nthis.run = followScroll;', sb);
  sb.run(el);
  return moved;
}

/* no bar -> fall back to 82% line (vh=1000 => 820) */
assert.strictEqual(scrollHappened(500, 0), false, 'no bar, block mid-screen -> no scroll');
assert.strictEqual(scrollHappened(50, 0), true, 'no bar, block near top -> scroll');
assert.strictEqual(scrollHappened(900, 0), true, 'no bar, block near bottom -> scroll');

/* bar present (120px) -> safe bottom = 1000 - 120 - 6 = 874,
   warn = max(48, min(120, 90)) = 90  ->  trigger = 784 */
assert.strictEqual(scrollHappened(600, 120), false,
  'with bar, block well above the early-trigger line -> no scroll');
assert.strictEqual(scrollHappened(800, 120), true,
  'with bar, block inside pre-warn band -> must pre-scroll (2026-12-16)');
assert.strictEqual(scrollHappened(860, 120), true,
  'with bar, top in old 82% band but under bar -> must scroll');
assert.strictEqual(scrollHappened(700, 120, 900), true,
  'with bar, top in view but bottom under bar -> must scroll by bottom edge');

/* ---- markNow: null el + text fallback -> highlight + scroll ---- */
{
  const block = { textContent: '莱人是以部落名自居的东方族群，其后形成莱国。', className: 'para' };
  const fakeDoc = { querySelectorAll: () => [block] };
  let scrolled = false;
  block.scrollIntoView = () => { scrolled = true; };
  block.getBoundingClientRect = () => ({ top: 50, bottom: 90, height: 40 });
  const s = {
    queue: [{ idx: 0 }], idx: 0, chunks: [{ text: '莱人是以部落名自居的东方族群', el: null }],
    lastMarkIdx: -1, lastEls: null
  };
  Object.assign(fakeDoc, { documentElement: {}, getElementById: () => null });
  const sb = { document: fakeDoc,
               window: { innerHeight: 1000, pageYOffset: 0, scrollTo: () => { scrolled = true; } },
               followOn: true };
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
