/* verify_legacy_tts.js — 2026-11-30 Android 4.4 / API 19 TTS guard.
 *
 * Run: node tests/verify_legacy_tts.js [path/to/TtsBridge.java]
 *
 * Why this exists: the old bridge hard-disabled reading on SDK < 21. That was
 * correct when 4.4 boxes had no engine, but wrong once 讯飞语音引擎 3.0 was
 * installed and verified in system TTS settings. Removing the ban is NOT enough
 * — several calls in the bridge are API 21+ and would throw NoSuchMethodError
 * on API 19. This guard checks that runtime detection replaced the blanket ban
 * AND that every API 21+ call has an API 19 fallback.
 *
 * Point it at a pre-fix copy to see it go RED (proves the guard has teeth).
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const JAVA_REL = process.argv[2] || 'src/song/tools/tfreader/TtsBridge.java';
const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const s = R(JAVA_REL);
const js = R('assets/tts_bridge.js');
const failed = [];

function ck(label, fn) {
  try { fn(); console.log('PASS  ' + label); }
  catch (e) { failed.push(label); console.log('FAIL  ' + label + '  ::  ' + e.message); }
}

// --- the old blanket ban is gone ---
ck('SDK<21 一刀切禁用已移除',
   () => assert.ok(!/SDK_INT < 21[\s\S]{0,180}notifyUnavailable\("legacy-no-tts"\)/.test(s),
     'legacy-no-tts hard gate still present'));

// --- the replacement is runtime engine detection, not "always on" ---
ck('构造函数改用 detectEngine 运行时检测',
   () => assert.ok(/enginePresent = detectEngine\(act\)/.test(s),
     'runtime engine detection missing'));
ck('detectEngine 保留 PackageManager 与 Settings 双路径',
   () => {
     assert.ok(/queryIntentServices/.test(s), 'PackageManager probe gone');
     assert.ok(/tts_default_synth/.test(s), 'Settings fallback gone');
   });

// --- API 21+ calls are all guarded ---
ck('LEGACY 版本标志存在',
   () => assert.ok(/private static final boolean LEGACY\s*=/.test(s),
     'no API-level flag to branch on'));
ck('getVoices 对 API19 直接返回空表（Voice 是 API21+）',
   () => assert.ok(/if \(LEGACY\) return arr\.toString\(\)/.test(s),
     'getVoices() called unguarded on API 19'));
ck('setVoice 应用块被 LEGACY 守卫',
   () => assert.ok(/if \(!LEGACY && ready\) \{[\s\S]{0,4000}?tts\.setVoice\(/.test(s),
     'setVoice()/getVoices() block unguarded on API 19'));
ck('speak 有 API19 HashMap 降级分支',
   () => assert.ok(/if \(LEGACY\) \{[\s\S]{0,400}HashMap<String, String> params[\s\S]{0,200}QUEUE_ADD, params\)/.test(s),
     'four-arg speak() has no API 19 fallback'));
ck('API19 路径仍传 utterance id（回调才不会丢）',
   () => assert.ok(/KEY_PARAM_UTTERANCE_ID/.test(s),
     'utterance id no longer reaches UtteranceProgressListener on API 19'));
ck('新机四参数 speak 路径保留（不得误伤）',
   () => assert.ok(/QUEUE_ADD, b, id\)/.test(s),
     'modern speak path was removed'));

// --- 2026-12-16: 新装机「未设置旁白发音人」兜底不得回退 ---
ck('音色解析失败时不标记已配置，下一句重试（新装机旁白发音人兜底）',
   () => assert.ok(/boolean voiceResolved = true;/.test(s) &&
                   /if \(voiceResolved\) appliedCfg = cfgKey;/.test(s) &&
                   /pickAutoVoice\(vs, loc\)/.test(s) &&
                   /* 2026-12-30: 只回写确有设置项的 zh/en，避免 ja 等语种污染 en 存档 */
                   /setVoiceFor\("zh", auto\.getName\(\)\)/.test(s) &&
                   /setVoiceFor\("en", auto\.getName\(\)\)/.test(s),
     'voice-resolution retry / stale-voice repair guard removed'));

// --- 2026-12-17: onEnd 乱序保护不得回退 ---
// 根因：MultiTTS 引擎 onEnd 回调可能比 speak 调用顺序还乱序到达（段 22 的 onEnd
// 先于段 20），JS route() 里 s.queue[0].id !== id 不匹配 → 同段被重发 → 重复朗读。
// 修法：按 speak 调用顺序记录 liveOrder，onEnd 只放行"最早未完成的段"；乱序到达的
// onEnd 暂存到 outOfOrder，等最早段 complete 后再重放，保证 JS 收到的完成事件
// 严格是 speak 顺序。
ck('onEnd 乱序保护：liveOrder 记录 speak 调用顺序',
   () => assert.ok(/liveOrder\.add\(id\)/.test(s) &&
                   /LinkedHashSet<String> liveOrder/.test(s),
     'liveOrder not recording speak order'));
ck('onEnd 乱序保护：只有最早未完成段能立即 emit',
   () => assert.ok(/liveOrder\.remove\(id\);[\s\S]{0,600}liveOrder\.iterator\(\)\.next\(\)/.test(s) &&
                   /outOfOrder\.add\(id\)/.test(s) &&
                   /liveOrder\.isEmpty\(\)/.test(s),
     'earliest-first gating missing (isEmpty guard for WINDOW=1 last segment)'));
ck('onEnd 乱序保护：乱序 onEnd 在最早段后重放',
   () => assert.ok(/outOfOrder\.clear\(\)/.test(s) &&
                   /outOfOrder\.toArray\(new String\[0\]\)/.test(s) &&
                   /event\(rid, "end", ""\)/.test(s),
     'out-of-order replay missing'));
ck('onEnd 乱序保护：stopEngine 清空 liveOrder 与 outOfOrder',
   () => assert.ok(/liveOrder\.clear\(\)/.test(s) &&
                   /outOfOrder\.clear\(\)/.test(s),
     'liveOrder/outOfOrder not cleared on stop'));

// --- structural sanity ---
ck('Java 源码大括号平衡',
   () => assert.equal((s.match(/\{/g) || []).length, (s.match(/\}/g) || []).length));

// --- JS side must still honour the hide-UI contract ---
ck('JS 仍尊重 isEnginePresent=false',
   () => assert.ok(/isEnginePresent\(\) === false/.test(js),
     'JS no-engine guard removed'));
ck('JS 空音色列表有兜底，不会因 API19 空表报错',
   () => assert.ok(/function nativeVoices\(\)[\s\S]{0,400}return \[\]/.test(js),
     'nativeVoices() has no empty-list fallback'));

console.log('\n' + (failed.length ? 'FAILED: ' + failed.length + ' checks' : 'ALL PASSED') +
            '  [' + JAVA_REL + ']');
if (failed.length) process.exit(1);
