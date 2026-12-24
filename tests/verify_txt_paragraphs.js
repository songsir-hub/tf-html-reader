/* 守卫：安卓 TXT 按行分段 + 段首序号跳过（2026-12-24）
 * 1) FormatConverter.txtToHtml 非 md 分支每行输出一个 <p>（与 EPUB/DOCX 对齐）
 * 2) tts_bridge.js makeUtt 对送入朗读的文本调 stripLeadingNumber，高亮偏移不动
 * 判据从真实源码抽取，非重写副本。 */
const fs = require('fs');
const vm = require('vm');
const path = require('path');
const js = fs.readFileSync(path.join(__dirname, '../assets/tts_bridge.js'), 'utf8');
const java = fs.readFileSync(path.join(__dirname, '../src/song/tools/tfreader/FormatConverter.java'), 'utf8');

let pass = 0, fail = 0;
function ok(cond, msg) { if (cond) { pass++; console.log('  PASS', msg); } else { fail++; console.log('  FAIL', msg); } }

console.log('== FormatConverter.java · TXT 按行分段 ==');
ok(/if \(md\) \{[\s\S]*?\} else \{[\s\S]*?body\.append\("<p>"\)\.append\(escapeHtml\(t\)\)\.append\("<\/p>"\)/.test(java),
  '非 md 分支每行输出独立 <p>');
ok(!/para\.append\(md \? inlineMd\(escapeHtml\(t\)\) : escapeHtml\(t\)\)/.test(java),
  '旧「TXT 拼同一段」写法已移除');

console.log('== tts_bridge.js · 段首序号跳过 ==');
const i = js.indexOf('function stripLeadingNumber(');
const j = js.indexOf('\n  function makeUtt', i);
ok(i >= 0 && j > i, 'stripLeadingNumber 存在');
const ctx = {};
vm.createContext(ctx);
vm.runInContext(js.slice(i, j) + '\nthis.strip=stripLeadingNumber;', ctx);
const f = ctx.strip;
ok(f('001天地玄黄，宇宙洪荒。') === '天地玄黄，宇宙洪荒。', '001+汉字 → 跳');
ok(f('002日月盈昃，辰宿列张。') === '日月盈昃，辰宿列张。', '002+汉字 → 跳');
ok(f('003寒来暑往，秋收冬藏。') === '寒来暑往，秋收冬藏。', '003+汉字 → 跳');
ok(f('001. 缘起') === '缘起', '数字+点号 → 跳');
ok(f('002 改动清单') === '改动清单', '补零数字+空格 → 跳');
ok(f('2026 年 12 月') === '2026 年 12 月', '年份 → 保留');
ok(f('一、缘起') === '一、缘起', '中文序号 → 保留');
ok(/new Utterance\(stripLeadingNumber\(s\.chunks\[idx\]\.text\)\)/.test(js),
  'makeUtt 对朗读文本调用 stripLeadingNumber，chunk 原文/偏移不动');

console.log('\n结果 ' + pass + '/' + (pass + fail) + ' 通过，' + fail + ' 失败');
process.exit(fail ? 1 : 0);
