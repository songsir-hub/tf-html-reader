#!/usr/bin/env node
/* 2026-12-25 守卫：MultiTTS neural 音色 getName() 返回空串时，
   getVoices() 必须用 locale 兜底生成 microsoft_<locale>Neural 名，
   pickVoice 必须能按该约定名匹配到 Voice 对象。
   模拟 TtsBridge.java 的核心过滤/匹配逻辑（用 JS 镜像），验证行为。 */
'use strict';

function simulateGetVoices(voices, multi, offlineOnly, isLocal) {
  const arr = [];
  for (const v of voices) {
    if (offlineOnly && !isLocal(v)) continue;
    let vnm = v.name;
    const vloc = v.locale;
    if (vnm === null || vnm === undefined || vnm.length === 0 || vnm === 'NOT_SET') {
      if (vnm === 'NOT_SET') continue;          /* 哨兵：任何引擎都跳过 */
      if (!multi) continue;                     /* 非 MultiTTS 空 name 保持过滤 */
      if (vloc === null || vloc === undefined) continue;
      vnm = 'microsoft_' + vloc + 'Neural';     /* MultiTTS 空 name 兜底 */
    }
    arr.push({ name: vnm, lang: vloc || '', voiceURI: vnm, localService: true });
  }
  return arr;
}

function simulatePickVoice(voices, override, loc, multi) {
  let pick = null, undeclared = null, multiPick = null;
  for (const v of voices) {
    if (v.name === 'NOT_SET') continue;
    const vn = v.name === null || v.name === undefined ? '' : v.name;
    const vl = v.locale;
    const localeEmpty = vl === null || vl === undefined || vl.length === 0;
    if (multi && vn.length === 0 && !localeEmpty) {
      const want = 'microsoft_' + vl + 'Neural';
      if (want === override || vl.toLowerCase() === loc.toLowerCase()) multiPick = v;
    }
    if (override !== vn) continue;
    if (localeEmpty) undeclared = v;
    else if (vl.toLowerCase() === loc.toLowerCase()) pick = v;
    break;
  }
  if (pick) return { chosen: 'pick', voice: pick };
  if (multiPick) return { chosen: 'multiPick', voice: multiPick };
  if (undeclared) return { chosen: 'undeclared', voice: undeclared };
  return { chosen: null, voice: null };
}

let pass = 0, fail = 0;
function assert(cond, msg) { if (cond) { pass++; console.log('  ✓ ' + msg); } else { fail++; console.log('  ✗ FAIL: ' + msg); } }

console.log('== MultiTTS 空 name 音色守卫 ==');

// 场景 1：MultiTTS neural 音色（name 空，locale 有）
const multiVoices = [
  { name: '', locale: 'zh-CN', tagSet: ['Yunxi'] },
  { name: '', locale: 'en-US', tagSet: ['Aria'] },
];

// getVoices 应生成 microsoft_zh-CNNeural / microsoft_en-USNeural
const gv = simulateGetVoices(multiVoices, true, false, () => true);
assert(gv.length === 2, 'MultiTTS 2 个 neural 音色都进列表（旧逻辑被过滤掉）');
assert(gv[0].name === 'microsoft_zh-CNNeural', '中文音色名 = microsoft_zh-CNNeural');
assert(gv[1].name === 'microsoft_en-USNeural', '英文音色名 = microsoft_en-USNeural');

// pickVoice 按约定名匹配
const r1 = simulatePickVoice(multiVoices, 'microsoft_en-USNeural', 'en-US', true);
assert(r1.chosen === 'multiPick' && r1.voice.locale === 'en-US', 'pickVoice 按 microsoft_en-USNeural 匹配到 Aria');

// 非 MultiTTS 空 name 仍被过滤（不误伤）
const gv2 = simulateGetVoices([{ name: '', locale: 'zh-CN' }], false, false, () => true);
assert(gv2.length === 0, '非 MultiTTS 空 name 仍被过滤（保持原行为）');

// NOT_SET 哨兵仍被过滤（MultiTTS + 非 MultiTTS 两种场景）
const gv3a = simulateGetVoices([{ name: 'NOT_SET', locale: 'zh-CN' }], true, false, () => true);
const gv3b = simulateGetVoices([{ name: 'NOT_SET', locale: 'zh-CN' }], false, false, () => true);
assert(gv3a.length === 0 && gv3b.length === 0, 'NOT_SET 哨兵在 MultiTTS/非MultiTTS 下均被过滤');

// 混合场景：MultiTTS 下既有 neural 音色又有 NOT_SET
const gv4 = simulateGetVoices([
  { name: '', locale: 'zh-CN' },
  { name: 'NOT_SET', locale: 'zh-CN' },
  { name: '', locale: 'en-US' },
], true, false, () => true);
assert(gv4.length === 2, 'MultiTTS 混合场景：2 个 neural 进列表、NOT_SET 被过滤');

console.log(`\n结果：${pass} 通过，${fail} 失败`);
process.exit(fail ? 1 : 0);
