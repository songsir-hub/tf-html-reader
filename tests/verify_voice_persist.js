/* verify_voice_persist.js
 * Run: node tests/verify_voice_persist.js
 *
 * Guards the "remember last neural voice + speed across app restart" feature
 * added 2026-11-22. Reads the REAL shipped sources so a rename or a dropped
 * call fails here instead of silently on the phone. */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const js = R('assets/tts_bridge.js');
const java = R('src/song/tools/tfreader/TtsBridge.java');

/* ---------- 1. native side persists voice + rate in SharedPreferences ---------- */
assert.ok(/private static final String PREF = "tf_reader"/.test(java),
  'must reuse the activity SharedPreferences file');
assert.ok(/private static final String KEY_VOICE = "tts_voice_name"/.test(java),
  'voice key missing');
assert.ok(/private static final String KEY_RATE = "tts_rate_idx"/.test(java),
  'rate key missing');
assert.ok(/getString\(KEY_VOICE, ""\)/.test(java),
  'constructor must restore the saved voice');
assert.ok(/@JavascriptInterface\s+public void setVoiceFor\(String lang, String name\)[\s\S]{0,500}putString\((isZh \? KEY_VOICE_ZH : KEY_VOICE_EN)/.test(java),
  'setVoiceFor must persist the per-language default voice (KEY_VOICE_ZH / KEY_VOICE_EN)');
assert.ok(/@JavascriptInterface\s+public void setVoice\(String name\)/.test(java) &&
          !/@JavascriptInterface\s+public void setVoice\(String name\)[\s\S]{0,200}putString\(KEY_VOICE/.test(java),
  'setVoice is now a TEMPORARY session override (memory only, no KEY_VOICE commit); persistence moved to setVoiceFor');
assert.ok(/@JavascriptInterface\s+public String getSavedVoice\(\)/.test(java),
  'getSavedVoice must be reachable from JS');
assert.ok(/@JavascriptInterface\s+public void saveRate\(int idx\)/.test(java) &&
          /putInt\(KEY_RATE, idx\)/.test(java),
  'saveRate must persist the rate index');
assert.ok(/@JavascriptInterface\s+public int getSavedRate\(\)/.test(java),
  'getSavedRate must be reachable from JS');

/* ---------- 2. JS side restores on boot, persists on change ---------- */
assert.ok(/function restoreReadingSetup\(\)/.test(js) &&
          /AndroidTts\.getSavedVoice\(\)/.test(js) &&
          /AndroidTts\.getSavedRate\(\)/.test(js),
  'JS must read back voice + rate at startup');
assert.ok(/if \(typeof r === 'number' && r >= 0 && r < RATES\.length\) rateIdx = r/.test(js),
  'restored rate must be range-checked against RATES');
assert.ok(/function persistRate\(\)/.test(js) &&
          /AndroidTts\.saveRate\(rateIdx\)/.test(js),
  'JS must persist rate on change');
/* 2026-12-09：setRate 的落盘动作没变，但重念时机从"立即"改为"防抖合并"
 * （见 tts_bridge.js 的 scheduleReplay）。契约要点仍是两条：
 *   ① 必须 persistRate() 落盘；
 *   ② 必须触发一次重念（现在是 scheduleReplay，不是裸 replayCurrent）。
 * 断言拆成两个正则，避免把变量名写死导致一改就误报。 */
assert.ok(/function setRate\(idx\) \{ rateIdx = idx; persistRate\(\); scheduleReplay\(\); \}/.test(js),
  'setRate must call persistRate and schedule a debounced replay');
assert.ok(/function scheduleReplay\(\)/.test(js) &&
          /replayCurrent\(\);/.test(js),
  'scheduleReplay must eventually call replayCurrent');
assert.ok(/var cur = sel\.value \|\| voiceName/.test(js),
  'voice dropdown must preselect the restored voice when no live selection exists');

/* ---------- 2b. 3.0x speed tier present (2026-12-16 added) ---------- */
assert.ok(/var RATES = \[[^\]]*2\.0,\s*3\.0\s*\]/.test(js), 'RATES must end with the 2.0x + 3.0x tiers');
assert.ok(/var RATE_LABELS = \[[^\]]*'2\.0×',\s*'3\.0×'/.test(js), 'RATE_LABELS must label the 3.0x tier');

/* ---------- 2c. default rate tier is 2.0x (index 5) ---------- */
assert.ok(/var DEFAULT_RATE_IDX = 5;/.test(js) && /var rateIdx = DEFAULT_RATE_IDX/.test(js),
  'default speech rate must be 2.0x (index 5; user 2026-12-16: 默认改成 2.0×)');

/* ---------- 3. define-before-use: RATES declared before restore IIFE runs ---------- */
const ratesPos = js.indexOf('var RATES =');
const restorePos = js.indexOf('function restoreReadingSetup()');
assert.ok(ratesPos > 0 && restorePos > ratesPos,
  'RATES must be declared before restoreReadingSetup() executes (no TDZ)');

/* ---------- 4. simulate restore behaviour in a VM with a fake AndroidTts ---------- */
const vm = require('vm');
let store = { voice: 'zh-CN-YunxiNeural', rate: 3 };
const fakeAndroid = {
  getSavedVoice: () => store.voice,
  getSavedRate: () => store.rate,
  saveRate: (idx) => { store.rate = idx; },
  setVoice: (n) => { store.voice = n; }
};
/* Extract the REAL restore IIFE and run it against a fake bridge. The IIFE
   executes immediately and writes into rateIdx / voiceName, so we read those
   vars afterwards. RATES must exist before it runs. */
const restoreIIFE = js.slice(js.indexOf('(function restoreReadingSetup()'), js.indexOf('function persistRate()'));
const harness =
  'var RATES=[0.8,1.0,1.25,1.5,1.75,2.0];' +
  'var rateIdx=1, voiceName="";' +
  restoreIIFE +
  '\nthis.__read = function(){ return {rateIdx:rateIdx, voiceName:voiceName}; };';
function runOnce() {
  const sb = { window: { AndroidTts: fakeAndroid } };
  vm.createContext(sb);
  vm.runInContext(harness, sb);
  return sb.__read();
}
let out = runOnce();
assert.strictEqual(out.voiceName, 'zh-CN-YunxiNeural', 'voice must be restored from bridge');
assert.strictEqual(out.rateIdx, 3, 'rate index must be restored from bridge');
/* The new 2.0x tier is index 5 and must be restorable. */
store.rate = 5;
out = runOnce();
assert.strictEqual(out.rateIdx, 5, '2.0x rate (index 5) must be restorable');
/* Out-of-range rate must be ignored (falls back to default 1). */
store.rate = 99;
out = runOnce();
assert.strictEqual(out.rateIdx, 1, 'out-of-range rate must be ignored');
/* Missing bridge must not throw and must keep defaults. */
const sbNoBridge = { window: {} };
vm.createContext(sbNoBridge);
vm.runInContext('var RATES=[0.8,1.0,1.25,1.5,1.75,2.0];var rateIdx=1,voiceName="";' +
  restoreIIFE + '\nthis.__read=function(){return {rateIdx:rateIdx,voiceName:voiceName};};', sbNoBridge);
const outNB = sbNoBridge.__read();
assert.strictEqual(outNB.rateIdx, 1, 'no bridge -> default rate');
assert.strictEqual(outNB.voiceName, '', 'no bridge -> default (Auto) voice');

console.log('PASS: voice/rate persistence verified (native + JS + VM restore)');
