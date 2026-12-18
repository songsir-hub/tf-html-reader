# Boya Reader v1.5.0 · installation and neural-voice setup

> **Positioning (2026-12-18, must-read)**: this is the old TTS Server route (from the v1.5.0 era), **for private customization only** — it requires internet and sends the text to a third-party voice service, so it is **not the official recommended route**. Boya Reader's public releases (PC / Android) lead with **no internet / offline**; the official recommendation is the **MultiTTS offline + iFlytek offline** route (fully offline, text never leaves the device). If you don't need private customization, for the current route see [`../multitts-install-guide.md`](../multitts-install-guide.md) (中文) or [`multitts-install-guide.md`](multitts-install-guide.md) (English) first.

## 1. Install the reader

Install `boya-reader-1.5.0.apk` from the same folder (includes: Simplified/English/Traditional UI, remembered voice + speed, 2.0× speed tier, **read-along highlight + auto-scroll**).

> v1.5.0 update: one APK carries **Simplified Chinese / English / Traditional Chinese** UI, switchable from the toolbar "Language" button (follow system / Simplified / English / Traditional), and the choice is remembered. While reading aloud the current paragraph is highlighted (pale gold background + red left border) and the page scrolls to follow; even without proper paragraph tags the reader locates the text by searching backwards. Highlight and scroll are on by default. The book's text language is still detected from content, independent of the UI language.

## 2. Get Microsoft neural voices into the reader (Xiaoxiao / Yunxi)

The reader itself uses the system TTS engine. To use Microsoft neural voices you install a "system speech engine" app:

### 2.1 Install TTS Server

- Open-source project: `jing332/tts-server-android` (**hyphen `-`, not underscore**)
- Package name: `com.github.jing332.tts_server_android` (verify this package name)
- Size: about 16–27 MB

**Download links (the first two are fastest from China):**

| Source | Link | Notes |
|---|---|---|
| ① Author's official Lanzou Cloud · stable | https://jing332.lanzn.com/b09jpjd2d | password `1234`, official, fast in China |
| ② Author's official Lanzou Cloud · dev | https://jing332.lanzn.com/b09ig9qla | password `1234`, newer builds |
| ③ GitHub official Releases | https://github.com/jing332/tts-server-android/releases | needs GitHub access |
| ④ Direct APK from GitHub (arm64, 0.9 from 2023-07) | https://github.com/jing332/tts-server-android/releases/download/0.9_202307261647/TTS-Server-v0.9_202307261647_arm64-v8a.apk | old build, may lack the "Microsoft Translator" interface |

**Important**: the official GitHub Releases latest stable is still 0.9 from 2023 (code has moved on to 2026-09). To get the "Microsoft Translator" interface, **prefer the Lanzou Cloud builds ①②** (newer); ③'s old build may only have the deprecated Edge interface. If unsure of the phone architecture, take the universal build without an architecture suffix (~18 MB) or the arm64 one.

### 2.2 Import the "Microsoft Translator" plugin first (key step; otherwise "no plugin")

The stock app **does not ship** the Microsoft Translator plugin; tapping "Add plugin TTS" directly shows "no plugin". You must first import `微软翻译.json` from the same folder:

1. Open TTS Server → top-right **three-dot menu** → **Plugin manager**
2. In the plugin manager tap the top-right **three dots** → **Import** → source **File**
3. Find and select `微软翻译.json` (in this folder) → import
4. **Tick** the newly imported "Microsoft Translator" plugin (unticked = inactive) → back to the main screen

> If there is no "Import" button, tap the drag handle / more icon on the page and it appears. If import errors, ignore it and try again.

> **HarmonyOS 2.0: the file appears greyed out and cannot be picked?** The HarmonyOS file picker misreads the `.json` MIME type; the plugin file is not broken. Two workarounds:
> 1. Use `ms_plugin.txt` from the same folder (content is identical to the JSON; TTS Server reads it as text and ignores the suffix) — pick that instead;
> 2. Or set TTS Server "Settings → File picker mode" to "Built-in file picker", then pick `ms_plugin.json` again.
> If the file is in a WeChat/QQ download folder, copy it to "Download" first.

### 2.3 Add a voice source (pick the right one)

> **Key: importing the plugin ≠ sound.** Importing only installs the "Microsoft Translator" engine; you must also **create and save a TTS config** inside TTS Server for the system TTS to list voices.

Back on the main screen → tap the **green `+` at the bottom right** (not the top right) → Add plugin TTS → **Microsoft Translator**:

- ✗ **Do not pick** "Built-in TTS / Edge server" — Microsoft has tightened token validation, that interface is dead, no sound
- ✓ **Pick "Microsoft Translator"** — still works, no VPN needed

Then pick a voice: Xiaoxiao (female), Yunxi (male), Yunjian, Yunyang, etc. Tap **Preview** to confirm sound, give it a display name (e.g. `Xiaoxiao`), tap **Save**. Back in the list, confirm the config is **enabled**.

### 2.4 Set the system default speech engine

Phone Settings → Accessibility → Text-to-speech / Read aloud → Preferred engine → **TTS Server**.

> **Engine is not a voice.** Picking TTS Server in system settings only swaps the "engine"; the actual voice is decided by the config saved in step 2.3.
> If "Listen to an example" here is silent, nine times out of ten the config was not saved in 2.3 or is switched off. Go back to TTS Server, confirm the config exists with its switch on, then come back.

### 2.5 Pick the voice in the reader

Open Boya Reader, start reading aloud — the voice dropdown shows the config names saved in 2.3 (e.g. `Xiaoxiao_123`, `Yunxi_456`); **it never shows the text "TTS Server"** — TTS Server is the engine, not a voice. If the dropdown only shows `DEFAULT` or no Xiaoxiao/Yunxi at all, the config did not save — redo 2.3.

Once chosen it is remembered; speed (including 2.0×) is remembered too.

## 3. Notes

- Neural voices need internet (synthesis happens in Microsoft's cloud); phone CPU is not stressed; smooth on WiFi, possible pauses between sentences on weak networks.
- Offline, reading aloud is unavailable — it falls back or is silent.
- **Do not judge by the system "Listen to an example" alone**: on the same HarmonyOS 2.0 phone, some samples are silent while the TTS Server preview and the reader both work. The yardstick is the **"Preview" in the TTS Server config row** and **actual reading in Boya Reader**.
- **Same system, one phone works and another still uses the old engine (e.g. iFlytek)**: that is local residue on that phone, not the APK or plugin. Clean in this order: ① force-stop Boya Reader; ② Settings → Apps → Boya Reader → **Clear data** (it stores the last voice name and will keep bringing iFlytek back); ③ **disable the old iFlytek engine** in the system TTS engine list (no need to uninstall — remove the fallback target); ④ TTS Server top-right menu, **turn off "Multi-voice (narration/dialogue)"** (on without rules reports "missing reading rules"); ⑤ confirm the preferred engine is still TTS Server in system settings; ⑥ **reboot then set the preferred engine again** — in testing this last step was the key: reboot resets the setting, and only re-setting makes it stick.
- If only "Listen to an example" is silent while the reader works, you can ignore it — a quirk of that system settings screen.
- If the "Microsoft Translator" interface ever dies, reopen TTS Server and switch to another working voice source; the reader needs no change.
- This machine has no Java/Android SDK; the APK is built in GitHub Actions in the cloud (main run `46420542685` / legacy run `46420609915`, commit `b65192e`; the old 11-28 build was `46129076586` / `46129113914`); SHA256 below.

Modern build `boya-reader-1.5.0.apk` SHA256: `9aca9fed594028740c128eb428879441e6e6d112e6cbd8639571b082fff60427`

Legacy build `boya-reader-legacy-1.5.0.apk` (verified on an Android 4.4 phone / Android 5.0 tablet; vc25 / minSdk19; since 11-30 it is the read-aloud build: 4.4 installs iFlytek Speech Engine 3.0 and sets it as preferred TTS and reads aloud; without an engine it only reads and plays local audio) SHA256: `0867cce5cfac20cd073a114500b007919877c0cc60c1d97a14e018463e1892ac`

Full checksums: `SHA256SUMS.txt` in the distributed folder.

## 6. Legacy read-aloud (Android 4.4 / 5.0)

The legacy build supports read-aloud, but you must first install a Chinese TTS engine on the system:

1. Install "iFlytek Speech Engine 3.0" (package `com.iflytek.speechcloud`):
   https://wwamk.lanzoum.com/iAUVg4hwhyvg — code ggtw
2. Phone Settings → Text-to-speech → Preferred engine → iFlytek; if the test sounds, done.
3. Open the reader and read aloud: the app shows the read button once it detects an engine. The voice dropdown being empty on 4.4 is normal — the system default Chinese voice reads. Without an engine the app still reads and plays local audio, with no fake button that does nothing.

Microsoft neural voices (Xiaoxiao / Yunxi) need a newer system; legacy does not support them — use the modern build if you want them.
