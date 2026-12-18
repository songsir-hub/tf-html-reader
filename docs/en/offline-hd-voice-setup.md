# Offline HD voices on Android: listen without any network

> 2026-12-10 · **Free and public.** Works with Boya Reader and with any other reader that uses the system TTS engine.
>
> This guide covers the **officially recommended offline route**: no internet, your text never leaves the device. The cloud neural-voice route (TTS Server) is **for private customization only, not the official recommended route** — it requires internet and sends your text to a third party; see [`neural-voice-setup.md`](neural-voice-setup.md) (English) or [`../neural-voice-setup.md`](../neural-voice-setup.md) (中文) for reference. The official recommendation is this offline path (MultiTTS / iFlytek offline).

## First, an honest picture of offline voice quality

Said upfront so you don't feel cheated after installing.

| Type | Typical example | Naturalness | Network | Where the text goes |
|---|---|---|---|---|
| Legacy concatenative voice | System "Chinese (China)" | Robotic | Not needed | Stays on device |
| **Offline HD voice** | iFlytek Xiaoyan, Xujiu, Xiaofeng | **Listenable, near-broadcast** | Not needed | **Stays on device** |
| Cloud neural voice | Microsoft Xiaoxiao, Yunxi | Near-human | **Internet required** | **Sent to Microsoft** |

**Offline HD sits between "robotic" and "human"**. It is clearly better than the default legacy voice — sentence breaks, stress and intonation are there — but still has an audible electronic flavour. What you get in exchange: **no network, text never leaves the device, no dropped connections, no dependency on a third-party service staying alive**.

If you want "80% of a real person", offline cannot do that; don't look for it here.

## How it works (one sentence)

On Android, speaking is provided by a **system-level TTS engine**, not by the reader app itself. So "changing the voice" = **changing the engine, or changing the voice pack inside the engine**; the reader just lists whatever the system reports.

That means: **install the engine and Boya Reader will pick it up automatically** — no setting needs to change.

## Steps (Android 11 and above)

### 1. Check the system version

Settings → About phone → Android version. This guide's engine package applies to **Android 11 or newer**; older devices (e.g. 4.4 / 5.0) use the 3.0 legacy engine, see the end of this page.

### 2. Download the right architecture

Unzip and pick according to the phone's CPU architecture:

| Phone shows | Choose |
|---|---|
| arm64 / aarch64 | **64-bit** (most devices since 2018) |
| armeabi-v7a / 32-bit | 32-bit |

**Typical symptom of the wrong architecture**: installation fails, or the app crashes on open. Just try the other build.

### 3. Install

Tap the APK and allow "install unknown apps".
**No icon appears on the home screen after install** — that is not a failure; a TTS engine does not need a UI.

### 4. Set it as the default engine

Settings → Accessibility (called "Assistive features" on some ROMs) → **Text-to-speech** (or "Speech output") → Preferred engine → choose **iFlytek Speech Engine**.

The exact path differs slightly on Huawei, Xiaomi and others; the fastest way is to search "text-to-speech" in the Settings search box.

### 5. Pick a voice and download its offline pack

Open the iFlytek engine settings and pick a speaker. **The first use of some voices requires downloading their offline voice pack** (tens to hundreds of MB); once downloaded it works offline.

**This step must be done while online**: after the pack is downloaded, it keeps working with the network off; but if you go offline before downloading it, that voice stays silent.

### 6. Verify

Type a sentence into the test box on the engine settings page, or just open Boya Reader and start reading aloud. If there is sound, it works.

## Configuring Boya Reader

After the engine is installed and set as default: open Boya Reader → Settings → Audio → the **Chinese voice / English voice** rows, pick one each.

> **What about English?** The iFlytek engine ships English speakers (e.g. John, Catherine) — select one. **Mixed-language books switch automatically per paragraph** — Chinese paragraphs use the Chinese voice, English paragraphs use the English voice (since v1.6.8).

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| iFlytek not in the engine list | Install failed / system too old | Settings → Apps, search "iFlytek" to confirm it exists; confirm Android 11+ |
| Install errors, or crashes on open | Wrong architecture | Try the other architecture build |
| Voice selectable but silent | Offline voice pack not downloaded | Go online, open the engine settings, download that voice's pack |
| Preferred engine reverts after leaving Settings | System settings rollback | Disable the old TTS engine (no need to uninstall) → reboot → set the preferred engine again |
| English read with a Chinese accent | English voice not picked, or no English pack in the engine | Assign a separate English voice in the reader settings |

## Older devices (Android 4.4 / 5.0)

These systems do not support the new engine; use **iFlytek Speech Engine 3.0** (package `com.iflytek.speechcloud`):

1. Install the 3.0 engine package
2. Settings → Text-to-speech → Preferred engine → iFlytek
3. If the test sentence plays, you are done

Note: on old devices the **voice list may be empty** (Android 4.4 cannot enumerate voices). In that case Boya Reader's voice dropdown shows only "Auto" and the engine picks a voice itself — reading aloud still works. This is a system limitation, not an app defect.

## How it relates to the online route (for reference)

The offline route (iFlytek / MultiTTS) is the **official recommendation** — no network, text stays on the device. The online route (TTS Server neural voices) exists only for **private customization**, is **not the official recommended route**, and is not what we ship publicly: it needs internet and sends text to a third party.

- **Everyday reading / what we recommend** → iFlytek / MultiTTS offline HD: low battery cost, no drops, text never leaves the device
- **Private customization only** → TTS Server (online) neural voices: closer to a real person, but text is sent to a third party

Boya Reader remembers the selected voice by name. **If the voice does not match after switching engines, pick it again in the settings** — voice names are not shared between engines.

## One honest note

The offline HD route carries **no uncertainty**: iFlytek is a legitimate commercial engine, the interface is standard Android TTS, and once installed it keeps working — it will not break because some third-party project shuts down.

The price is that it never reaches "near-human". The trade-off is on the table; pick what suits you.

---

*The engine described here is third-party software and is not affiliated with Boya Reader. Use your own judgement when installing; this document makes no guarantee about its behaviour.*
