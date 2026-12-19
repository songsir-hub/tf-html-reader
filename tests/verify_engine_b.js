/* verify_engine_b.js — 2026-12-19 TTS 引擎选取策略方案 B 守卫
 * Run: node tests/verify_engine_b.js
 *
 * 守护四件事（OPPO ColorOS Athena 禁用 MultiTTS 后的自愈与提示）：
 *  1. native 侧暴露引擎身份 getEngineInfo()（pkg / label / multi）与 openTtsSettings()；
 *  2. getVoices() 过滤 NOT_SET 占位项（选中没声音）；
 *  3. JS 侧下拉同样过滤 NOT_SET，并在「非 MultiTTS 引擎」时显示提示行 + 按钮；
 *  4. 十二套 UI_DICT 都带 engineWarn / btnTtsSettings 两个键。 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const js = R('assets/tts_bridge.js');
const java = R('src/song/tools/tfreader/TtsBridge.java');

/* ---------- 1. native: engine identity + open settings ---------- */
assert.ok(/@JavascriptInterface\s+public String getEngineInfo\(\)/.test(java),
  'getEngineInfo must be exposed to JS');
assert.ok(/@JavascriptInterface\s+public void openTtsSettings\(\)/.test(java),
  'openTtsSettings must be exposed to JS');
assert.ok(/com\.android\.settings\.TTS_SETTINGS/.test(java),
  'openTtsSettings must try the OPPO vendor action first');
assert.ok(/org\.nobody\.multitts/.test(java) && /multiTtsBound|isMultiTtsBound/.test(java),
  'engine identity must recognise MultiTTS by package');
assert.ok(/getDefaultEngine\(\)/.test(java),
  'identity must come from the actually bound engine (getDefaultEngine)');

/* ---------- 2. native: NOT_SET filtered in getVoices + doSpeak ---------- */
const gv = java.slice(java.indexOf('public String getVoices()'), java.indexOf('ONLINE_BRIDGE_PKGS'));
assert.ok(/NOT_SET/.test(gv), 'getVoices must skip the NOT_SET sentinel voice');
assert.ok(/NOT_SET/.test(java.slice(java.indexOf('private void doSpeak('), java.indexOf('private static Locale parseLocale'))),
  'doSpeak voice lookup must skip NOT_SET');

/* ---------- 3. JS: filter + note + hook ---------- */
assert.ok(/function engineInfo\(\)/.test(js), 'JS engineInfo() helper missing');
assert.ok(/function openTtsSettings\(\)/.test(js), 'JS openTtsSettings() helper missing');
assert.ok(/function refreshVoiceNote\(\)/.test(js), 'JS refreshVoiceNote() missing');
assert.ok(/__tf_engnote/.test(js), 'engine note element missing');
assert.ok(/__tf_engbtn/.test(js), 'engine settings button missing');
assert.ok(/window\.__tfNotMultiTts\s*=/.test(js), 'window.__tfNotMultiTts hook missing');
assert.ok(/info\.pkg\s*&&\s*!info\.multi/.test(js), 'note must only show for a known non-MultiTTS engine');
const pvs = js.slice(js.indexOf('function populateVoiceSel'), js.indexOf('function refreshVoiceNote'));
assert.ok(/NOT_SET/.test(pvs), 'populateVoiceSel must filter NOT_SET');

/* ---------- 4. i18n parity ---------- */
const dict = js.slice(js.indexOf('var UI_DICT = {'), js.indexOf('var UI_LANG_BASE'));
const warnCount = (dict.match(/engineWarn:/g) || []).length;
const btnCount = (dict.match(/btnTtsSettings:/g) || []).length;
assert.strictEqual(warnCount, 12, 'engineWarn must exist in all 12 UI dicts, got ' + warnCount);
assert.strictEqual(btnCount, 12, 'btnTtsSettings must exist in all 12 UI dicts, got ' + btnCount);

/* ---------- 5. behavioural: refreshVoiceNote shows/hides ---------- */
const vm = require('vm');
function mkNote() {
  return {
    style: {}, txt: '',
    querySelector: (sel) => sel === '.__tf_engnote_txt' ? { set textContent(v) { this._v = v; }, get textContent() { return this._v; } } : null
  };
}
const txtNode = { textContent: '' };
function runNote(info) {
  const note = { style: {}, querySelector: () => txtNode };
  const sandbox = {
    document: { getElementById: () => note },
    window: { AndroidTts: { getEngineInfo: () => JSON.stringify(info) } },
    UI_TXT: { engineWarn: '当前音色引擎：{engine}（非离线神经引擎）', btnTtsSettings: '去系统 TTS 设置' },
    JSON, String
  };
  vm.createContext(sandbox);
  vm.runInContext(js.slice(js.indexOf('function engineInfo()'), js.indexOf('function openTtsSettings()')) +
    js.slice(js.indexOf('function refreshVoiceNote()'), js.indexOf('function buildBar()')), sandbox);
  sandbox.refreshVoiceNote();
  return { display: note.style.display, txt: txtNode.textContent };
}
let r = runNote({ pkg: 'com.iflytek.speechsuite', label: '语音设置', multi: false });
assert.strictEqual(r.display, 'flex', 'non-MultiTTS engine must show the note');
assert.ok(/语音设置/.test(r.txt), 'note must name the current engine, got: ' + r.txt);
r = runNote({ pkg: 'org.nobody.multitts', label: 'MultiTTS', multi: true });
assert.strictEqual(r.display, 'none', 'MultiTTS in control must hide the note');
r = runNote({});
assert.strictEqual(r.display, 'none', 'missing engine info must not show the note');

console.log('PASS: engine-B guard verified (native identity + NOT_SET filter + note + 12-lang parity)');
