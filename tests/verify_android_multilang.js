/* verify_android_multilang.js — 2026-12-31 安卓多语言/多音色 5 条短板守卫
 * 1) detectLocale 认阿拉伯/天城文(印地)等脚本（旧版落回 zh-CN）
 * 2) 原生资源默认英文 + values-zh-rCN 中文（非命中语言回退 English 不再是中文）
 * 3) setLanguage 返回码检查（LANG_NOT_SUPPORTED/MISSING_DATA 不再静默沿用上一语种）
 * 4) pickAutoVoice 空 locale 弱候选不再跨语种乱挑（印地语不挑晓晓）
 * 5) parseLocale 补齐 pt/hi/ar/th/he；about.html 非 zh 语言显示英文
 * 运行：node tests/verify_android_multilang.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const R = p => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');

const js = R('assets/tts_bridge.js');
const java = R('src/song/tools/tfreader/TtsBridge.java');
const about = R('assets/about.html');
const strsDefault = R('res/values/strings.xml');
const strsZhCn = R('res/values-zh-rCN/strings.xml');
const strsEn = R('res/values-en/strings.xml');

let pass = 0, fail = 0;
function ok(c, m) { if (c) { pass++; console.log('  PASS', m); } else { fail++; console.log('  FAIL', m); } }

/* extract detectLocale from tts_bridge.js (brace matching) */
function extract(src, name) {
  const i = src.indexOf('function ' + name + '(');
  if (i < 0) return '';
  let d = 0, st = false, j = i;
  for (; j < src.length; j++) {
    if (src[j] === '{') { d++; st = true; }
    else if (src[j] === '}') { d--; if (st && d === 0) { j++; break; } }
  }
  return src.slice(i, j);
}
const ctx = {};
vm.createContext(ctx);
vm.runInContext(extract(js, 'detectLocale') + ';this.detectLocale=detectLocale;', ctx);
const dl = ctx.detectLocale;

console.log('== detectLocale scripts ==');
const cases = [
  ['Hello world, this is English.', 'en-US'], ['我的公寓在中野。', 'zh-CN'],
  ['私のアパートは中野にあります。', 'ja-JP'], ['안녕하세요 반갑습니다', 'ko-KR'],
  ['Привет, как дела?', 'ru-RU'], ['Γειά σου', 'el-GR'],
  ['مرحبا كيف حالك', 'ar-SA'], ['नमस्ते आप कैसे हैं', 'hi-IN'],
  ['สวัสดีครับ', 'th-TH'], ['שלום עולם', 'he-IL'],
];
for (const [t, want] of cases) ok(dl(t) === want, JSON.stringify(t.slice(0, 12)) + ' => ' + want);

console.log('== native UI fallback English ==');
ok(/<string name="app_name">Boya Reader<\/string>/.test(strsDefault), 'res/values 默认已改英文（非命中语言回退 English）');
ok(/<string name="app_name">博雅阅读器<\/string>/.test(strsZhCn), 'res/values-zh-rCN 保留简体中文');
ok(/toast_lang_unsupported/.test(strsDefault) && /toast_lang_unsupported/.test(strsZhCn) && /toast_lang_unsupported/.test(strsEn),
  'toast_lang_unsupported 存在于各语言资源');

console.log('== setLanguage 返回码检查 ==');
ok(/int lr\s*=\s*tts\.setLanguage\(loc\)/.test(java) && />= TextToSpeech\.LANG_AVAILABLE/.test(java), 'setLanguage 返回值已判 LANG_AVAILABLE');
ok(/warnLangUnsupported\(loc\)/.test(java) && /R\.string\.toast_lang_unsupported/.test(java), '不支持时提示用户一次');

console.log('== pickAutoVoice 弱候选限制 ==');
ok(/voiceHintsLang\(v, want\)/.test(java) && /!anyExplicit && emptyAny != null/.test(java) && /"zh"\.equalsIgnoreCase\(want\) && emptyAny != null/.test(java),
  '空 locale 弱候选只在 无显式语种 或 目标为 zh 时放行');

console.log('== parseLocale 补齐 ==');
ok(/low\.startsWith\("pt"\)/.test(java) && /low\.startsWith\("hi"\)/.test(java) && /low\.startsWith\("ar"\)/.test(java),
  'parseLocale 静态回落表含 pt/hi/ar');

console.log('== about.html ==');
ok(/html\[lang\^="zh"\] \.en\{display:none!important;\}/.test(about) &&
   /html:not\(\[lang\^="zh"\]\) \.cn/.test(about), 'about.html 仅 zh 显示中文、其他语言显示英文');

console.log(`\n结果 ${pass}/${pass + fail} 通过，${fail} 失败`);
process.exit(fail ? 1 : 0);
