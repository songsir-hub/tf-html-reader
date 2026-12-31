/* verify_lang_full.js — 2026-12-19 安卓全语言菜单（离线内置十二语种）守卫
 * 运行：node tests/verify_lang_full.js
 * 断言：
 *  1) I18n.tagOf / langCode 支持任意 BCP-47 tag（ja-JP、de-DE…）
 *  2) tts_bridge.js 的 UI_DICT 内置 12 套词表（zh-CN/en/zh-TW/ja/ko/fr/de/es/pt/hi/ru/ar），每套 48 键、键集一致
 *  3) UI_LANG 归一化：ja-JP→ja、zh-HK→zh-TW、de-DE→de…非内置（th-TH）→ en
 *  4) 在线翻译机制已移除：无 getUiDict / UiLangPack 引用 / scheduleUiLangPrefetch / getUiDict 调用
 *  5) about.html 文案改为离线内置十二语种（不再含联网翻译提示），且仍可手动选三语
 *  6) 三语（zh-CN/en/zh-TW）资源 parity 仍完整
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = p => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const i18n = R('src/song/tools/tfreader/I18n.java');
const main = R('src/song/tools/tfreader/MainActivity.java');
const bridge = R('src/song/tools/tfreader/TtsBridge.java');
const js = R('assets/tts_bridge.js');
const about = R('assets/about.html');

const checks = [];
const push = (name, ok, detail) => checks.push([name, ok, detail || '']);

/* 1) I18n 归一 */
push('I18n.tagOf / langCode 保留',
  /public static String tagOf\(Locale l\)/.test(i18n) &&
  /public static String langCode\(Context ctx, String setting\)/.test(i18n) &&
  /zh-TW/.test(i18n));
push('I18n.langCode 空设置跟随系统（不再只认三语）',
  /if \(setting != null && setting\.length\(\) > 0\) return setting;[\s\S]{0,100}return tagOf\(Locale\.getDefault\(\)\)/.test(i18n));

/* 2) tts_bridge.js 12 套词表 */
const want = ['zh-CN', 'en', 'zh-TW', 'ja', 'ko', 'fr', 'de', 'es', 'pt', 'hi', 'ru', 'ar'];
const blocks = {};
let allOk = true, badDetail = '';
for (const lang of want) {
  const re = new RegExp("^  '" + lang.replace('zh-CN', 'zh\\-CN').replace('zh-TW', 'zh\\-TW') + "': \\{\\n([\\s\\S]*?)\\n  \\}", 'm');
  const m = js.match(re) || js.match(new RegExp("  '" + lang + "': \\{\\n([\\s\\S]*?)\\n  \\}", 'm'));
  if (!m) { allOk = false; badDetail += lang + ' missing; '; continue; }
  const keys = [...m[1].matchAll(/^\s*([A-Za-z][A-Za-z0-9_]*)\s*:/gm)].map(x => x[1]);
  if (keys.length !== 48) { allOk = false; badDetail += lang + ' keys=' + keys.length + '; '; }
  blocks[lang] = keys;
}
push('UI_DICT 内置 12 套词表且每套 48 键', allOk, badDetail);
{
  const ref = blocks['en'] || [];
  const sameKeys = want.every(l => JSON.stringify(blocks[l]) === JSON.stringify(ref));
  push('十二套词表键集一致', sameKeys && ref.length === 48, '');
}

/* 3) UI_LANG 归一函数 + 回退 */
push('JS 有 uiLangKey 归一函数且回退 en',
  /function uiLangKey\(raw\)/.test(js) &&
  /if \(UI_DICT\[raw\]\) return raw;/.test(js) &&
  /UI_LANG_BASE\[lang\] \|\| 'en'/.test(js) &&
  /var UI_TXT = UI_DICT\[UI_LANG\] \|\| UI_DICT\['en'\];/.test(js));

/* 4) 在线翻译机制已移除 */
push('getUiDict / scheduleUiLangPrefetch / UiLangPack 已移除',
  !/getUiDict/.test(js) && !/getUiDict/.test(bridge) &&
  !/scheduleUiLangPrefetch/.test(main) &&
  !/UiLangPack/.test(main) && !/UiLangPack/.test(bridge));

/* 5) about.html 文案 */
push('about.html 含十二语种离线说明（中英）',
  /十二种语言/.test(about) && /Twelve languages are built in/.test(about) &&
  !/首次启动建议联网一次/.test(about) &&
  !/go online once on first launch/.test(about));

/* 6) 三语资源 parity */
{
  const res = ['res/values/strings.xml', 'res/values-en/strings.xml', 'res/values-zh-rTW/strings.xml', 'res/values-zh-rCN/strings.xml'];
  const sets = res.map(p => new Set([...R(p).matchAll(/<string\s+name="([^"]+)"/g)].map(m => m[1])));
  const base = sets[0];
  const eq = sets.every(s => s.size === base.size && [...base].every(k => s.has(k)));
  push('三语资源 parity 仍完整', eq && base.size > 50, '');
}
/* 7) 语言对话框仍为三语手选 + 跟随系统 */
push('语言对话框仍含跟随系统 + 简/英/繁',
  /showLanguageDialog\(\)/.test(main) &&
  /final String\[\] codes = \{ "", "zh-CN", "en", "zh-TW" \};/.test(main));

let pass = 0;
for (const [n, ok, d] of checks) {
  if (ok) { console.log('PASS ', n); pass++; }
  else console.error('FAIL ', n, d || '');
}
console.log(`\n${pass}/${checks.length} passed`);
process.exit(pass === checks.length ? 0 : 1);
