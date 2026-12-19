# Audiobook HTML template · authoring guide

> Companion file: `audiobook-template.html` (single file, zero dependencies, fully offline)
> Works with: Boya Reader v1.2.7 or later
> Purpose: pair your own audio (lesson reading, vocabulary drill, stories, lectures…) with matching text to build a tap-to-play audiobook for phone/tablet, stored on an SD card for offline use.

---

## 1. What the result looks like

- A fixed toolbar at the top: **"Play from start" button + speed dropdown (0.8×/1.0×/1.25×/1.5×/1.75×/2.0×/3.0×, default 2.0×)**.
- A **fixed chapter navigation bar at the bottom**: `◀ Previous` ｜ `☰ Contents` ｜ `Next ▶`. Switch chapters without scrolling back to the top; `Contents` scrolls smoothly back to the top list; first/last chapter disables the corresponding button.
- Below is a list of cards; each card = one audio clip + optional source text / translation.
- **Tap a card to play it**; "Play from start" plays through the list in order, auto-advancing when a clip ends.
- The playing card is highlighted (warm yellow background).
- Speed changes apply instantly — pick from the dropdown; **pitch is not affected**.

When opened in Boya Reader the page is **auto-detected as a "self-player"**: the reader hides its built-in TTS bar and rate/voice buttons (the top-bar "Read/Stop" is greyed out with a hint), so the two players do not fight. It also works when opened directly in an ordinary browser.

---

## 2. File structure (one folder does it)

```
MyReader/
├── audiobook-template.html   ← the template itself (rename to your own, e.g. english.html)
└── audio/                    ← audio folder (must be named audio, same level as the html)
    ├── 01.mp3
    ├── 02.mp3
    └── ……
```

> Key point: **audio must live in an `audio/` folder next to this HTML**, and file names must match the paths you fill into the template.

---

## 3. Three steps to build one

### Step 1: prepare audio

- Format: MP3 is safest (supported by nearly every device/WebView). WAV is large; OGG is rejected by some old devices — **prefer MP3**.
- Naming: `01.mp3`, `02.mp3`… or `lesson1.mp3` — ordered names make sorting easy.
- Granularity is up to you:
  - **Lesson level**: one file per lesson (good for shadowing whole texts);
  - **Sentence/paragraph level**: one file per sentence (good for tapping individual sentences; the template defaults to this).
- Bitrate: 128–192 kbps is enough — small files load fast.

### Step 2: fill in the BOOK array

Open `audiobook-template.html` in any text editor (Notepad, VS Code, even the reader's own editor) and find this inside `<script>`:

```js
const BOOK = [
  { title:"第 1 课 / Lesson 1", audio:"audio/01.mp3",
    text:"Hello, this is lesson one.", translation:"你好，这是第一课。" },
  { title:"第 2 课 / Lesson 2", audio:"audio/02.mp3",
    text:"Practice makes perfect.", translation:"熟能生巧。" },
  // 继续往下添加更多条目 / add more entries below ...
];
```

Copy a line, change the contents, done:

| Field | Meaning | Required | Notes |
|---|---|---|---|
| `title` | Title shown in the list | Required | Bilingual suggested, e.g. `"Lesson 3 / 第 3 课"` |
| `audio` | Path to the audio | Required | Relative to this HTML, e.g. `"audio/03.mp3"` |
| `text` | Source text | Optional | Empty `""` = no text for this card, audio only |
| `translation` | Translation | Optional | Empty `""` = hidden; use this for bilingual |

**Adding/removing entries**: copy a `{ … },` line and edit it; delete unwanted lines; **do not leave a trailing comma after the last entry** (some old browsers error out).

> Ordering a bilingual pair: `text` is the source, `translation` shows below it in small grey type. If you want Chinese first and English second, just swap them.

### Step 3: put it on the SD card and open it

1. Copy `your.html` + the `audio/` folder together to any folder on the SD card (or phone storage).
2. Find the HTML in Boya Reader and tap it.
3. The reader hides its own TTS bar automatically, leaving only the template's play/speed controls.

---

## 4. Why the reader will not "fight" with the template

The template ships two self-identification markers; the reader recognises both:

1. **HTML declaration** (line 7):
   ```html
   <meta name="tf-reader" content="self-player" />
   ```
   The reader sees it while generating the page and skips injecting its built-in TTS bridge.
2. **Real controls**: the page has `<audio id="player">` **and** a speed control `<select id="speedSelect">`; the reader's JS fallback also detects it as a self-player.

So even if you restyle or re-layout the page later, as long as **these two are kept** the reader will not stack a second player on top.

---

## 5. FAQ

**Q1: Tapped but no sound / "audio cannot play"?**
- Nine times out of ten the path is wrong: check that the file name in `audio` matches the actual file in `audio/` **exactly** (case, `.mp3` extension).
- Confirm the `audio/` folder is at the **same level** as the HTML.

**Q2: Auto-play stops at some entry?**
- That entry's `audio` path is wrong or the file is corrupt, so the previous clip's `ended` event cannot advance. Tap entries one by one to locate the bad file.

**Q3: Want to change the title / colours?**
- Title: edit the text inside `<h1>` (around line 49).
- Colours: edit the CSS variables in `:root` at the top of `<style>` (`--bg` background, `--accent` theme colour, etc.); nothing else depends on them.

**Q4: One long audio clip with multiple subtitle lines?**
- This template is a "one subtitle line = one audio file" tap-to-play model. A single long audio + scrolling subtitles needs an extra timeline (LRC) — an advanced extension you can build on top of this template.

**Q5: Can I have the original text without the translation?**
- Yes. Set `translation` to `""`; likewise set `text` to `""` to show nothing and just play audio.

---

## 6. Tips

- **Cover/notes**: add an intro block before `<main>`, or make the first entry a "how to use" card.
- **Several books in one page**: change `BOOK` to an array of objects and render in groups (small JS change).
- **Volume/loop**: not built in, but native `<audio>` supports `loop` / `volume`; add `player.loop = ...` inside `playIndex()`.
- **Works outside the reader**: this is plain standard HTML, so it opens in a desktop browser or inside WeChat too — handy for previewing on a big screen first.

---

## 7. Relation to the NCE point-reading pack

The "New Concept English point-reading" pack (NCE) is a mature example of the same idea: `index.html` + `audio/` + its own `<audio>` with speed control + a `self-player` declaration. This template is a **simplified generic version** so you can quickly build new readers from your own material instead of editing the complex NCE code. To get NCE-style "sentence highlight that follows playback and scrolls", cut `BOOK` to sentence granularity and add `scrollIntoView` inside `playIndex()`.

---

*End of guide. The template and this guide live under `D:\tools\tf-html-reader\` and can be shared with friends who want to make their own audiobooks.*
