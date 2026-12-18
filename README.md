# 博雅阅读器 / Boya Reader

> 一百多 KB 的安卓本地阅读器 · A local reader for Android in just over 100 KB

[简体中文](#简体中文) · [English](#english)

---

## 简体中文

博雅阅读器是一个跑在安卓手机与平板上的轻量级本地阅读器。「博雅」二字取「博学、优雅」之意。APK 仅一百多 KB，打开 EPUB、HTML、DOCX、TXT 等常见格式不依赖任何在线服务。无广告；阅读或使用终端内置 TTS 朗读时不收集、不上传任何数据。

### 主要功能

- **格式**：EPUB、HTML/HTM、TXT、Markdown、DOCX。PDF 不适合小屏幕，建议先转 EPUB 或 DOCX。
- **书库**：自动索引指定文件夹下的可读文件；字号、背景色可调。
- **朗读**：调用系统 TTS，中文与英文分开朗读；七档语速（0.8×–3.0×，默认 2.0×）；音色可选并记忆；朗读时当前段落高亮并自动滚屏；支持后台播放；点正文任意处从该句读起。
- **离线音色（官方推荐）**：搭配 MultiTTS 离线自然语音或讯飞离线高清音色，完全离线、文本不出本机，详见 [docs/multitts-install-guide.md](docs/multitts-install-guide.md) 与 [docs/offline-hd-voice-setup.md](docs/offline-hd-voice-setup.md)。
- **私人定制可选（非官方路线）**：如需更接近真人的微软神经音色，可自装 TTS Server + 微软翻译插件（见 [docs/neural-voice-setup.md](docs/neural-voice-setup.md)）。**此方案需联网、文本会发给语音服务方，仅供私人定制；对外发布版本均以不上网为卖点，不随包提供。**
- **目录**：DOCX 支持目录跳转。
- **老机版**：Android 4.4 / 5.0 可用。装讯飞语音引擎 3.0 并设为首选后可朗读；未装引擎时仍可看书与点读本地音频。
- **有声读物闭环**：附带新概念英语点读 HTML（含音频）与通用有声读物模板；本地播放不联网。

### 文档

安装与朗读引擎配置教程见 [docs/](docs/README.md)（含文档索引）。

### 下载

**海外 / 全球用户**：直接从 [GitHub Releases](https://github.com/songsir-hub/tf-html-reader/releases) 下载 —— 每个版本都有 APK 与 `SHA256SUMS.txt`，下载后请核对校验值。

**国内用户**：除 GitHub 外，还有蓝奏云（免登录，不受网络环境影响），入口见项目首页或发布页。

| 版本 | 适用系统 | 文件名 |
|---|---|---|
| 新机版 | Android 7.0+（minSdk 24） | `boya-reader-1.6.8.apk` |
| 老机朗读版 | Android 4.4 / 5.0（minSdk 19） | `boya-reader-legacy-1.6.7.apk` |

校验文件：`SHA256SUMS.txt`（随每个 Release 发布）。

新机版单个 APK 内置简体 / English / 繁体三语界面，在工具栏「语言」切换并记忆；书稿正文语种自动识别，与界面语言无关。

### 构建

纯原生 Android，无 Gradle / 无 Maven 依赖，用 aapt2 + javac + d8 命令行构建；本机无需 Java 或 Android SDK，由 GitHub Actions 云端打包。

```bash
bash build.sh               # 新机版，minSdk 24
bash build-legacy-apk.sh    # 老机版，minSdk 19
```

固定签名密钥通过仓库 Secret `TF_READER_KEYSTORE_B64` 注入；未提供时使用临时密钥。

### 测试

```bash
node tests/tts_state_smoke.js
node tests/verify_toc_click.js
node tests/verify_blackout.js
node tests/verify_voice_persist.js
node tests/verify_follow.js
node tests/verify_i18n.js
node tests/verify_legacy_tts.js
python3 tests/verify_docx_toc.py
python3 tests/verify_tts_language_fix.py src/song/tools/tfreader/TtsBridge.java
```

### 授权与联系

GPL-3.0，允许个人及商业使用、修改与再发布，衍生作品须同样以 GPL-3.0 开源，永久免费。许可证全文见 [LICENSE](LICENSE)。

作者署名：松朗。个人网站：[博雅小筑](https://songsir-hub.github.io/)（部分网络可能访问困难）。项目主页与源码：[github.com/songsir-hub/tf-html-reader](https://github.com/songsir-hub/tf-html-reader)。邮箱：boyaware@qq.com。

---

## English

Boya Reader is a lightweight local reader for Android phones and tablets. "Boya" is the Chinese pinyin for 博雅, meaning broad learning and elegance. The APK is just over 100 KB and opens EPUB, HTML, DOCX and TXT without any online service. No ads. Reading or using the device's built-in TTS collects and uploads no data.

### Features

- **Formats**: EPUB, HTML/HTM, TXT, Markdown and DOCX. PDF is not suitable for small screens; convert to EPUB or DOCX first.
- **Library**: automatically indexes readable files in a chosen folder; adjustable font size and background.
- **Read-aloud**: uses the system TTS engine, with separate Chinese and English reading; seven speed steps (0.8×–3.0×, default 2.0×); selectable and remembered voices; current-paragraph highlighting with follow scrolling; background playback; tap any sentence to start reading there.
- **Offline voices (officially recommended)**: pair with MultiTTS offline natural voices or iFlytek offline HD voices — fully offline, text stays on the device. See [docs/multitts-install-guide.md](docs/multitts-install-guide.md) and [docs/offline-hd-voice-setup.md](docs/offline-hd-voice-setup.md).
- **Private customization only (not the official route)**: if you want near-human Microsoft neural voices, self-install TTS Server plus the Microsoft Translator plugin (see [docs/neural-voice-setup.md](docs/neural-voice-setup.md)). **This route needs the internet and sends text to the speech provider; it is for private customization only. Public releases treat no-network as the selling point and do not ship it.**
- **Navigation**: DOCX table-of-contents jumping.
- **Legacy build**: Android 4.4 / 5.0. Install iFlytek Speech Engine 3.0 and set it as the preferred TTS engine to enable reading aloud; without it, reading and local audio point-reading still work.
- **Audiobook workflow**: ships with a New Concept English point-reading HTML (audio included) and a general audiobook template; local playback needs no internet.

### Docs

Setup guides for read-aloud engines live in [docs/](docs/README.md) (with an index).

### Download

**Worldwide / outside China**: download directly from [GitHub Releases](https://github.com/songsir-hub/tf-html-reader/releases) — every release ships the APKs plus `SHA256SUMS.txt`. Verify the checksum after downloading.

**Users in China**: GitHub Releases works as usual, and there is also Lanzou Cloud (no login required) as a mirror that is not affected by network conditions; links are in the project home page / release notes.

| Build | Target | File |
|---|---|---|
| Modern | Android 7.0+ (minSdk 24) | `boya-reader-1.6.8.apk` |
| Legacy (with TTS) | Android 4.4 / 5.0 (minSdk 19) | `boya-reader-legacy-1.6.7.apk` |

Checksums: `SHA256SUMS.txt` (shipped with each Release).

The modern APK ships Simplified Chinese, English and Traditional Chinese UI in one package; switch via the toolbar language button. Book text language is detected automatically and is independent of the UI language.

### Build

Native Android only — no Gradle, no Maven. Built with aapt2 + javac + d8 from the command line; no local Java or Android SDK is needed because GitHub Actions produces the packages.

```bash
bash build.sh               # modern, minSdk 24
bash build-legacy-apk.sh    # legacy, minSdk 19
```

A fixed signing key is injected through the repository secret `TF_READER_KEYSTORE_B64`; an ephemeral key is used when absent.

### Tests

```bash
node tests/tts_state_smoke.js
node tests/verify_toc_click.js
node tests/verify_blackout.js
node tests/verify_voice_persist.js
node tests/verify_follow.js
node tests/verify_i18n.js
node tests/verify_legacy_tts.js
python3 tests/verify_docx_toc.py
python3 tests/verify_tts_language_fix.py src/song/tools/tfreader/TtsBridge.java
```

### License & contact

GPL-3.0. Personal and commercial use, modification and redistribution are allowed; derivative works must be licensed under GPL-3.0 as well. The software is free. See [LICENSE](LICENSE).

Author: Songlang. Website: [Boya Xiaozhu](https://songsir-hub.github.io/) (may be inaccessible on some networks). Project home & source: [github.com/songsir-hub/tf-html-reader](https://github.com/songsir-hub/tf-html-reader). Email: boyaware@qq.com.
