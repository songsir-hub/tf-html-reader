/* verify_excerpts.js — 2026-12-26 安卓摘录功能守卫
 * 运行：node tests/verify_excerpts.js
 * 断言：
 *  1) 12 套 UI_DICT 均含 7 个摘录键且同键同序（总 48 键）
 *  2) 笔记面板含「＋摘录」按钮、批注弹层、摘录列表（按书存储键 rd_ex_*）
 *  3) 导出 Markdown 与 PC 端博雅阅读定稿格式一致：
 *     标题带书名、划重点/摘录分节、批注 0 缩进引用块
 *  4) 选区先取进变量再弹层（规避安卓 WebView 弹层打开后选区丢失）
 */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');

const js = fs.readFileSync(path.join(__dirname, '..', 'assets/tts_bridge.js'), 'utf8');
const checks = [];
const push = (name, ok, detail) => checks.push([name, !!ok, detail || '']);

const EX_KEYS = ['addEx', 'exList', 'exEmpty', 'exDlgTitle', 'exNoteHint', 'exSave', 'exCancel'];
const want = ['zh-CN', 'en', 'zh-TW', 'ja', 'ko', 'fr', 'de', 'es', 'pt', 'hi', 'ru', 'ar'];
const blocks = {};
let allOk = true, bad = '';
for (const lang of want) {
  const re = new RegExp("^  '" + lang.replace('zh-CN', 'zh\\-CN').replace('zh-TW', 'zh\\-TW') + "': \\{\\n([\\s\\S]*?)\\n  \\}", 'm');
  const m = js.match(re) || js.match(new RegExp("  '" + lang + "': \\{\\n([\\s\\S]*?)\\n  \\}", 'm'));
  if (!m) { allOk = false; bad += lang + ' missing; '; continue; }
  const keys = [...m[1].matchAll(/^\s*([A-Za-z][A-Za-z0-9_]*)\s*:/gm)].map(x => x[1]);
  if (keys.length !== 48) { allOk = false; bad += lang + ' keys=' + keys.length + '; '; }
  blocks[lang] = keys;
}
push('12 套词表各 48 键（含 7 个摘录键）', allOk, bad);
{
  const ref = blocks['en'] || [];
  const same = want.every(l => JSON.stringify(blocks[l]) === JSON.stringify(ref));
  const has = EX_KEYS.every(k => ref.includes(k));
  push('摘录 7 键十二套同键同序', same && has && ref.length === 48, '');
}

push('笔记面板有「＋摘录」按钮', /var bAddEx\s*=\s*el\('button',\s*'__tf_act',\s*UI_TXT\.addEx\)/.test(js) &&
  /tools\.appendChild\(bAddEx\)/.test(js));
push('摘录按书独立存储（rd_ex_*）', /loadJSON\('ex',\s*\[\]\)/.test(js) &&
  /saveJSON\('ex',\s*arr\)/.test(js) && /storeKey\(kind\)\s*\{\s*return 'rd_' \+ kind/.test(js));
push('摘录条含原文快照与批注引用', /item\.text \|\|/.test(js) &&
  /item\.note/.test(js) && /'> ' \+ item\.note/.test(js));
push('批注弹层存在且支持保存/取消', /dlg\.id = '__tf_exdlg'/.test(js) &&
  /ta\.placeholder = UI_TXT\.exNoteHint/.test(js) &&
  /sv\.addEventListener\('click'/.test(js) && /cn\.addEventListener\('click', dismiss\)/.test(js));
push('选区先取进变量再弹层（防弹层清选区）',
  /bAddEx\.addEventListener\('click', function \(\) \{\s*var sel = '';[\s\S]{0,1600}document\.body\.appendChild\(dlg\)/.test(js));
push('关闭笔记面板时同时移除批注弹层', /function closeNotes\(\)[\s\S]{0,240}__tf_exdlg/.test(js));

push('导出标题带书名且与 PC 定稿一致', /lines = \['# ' \+ title \+ ' · 重点与摘录', ''\]/.test(js) &&
  /var title = \(BOOK_KEY \|\| ''\)\.replace\(/.test(js));
push('导出分「划重点」「摘录」两节', /lines\.push\('## 划重点', ''\)/.test(js) &&
  /lines\.push\('## 摘录', ''\)/.test(js));
push('批注为 0 缩进引用块（贴 Obsidian，与 PC 一致）',
  /lines\.push\('> 批注：' \+ exs\[j\]\.note\)/.test(js) &&
  !/lines\.push\('   > 批注：/.test(js));
push('空批注不产引用行', /if \(exs\[j\]\.note\) lines\.push\('> 批注：'/.test(js));
push('导出仍走原生 exportText（Java 零改动）', /AndroidTts\.exportText\('boya_' \+ BOOK_KEY, text\)/.test(js));

const failed = checks.filter(c => !c[1]);
checks.forEach(c => console.log((c[1] ? 'PASS  ' : 'FAIL  ') + c[0] + (c[2] ? '  ' + c[2] : '')));
console.log((checks.length - failed.length) + '/' + checks.length + ' passed');
if (failed.length) process.exit(1);
