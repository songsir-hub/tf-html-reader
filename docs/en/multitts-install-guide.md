# Boya Reader + MultiTTS · Chinese-English 4-voice fresh install guide

> Applies to: reader **1.6.8m** (the app showing `1.6.8` is normal — the trailing letter is only an internal build code), MultiTTS 1.8.1, Android 7.0+.
> This route replaces the old "TTS Server + Microsoft Translator plugin" route; the old guide `installation-and-tts.md` is outdated.

---

## 0. Prepare three files first

| Purpose | File | Local path |
|---|---|---|
| Reader | `boya-reader.apk` | `D:\tools\tf-html-reader\_apk168m\boya-reader.apk` |
| Speech engine | `MultiTTS.1.8.1.Release.apk` | `D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\交付包\分包-中英4音\MultiTTS.1.8.1.Release.apk` |
| Voice pack | the whole `_push_中英4音` folder (122 files, ~191 MB) | `D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\_push_中英4音\` |

Reader APK SHA256: `98d528ec3efc6a04d4cf59768cef0f33edd89b6d6f523ccb508488f6c1f16bbd`.

---

## 1. Manual install on the phone (no computer)

Good for phones where you can tap an APK and the system allows writing to `Android/data`.

1. Copy the three items above to the phone, e.g. into "Download" (USB cable, or QQ/WeChat file transfer).
2. **Install the reader first**: tap `boya-reader.apk` → when "unknown sources" appears, grant the file manager / QQ / WeChat "install unknown apps" permission → install.
3. **Then install MultiTTS**: tap `MultiTTS.1.8.1.Release.apk` → allow unknown sources → install.
4. Open MultiTTS once: if it asks for "access photos, media and files", tap **Allow all the time**.
5. **Copy the voice pack**: in a file manager open `_push_中英4音`, **select all 122 files** and copy them to:
   ```
   Internal storage/Android/data/org.nobody.multitts/files/voice/
   ```
   Create the folder if it does not exist (`Android/data/org.nobody.multitts/files/voice`).

> **Android 11 and above**: the system blocks ordinary file managers from writing to `Android/data`, so this copy will likely fail. If it does, use the ADB route in section 2 — it is the most reliable.

---

## 2. One-shot ADB install from a computer (recommended; reliable on old and new phones)

### 2.1 Prepare the phone

1. Connect by USB cable; choose **"File transfer / MTP"** mode, not charging only.
2. Settings → About phone → tap "Build number" 7 times to enable **Developer options**.
3. In Developer options enable **USB debugging** (also enable "Allow ADB debugging in charge-only mode" if present).
4. Unlock the phone; when "Allow USB debugging" appears, tap **OK** (you may tick "always allow").

### 2.2 Prepare the computer

Install `adb` (Android platform-tools) and check:

```bash
adb devices
```

- `device` → good;
- `unauthorized` → unlock the phone and accept the dialog again;
- empty list → check USB debugging / driver / cable.

### 2.3 Run in order (replace paths with where your files actually are)

```bash
# 1) Reader
adb install -r "D:\tools\tf-html-reader\_apk168m\boya-reader.apk"

# 2) MultiTTS
adb push "D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\交付包\分包-中英4音\MultiTTS.1.8.1.Release.apk" /data/local/tmp/multitts.apk
adb shell pm install -r /data/local/tmp/multitts.apk

# 3) Voice pack (note the trailing /. — it copies the contents of the folder)
adb shell mkdir -p /sdcard/Android/data/org.nobody.multitts/files/voice
adb push "D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\_push_中英4音\." /sdcard/Android/data/org.nobody.multitts/files/voice/

# 4) Set the system default TTS engine + rate/pitch (most phones accept this)
adb shell settings put secure tts_default_synth org.nobody.multitts
adb shell settings put secure tts_default_rate 400
adb shell settings put secure tts_default_pitch 100

# 5) Open MultiTTS and confirm the 4 voices appear
adb shell am start -n org.nobody.multitts/.ui.main.MainActivity
```

> Step 4 is refused on some phones (e.g. OPPO ColorOS). In that case set the preferred engine to **MultiTTS** manually in **Settings → Text-to-speech / Read aloud**, slide the rate to the right and keep pitch default. The system rate barely affects reading in the reader — the app's own speed setting is what matters.

---

## 3. Settings you must do on the phone

### 3.1 System preferred engine

Settings → Accessibility / Other settings → **Text-to-speech (TTS) / Read aloud** → Preferred engine → **MultiTTS**.
If MultiTTS is not listed, confirm it was installed in step 1/2 and has been opened at least once.

### 3.2 Voice and speed inside the reader (key)

Open Boya Reader → toolbar **⚙ Settings** → Preferences:

| Item | Suggested value |
|---|---|
| Chinese voice | `microsoft_zh-CN-XiaoxiaoNeural` (Xiaoxiao) |
| English voice | `microsoft_en-US-GuyNeural` (Guy) |
| Speed | `2.0×` (`3.0×` if you find it slow) |

**Why pick manually once**: MultiTTS has no "system default narrator", so on a fresh install or after clearing data, leaving it on "Auto" makes the first sentence prone to "no narrator set". 1.6.8m has an automatic fallback, but picking a voice explicitly once is the safest. The choice is remembered; no need to pick again.

---

## 4. Verification checklist (check each after installing)

1. MultiTTS main screen shows the four voices **Xiaoxiao / Yunxi / Aria / Guy**;
2. In the reader's "Choose folder" the library files show up (even a few thousand books);
3. Open any book → tap a chapter to enter the text → tap "Read aloud" — **the very first sentence speaks**;
4. No "no narrator set" dialog;
5. After upgrading and reopening, no "page not found" (fixed in 1.6.8i/j);
6. If speed is wrong, change the reader's "Settings → Speed"; do **not** touch the MultiTTS main-screen slider (it has no effect on the reader).

---

## 5. FAQ

| Symptom | Cause / fix |
|---|---|
| Version shows only `1.6.8` | Normal. h/i/j/k/l/m are internal build codes, not part of `versionName`; confirm the version from the install time or which of the paths above you took |
| Slow speed, system/MultiTTS slider does nothing | The reader calls `setSpeechRate(app setting)` per sentence, overriding the engine default; change the reader's own "Speed" |
| Dialog "no narrator set" | In the reader settings pick Xiaoxiao / Guy; confirm the preferred engine is MultiTTS; confirm you are on 1.6.8m |
| "Page not found" after upgrade | Fixed in 1.6.8i/j; if it still appears, tap "Choose folder" to re-enter the library, or confirm you installed 1.6.8m |
| Voice/speed lost after clearing data | Normal — clearing data wipes saved state; redo section 3.2. Default speed is now 2.0× |
| Voice dropdown is empty | MultiTTS never opened / wrong voice pack path / storage permission not granted; redo section 1 steps 4–5 or section 2 step 3 |
| Cannot install on old Android (4.4 / 5.0) | 1.6.8m requires Android 7.0+; old devices use the legacy build with a different voice setup — do not mix |

---

## 6. Uninstall / change engine

Before uninstalling MultiTTS, **change the system preferred TTS to another engine first** (e.g. iFlytek or the system one), otherwise the reader points at a missing engine and reads aloud silently. The voice pack in `Android/data/org.nobody.multitts/files/voice/` is wiped by the system when MultiTTS is uninstalled; push it again after reinstalling.

---

## 7. Reference state of five installed devices (2026-12-16)

| Device | Version | Notes |
|---|---|---|
| Huawei tablet BAH2-AL10 | 1.6.8m | fresh-install scenario verified, first sentence speaks |
| A8 | 1.6.8m | voice pack + books configured |
| OPPO | 1.6.8m | system rate 400 / pitch 100 |
| Huawei phone MHA-TL00 | 1.6.8m | same settings |
| vivo V2134A | 1.6.8m | — |
