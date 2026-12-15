# -*- coding: utf-8 -*-
"""Static regression guard for the 2026-12-10 fix:
"联网的英文音色不可选，英文念成中文腔" (Android).

Background
----------
2026-11-16 fixed "English paragraphs spoken by a Chinese voice" by requiring a
voice's locale to MATCH the sentence language, otherwise it was skipped:

    if (vl != null && !vl.getLanguage().isEmpty() &&
            !vl.getLanguage().equalsIgnoreCase(loc.getLanguage())) continue;

That rule assumed the upstream reports locale honestly. TTS Server relaying
Microsoft neural voices often reports an English voice as zh-CN or an empty
locale, so the English voice was filtered out on English sentences, the engine
fell back to its Chinese default, and English came out in a Chinese accent --
the very symptom the 2026-11-16 fix was meant to remove.

The fix replaces a single veto with a graded fallback:
  (1) locale explicitly matches                -> use it
  (2) locale empty / undeclared                -> honour the user's explicit pick
  (3) locale explicitly a DIFFERENT language   -> do NOT apply (keep 11-16's win)

Usage:
  python tests/verify_voice_lang_fallback.py <TtsBridge.java> <tts_bridge.js>

Run it on a PRE-FIX copy to confirm it goes RED, then on current source.
Source-level invariants only -- not a device test, not a CI compile.
"""
import io
import sys

A = []


def ck(label, ok):
    A.append((label, bool(ok)))


if len(sys.argv) < 3:
    raise SystemExit('usage: verify_voice_lang_fallback.py <TtsBridge.java> <tts_bridge.js>')

java = io.open(sys.argv[1], 'r', encoding='utf-8').read()
js = io.open(sys.argv[2], 'r', encoding='utf-8').read()

# ---------- TtsBridge.java ----------
ck('TtsBridge: 大括号平衡', java.count('{') == java.count('}'))
ck('TtsBridge: 仍是真实文件（parseLocale 在）', 'private static Locale parseLocale(' in java)
ck('TtsBridge: 分级降级注释已写入', '分级降级' in java)

# The exact veto line must be gone -- it is the root cause.
ck('TtsBridge: 旧的一票否决已删除',
   '!vl.getLanguage().equalsIgnoreCase(loc.getLanguage())) continue' not in java)

# The graded branches must exist.
ck('TtsBridge: 有 locale 明确一致的直选分支',
   'else if (vl.getLanguage().equalsIgnoreCase(loc.getLanguage()))' in java)
ck('TtsBridge: 有 locale 为空时认用户选择的分支',
   'boolean localeEmpty' in java and 'undeclared = v;' in java)
ck('TtsBridge: 明确不一致时不套用（两个变量都不设）',
   'locale 明确是别的语言：两个变量都不设' in java or '等于否决' in java)

# setLanguage must still happen unconditionally BEFORE the voice block:
# it is what makes the "engine picks by itself" fallback work at all.
ck('TtsBridge: setLanguage 仍在音色块之前',
   java.find('tts.setLanguage(loc)') >= 0
   and java.find('tts.setLanguage(loc)') < java.find('if (!LEGACY && ready)'))
ck('TtsBridge: cfgKey 仍含语言+音色（缓存不被绕过）',
   '"L:" + langKey + "|V:"' in java)
ck('TtsBridge: LEGACY 守卫仍在（API19 不调 getVoices）',
   'if (!LEGACY && ready)' in java)

# ---------- tts_bridge.js ----------
ck('JS: 语法块完整（populateVoiceSel 存在）',
   'function populateVoiceSel(voices)' in js)
ck('JS: 英文名特征表已定义', 'EN_NAME_HINT' in js)
ck('JS: 空 locale 不再默认塞进中文组',
   'else if (!vl) {' in js)
ck('JS: 中文组只收确定的中文（zh 开头）',
   "if (vl.indexOf('zh') === 0) zh.push(nm);" in js)
ck('JS: 仍保留三组分组渲染',
   'groupZh' in js and 'English en' in js and 'groupOther' in js)

# The old unconditional "else other" for empty locale must be replaced by the
# new branch, otherwise English voices with empty lang still vanish from the
# English group.
ck('JS: 旧「空 locale 一律进其他组」已改造',
   js.count('else if (!vl) {') >= 1)

bad = [l for l, ok in A if not ok]
for l, ok in A:
    print(('PASS  ' if ok else 'FAIL  ') + l)
print('\n%d/%d passed' % (len(A) - len(bad), len(A)))
if bad:
    raise SystemExit('FAILED: ' + '; '.join(bad))
