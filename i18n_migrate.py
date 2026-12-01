#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""v1.5.0 one-off i18n migration.

Generates three strings.xml files, I18n.java, the JS UI dictionary, and replaces
hard-coded UI literals in the shipped Java/JS sources. Run from anywhere:
    python3 D:/tools/tf-html-reader/i18n_migrate.py

Backups (*.bak-20261128-i18n) were taken before this script ran.
"""
import io
import json
import os
import re

ROOT = os.path.dirname(os.path.abspath(__file__))

# key -> (Simplified Chinese, English, Traditional Chinese)
STRINGS = {
    "theme_original": ("原样（书籍配色）", "Original (book colors)", "原樣（書籍配色）"),
    "theme_beige": ("米黄 · 羊皮纸", "Beige · Parchment", "米黃 · 羊皮紙"),
    "theme_green": ("豆绿 · 护眼绿", "Soft green · Eye care", "豆綠 · 護眼綠"),
    "theme_bluegray": ("淡蓝灰", "Pale blue-gray", "淡藍灰"),
    "theme_gray": ("浅灰 · 中性", "Light gray · Neutral", "淺灰 · 中性"),
    "theme_dark": ("深灰 · 夜读", "Dark gray · Night reading", "深灰 · 夜讀"),
    "theme_short_original": ("原样", "Original", "原樣"),
    "theme_short_beige": ("米黄", "Beige", "米黃"),
    "theme_short_green": ("豆绿", "Green", "豆綠"),
    "theme_short_bluegray": ("蓝灰", "Blue-gray", "藍灰"),
    "theme_short_gray": ("浅灰", "Light gray", "淺灰"),
    "theme_short_dark": ("深灰", "Dark gray", "深灰"),
    "status_no_dir": ("未选择目录", "No folder selected", "未選擇目錄"),
    "status_no_dir_hint": ("未选择目录 · 点「选目录」", "No folder selected · tap Choose folder", "未選擇目錄 · 點「選目錄」"),
    "status_need_subfolder": ("需进入具体文件夹", "Open a specific folder", "需進入具體資料夾"),
    "status_loading_books": ("正在读取 Books…", "Reading Books…", "正在讀取 Books…"),
    "status_scanning": ("正在扫描目录…", "Scanning folder…", "正在掃描目錄…"),
    "err_unreadable": ("无法读取该文件（仅支持 HTML／TXT／DOCX／EPUB，且不超过 64MB）", "Cannot read this file (HTML/TXT/DOCX/EPUB only, max 64 MB)", "無法讀取該檔案（僅支援 HTML／TXT／DOCX／EPUB，且不超過 64MB）"),
    "err_no_books": ("未找到存储卡根目录的 Books 文件夹，请创建后重启", "Books folder not found at the storage root; create it and restart", "找不到儲存根目錄的 Books 資料夾，請建立後重新啟動"),
    "err_server_start": ("本地服务启动失败：", "Local server failed to start: ", "本機服務啟動失敗："),
    "status_open_mode": ("打开方式 · ", "Open with · ", "開啟方式 · "),
    "btn_pick_dir": ("选目录", "Choose folder", "選目錄"),
    "btn_catalog": ("目录", "Contents", "目錄"),
    "btn_read": ("朗读", "Read aloud", "朗讀"),
    "btn_stop": ("停止", "Stop", "停止"),
    "btn_background": ("背景", "Background", "背景"),
    "btn_about": ("关于", "About", "關於"),
    "btn_blackout": ("后台播放", "Background playback", "後台播放"),
    "btn_blackout_on": ("后台播放 ✓", "Background playback ✓", "後台播放 ✓"),
    "toast_single_mode": ("当前为「打开方式」单文件模式，退出后重开可回书库", "Single-file Open-with mode; exit and reopen to return to the library", "目前為「開啟方式」單檔案模式，退出後重新開啟可回首頁"),
    "toast_legacy_books": ("老机版自动读取存储卡根目录的 Books 文件夹", "Legacy build reads the Books folder at the storage root automatically", "舊機版會自動讀取儲存根目錄的 Books 資料夾"),
    "toast_page_missing": ("页面没找到，已返回书库目录", "Page not found; returned to the library", "找不到頁面，已返回書庫目錄"),
    "toast_self_player": ("本页自带播放与调速控件，无需 App 朗读", "This page has its own playback and speed controls; App reading is not needed", "本頁已有播放與速度控制，無需 App 朗讀"),
    "tts_state_stopped": ("双击正文朗读 · 朗读已停止", "Double-tap text to read · Reading stopped", "點兩下內文朗讀 · 朗讀已停止"),
    "toast_no_tts": ("本机未安装语音引擎（TTS），朗读功能已自动隐藏", "No speech engine (TTS) installed; reading controls are hidden", "本機未安裝語音引擎（TTS），朗讀功能已自動隱藏"),
    "status_prefix": ("博雅阅读 · ", "Boya Reader · ", "博雅閱讀 · "),
    "status_progress": (" · 进度 ", " · Progress ", " · 進度 "),
    "status_zoom": (" · 字号 ", " · Text size ", " · 字級 "),
    "status_background": (" · 背景 ", " · Background ", " · 背景 "),
    "toast_zoom_min": ("字号已到最小 50%", "Text size is already at the 50% minimum", "字級已達最小 50%"),
    "toast_zoom_max": ("字号已到最大 400%", "Text size is already at the 400% maximum", "字級已達最大 400%"),
    "dlg_reading_bg": ("阅读背景", "Reading background", "閱讀背景"),
    "dlg_cancel": ("取消", "Cancel", "取消"),
    "dlg_pick_folder": ("选择读物文件夹", "Choose the books folder", "選擇讀物資料夾"),
    "dlg_close": ("关闭", "Close", "關閉"),
    "dlg_choose_page": ("选择页面（共 ", "Choose a page (", "選擇頁面（共 "),
    "dlg_pages_tail": (" 个）", " pages)", " 頁）"),
    "dlg_pdf_title": ("PDF 转换建议", "PDF conversion suggestions", "PDF 轉換建議"),
    "dlg_got_it": ("知道了", "Got it", "知道了"),
    "hint_filter": ("输入文件名关键词筛选", "Filter by file name", "輸入檔名關鍵字篩選"),
    "toast_picker_fail": ("无法打开系统文件选择器：", "Cannot open the system file picker: ", "無法開啟系統檔案選擇器："),
    "toast_grant_warn": ("目录授权未能持久化，下次启动可能需要重新选择", "Folder permission was not persisted; you may need to choose it again", "資料夾授權未能保存，下次啟動可能需重新選擇"),
    "toast_books_empty": ("Books 目录没有读取到文件，请放入读物后重启", "No files found in Books; add books and restart", "Books 資料夾沒有讀到檔案，請放入讀物後重新啟動"),
    "toast_dir_empty": ("该目录没有读取到文件，请改选 TF 卡内的子文件夹", "No files here; choose a subfolder on the TF card", "此資料夾沒有讀到檔案，請改選 TF 卡內的子資料夾"),
    "toast_pdf_only": ("该目录只有 PDF，点「目录」看转换建议", "Only PDFs here; tap Contents for conversion tips", "此資料夾只有 PDF，點「目錄」看轉換建議"),
    "toast_pdf_found": ("发现 ", "Found ", "發現 "),
    "toast_pdf_tail": (" 个 PDF，本阅读器暂不支持 · 点这里看转换建议 →", " PDF files; not supported here · tap for conversion tips →", " 個 PDF，本閱讀器暫不支援 · 點這裡看轉換建議 →"),
    "toast_back_to_last": ("已回到上次阅读", "Resumed your last book", "已回到上次閱讀"),
    "toast_last_gone": ("上次阅读的文件已不在当前目录", "The last book is no longer in this folder", "上次閱讀的檔案已不在目前資料夾"),
    "toast_no_readable": ("未找到可读文件（HTML / TXT / DOCX / EPUB）", "No readable files found (HTML / TXT / DOCX / EPUB)", "找不到可讀取檔案（HTML / TXT / DOCX / EPUB）"),
    "status_library": ("书库 ", "Library ", "書庫 "),
    "status_files": ("文件 ", "Files ", "檔案 "),
    "status_pdfs": (" · PDF ", " · PDF ", " · PDF "),
    "toast_about_fail": ("无法打开链接", "Cannot open the link", "無法開啟連結"),
    "about_read_fail": ("读取失败", "Read failed", "讀取失敗"),
    "about_version": ("<p>版本 Version：", "<p>Version：", "<p>版本 Version："),
    "about_package": ("<p>包名 Package：", "<p>Package：", "<p>包名 Package："),
    "about_signature": ("<p>签名证书 SHA-256 · Signing certificate：<br/>", "<p>Signing certificate SHA-256：<br/>", "<p>簽章憑證 SHA-256 · Signing certificate：<br/>"),
    "toast_blackout_on": ("已进入后台播放 · 屏幕可变黑，声音继续；点屏幕唤醒", "Background playback on · the screen may turn off; tap to wake", "已進入後台播放 · 螢幕可變黑，聲音繼續；點螢幕喚醒"),
    "tts_no_lang_pack": ("语音引擎未安装中/英文语音包，朗读可能无声", "The speech engine has no Chinese/English voice pack; reading may be silent", "語音引擎未安裝中／英文語音包，朗讀可能無聲"),
    "tts_init_fail": ("语音引擎初始化失败，朗读功能已隐藏：", "Speech engine initialization failed; reading controls hidden: ", "語音引擎初始化失敗，朗讀功能已隱藏："),
    "web_unreadable": ("无法读取这个文件。它可能不是标准的 ", "Cannot read this file. It may not be a valid ", "無法讀取這個檔案。它可能不是標準的 "),
    "web_old_doc": ("若是旧版 .doc 格式，请用 Word/WPS 另存为 .docx。", "If this is a legacy .doc file, save it as .docx with Word/WPS.", "若是舊版 .doc 格式，請用 Word/WPS 另存為 .docx。"),
    "web_not_found": ("没找到这个页面", "Page not found", "找不到這個頁面"),
    "web_request_path": ("请求路径：", "Requested path: ", "請求路徑："),
    "web_not_found_tip": ("常见原因：TF 卡刚换过、文件被移动或改名，或目录授权指向了别的文件夹。", "Common causes: the TF card was replaced, the file moved or was renamed, or folder permission points elsewhere.", "常見原因：TF 卡剛換過、檔案被移動或改名，或資料夾授權指向其他資料夾。"),
    "web_back_library": ("返回书库目录", "Back to library", "返回書庫目錄"),
    "web_pick_again": ("也可以点顶部「选目录」重新指定文件夹。", "You can also tap Choose folder above to pick another folder.", "也可點頂部「選目錄」重新指定資料夾。"),
    "web_tf_dir": ("TF 卡目录", "TF card contents", "TF 卡目錄"),
    "web_no_files": ("未找到可读文件。请点顶部「选目录」重新选择 TF 卡文件夹。", "No readable files. Tap Choose folder above to pick a TF card folder.", "找不到可讀取檔案。請點頂部「選目錄」重新選擇 TF 卡資料夾。"),
    "web_pages": (" 个页面", " pages", " 個頁面"),
    "fmt_untitled": ("未命名", "Untitled", "未命名"),
    "fmt_docx_meta": ("Word 文档 · ", "Word document · ", "Word 文件 · "),
    "fmt_chapter_prev": ("‹ 上一章", "‹ Previous", "‹ 上一章"),
    "fmt_chapter_toc": ("目录 ", "Contents ", "目錄 "),
    "fmt_chapter_next": ("下一章 ›", "Next ›", "下一章 ›"),
    "fmt_chapter_last": ("已是最后一章", "Last chapter", "已是最後一章"),
    "fmt_epub_chapter": ("第 ", "Chapter ", "第 "),
    "fmt_epub_chapter_tail": (" 章", "", " 章"),
}

# Java files: (relative path, literal, string key)
JAVA_REPLACES = [
    ("src/song/tools/tfreader/MainActivity.java", "未选择目录", "status_no_dir"),
    ("src/song/tools/tfreader/MainActivity.java", "无法读取该文件（仅支持 HTML／TXT／DOCX／EPUB，且不超过 64MB）", "err_unreadable"),
    ("src/song/tools/tfreader/MainActivity.java", "未找到存储卡根目录的 Books 文件夹，请创建后重启", "err_no_books"),
    ("src/song/tools/tfreader/MainActivity.java", "本地服务启动失败：", "err_server_start"),
    ("src/song/tools/tfreader/MainActivity.java", "打开方式 · ", "status_open_mode"),
    ("src/song/tools/tfreader/MainActivity.java", "选目录", "btn_pick_dir"),
    ("src/song/tools/tfreader/MainActivity.java", "当前为「打开方式」单文件模式，退出后重开可回书库", "toast_single_mode"),
    ("src/song/tools/tfreader/MainActivity.java", "老机版自动读取存储卡根目录的 Books 文件夹", "toast_legacy_books"),
    ("src/song/tools/tfreader/MainActivity.java", "目录", "btn_catalog"),
    ("src/song/tools/tfreader/MainActivity.java", "朗读", "btn_read"),
    ("src/song/tools/tfreader/MainActivity.java", "停止", "btn_stop"),
    ("src/song/tools/tfreader/MainActivity.java", "背景", "btn_background"),
    ("src/song/tools/tfreader/MainActivity.java", "关于", "btn_about"),
    ("src/song/tools/tfreader/MainActivity.java", "后台播放 ✓", "btn_blackout_on"),
    ("src/song/tools/tfreader/MainActivity.java", "后台播放", "btn_blackout"),
    ("src/song/tools/tfreader/MainActivity.java", "页面没找到，已返回书库目录", "toast_page_missing"),
    ("src/song/tools/tfreader/MainActivity.java", "本页自带播放与调速控件，无需 App 朗读", "toast_self_player"),
    ("src/song/tools/tfreader/MainActivity.java", "双击正文朗读 · 朗读已停止", "tts_state_stopped"),
    ("src/song/tools/tfreader/MainActivity.java", "本机未安装语音引擎（TTS），朗读功能已自动隐藏", "toast_no_tts"),
    ("src/song/tools/tfreader/MainActivity.java", "博雅阅读 · ", "status_prefix"),
    ("src/song/tools/tfreader/MainActivity.java", " · 进度 ", "status_progress"),
    ("src/song/tools/tfreader/MainActivity.java", " · 字号 ", "status_zoom"),
    ("src/song/tools/tfreader/MainActivity.java", " · 背景 ", "status_background"),
    ("src/song/tools/tfreader/MainActivity.java", "字号已到最小 50%", "toast_zoom_min"),
    ("src/song/tools/tfreader/MainActivity.java", "字号已到最大 400%", "toast_zoom_max"),
    ("src/song/tools/tfreader/MainActivity.java", "阅读背景", "dlg_reading_bg"),
    ("src/song/tools/tfreader/MainActivity.java", "取消", "dlg_cancel"),
    ("src/song/tools/tfreader/MainActivity.java", "选择读物文件夹", "dlg_pick_folder"),
    ("src/song/tools/tfreader/MainActivity.java", "选择页面（共 ", "dlg_choose_page"),
    ("src/song/tools/tfreader/MainActivity.java", " 个）", "dlg_pages_tail"),
    ("src/song/tools/tfreader/MainActivity.java", "关闭", "dlg_close"),
    ("src/song/tools/tfreader/MainActivity.java", "PDF 转换建议", "dlg_pdf_title"),
    ("src/song/tools/tfreader/MainActivity.java", "知道了", "dlg_got_it"),
    ("src/song/tools/tfreader/MainActivity.java", "输入文件名关键词筛选", "hint_filter"),
    ("src/song/tools/tfreader/MainActivity.java", "无法打开系统文件选择器：", "toast_picker_fail"),
    ("src/song/tools/tfreader/MainActivity.java", "需进入具体文件夹", "status_need_subfolder"),
    ("src/song/tools/tfreader/MainActivity.java", "目录授权未能持久化，下次启动可能需要重新选择", "toast_grant_warn"),
    ("src/song/tools/tfreader/MainActivity.java", "正在读取 Books…", "status_loading_books"),
    ("src/song/tools/tfreader/MainActivity.java", "书库 ", "status_library"),
    ("src/song/tools/tfreader/MainActivity.java", "文件 ", "status_files"),
    ("src/song/tools/tfreader/MainActivity.java", " · PDF ", "status_pdfs"),
    ("src/song/tools/tfreader/MainActivity.java", "Books 目录没有读取到文件，请放入读物后重启", "toast_books_empty"),
    ("src/song/tools/tfreader/MainActivity.java", "正在扫描目录…", "status_scanning"),
    ("src/song/tools/tfreader/MainActivity.java", "该目录只有 PDF，点「目录」看转换建议", "toast_pdf_only"),
    ("src/song/tools/tfreader/MainActivity.java", "该目录没有读取到文件，请改选 TF 卡内的子文件夹", "toast_dir_empty"),
    ("src/song/tools/tfreader/MainActivity.java", "已回到上次阅读", "toast_back_to_last"),
    ("src/song/tools/tfreader/MainActivity.java", "上次阅读的文件已不在当前目录", "toast_last_gone"),
    ("src/song/tools/tfreader/MainActivity.java", "未找到可读文件（HTML / TXT / DOCX / EPUB）", "toast_no_readable"),
    ("src/song/tools/tfreader/MainActivity.java", "发现 ", "toast_pdf_found"),
    ("src/song/tools/tfreader/MainActivity.java", " 个 PDF，本阅读器暂不支持 · 点这里看转换建议 →", "toast_pdf_tail"),
    ("src/song/tools/tfreader/MainActivity.java", "无法打开链接", "toast_about_fail"),
    ("src/song/tools/tfreader/MainActivity.java", "读取失败", "about_read_fail"),
    ("src/song/tools/tfreader/MainActivity.java", "<p>版本 Version：", "about_version"),
    ("src/song/tools/tfreader/MainActivity.java", "<p>包名 Package：", "about_package"),
    ("src/song/tools/tfreader/MainActivity.java", "<p>签名证书 SHA-256 · Signing certificate：<br/>", "about_signature"),
    ("src/song/tools/tfreader/MainActivity.java", "已进入后台播放 · 屏幕可变黑，声音继续；点屏幕唤醒", "toast_blackout_on"),
    ("src/song/tools/tfreader/MainActivity.java", "未选择目录 · 点「选目录」", "status_no_dir_hint"),
    ("src/song/tools/tfreader/TtsBridge.java", "语音引擎未安装中/英文语音包，朗读可能无声", "tts_no_lang_pack"),
    ("src/song/tools/tfreader/TtsBridge.java", "语音引擎初始化失败，朗读功能已隐藏：", "tts_init_fail"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "无法读取这个文件。它可能不是标准的 ", "web_unreadable"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "若是旧版 .doc 格式，请用 Word/WPS 另存为 .docx。", "web_old_doc"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "没找到这个页面", "web_not_found"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "请求路径：", "web_request_path"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "常见原因：TF 卡刚换过、文件被移动或改名，或目录授权指向了别的文件夹。", "web_not_found_tip"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "返回书库目录", "web_back_library"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "也可以点顶部「选目录」重新指定文件夹。", "web_pick_again"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "TF 卡目录", "web_tf_dir"),
    ("src/song/tools/tfreader/LocalHttpServer.java", "未找到可读文件。请点顶部「选目录」重新选择 TF 卡文件夹。", "web_no_files"),
    ("src/song/tools/tfreader/LocalHttpServer.java", " 个页面", "web_pages"),
    ("src/song/tools/tfreader/FormatConverter.java", "未命名", "fmt_untitled"),
    ("src/song/tools/tfreader/FormatConverter.java", "Word 文档 · ", "fmt_docx_meta"),
    ("src/song/tools/tfreader/FormatConverter.java", "‹ 上一章", "fmt_chapter_prev"),
    ("src/song/tools/tfreader/FormatConverter.java", "目录 ", "fmt_chapter_toc"),
    ("src/song/tools/tfreader/FormatConverter.java", "下一章 ›", "fmt_chapter_next"),
    ("src/song/tools/tfreader/FormatConverter.java", "已是最后一章", "fmt_chapter_last"),
    ("src/song/tools/tfreader/FormatConverter.java", "第 ", "fmt_epub_chapter"),
    ("src/song/tools/tfreader/FormatConverter.java", " 章", "fmt_epub_chapter_tail"),
]

# JS literals: (literal, dict key)
JS_REPLACES = [
    ("读中文", "playZh"),
    ("暂停", "pause"),
    ("续读", "resume"),
    ("重读", "restart"),
    ("停止", "stop"),
    ("已读完", "done"),
    ("朗读中 · ", "stateReading"),
    ("双击正文朗读 · 朗读已停止", "stateStopped"),
    ("自动 / Auto", "optAuto"),
    ("中文 zh", "groupZh"),
    ("其他 / Other", "groupOther"),
    ("语速 / Speed", "labelSpeed"),
    ("音色 / Voice", "labelVoice"),
    ("后台播放 ✓", "blackoutOn"),
    ("后台播放", "blackout"),
]

JS_DICT = {
    "playZh": ("读中文", "Read Chinese", "讀中文"),
    "pause": ("暂停", "Pause", "暫停"),
    "resume": ("续读", "Resume", "續讀"),
    "restart": ("重读", "Re-read", "重讀"),
    "stop": ("停止", "Stop", "停止"),
    "done": ("已读完", "Finished", "已讀完"),
    "stateReading": ("朗读中 · ", "Reading · ", "朗讀中 · "),
    "stateStopped": ("双击正文朗读 · 朗读已停止", "Double-tap text to read · Reading stopped", "點兩下內文朗讀 · 朗讀已停止"),
    "optAuto": ("自动 / Auto", "Auto", "自動 / Auto"),
    "groupZh": ("中文 zh", "Chinese zh", "中文 zh"),
    "groupOther": ("其他 / Other", "Other", "其他 / Other"),
    "labelSpeed": ("语速 / Speed", "Speed", "語速 / Speed"),
    "labelVoice": ("音色 / Voice", "Voice", "音色 / Voice"),
    "blackout": ("后台播放", "Background playback", "後台播放"),
    "blackoutOn": ("后台播放 ✓", "Background playback ✓", "後台播放 ✓"),
    "blackoutTitle": ("默认朗读时屏幕常亮；开启后进入后台播放，可黑屏继续听，点屏幕唤醒", "Screen stays on while reading by default; when on, audio continues with the screen off. Tap the screen to wake.", "預設朗讀時螢幕常亮；開啟後進入後台播放，可關閉螢幕繼續聽，點螢幕喚醒。"),
    "sessions": ("种语言", " languages", "種語言"),
    "langZh": ("中文", "Chinese", "中文"),
    "langEn": ("English", "English", "English"),
}


def write_xml(path, idx):
    lines = ['<?xml version="1.0" encoding="utf-8"?>', '<resources>',
             '    <string name="app_name">%s</string>' % ("Boya Reader" if idx == 1 else ("博雅閱讀器" if idx == 2 else "博雅阅读器"))]
    for key, vals in STRINGS.items():
        esc = vals[idx].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', '\\"')
        lines.append('    <string name="%s">%s</string>' % (key, esc))
    lines.append('    <string-array name="theme_names">')
    for k in ("theme_original", "theme_beige", "theme_green", "theme_bluegray", "theme_gray", "theme_dark"):
        lines.append('        <item>%s</item>' % STRINGS[k][idx].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
    lines.append('    </string-array>')
    lines.append('    <string-array name="theme_short">')
    for k in ("theme_short_original", "theme_short_beige", "theme_short_green", "theme_short_bluegray", "theme_short_gray", "theme_short_dark"):
        lines.append('        <item>%s</item>' % STRINGS[k][idx].replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
    lines.append('    </string-array>')
    lines.append('</resources>')
    with io.open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def write_i18n():
    src = '''package song.tools.tfreader;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** v1.5.0: runtime UI language. Book text language remains a separate concern. */
public final class I18n {
    private static Context app;
    private I18n() {}

    public static void init(Context ctx) {
        app = ctx.getApplicationContext();
    }

    public static String t(int resId) {
        return app == null ? "" : app.getString(resId);
    }

    public static String langCode(Context ctx, String setting) {
        if (android.os.Build.VERSION.SDK_INT < 21) return "zh-CN";
        if ("en".equals(setting)) return "en";
        if ("zh-TW".equals(setting)) return "zh-TW";
        Locale l = Locale.getDefault();
        if ("en".equalsIgnoreCase(l.getLanguage())) return "en";
        if ("zh".equalsIgnoreCase(l.getLanguage()) && ("TW".equalsIgnoreCase(l.getCountry()) ||
                "HK".equalsIgnoreCase(l.getCountry()) || "MO".equalsIgnoreCase(l.getCountry()))) return "zh-TW";
        return "zh-CN";
    }

    public static Locale localeFor(String setting) {
        if ("en".equals(setting)) return Locale.US;
        if ("zh-TW".equals(setting)) return Locale.TAIWAN;
        if ("zh-CN".equals(setting)) return Locale.SIMPLIFIED_CHINESE;
        return Locale.getDefault();
    }
}
'''
    with io.open(os.path.join(ROOT, "src/song/tools/tfreader/I18n.java"), "w", encoding="utf-8", newline="\n") as f:
        f.write(src)


def replace_java():
    counts = {}
    missed = []
    by_file = {}
    for rel, literal, key in JAVA_REPLACES:
        by_file.setdefault(rel, []).append((literal, key))
    for rel, items in by_file.items():
        p = os.path.join(ROOT, rel)
        text = io.open(p, encoding="utf-8").read()
        for literal, key in items:
            old = '"%s"' % literal
            new = 'I18n.t(R.string.%s)' % key
            n = text.count(old)
            if n == 0:
                missed.append((rel, literal))
                continue
            text = text.replace(old, new)
            counts[key] = counts.get(key, 0) + n
        io.open(p, "w", encoding="utf-8", newline="\n").write(text)
    return counts, missed


def replace_js():
    p = os.path.join(ROOT, "assets/tts_bridge.js")
    text = io.open(p, encoding="utf-8").read()
    # Insert dictionary before RATES declaration.
    dict_lines = ["var UI_LANG = 'zh-CN';",
                  "try { if (window.AndroidTts && typeof window.AndroidTts.getUiLanguage === 'function') { UI_LANG = window.AndroidTts.getUiLanguage() || 'zh-CN'; } } catch (e) {}",
                  "var UI_DICT = {"]
    for lang_idx, lang_name in enumerate(("zh-CN", "en", "zh-TW")):
        entries = []
        for k, vals in JS_DICT.items():
            entries.append("    %s: %s" % (k, json.dumps(vals[lang_idx], ensure_ascii=False)))
        dict_lines.append("  '%s': {" % lang_name)
        dict_lines.append(",\n".join(entries))
        dict_lines.append("  },")
    dict_lines.append("};")
    dict_lines.append("var UI_TXT = UI_DICT[UI_LANG] || UI_DICT['zh-CN'];")
    dict_lines.append("")
    marker = "  var RATES = [0.8, 1.0, 1.25, 1.5, 1.75, 2.0];"
    if marker not in text:
        raise SystemExit("JS marker not found: RATES")
    text = text.replace(marker, "\n".join(dict_lines) + "\n" + marker, 1)
    counts = {}
    missed = []
    for literal, key in JS_REPLACES:
        old = "'%s'" % literal
        new = "UI_TXT.%s" % key
        n = text.count(old)
        if n == 0:
            missed.append(literal)
            continue
        text = text.replace(old, new)
        counts[key] = counts.get(key, 0) + n
    # The blackout button's title attribute is patched manually after migration
    # to avoid corrupting its single-quoted JS string literal.
    # Multi-language session tail: "种语言" is now UI_TXT.sessions.
    text = text.replace("+ ' 种语言'", "+ UI_TXT.sessions")
    # State language labels.
    text = text.replace("(s.lang === 'zh' ? '中文' : 'English')",
                        "(s.lang === 'zh' ? UI_TXT.langZh : UI_TXT.langEn)")
    io.open(p, "w", encoding="utf-8", newline="\n").write(text)
    return counts, missed


def patch_about():
    p = os.path.join(ROOT, "assets/about.html")
    text = io.open(p, encoding="utf-8").read()
    text = text.replace('<html lang="zh-CN">', '<html lang="__TF_UI_LANG__">', 1)
    marker = '    <p class="cn">许可证全文见仓库根目录的 <code>LICENSE</code> 文件，或查阅 <a href="https://www.gnu.org/licenses/gpl-3.0.html">GNU GPL v3.0 官方页面</a>。</p>'
    if marker in text and 'The full license text is in the repository root' not in text:
        text = text.replace(marker, marker + '\n    <p class="en">The full license text is in the repository root as <code>LICENSE</code>, or on the <a href="https://www.gnu.org/licenses/gpl-3.0.html">GNU GPL v3.0 official page</a>.</p>', 1)
    io.open(p, "w", encoding="utf-8", newline="\n").write(text)


def main():
    write_xml(os.path.join(ROOT, "res/values/strings.xml"), 0)
    write_xml(os.path.join(ROOT, "res/values-en/strings.xml"), 1)
    tw_dir = os.path.join(ROOT, "res/values-zh-rTW")
    if not os.path.isdir(tw_dir):
        os.makedirs(tw_dir)
    write_xml(os.path.join(tw_dir, "strings.xml"), 2)
    write_i18n()
    jc, jm = replace_java()
    sc, sm = replace_js()
    patch_about()
    print(json.dumps({"strings": len(STRINGS), "java_replacements": sum(jc.values()),
                      "java_missed": jm, "js_replacements": sum(sc.values()),
                      "js_missed": sm}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
