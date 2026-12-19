/* verify_reading_state.js — v1.6 reading-state guard.
 * Run: node tests/verify_reading_state.js
 *
 * Covers the four 2026-12-01 changes, chosen so that a silent revert FAILS:
 *   1. language is decided PER SENTENCE, never per paragraph;
 *   2. the top toolbar reads in DOCUMENT ORDER from the current position
 *      (idx assigned before begin(), no zh-then-en bucketing);
 *   3. a tap picks the NEAREST sentence across both language buckets
 *      (no "first Chinese chunk wins" fallback);
 *   4. resume / bookmarks / highlights persist through the native store and
 *      export as plain text, with a highlight class separate from the
 *      reading-follow class.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const js = R('assets/tts_bridge.js');
const bridge = R('src/song/tools/tfreader/TtsBridge.java');
const java = R('src/song/tools/tfreader/MainActivity.java');

/* ---------- 1. per-sentence language detection ---------- */
assert.ok(/detectLocale\(_ct\)/.test(js),
  'collect() must call detectLocale() on each chunk, not on the paragraph');
assert.ok(!/var loc = detectLocale\(t\);/.test(js),
  'paragraph-level detectLocale(t) is back — bilingual paragraphs will read as one language');
assert.ok(/var _target = \(_loc === 'zh-CN'\) \? zh : en;/.test(js),
  'chunk must be routed by its own locale');
assert.ok(/ordered\.push\(\{ text: _ct/.test(js),
  'collect() must also build the document-order chunk list');
assert.ok(/var _hit = t\.indexOf\(_ct, _pos\);/.test(js),
  'chunk offsets must be measured in the paragraph text, not accumulated '
  + '(trimmed chunks drift and taps land on the wrong sentence)');

/* ---------- 2. document-order reading from the current position ---------- */
assert.ok(/seq: newSession\('seq'\)/.test(js), 'seq session is missing');
for (const k of ["['zh', 'en', 'seq']"]) {
  const n = js.split(k).length - 1;
  assert.ok(n >= 3, `seq must be enumerated in every session loop (found ${n})`);
}
/* 2026-12-08 (Song): "read in order" is pinned to the CHAPTER HEAD when there is
   no break point -- a fresh entry must start at chunks[0] (the chapter title),
   never from a stale active chunk or the first visible line.
   2026-12-19 (Song): 但「停止 → 朗读」要续读：stopAll 记下 stopPos 断点，
   __tfReadAll 有断点时从断点继续，没有断点（首次 / 自然读完）才从章头开始。 */
assert.ok(/var resume = \(stopPos > 0 && stopPos < s\.chunks\.length\) \? stopPos : 0;/.test(js),
  '__tfReadAll must consume the stopPos break point (resume after stop)');
assert.ok(/s\.idx = resume;/.test(js) && /s\.nextIdx = resume;/.test(js),
  'resume from break point: s.idx/s.nextIdx = resume');
assert.ok(/stopPos = 0;/.test(js), 'break point must be cleared after it is consumed');
assert.ok(/begin\('seq', false\);/.test(js),
  'begin(seq) fills the queue from the chosen start');
assert.ok(!/var idx = act \? findSeqIdx\(act\) : firstVisibleChunkIdx\(\);/.test(js),
  'no active/first-visible start in __tfReadAll');
assert.ok(!/_seqLangs/.test(js), 'legacy zh-then-en bucketing is back');
assert.ok(!/_isSeq|advanceSequence/.test(js), 'legacy sequence hand-off is back');
/* firstVisibleChunkIdx still EXISTS (taps/bookmarks use it) but __tfReadAll no
   longer starts from it -- pinning the start to the head is the whole point. */
assert.ok(/function firstVisibleChunkIdx/.test(js), 'firstVisibleChunkIdx helper must remain');

/* ---------- 3. tap picks the nearest sentence in either language ---------- */
const cc = js.slice(js.indexOf('function chunkForClick'), js.indexOf('function findSeqIdx'));
assert.ok(/return \{ lang: lang, idx: i \};/.test(cc),
  'chunkForClick must return the sentence whose span contains the tap');
assert.ok(/bestDist/.test(cc),
  'chunkForClick must fall back to the NEAREST sentence, not the first of the element');
assert.ok(!/fallback/.test(cc),
  'chunkForClick still uses the old first-chunk fallback (tapping English can read Chinese)');

/* ---------- 4. native persistence + plain-text export ---------- */
assert.ok(/@JavascriptInterface\s+public String getStore\(String key\)/.test(bridge),
  'native store reader missing');
assert.ok(/@JavascriptInterface\s+public void setStore\(String key, String value\)/.test(bridge),
  'native store writer missing');
assert.ok(/\.putString\("store_" \+ key/.test(bridge),
  'store must be namespaced under the existing tf_reader preferences');
assert.ok(/@JavascriptInterface\s+public String exportText\(String name, String text\)/.test(bridge),
  'plain-text export bridge missing');
assert.ok(/getBytes\("UTF-8"\)/.test(bridge), 'export must be UTF-8');
assert.ok(/getExternalFilesDir\(null\)[\s\S]{0,160}getFilesDir\(\)/.test(bridge),
  'export must fall back to internal storage when no external dir exists');
assert.ok(/\.apply\(\)/.test(bridge), 'frequent position writes must not block on commit()');

/* ---------- 4b. JS state layer ---------- */
assert.ok(/function storeKey\(kind\) \{ return 'rd_' \+ kind \+ '_' \+ BOOK_KEY; \}/.test(js),
  'reading state must be scoped per book');
/* 2026-12-09：savePos 增加了 force 参数（进度写盘节流，见 tts_bridge.js）。
   契约：① 每句推进仍调用 savePos；② 存在 force 路径，供暂停/读完时强制落盘，
   否则节流会吞掉最后几秒进度。 */
assert.ok(/function savePos\(s, force\)/.test(js) && /savePos\(s\);/.test(js),
  'position must be saved as playback advances');
assert.ok(/savePos\([a-zA-Z]+, true\)/.test(js),
  'a forced save must exist for pause/finish so throttling cannot lose the tail');
assert.ok(/restorePos\(\)/.test(js), 'position must be restored on load');
assert.ok(/paintHighlights\(\)/.test(js), 'saved highlights must be repainted on load');
assert.ok(/AndroidTts\.exportText/.test(js), 'export button must call the native bridge');

/* ---------- 4c. highlight class must not collide with the reading class ---------- */
assert.ok(/\.__tf_note\{/.test(js), 'highlight style __tf_note missing');
assert.ok(/__tf_note/.test(js) && /__tf_active/.test(js),
  'highlight and reading-follow classes must both exist and stay distinct');
assert.ok(/replace\(\/\\s\*__tf_note\/g, ''\)/.test(js),
  'deleting a highlight must clear its class without reloading the page');

/* ---------- 5. no window.alert (this WebView has no WebChromeClient) ---------- */
assert.ok(!/[^.\w]alert\(/.test(js), 'alert() is a silent no-op here — use pageToast()');
assert.ok(/function pageToast\(msg\)/.test(js), 'in-page toast missing');

/* ---------- 6. resources ---------- */
for (const rel of ['res/values/strings.xml', 'res/values-en/strings.xml',
  'res/values-zh-rTW/strings.xml']) {
  assert.ok(/<string name="btn_note">[^<]+<\/string>/.test(R(rel)),
    `${rel}: btn_note missing`);
}
assert.ok(/I18n\.t\(R\.string\.btn_note\)/.test(java), 'toolbar notes button missing');
assert.ok(/__tfNotesPanel/.test(java), 'toolbar notes button must open the injected panel');
assert.ok(/__tfReadAll/.test(java), 'toolbar read button must call __tfReadAll');

console.log('PASS  reading state: per-sentence locale, document-order read, '
  + 'nearest-sentence tap, per-book resume/bookmarks/highlights, plain-text export');
