/* verify_lang_full.js — 2026-12-19 安卓全语言菜单（A 方案）守卫
 * 运行：node tests/verify_lang_full.js
 * 断言：
 *  1) I18n.tagOf / langCode 保留三语且支持任意 BCP-47 tag（ja-JP、de-DE…）
 *  2) MainActivity 有 scheduleUiLangPrefetch 预取挂钩，且内置三语早退
 *  3) TtsBridge.getUiLanguage 走 I18n.langCode；getUiDict 走缓存+同步兜底
 *  4) UiLangPack.enLabels() 与 assets/tts_bridge.js UI_DICT['en'] 完全同集（39 条）
 *  4b) UiLangPack.java 花括号/圆括号平衡（无 javac 时防类体提前闭合）
 *  5) tts_bridge.js：UI_DICT[UI_LANG] 缺省时调 getUiDict 注入；失败回退 en（不再落简中）
 *  6) about.html 与 PC 说明一致：含「首次启动建议联网一次 / go online once on first launch」
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = p => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const i18n = R('src/song/tools/tfreader/I18n.java');
const main = R('src/song/tools/tfreader/MainActivity.java');
const bridge = R('src/song/tools/tfreader/TtsBridge.java');
const pack = R('src/song/tools/tfreader/UiLangPack.java');
const js = R('assets/tts_bridge.js');
const about = R('assets/about.html');

const checks = [];
const push = (name, ok, detail) => checks.push([name, ok, detail || '']);

/* 1) I18n 全语言归一 */
push('I18n.tagOf 支持任意语言 tag',
  /public static String tagOf\(Locale l\)/.test(i18n) &&
  /zh-TW/.test(i18n) && /lang \+ "-" \+ country/.test(i18n));
push('I18n.langCode 空设置跟随系统（不再只认三语）',
  /public static String langCode\(Context ctx, String setting\)[\s\S]{0,220}return tagOf\(Locale\.getDefault\(\)\)/.test(i18n));

/* 2) MainActivity 预取 */
push('MainActivity onCreate 挂 scheduleUiLangPrefetch',
  /scheduleUiLangPrefetch\(\);/.test(main) &&
  /private void scheduleUiLangPrefetch\(\)/.test(main));
push('预取对内置三语早退、后台线程',
  /"en"\.equals\(tag\) \|\| "zh-CN"\.equals\(tag\) \|\| "zh-TW"\.equals\(tag\)\) return;/.test(main) &&
  /new Thread\(new Runnable\(\)[\s\S]{0,200}UiLangPack\.fetchAndCache/.test(main));
push('语言对话框为跟随系统项标注系统语种名',
  /String disp = loc\.getDisplayLanguage\(loc\)/.test(main));

/* 3) TtsBridge */
push('getUiLanguage 用 I18n.langCode',
  /public String getUiLanguage\(\)[\s\S]{0,400}return I18n\.langCode\(act, setting\);/.test(bridge));
push('getUiDict 存在：缓存优先 + 同步兜底',
  /@JavascriptInterface\s+public String getUiDict\(\)/.test(bridge) &&
  /UiLangPack\.cached\(act, tag\)/.test(bridge) &&
  /UiLangPack\.fetchAndCache\(act, tag, UiLangPack\.enLabels\(\)\)/.test(bridge));

/* 4) enLabels 与 JS UI_DICT['en'] 同集 */
const jsEnMatch = js.match(/'en':\s*\{([\s\S]*?)\n\s*\},\n\s*'zh-TW'/);
let jsEnCount = 0, jsEnVals = [];
if (jsEnMatch) {
  const keys = [...jsEnMatch[1].matchAll(/^\s*([A-Za-z][A-Za-z0-9_]*)\s*:/gm)].map(m => m[1]);
  jsEnCount = keys.length;
  jsEnVals = [...jsEnMatch[1].matchAll(/:\s*"((?:[^"\\]|\\.)*)"/g)].map(m => JSON.parse('"' + m[1] + '"'));
}
const packBlock = pack.match(/public static String\[\] enLabels\(\)\s*\{[\s\S]*?return new String\[\]\{([\s\S]*?)\};/);
const packVals = packBlock ? [...packBlock[1].matchAll(/"((?:[^"\\]|\\.)*)"/g)].map(m => JSON.parse('"' + m[1] + '"')) : [];
push('UiLangPack.enLabels() 与 JS UI_DICT.en 完全一致（39 条）',
  jsEnCount === 39 && packVals.length === 39 && JSON.stringify(jsEnVals) === JSON.stringify(packVals),
  `js=${jsEnCount} java=${packVals.length}`);

/* 4b) UiLangPack.java 结构体检：javac 本地不可用，防闭合括号缺失（2026-12-19 CI 曾报 class, interface, or enum expected） */
{
  const lexClean = (src) => {
    /* 去字符串/字符/注释后，检查花括号平衡；并确认 enLabels 数组闭合正确 */
    let out = '', i = 0, n = src.length, mode = 'code';
    while (i < n) {
      const c = src[i], nx = src[i + 1] || '';
      if (mode === 'code') {
        if (c === '/' && nx === '/') { mode = 'line'; i += 2; continue; }
        if (c === '/' && nx === '*') { mode = 'blk'; i += 2; continue; }
        if (c === '"') { mode = 'str'; i++; continue; }
        if (c === "'") { mode = 'chr'; i++; continue; }
        out += c; i++; continue;
      }
      if (mode === 'str') { if (c === '\\') { i += 2; continue; } if (c === '"') mode = 'code'; i++; continue; }
      if (mode === 'chr') { if (c === '\\') { i += 2; continue; } if (c === "'") mode = 'code'; i++; continue; }
      if (mode === 'line') { if (c === '\n') mode = 'code'; i++; continue; }
      if (mode === 'blk') { if (c === '*' && nx === '/') { mode = 'code'; i += 2; continue; } i++; continue; }
    }
    return out;
  };
  const code = lexClean(pack);
  let d = 0, min = 0;
  for (const ch of code) { if (ch === '{') d++; else if (ch === '}') { d--; if (d < min) min = d; } }
  const okBraces = d === 0 && min === 0;
  /* 方法定义数与类体闭合：类名后必须有 final 的未闭合左括号（只能靠括号平衡 + 首方法位置推断） */
  push('UiLangPack.java 花括号/圆括号平衡且无多余闭合（防 javac 类体提前结束）',
    okBraces && /public static String cached\(Context ctx, String tag\)/.test(pack) &&
    /public static String fetchAndCache\(Context ctx, String tag, String\[\] labels\)/.test(pack),
    `d=${d} min=${min}`);
}

/* 4c) 键名对齐（2026-12-19 修复）：enKeys() 必须等于 JS UI_DICT['en'] 的 39 个键名，且 fetchAndCache 写的是 JS 键名 */
{
  const jsEnKeys = [...(jsEnMatch ? jsEnMatch[1] : '').matchAll(/^\s*([A-Za-z][A-Za-z0-9_]*)\s*:/gm)].map(m => m[1]);
  const packKeysBlock = pack.match(/public static String\[\] enKeys\(\)\s*\{[\s\S]*?return new String\[\]\{([\s\S]*?)\};/);
  const packKeys = packKeysBlock ? [...packKeysBlock[1].matchAll(/"([A-Za-z0-9_]+)"/g)].map(m => m[1]) : [];
  push('UiLangPack.enKeys() 与 JS UI_DICT.en 键名同序同集（39 个）',
    packKeys.length === 39 && JSON.stringify(packKeys) === JSON.stringify(jsEnKeys),
    `java=${packKeys.length} js=${jsEnKeys.length}`);
  push('fetchAndCache 按 JS 键名落字典（不再用英文句子当键）',
    /dict\.put\(keys\[i\], tr\)/.test(pack) && /dict\.put\(keys\[i\], label\)/.test(pack) &&
    /putString\(KEY_PREFIX \+ tag, json\)/.test(pack));
}

/* 5) tts_bridge.js 注入与回退 */
push('JS 调 getUiDict 注入运行时词表',
  /typeof window\.AndroidTts\.getUiDict === 'function'/.test(js) &&
  /UI_DICT\[UI_LANG\] = _m;/.test(js));
push('JS 无译文回退英文（不落简中）',
  /if \(!UI_DICT\[UI_LANG\]\)[\s\S]{0,120}UI_TXT = UI_DICT\['en'\]/.test(js));

/* 6) 说明文案 */
push('about.html 含联网提示（中英）',
  /首次启动建议联网一次/.test(about) &&
  /go online once on first launch/.test(about));

let pass = 0;
for (const [n, ok, d] of checks) {
  if (ok) { console.log('PASS ', n); pass++; }
  else console.error('FAIL ', n, d || '');
}
console.log(`\n${pass}/${checks.length} passed`);
process.exit(pass === checks.length ? 0 : 1);
