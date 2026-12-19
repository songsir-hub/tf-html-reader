/* 2026-12-19 Song: 单语文章（某语种内容 > 85%）不显示「读中文/读英文/顺序朗读」会话行，
   且朗读条不折叠（否则整条只剩 ▴ 抓手）。双语文章照旧。
   用法：node tests/verify_single_lang_bar.js */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const src = fs.readFileSync(path.join(__dirname, '..', 'assets', 'tts_bridge.js'), 'utf8');

/* 结构性守卫：关键语句存在 */
assert.ok(/function dominantLang\(\)/.test(src), 'dominantLang() 未定义');
assert.ok(/SINGLE_LANG_RATIO\s*=\s*0\.85/.test(src), '单语阈值应为 0.85');
assert.ok(/if \(singleLang\) continue;/.test(src), '单语时未跳过语种会话行');
assert.ok(/S\.seq\.chunks\.length && !singleLang/.test(src), '单语时未跳过顺序朗读行');
assert.ok(/if \(on && dominantLang\(\)\) on = false;/.test(src), '单语时 setBarCollapsed 未禁用折叠');
assert.ok(/!barUserPinned && !dominantLang\(\)/.test(src), '单语时 begin() 未跳过折叠');

/* 行为：把 dominantLang 的判定逻辑按源码重跑 */
const SINGLE_LANG_RATIO = 0.85;
function dominantLang(chunks) {
  let total = 0, by = { 'zh-CN': 0, other: 0 };
  for (const ch of chunks) {
    const n = (ch.text || '').length;
    if (!n) continue;
    total += n;
    if ((ch.lang || 'zh-CN') === 'zh-CN') by['zh-CN'] += n; else by.other += n;
  }
  if (total < 24) return 'zh-CN';
  if (by['zh-CN'] / total >= SINGLE_LANG_RATIO) return 'zh-CN';
  if (by.other / total >= SINGLE_LANG_RATIO) return 'other';
  return '';
}
const zhOnly = dominantLang([{ text: '这是一段中文内容用于测试语种判定比例是否达到百分之八十五以上', lang: 'zh-CN' }]);
assert.strictEqual(zhOnly, 'zh-CN', '纯中文应判为单语 zh');
const enOnly = dominantLang([{ text: 'This is an English paragraph used to test the ratio threshold of 85 percent.', lang: 'en-US' }]);
assert.strictEqual(enOnly, 'other', '纯英文应判为单语 other');
const bilingual = dominantLang([
  { text: '这是一段中文内容用来测试双语场景下的比例', lang: 'zh-CN' },
  { text: 'This is an English paragraph to test bilingual ratio scenario.', lang: 'en-US' },
  { text: '再来一段中文内容接着测试', lang: 'zh-CN' }
]);
assert.strictEqual(bilingual, '', '双语应判为双语（不隐藏）');
assert.strictEqual(dominantLang([{ text: '短', lang: 'zh-CN' }]), 'zh-CN', '过短文本兜底为单语');
console.log('PASS  single-lang bar guard (ratio=0.85, hide sess rows, no collapse)');
