# 更新日志 / Changelog

## 1.6.21 (2027-01-01)

**中文**

- **按文件语种生成音色选项**：设置面板不再固定「中文/英文」两行，而是读取当前文件实际出现的语言生成对应音色行（如中日对照显示「日文音色」「中文音色」）；支持选择并持久化非中英音色（日语 Keita/Nanami 等）。
- **多语言识别与回退补强**：段落脚本识别补阿拉伯文、天城文、泰文、希伯来文；`setLanguage` 检查返回码并在引擎不支持时回退提示；弱候选空 locale 音色仅在目标语种允许时采用；`parseLocale` 补 pt/hi/ar/th/he；关于页对非中文系统语言只显示英文。
- **朗读稳定性**：底部会话栏按真实检测语种本地化显示（「读中文 / 读日语」等）；放宽 watchdog 重发阈值，修复 MultiTTS 切节延迟导致小节标题重读与卡顿。

**English**

- **File-language-driven voice pickers**: Settings now builds one voice row per language actually detected in the open document (e.g. Japanese + Chinese for bilingual books) instead of fixed Chinese/English rows; non-zh/en voices (Japanese Keita/Nanami, etc.) can be selected and persist per language.
- **Wider language support & safer fallback**: script detection adds Arabic, Devanagari, Thai and Hebrew; `setLanguage` checks its return code and warns on unsupported languages; empty-locale voices are only accepted as weak matches where appropriate; `parseLocale` adds pt/hi/ar/th/he; the About page shows English for non-Chinese UI locales.
- **Reading stability**: the bottom TTS bar labels sessions with the real detected language, and the relaxed watchdog threshold stops MultiTTS section-swap delays from re-reading headings.

## 1.6.20 (2026-12-26)

**中文**

- **摘录与批注**：笔记面板新增「＋摘录」——选中正文即可连同一句可空批注保存原文快照，按书归档、点击跳转、可删除；与「划重点」并存，互不覆盖。
- **导出格式与桌面端统一**：「导出重点」改为 Markdown，标题带书名，分「划重点」「摘录」两节，批注以 0 缩进 `> 批注：…` 呈现，兼容 Obsidian 等笔记软件。
- **修复 MultiTTS 空名音色与 TXT 段首**：空 name 音色不再导致下拉失效；TXT 段首序号/空白跳过规则修正。

**English**

- **Excerpts with notes**: the notes panel gains "＋摘录" — save a snapshot of any selected passage with an optional one-line annotation, stored per book, jumpable and deletable, alongside (not replacing) highlights.
- **PC-parity Markdown export**: exported notes now use Markdown with the book title in the heading, separate Highlights and Excerpts sections, and zero-indent `> 批注：…` annotation lines.
- **Fixes**: unnamed MultiTTS voices no longer break the voice list; TXT leading line-number/whitespace skipping corrected.

## 1.6.19 (2026-12-19)

**中文**

- **音色引擎身份识别与提示**：朗读条下方显示当前 TTS 引擎。若第三方离线神经引擎（MultiTTS）被系统省电/安全管理禁用、系统回落到讯飞等普通引擎，音色下拉只剩 zh/en/ru 语种码时，朗读条会提示「当前音色引擎：××（非离线神经引擎）」并给出「去系统 TTS 设置」按钮，一键直达系统文字转语音页改回。
- **过滤 NOT_SET 占位项**：MultiTTS 未设音色时会吐出一个 NOT_SET 哨兵音色（选中没有声音），现在下拉与语音查找两处都过滤掉。

**English**

- **TTS engine identity + recovery hint**: the reading bar now shows which engine is actually in control. If the offline neural engine (MultiTTS) is disabled by the system (e.g. ColorOS Athena) and the default falls back to a plain engine, leaving only language codes in the voice list, the bar shows "Voice engine: X (not the offline neural engine)" plus an "Open TTS settings" button that jumps straight to the system text-to-speech page.
- **Filter the NOT_SET sentinel voice**: MultiTTS emits a NOT_SET placeholder voice when no voice is set (selecting it is silent); both the voice dropdown and the voice lookup now skip it.

## 1.6.18 (2026-12-19)

**中文**

- **菜单语言全语种离线内置**：朗读栏菜单内置简体中文、繁體中文、English、日本語、한국어、Français、Deutsch、Español、Português、हिन्दी、Русский、العربية 十二种语言。系统语言命中其一即显示对应语言，全部离线可用，不再联网翻译也不缓存译文；不在十二语种内的系统语言（如泰语）回退 English，不再回落到简体中文。
- **手动可选**：设置里仍可手动指定 简体中文 / English / 繁體中文，「跟随系统」项保留。

**English**

- **Twelve built-in UI languages, fully offline**: the reading-bar menu now ships Simplified Chinese, Traditional Chinese, English, Japanese, Korean, French, German, Spanish, Portuguese, Hindi, Russian and Arabic. When the system language matches one of them, its interface is used — no online translation and no cached dictionaries. Other system languages (e.g. Thai) fall back to English instead of Simplified Chinese.
- **Manual choice** remains: Simplified Chinese / English / Traditional Chinese in Settings, plus "Follow system".

## 1.6.17 (2026-12-19)

**中文**

- **菜单语言全语种跟随系统**：启动时读取系统语言。简体中文、English、繁體中文为内置；其余语种（如日本語）在首次启动时联网把朗读栏菜单文案逐条译成系统语言，结果存入本机缓存，之后离线也直接复用。翻译未成（未联网、超时或失败）则界面以英文兜底，不会回落到简体中文。
- **手动可选**：设置里仍可手动指定 简体中文 / English / 繁體中文，"跟随系统"选项会标出当前系统语种名（如「跟随系统（日本語）」）。
- **译文按界面词条落盘**：运行时译文按 JS 词条的键名（playZh、pause 等）存储，每条菜单项都能对上号。
- **说明已更新**：关于页提示——非中英系统环境，建议首次启动时联网一次，以便生成并缓存系统语言的菜单译文。

**English**

- **Menu language follows the system, for any language**: the system language is read at start-up. Simplified Chinese, English and Traditional Chinese are built in; for any other language (e.g. Japanese) the reading-bar menu labels are translated one by one on first launch, saved to a local cache and reused offline afterwards. If translation fails (no network, timeout or error) the UI falls back to English — never to Simplified Chinese.
- **Manual choice kept**: Settings still lets you pick 简体中文 / English / 繁體中文; the "Follow system" option shows the current system language name (e.g. "Follow system (日本語)").
- **About page updated**: on systems that are neither Chinese nor English, a note suggests going online once on first launch so the menu translations can be fetched and cached.

## 1.6.16 (2026-12-19)

**中文**

- **单语文章隐藏语种朗读行**：按字符数加权判定，某语种内容 ≥85% 即视为单语文章，「读中文 / 读英文 / 顺序朗读」行连同其暂停按钮一起隐藏（顶栏「朗读」照常可用）；单语文章朗读条不再折叠（否则只剩 ▴ 抓手）。
- **停止后朗读续读**：顶栏「停止」记下顺序朗读断点，再按「朗读」从断点续读，不再回到章头；自然读完不留断点。
- **修复断续重复（引擎重建）**：TTS 绑定掉线重建时，把在途 id 全记取消并清空等待队列，旧引擎的 onDone 不再冒充完成；重建后 waiting 重放与 JS 补发只走一条，防止同一句念两遍。

**English**

- **Hide language rows on single-language texts**: weighted by character count, a text whose dominant language is ≥85% is treated as single-language; the "Read Chinese / Read English / Read in order" rows and their pause button are hidden (top-bar "Read" still works). Single-language reading bars no longer fold (which would leave only the ▴ grip).
- **Resume after Stop**: Stop remembers the sequential-reading break point; pressing Read resumes from it instead of restarting the chapter. Finishing a chapter naturally leaves no break point.
- **Fix stutter/repeat on engine restart**: on TTS binding loss the in-flight ids are marked cancelled and the waiting queue cleared so stale onDone cannot pose as completion; after rebuild only one of (Java waiting replay / JS re-speak) fires, so the same sentence is never read twice.

## 1.6.13 (2026-12-18)

**中文**

- **取消繁简转换功能**：1.6.9 加入、1.6.12 改用系统 ICU 的繁简转换，最终整体移除。原因：简→繁存在语境歧义（发→發/髮、干→乾/幹、后→後/后、面→麵/面），单字映射无论手写表还是 ICU 都只能取默认值，不看上下文必然产出错字——例如"发明"误转为"髮明"。与其提供半对半错的功能，不如不提供。全文搜索、TXT 智能分章、字体选择三项功能保留。

**English**

- **Removed Simplified/Traditional conversion**: added in 1.6.9, switched to system ICU in 1.6.12, now removed entirely. Reason: Simplified→Traditional has context ambiguity (发→發/髮, 干→乾/幹, 后→後/后, 面→麵/面); single-character mapping — whether a hand-written table or ICU — picks one default without context and inevitably produces wrong characters (e.g. "发明" mis-converted to "髮明"). Better to omit the feature than ship a half-correct one. Full-text search, TXT smart chapters and font selection remain.

## 1.6.12 (2026-12-18)

**中文**

- **繁简转换改用系统 ICU**：放弃原手写 242 字表（只覆盖约 7% 常用字，港澳台用户打开简体书选繁体后大部分字仍是简体）。改用 Android 系统自带的 `android.icu.text.Transliterator`（`Han-Simp`/`Han-Trad`），覆盖 CJK 基本区全部常用字（3500+），**零 APK 体积增量**，转换结果缓存复用。ICU 不可用时自动降级到手写字表兜底。

## 1.6.11 (2026-12-18)

**中文**

- **修复繁简转换不生效与设置显示不同步**：注入 JS 存在语法错误（catch 无配对 try、IIFE 括号错乱）被 WebView 静默丢弃，重写为严格 IIFE+try/catch 并通过语法校验；转换改为"缓存原文 + 每次从原文重放"，可反复切换还原；设置面板字体/简繁行的显示在选择后立即刷新，不再停留在旧值。

**English**

- **Fixed Traditional/Simplified conversion and stale settings display**: the injected JS had a syntax error (catch without matching try, broken IIFE parens) that WebView silently discarded; rewritten as strict IIFE+try/catch and syntax-checked. Conversion now caches the original text and regenerates from source on every switch, so it is reversible. The font/script rows in Settings refresh immediately after selection instead of showing stale values.

## 1.6.9 (2026-12-18)

**中文**

- **全文搜索**：工具栏新增「搜索」按钮，弹出原生输入框；对当前页面高亮全部命中、显示命中计数、上下跳转、一键清除。纯本地 DOM 操作，不依赖网络、不改动 TTS 桥。
- **TXT 智能分章**：纯文本（非 Markdown）在检测到 ≥2 个「第X章/节/回/卷/部/幕/编、Chapter N、上下册」式章节行时，自动把章节行升级为带锚点的小节标题，并在文首生成一份可点目录，方便长文跳读。
- **字体选择**：设置面板新增「字体」档（默认 / 衬线 / 无衬线 / 等宽），注入 CSS `font-family` 切换，全部走系统内置字体，**APK 零体积增量**。
- **繁简转换**：设置面板新增「简繁」档（自动 / 简体 / 繁体），用一张离线常用字映射表对正文做原地替换，不联网、不引第三方库；只改正文文本节点，不影响标签、代码块与 TTS。
- **音色定位澄清**：对外发布一律以「不上网、不联网」为卖点；**官方推荐路线是 MultiTTS 离线 + 讯飞离线高清**，TTS Server 微软神经音色仅面向私人定制（需联网、文本发给服务方），不随发布版提供。

**English**

- **Full-text search**: a new toolbar "Search" button opens a native input box; highlights every match in the current page, shows the hit count, jumps up/down, and clears in one tap. Pure local DOM work — no network, no TTS-bridge changes.
- **Smart TXT chapters**: a plain-text (non-Markdown) book that shows ≥2 chapter lines like "第X章/节/回/卷/部/幕/编", "Chapter N" or "上/中/下册" gets those lines promoted to anchored section headings, plus a clickable table of contents at the top for long-form navigation.
- **Font picker**: a new "Font" setting (Default / Serif / Sans / Mono) swaps CSS `font-family` using built-in system fonts, with **zero APK size increase**.
- **Simplified/Traditional toggle**: a new "Script" setting (Auto / Simplified / Traditional) converts body text in place with an offline common-character map — no network, no third-party library; it only rewrites text nodes and leaves tags, code blocks and TTS untouched.
- **Voice-route clarification**: public releases all lead with "no network / offline"; the **officially recommended route is MultiTTS offline + iFlytek offline HD**, while TTS Server's Microsoft neural voices are for private customization only (needs internet, text sent to the provider) and are not shipped with public builds.

## 1.6.7 (2026-12-09)

**中文**

- **修复设置面板音色下拉永远是空的**：给原生侧拼装音色列表的那段 JS 多写了一行循环外的 `list.push(v[i].name)`，`i` 已等于数组长度，取值抛异常被 catch 吞掉，直接返回空数组。删掉多余那行即恢复。
- **语速改为下拉选择**：原来点一下切一档，看不出当前是哪档、想回到 1.0 还要点好几下。现在与音色一样是下拉框，六档直接选，选中即生效并记忆。
- **关于区新增作者与博客**：显示作者「松朗」与博客地址，点击用系统浏览器打开；点公众号一行可复制公众号名，方便去微信粘贴搜索。
- **默认阅读背景改为豆绿**：新装即为「豆绿 · 护眼绿」，窗口底色同步跟着主题走，不再先闪一下米白。老用户已选的背景不受影响。
- **朗读卡顿专项修复四处**：
  - 语速/音色变更合并为一次：原来一变就取消当前句重念，连续调整时句子被切断又重念，听起来像卡住；
  - 引擎内排队句数由 2 提到 3：主线程忙时回调会迟到，两句排满就只能干等，表现为「每两句停一下」；
  - 跟随滚动改为瞬时：原来的平滑滚动每句触发一次，低端机上和高亮重绘抢 GPU，掉帧明显；
  - 进度写盘节流到每 3 秒一次：原来每念一句都同步写一次存储，正好砸在下一句该出声的时刻。暂停与读完时会强制补存，不丢位置。

**English**

- **Fixed the settings voice dropdown always being empty**: the native side's list-building JS had a stray `list.push(v[i].name)` outside the loop; `i` already equalled the array length, so it threw and the catch swallowed it, returning an empty array. Removing that line restores the list.
- **Speed is now a dropdown**: it used to cycle one tier per tap, so you could not tell which tier was active and getting back to 1.0x took several taps. It now matches the voice picker: six tiers, pick one, applied and remembered immediately.
- **Author and blog added to About**: shows the author "Songlang" and the blog address (opens in the system browser); tapping the official-account line copies the account name for pasting into WeChat search.
- **Default reading background is now bean-green**: fresh installs start on the eye-friendly green theme, and the window backdrop follows the theme instead of flashing off-white first. Existing users keep whatever they chose.
- **Four targeted stutter fixes for read-aloud**:
  - speed/voice changes are coalesced into one: previously each change cancelled the current sentence and re-read it, so rapid adjustments chopped the audio apart;
  - sentences queued inside the engine raised from 2 to 3: when the main thread is busy the callback arrives late, and a two-sentence buffer left the engine idle — heard as "a pause every two sentences";
  - follow-scroll switched to instant: smooth scrolling fired once per sentence and competed with highlight repaints for GPU on low-end devices;
  - progress writes throttled to once every 3 seconds: every finished sentence used to commit to storage synchronously, landing exactly when the next one should start. Pause and end-of-reading force a final save, so no position is lost.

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
