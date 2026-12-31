/* verify_i18n.js — v1.5.0 three-language parity guard.
 * Run: node tests/verify_i18n.js
 *
 * Checks that Simplified / English / Traditional resource sets stay in sync,
 * that the runtime language switch is wired on both sides, and that a sample
 * of old hard-coded UI literals no longer ships in the sources.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const RES = ['res/values/strings.xml', 'res/values-en/strings.xml',
  'res/values-zh-rTW/strings.xml', 'res/values-zh-rCN/strings.xml'];
const sets = [];
const texts = [];

for (const rel of RES) {
  const t = R(rel);
  texts.push(t);
  const names = [];
  const re = /<string\s+name="([^"]+)"\s*>([\s\S]*?)<\/string>/g;
  let m;
  while ((m = re.exec(t))) {
    names.push(m[1]);
    /* English uses "Chapter N" with no trailing suffix; that one value is
       intentionally empty in values-en. Every other resource must be non-empty. */
    if (m[1] !== 'fmt_epub_chapter_tail') {
      assert.ok(m[2].trim().length > 0, `${rel}: ${m[1]} is empty`);
    }
  }
  assert.ok(names.includes('app_name'), `${rel}: app_name missing`);
  sets.push(new Set(names));
}

const base = sets[0];
for (let i = 1; i < sets.length; i++) {
  for (const key of base) {
    assert.ok(sets[i].has(key), `${RES[i]} missing key: ${key}`);
  }
  for (const key of sets[i]) {
    assert.ok(base.has(key), `${RES[0]} missing key from ${RES[i]}: ${key}`);
  }
}
assert.ok(base.has('btn_pick_dir') && base.has('btn_language') &&
          base.has('btn_blackout') && base.has('status_no_dir') &&
          base.has('lang_dialog_title') && base.has('web_not_found') &&
          base.has('fmt_chapter_next'),
  'core UI keys must exist in all three languages');
assert.ok(/博雅閱讀器/.test(texts[2]), 'Traditional app_name must be 博雅閱讀器');
assert.ok(/Boya Reader/.test(texts[1]), 'English app_name must be Boya Reader');
assert.ok(/後台播放/.test(texts[2]),
  'Traditional background-playback label missing');

const js = R('assets/tts_bridge.js');
assert.ok(/var UI_DICT = \{/.test(js), 'JS UI dictionary missing');
for (const lang of ['zh-CN', 'en', 'zh-TW']) {
  assert.ok(new RegExp("'" + lang.replace('-', '\\-') + "': \\{").test(js),
    `JS UI dictionary missing ${lang}`);
}
for (const key of ['playZh', 'pause', 'resume', 'restart', 'stop', 'done',
  'blackout', 'blackoutOn', 'blackoutTitle', 'optAuto', 'labelSpeed']) {
  assert.ok(new RegExp('\\b' + key + ':').test(js), `JS UI key missing: ${key}`);
}
assert.ok(/AndroidTts\.getUiLanguage/.test(js),
  'JS must ask native layer for the UI language');

const java = R('src/song/tools/tfreader/MainActivity.java');
assert.ok(/KEY_LANG = "ui_lang"/.test(java), 'language preference key missing');
assert.ok(/attachBaseContext\(android\.content\.Context newBase\)/.test(java),
  'locale must be applied before resources are inflated');
assert.ok(/showLanguageDialog\(\)/.test(java) &&
          /putString\(KEY_LANG, codes\[which\]\)/.test(java) &&
          /recreate\(\)/.test(java),
  'manual language switch must persist and recreate the activity');
assert.ok(/I18n\.init\(this\)/.test(java), 'I18n must be initialized in onCreate');
assert.ok(/__TF_UI_LANG__/.test(java), 'About page lang placeholder must be replaced');

const bridge = R('src/song/tools/tfreader/TtsBridge.java');
assert.ok(/@JavascriptInterface\s+public String getUiLanguage\(\)/.test(bridge),
  'native bridge must expose UI language to JS');
assert.ok(/I18n\.langCode\(act, setting\)/.test(bridge),
  'native bridge must use the shared language resolver');

const i18n = R('src/song/tools/tfreader/I18n.java');
assert.ok(/localeFor\(String setting\)/.test(i18n) &&
          /langCode\(Context ctx, String setting\)/.test(i18n),
  'I18n resolver helpers missing');

const about = R('assets/about.html');
assert.ok(/<html lang="__TF_UI_LANG__">/.test(about),
  'about.html must use the runtime language placeholder');
assert.ok(/The full license text is/.test(about),
  'about.html license paragraph must have an English counterpart');

/* Sample of literals that used to be hard-coded; they must now live in resources. */
for (const lit of ['选目录', '未选择目录', '朗读', '后台播放', '字号已到最小 50%']) {
  assert.ok(!new RegExp('addButton\\(bar, "' + lit + '"').test(java),
    `hard-coded toolbar literal still present: ${lit}`);
  assert.ok(!new RegExp('Toast\\.makeText\\(this,\\s*"' + lit + '"').test(java),
    `hard-coded toast literal still present: ${lit}`);
}
assert.ok(!/'<option value="">自动 \/ Auto<\/option>'/.test(js),
  'JS voice dropdown still hard-codes its Auto label');

console.log(`PASS  i18n parity: ${base.size} resource keys x 3 languages; JS dictionary + switch wired`);
