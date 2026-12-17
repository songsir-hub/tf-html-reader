# 博雅阅读器 + MultiTTS 中英4音 · 全新安装教程

> English: [`en/multitts-install-guide.md`](en/multitts-install-guide.md)

> 适用：阅读器 **1.6.8m**（界面显示 `1.6.8` 是正常的，m 只是内部构建代号）、MultiTTS 1.8.1、Android 7.0 及以上。
> 这套方案取代旧的「TTS Server + 微软翻译插件」方案；旧教程 `installation-and-tts.md` 已过时。

---

## 0. 先准备三个文件

| 用途 | 文件 | 本机路径 |
|---|---|---|
| 阅读器 | `boya-reader.apk` | `D:\tools\tf-html-reader\_apk168m\boya-reader.apk` |
| 朗读引擎 | `MultiTTS.1.8.1.Release.apk` | `D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\交付包\分包-中英4音\MultiTTS.1.8.1.Release.apk` |
| 音色包 | 整个 `_push_中英4音` 文件夹（122 个文件，约 191 MB） | `D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\_push_中英4音\` |

阅读器 APK 的 SHA256：`98d528ec3efc6a04d4cf59768cef0f33edd89b6d6f523ccb508488f6c1f16bbd`。

---

## 1. 手机端手工安装（不用电脑）

适合：能在手机上直接点 APK 安装、且系统允许访问 `Android/data` 的机型。

1. 把上面三个文件传到手机，比如放进了「下载」目录（数据线复制、QQ/微信文件传输助手都可以）。
2. **先装阅读器**：点 `boya-reader.apk` → 提示「未知来源应用」时，按系统引导给文件管理器/QQ/微信「安装未知应用」权限 → 安装。
3. **再装 MultiTTS**：点 `MultiTTS.1.8.1.Release.apk` → 同样允许未知来源 → 安装。
4. 打开一次 MultiTTS：若弹「访问照片、媒体内容和文件」，点**始终允许**。
5. **放音色包**：用文件管理器进入 `_push_中英4音` 文件夹，**全选里面的 122 个文件**复制到：
   ```
   内部存储/Android/data/org.nobody.multitts/files/voice/
   ```
   目录不存在就先建好（`Android/data/org.nobody.multitts/files/voice`）。

> **Android 11 及以上注意**：系统限制普通文件管理器写入 `Android/data`，这一步很可能复制失败。遇到就改走第 2 节的电脑 ADB 方式，这是最稳的。

---

## 2. 电脑 ADB 一键安装（推荐，老机型/新机型都稳）

### 2.1 手机端准备

1. 数据线连电脑，USB 模式选「**传输文件 / MTP**」，不要只选充电。
2. 设置 → 关于手机 → 连点「版本号」7 次，打开**开发者选项**。
3. 开发者选项里打开 **USB 调试**（有「仅充电模式下允许 ADB 调试」也打开）。
4. 手机解锁，弹「允许 USB 调试」时点**确定**（可勾选一律允许）。

### 2.2 电脑端准备

电脑装好 `adb`（Android platform-tools），命令行里先确认：

```bash
adb devices
```

- 显示 `device` → 正常；
- 显示 `unauthorized` → 手机解锁后重新点允许弹窗；
- 列表为空 → 检查 USB 调试 / 驱动 / 数据线。

### 2.3 依次执行（把路径换成你实际放文件的位置）

```bash
# 1) 阅读器
adb install -r "D:\tools\tf-html-reader\_apk168m\boya-reader.apk"

# 2) MultiTTS
adb push "D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\交付包\分包-中英4音\MultiTTS.1.8.1.Release.apk" /data/local/tmp/multitts.apk
adb shell pm install -r /data/local/tmp/multitts.apk

# 3) 音色包（注意末尾的 /. 表示复制目录里的全部内容）
adb shell mkdir -p /sdcard/Android/data/org.nobody.multitts/files/voice
adb push "D:\AI\workbuddy\博雅软件\手机离线语音-MultiTTS\_push_中英4音\." /sdcard/Android/data/org.nobody.multitts/files/voice/

# 4) 设为系统首选 TTS 引擎 + 语速/音高（大部分机型可写）
adb shell settings put secure tts_default_synth org.nobody.multitts
adb shell settings put secure tts_default_rate 400
adb shell settings put secure tts_default_pitch 100

# 5) 打开 MultiTTS，确认 4 个音色出现
adb shell am start -n org.nobody.multitts/.ui.main.MainActivity
```

> 第 4 步在部分机型（如 OPPO ColorOS）会被系统拒绝写入。这时就在手机**设置 → 文字转语音/朗读内容**里手动把首选引擎选成 **MultiTTS**，语速滑条往右调，音高保持默认。系统语速对阅读器朗读影响很小，真正管速度的是 App 内的语速档。

---

## 3. 手机端必须做的设置

### 3.1 系统首选引擎

设置 → 辅助功能 / 其他设置 → **文字转语音（TTS）/ 朗读内容** → 首选引擎 → 选 **MultiTTS**。
若这里没有 MultiTTS，先确认第 1/2 步装好了、并且已经打开过一次。

### 3.2 阅读器里的音色和语速（关键）

打开博雅阅读器 → 工具栏 **⚙ 设置** → 首选项：

| 项 | 建议值 |
|---|---|
| 中文音色 | `microsoft_zh-CN-XiaoxiaoNeural`（晓晓） |
| 英文音色 | `microsoft_en-US-GuyNeural`（Guy） |
| 语速 | `2.0×`（嫌慢可选 `3.0×`） |

**为什么要手动选一次**：MultiTTS 没有"系统默认旁白人"，新装 / 清数据后如果一直留着「自动」，首句容易弹「未设置旁白发音人」。1.6.8m 已内置自动兜底，但显式选一次音色最保险。选完会自动记住，不用每次重选。

---

## 4. 验证清单（装完逐条对）

1. MultiTTS 主界面能看到 **晓晓 / 云希 / Aria / Guy** 四个音色；
2. 阅读器「选目录」里能看到书库文件（几千本也正常）；
3. 打开任意书 → 点章节进入正文 → 点「朗读」，**第一句就出声**；
4. 不弹「未设置旁白发音人」；
5. 升级后重新打开，不出现「没找到这个页面」（1.6.8i/j 已修）；
6. 语速不对时，改阅读器「设置 → 语速」，**不要**去调 MultiTTS 主界面的滑条（对阅读器无效）。

---

## 5. 常见问题

| 现象 | 原因 / 处理 |
|---|---|
| 界面版本只显示 `1.6.8` | 正常。h/i/j/k/l/m 是内部构建代号，不写进 `versionName`；确认版本看安装时间或在上面四个路径里取的包 |
| 语速慢，调系统/MultiTTS 没用 | 阅读器每句调用 `setSpeechRate(App 档位)`，会覆盖引擎默认；请改阅读器内「语速」 |
| 弹「未设置旁白发音人」 | 回阅读器设置里把中文/英文音色选成晓晓/Guy；确认首选引擎是 MultiTTS；确认阅读器是 1.6.8m |
| 升级后打开报「没找到这个页面」 | 1.6.8i/j 已修复；若仍出现，点「选目录」重新进入书库一次，或确认装的是 1.6.8m |
| 清过数据后音色/语速丢了 | 正常，清数据会清掉存档；重新按第 3.2 节选一次。默认语速已改为 2.0× |
| 音色下拉是空的 | MultiTTS 没打开过 / 音色包路径不对 / 存储权限没给；按第 1 节第 4–5 步或第 2 节第 3 步重做 |
| 老安卓（4.4 / 5.0）装不上 | 1.6.8m 要求 Android 7.0+；老机请用历史 legacy 版，音色方案也不同，不要混用 |

---

## 6. 卸载 / 换引擎

要卸载 MultiTTS 前，**先把系统首选 TTS 改回别的引擎**（如讯飞/系统自带），否则阅读器会指向一个不存在的引擎，朗读会无声。音色包放在 `Android/data/org.nobody.multitts/files/voice/`，卸载 MultiTTS 时会被系统一并清掉，重装需再推送一次。

---

## 7. 五台已装设备参考状态（2026-12-16）

| 设备 | 版本 | 备注 |
|---|---|---|
| 华为平板 BAH2-AL10 | 1.6.8m | 新装场景已验证首句出声 |
| A8 | 1.6.8m | 音色包 + books 已配好 |
| OPPO | 1.6.8m | 系统语速 400 / 音高 100 |
| 华为手机 MHA-TL00 | 1.6.8m | 同上 |
| vivo V2134A | 1.6.8m | — |
