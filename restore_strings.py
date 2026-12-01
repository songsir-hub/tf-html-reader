#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Rebuild the three strings.xml files after the 2026-11-28 escaping accident.

Regenerates from i18n_migrate.STRINGS (the authoritative table), then re-applies
the keys added manually after migration and the required %% escaping.
"""
import io
import os
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, ROOT)
import i18n_migrate as m

PATHS = [
    os.path.join(ROOT, "res/values/strings.xml"),
    os.path.join(ROOT, "res/values-en/strings.xml"),
    os.path.join(ROOT, "res/values-zh-rTW/strings.xml"),
]

EXTRA = [
    ("btn_language", "语言", "Language", "語言"),
    ("lang_dialog_title", "界面语言", "App language", "介面語言"),
    ("lang_follow_system", "跟随系统", "Follow system", "跟隨系統"),
    ("lang_simplified", "简体中文", "Simplified Chinese", "簡體中文"),
    ("lang_english", "English", "English", "English"),
    ("lang_traditional", "繁體中文", "Traditional Chinese", "繁體中文"),
    ("web_damaged", "，或者文件已损坏。", ", or the file is damaged.", "，或者檔案已損毀。"),
    ("web_count_prefix", "共 ", "Total ", "共 "),
]


def main():
    for i, p in enumerate(PATHS):
        m.write_xml(p, i)
        text = io.open(p, encoding="utf-8").read()
        # aapt2 requires %% for literal percent signs.
        text = text.replace("%", "%%")
        old = '<string name="status_background">%s</string>' % (
            " · Background " if i == 1 else " · 背景 ")
        new = '<string name="status_background">%s</string>' % (
            "%% · Background " if i == 1 else "%% · 背景 ")
        if old not in text:
            raise SystemExit("status_background marker missing in " + p)
        text = text.replace(old, new)
        addition = "".join(
            '    <string name="%s">%s</string>\n' % (key, vals[i])
            for key, *vals in EXTRA
        )
        text = text.replace("</resources>", addition + "</resources>")
        io.open(p, "w", encoding="utf-8", newline="\n").write(text)
    print("restored 3 strings.xml files")


if __name__ == "__main__":
    main()
