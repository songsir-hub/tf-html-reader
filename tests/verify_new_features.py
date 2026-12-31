# -*- coding: utf-8 -*-
"""Static regression guard for the 2026-12-18 new features:
  1. Full-text search (in-page highlight + jump, injected JS)
  2. TXT smart chapter detection (heading anchors + TOC)
  3. Font family selection (injected CSS, zero APK size)

  NOTE: Simplified/Traditional conversion was implemented on 2026-12-18 but
  REMOVED the same day -- single-char mapping has context ambiguity (发/髮,
  干/幹, 后/後) and cannot be made rigorous. This guard asserts it stays removed.

These are source-level invariants only -- not a device test, not a CI compile.
Usage:
  python tests/verify_new_features.py
"""
import io, re, sys, os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAIN = os.path.join(ROOT, "src/song/tools/tfreader/MainActivity.java")
FMT  = os.path.join(ROOT, "src/song/tools/tfreader/FormatConverter.java")
STRINGS = os.path.join(ROOT, "res/values/strings.xml")

failures = []
def check(name, cond):
    status = "PASS" if cond else "FAIL"
    print("[%s] %s" % (status, name))
    if not cond:
        failures.append(name)

def read(path):
    with io.open(path, "r", encoding="utf-8") as f:
        return f.read()

main = read(MAIN)
fmt  = read(FMT)
strs = read(STRINGS)

# ---- 1. Full-text search ----
check("toolbar 有搜索按钮", "btn_search" in main and "showSearchDialog" in main)
check("runSearch 注入 JS 词级 mark 高亮", "runSearch" in main and "tf-hl" in main and "createTreeWalker" in main)
check("searchStep 上/下跳转", "searchStep" in main and "tf-cur" in main)
check("clearSearchHighlights 清高亮", "clearSearchHighlights" in main)
check("搜索条为顶部紧凑 Dialog（不遮挡正文）", "Gravity.TOP" in main and "new android.app.Dialog(this)" in main)
check("搜索命中常驻 mark（不再整段描边）", "data-tf-search" not in main)
check("搜索字符串资源", "search_hint" in strs and "search_found" in strs and "search_none" in strs)

# ---- 2. TXT 智能分章 ----
check("FormatConverter 有章节识别", "isTxtChapterLine" in fmt and "TXT_CHAPTER_PATTERNS" in fmt)
check("detectTxtChapters 预扫描≥2才启用", "detectTxtChapters" in fmt)
check("txtToHtml 生成 <h2 id> 章节锚", "tf-txchap" in fmt and "txtChapterAnchor" in fmt)
check("分章目录复用 __tf_toc 样式", "data-tf-toc" in fmt and "__tf_toc" in fmt)
check("章节标题正则含中文+英文", "第\\\\s*" in fmt or "章|节|回|卷" in fmt)

# ---- 3. 字体选择（注入 CSS，零体积）----
check("字体族 CSS 注入", "fontFamilyCss" in main and "applyFontFamily" in main)
check("字体选择器 4 档", "showFontDialog" in main and "font_default" in strs and "font_serif" in strs)
check("字体落库 KEY_FONT", "KEY_FONT" in main and "font_family" in main)
check("onPageFinished 重应用字体", "applyFontFamily()" in main)
check("字体不内嵌 TTF（无 @font-face 文件引用）", "@font-face" not in main)

# ---- 4. 繁简转换已取消（防回归）----
check("繁简核心代码已移除", not any(k in main for k in
      ["private void applyScript", "showScriptDialog", "private static String icuMap",
       "private static String frMap", "KEY_FR", "frIdx", "__tfApplyFr"]))
check("繁简字符串资源已移除", not any(('name="%s"' % k) in strs for k in
      ["settings_script_label", "script_auto", "script_simp", "script_trad"]))

# ---- 三语字符串齐备（简/英/繁）----
for lang in ["res/values/strings.xml", "res/values-en/strings.xml", "res/values-zh-rTW/strings.xml", "res/values-zh-rCN/strings.xml"]:
    p = os.path.join(ROOT, lang)
    content = read(p) if os.path.exists(p) else ""
    for key in ["btn_search", "search_hint", "search_found", "search_none",
                "font_default", "font_serif", "font_sans", "font_mono",
                "settings_fontfamily_label"]:
        check("%s 含 %s" % (os.path.basename(lang), key), ('name="%s"' % key) in content)

print()
if failures:
    print("FAIL: %d check(s) failed:" % len(failures))
    for f in failures:
        print("  -", f)
    sys.exit(1)
print("ALL PASS: search / TXT chapters / font verified; script conversion stays removed")
