# 更新日志 / Changelog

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
