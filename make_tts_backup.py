# -*- coding: utf-8 -*-
"""生成 TTS Server 一键恢复备份包（plugins.json + list.json 打进 ZIP）。

原理（来自 TTS Server 源码 BackupRestoreViewModel.kt）：
  备份包 = ZIP，内部可含 plugins.json / list.json / speechRules.json / replaceRules.json
  恢复时按文件名后缀分发到对应 DAO。本脚本生成前两个。

用法：
  python make_tts_backup.py                    # 生成完整包（插件 + 晓晓配置）
  python make_tts_backup.py --plugin-only      # 只生成插件包（更保守）

输出：dist/微软语音-一键恢复包.zip
"""
from __future__ import annotations

import argparse
import json
import os
import time
import zipfile

TOOL_DIR = os.path.dirname(os.path.abspath(__file__))
DIST = os.path.join(TOOL_DIR, "dist")
PLUGIN_SRC = os.path.join(DIST, "ms_plugin.json")
OUT = os.path.join(DIST, "微软语音-一键恢复包.zip")

VOICE = "zh-CN-XiaoxiaoNeural"
DISPLAY = "晓晓"


def load_plugin() -> dict:
    with open(PLUGIN_SRC, encoding="utf-8") as f:
        data = json.load(f)
    if isinstance(data, list):
        data = data[0]
    # 备份里的 plugins.json 需要 userVars/defVars/order 等字段，源文件已齐全
    return data


def build_list(plugin_id: str) -> list:
    """构造 list.json：GroupWithSystemTts 列表。"""
    now = int(time.time() * 1000)
    group_id = now
    tts_id = now + 1
    entry = {
        "group": {
            "id": group_id,
            "name": "博雅神经语音",
            "order": 0,
            "isExpanded": True,
            "audioParams": {"speed": 0.0, "volume": 0.0, "pitch": 0.0},
        },
        "list": [{
            "id": tts_id,
            "displayName": DISPLAY,
            "groupId": group_id,
            "isEnabled": True,
            "order": 0,
            "config": {
                "#type": "tts",
                "speechRule": {
                    "target": 0,
                    "isStandby": False,
                    "specifiedStandbyId": None,
                    "tag": "",
                    "tagRuleId": "",
                    "tagName": "",
                    "tagData": {},
                    "configId": 0,
                },
                "audioParams": {"speed": 0.0, "volume": 0.0, "pitch": 0.0},
                "audioFormat": {"sampleRate": 24000, "bitRate": 2, "isNeedDecode": True},
                "source": {
                    "#type": "plugin",
                    "locale": "zh-CN",
                    "voice": VOICE,
                    "pluginId": plugin_id,
                    "speed": 1.0,
                    "volume": 1.0,
                    "pitch": 1.0,
                    "data": {},
                },
            },
        }],
    }
    return [entry]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--plugin-only", action="store_true")
    args = ap.parse_args()

    plugin = load_plugin()
    files = {"plugins.json": [plugin]}
    if not args.plugin_only:
        files["list.json"] = build_list(plugin["pluginId"])

    tmp = OUT + ".tmp"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
        for name, obj in files.items():
            z.writestr(name, json.dumps(obj, ensure_ascii=False))
    os.replace(tmp, OUT)
    print("OK:", OUT)
    print("contents:", ", ".join(files.keys()))
    print("size:", os.path.getsize(OUT))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
