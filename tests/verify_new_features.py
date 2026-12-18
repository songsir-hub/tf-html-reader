# -*- coding: utf-8 -*-
"""Static regression guard for the 2026-12-18 four new features:
  1. Full-text search (in-page highlight + jump, injected JS)
  2. TXT smart chapter detection (heading anchors + TOC)
  3. Font family selection (injected CSS, zero APK size)
  4. Simplified/Traditional Chinese conversion (injected JS char map)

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
check("runSearch 注入 JS 高亮命中", "runSearch" in main and "data-tf-search" in main)
check("searchStep 上/下跳转", "searchStep" in main and "__tfSearchRoots" in main)
check("clearSearchHighlights 清高亮", "clearSearchHighlights" in main)
check("搜索字符串资源", "search_hint" in strs and "search_found" in strs and "search_none" in strs)

# 注入 JS 里绝不能引用 Java 变量 frIdx（之前踩过的坑：JS 作用域无此变量）
runsearch_block = main.split("private void runSearch", 1)[1].split("private void searchStep", 1)[0]
check("runSearch JS 不引用 Java 变量 frIdx", "frIdx" not in runsearch_block)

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

# ---- 4. 繁简转换（注入 JS 映射表）----
check("简繁转换 JS 注入", "applyScript" in main and "__tfApplyFr" in main)
check("简繁选择器 3 档", "showScriptDialog" in main and "script_auto" in strs and "script_simp" in strs)
check("简繁落库 KEY_FR", "KEY_FR" in main and "font_script" in main)
check("简繁映射表生成", "frMap" in main and "toSimp" in main and "toTrad" in main)
check("简繁只改文本节点不碰标签", "nodeType===3" in main)

# ---- 设置面板接入 ----
check("设置面板有字体行", "settings_fontfamily_label" in main and "settings_fontfamily_label" in strs)
check("设置面板有简繁行", "settings_script_label" in main and "settings_script_label" in strs)

# ---- 三语字符串齐备（简/英/繁）----
for lang in ["res/values/strings.xml", "res/values-en/strings.xml", "res/values-zh-rTW/strings.xml"]:
    p = os.path.join(ROOT, lang)
    content = read(p) if os.path.exists(p) else ""
    for key in ["btn_search", "search_hint", "search_found", "search_none",
                "font_default", "font_serif", "font_sans", "font_mono",
                "script_auto", "script_simp", "script_trad",
                "settings_fontfamily_label", "settings_script_label"]:
        check("%s 含 %s" % (os.path.basename(lang), key), ('name="%s"' % key) in content)

print()
if failures:
    print("FAIL: %d check(s) failed:" % len(failures))
    for f in failures:
        print("  -", f)
    sys.exit(1)
print("ALL PASS: four new features (search / TXT chapters / font / script) verified")
