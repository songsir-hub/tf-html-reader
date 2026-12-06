# 更新日志 / Changelog

## 1.6.2 (2026-12-06)

**中文**

- 启动图标与「关于」页品牌统一为**四字「博雅阅读」印章**（沿用 12-02 换上的新图标重新打包；1.6.1 及更早仍为旧"书本+"双字图标）。

**English**

- Launcher icon and the "About" page brand unified to the four-character "博雅阅读" seal (re-packaging the new icon added on 12-02; 1.6.1 and earlier still carry the old "book+" two-character icon).

## 1.6.1 (2026-12-01)

**中文**

- 修复「从文件管理器用博雅阅读器打开」后**无法退出单文件模式**的问题：现在点工具栏「选目录」会回到书库，或重新让系统弹「打开方式」；状态栏提示同步更新，两条出路都写清楚。

**English**

- Fixed: opening a book via the system "Open with" dialog used to trap the app in single-file mode for the whole session. The toolbar "Choose folder" button now exits back to the library (or to the file manager) instead of being silently blocked; the toast wording was updated to list both escape hatches.

## 1.6.0 (2026-12-01)

**中文**

- 朗读语言判定下沉到**句子**：中英对照文本里点英文行就读英语，点中文行就读中文，不会再因为整段被判为中文而串到中文语音。
- 顶部「朗读」改为**按文档顺序从当前位置读**：先取正在读的那一句，没有就读屏幕上第一句，中英交替处按顺序自然过渡；不再是"先读完所有中文、再读所有英文"。
- 新增**续读**：按书保存阅读位置，重新打开自动回到上次看到的地方。
- 新增**书签**与**划重点**：工具栏「笔记」进入，可打点、列清单、跳转、删除；重点为浅绿底色，与朗读跟随高亮（浅金底）区分。
- 新增**导出重点**：把划出的重点导出为纯文本，存放在 App 外部文件目录 `notes/` 下，导出后提示完整路径。
- 回归守卫：新增 verify_reading_state，接入两个 CI workflow。

**English**

- Language detection now runs **per sentence**: in a bilingual page, tapping an English line reads English and a Chinese line reads Chinese, instead of the whole paragraph being classified once.
- The toolbar "Read aloud" now reads **in document order from the current position** — the sentence being read, else the first one on screen — so bilingual lines alternate naturally instead of "all Chinese, then all English".
- Added **resume**: the reading position is stored per book and restored on reopen.
- Added **bookmarks** and **highlights** behind a "Notes" toolbar button: add, list, jump, delete. Highlights use a light green background, distinct from the reading-follow highlight.
- Added **highlight export** to plain text under `notes/` in the app's external files directory, with the full path reported after export.
- New verify_reading_state guard wired into both CI workflows.

## 1.5.0 (2026-11-30)

**中文**

- 单个 APK 内置简体、English、繁体三语界面，工具栏「语言」切换并记忆；书稿正文语种自动识别。
- 新增 1.75×、2.0× 语速，音色与语速记忆；朗读当前段高亮并自动滚屏（避开底部朗读条）；支持后台播放。
- DOCX 目录跳转。
- 老机版（Android 4.4 / 5.0）改为运行时检测 TTS 引擎：安装讯飞语音引擎 3.0 并设为首选后即可朗读；未装引擎时仍可看书与点读本地音频。
- 授权改为 GPL-3.0；对外联系方式统一为 boyaware@qq.com。
- 回归守卫：verify_i18n、verify_legacy_tts 接入两个 CI workflow。

**English**

- One APK ships Simplified Chinese, English and Traditional Chinese UI; switch from the toolbar and the choice is remembered. Book text language is detected separately.
- Added 1.75× and 2.0× speeds; voice and rate persistence; follow-along highlighting that avoids the fixed bottom bar; background playback.
- DOCX table-of-contents jumping.
- The legacy build (Android 4.4 / 5.0) now detects the TTS engine at runtime: with iFlytek Speech Engine 3.0 installed as preferred engine, reading aloud works; without it, reading and local audio point-reading still work.
- License changed to GPL-3.0; contact unified to boyaware@qq.com.
- Added verify_i18n and verify_legacy_tts guards to both CI workflows.

## 1.3.9 (2026-11-16)

- 神经语音状态显示与取消恢复；语速不进入缓存键，播放时用 `playbackRate` 实时变速。
- 后台构建脚本修复：aapt2 生成的 `R.java` 纳入 javac 源列表。
- 老机版朗读跟随滚动修复。

## 0.1.0 (initial)

- 本地书库、EPUB/HTML/DOCX/TXT 阅读、系统 TTS 朗读。
