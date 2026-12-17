# -*- coding: utf-8 -*-
"""Static regression guard for the 2026-11-16 TtsBridge.doSpeak() fix.

Usage:
  python tests/verify_tts_language_fix.py <TtsBridge.java>

Run it on a PRE-FIX copy to see it go RED (proves the guard has teeth), then on
the current source to see it go GREEN. Source-level invariant check only -- it
does NOT replace a real device test or a CI compile.
"""
import io
import os
import sys

# default path so the guard can run with no args (CI / local convenience)
path = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(os.path.abspath(__file__)), '..', 'src', 'song', 'tools', 'tfreader', 'TtsBridge.java')
s = io.open(path, 'r', encoding='utf-8').read()
A = []


def ck(label, ok):
    A.append((label, bool(ok)))


# --- sanity: still a real TtsBridge, not a gutted stub ---
ck('parseLocale 仍在', 'private static Locale parseLocale(' in s)
ck('speak 调用仍在', 'tts.speak(text' in s)
ck('appliedCfg 缓存仍在', 'appliedCfg = cfgKey;' in s)
ck('大括号平衡', s.count('{') == s.count('}'))

# --- the four invariants of the fix ---
ck('cfgKey 同时含语言与音色（旧版只有 V:xxx）',
   '"L:" + langKey + "|V:"' in s)
# 2026-11-30: the voice block is now guarded by !LEGACY for API 19. Match the
# inner condition so the guard does not break this older invariant.
# 2026-12-16 (1.6.8d 自动兜底): condition changed from
# `!LEGACY && override != null && ready` to `!LEGACY && ready`
# (auto voice path also enters the block now) — guard updated isomorphically.
ck('setLanguage 在音色块之前且无条件执行',
   s.find('tts.setLanguage(loc)') >= 0 and
   s.find('if (!LEGACY && ready)') >= 0 and
   s.find('tts.setLanguage(loc)') < s.find('if (!LEGACY && ready)'))
ck('音色按语言匹配，跨语言不套用',
   'vl.getLanguage().equalsIgnoreCase(loc.getLanguage())' in s)
ck('不再用 voiceSet 跳过语言设置', 'boolean voiceSet' not in s)

bad = [l for l, ok in A if not ok]
for l, ok in A:
    print(('PASS  ' if ok else 'FAIL  ') + l)
print('\n%d/%d passed' % (len(A) - len(bad), len(A)))
if bad:
    raise SystemExit('FAILED: ' + '; '.join(bad))
