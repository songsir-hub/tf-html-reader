# Effortless setup: get Microsoft neural voices into Boya Reader

> 2026-11-24 · **Private/custom route** (needs internet) — read "Risks and fallback" at the end first.

> **2026-12-18 positioning (read first)**: The official Boya Reader releases
> (PC / Android) treat **no-network, offline** as their core selling point.
> The officially recommended route is **MultiTTS offline natural voices**
> (see `multitts-install-guide.md`) plus iFlytek offline HD voices
> (see `offline-hd-voice-setup.md`) — both fully offline, text stays on device.
>
> **This guide (TTS Server + Microsoft neural voices) is for private /
> custom users only** — it requires installing TTS Server, importing the
> Microsoft Translator plugin, and **an internet connection** (text is
> sent to Microsoft). It is not part of the officially recommended route
> and is not shipped with public releases. If you don't need private
> customization, skip this page and use the MultiTTS offline voices instead.

## How it works (one sentence)

TTS Server has a built-in "backup / restore" feature. I pre-packaged the "Microsoft Translator plugin + Xiaoxiao voice configuration" into a single restore archive. Import it once and you **skip four steps: import plugin, create config, preview, save**.

Old flow: seven steps → now three:

| Old flow | Now |
|---|---|
| Install TTS Server | Install TTS Server (unchanged) |
| Import plugin JSON (HarmonyOS has a greyed-out trap) | **Import one ZIP restore pack** |
| New config → pick Microsoft Translator → pick voice → preview → save | (already inside the pack) |
| Turn off multi-voice rules | Confirm it is off (unchanged) |
| Set preferred engine in system settings | Pick TTS Server (unchanged) |
| Pick the voice in the reader | "Xiaoxiao" appears automatically |

## Steps

### 1. Install TTS Server

Use the `TTS-Server-v1.25.071413.apk` in the same folder. Open it once after installing so it initialises.

### 2. One-tap restore (the key step)

1. Open TTS Server → **three-dot menu** at the top right → **"Backup & restore"** (on some builds it is under "Settings → Backup & restore")
2. Tap **"Restore" / "Import"** → choose `微软语音-一键恢复包.zip` from the same folder
3. Follow the prompts; if it asks for a restart, restart TTS Server

Back on the main screen you should see:
- "Microsoft Translator" in the plugin list, enabled
- A **"Xiaoxiao"** entry in the system TTS list, enabled

> **HarmonyOS: the file appears greyed out and cannot be picked?** Copy the ZIP to the "Download" folder first, then pick it; or change TTS Server "Settings → File picker mode" to "Built-in file picker".

### 3. Set it as the system default engine

Phone Settings → Accessibility → Text-to-speech → Preferred engine → **TTS Server**.

Then open Boya Reader and choose "Xiaoxiao" directly in the voice dropdown.

## Changing or adding voices

The restore pack only contains Xiaoxiao (female). For Yunxi (male) and others:

- Open TTS Server → system TTS list → `+` at the bottom right → Add plugin TTS → Microsoft Translator → pick a voice → preview → save
- Or tell me and I will build another voice pack for you to import.

## Risks and fallback (please read)

1. **This route is experimental**: the pack was built by hand from the TTS Server source; fields and keys were verified item by item, but **I cannot run Android apps here for on-device verification**. If the import fails or there is no sound, fall back immediately to the old manual route — the seven-step flow in `安装与设置说明.md`, which has been verified on your phone.
2. **Restore may insert duplicates**: if you already imported the plugin or config manually, restoring again may create two "Microsoft Translator" or two "Xiaoxiao" entries. Harmless, but delete the old ones first, or use this pack on a fresh TTS Server install.
3. **Multi-voice must be off**: TTS Server top-right three-dot menu → turn off "Multi-voice (narration/dialogue)". Turning it on without rules reports "missing reading rules" — a trap you hit before.
4. **System settings may revert**: if "Listen to an example" is silent, or leaving and re-entering Settings flips back to iFlytek, use the old closing steps: disable the old iFlytek → reboot → set the preferred engine again.
5. **The yardstick**: judge by the "preview" inside TTS Server and by actual reading in Boya Reader — not by the system "Listen to an example" button alone.

## File list

- `TTS-Server-v1.25.071413.apk` — the engine itself
- `微软语音-一键恢复包.zip` — plugin + Xiaoxiao config (the core of this route, 3614 bytes)
- `安装与设置说明.md` — the verified old flow (fallback)
- `ms_plugin.json` / `ms_plugin.txt` — for importing the plugin alone (fallback)
