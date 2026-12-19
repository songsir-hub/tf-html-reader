/* 2026-12-19：TTS 引擎重建（restartEngine）后「同一句重复念」防回归。
   背景（华为 MultiTTS 实测断续+重复）：
   1) restartEngine 时 live 里的 id 若不被 cancelled，旧引擎 tts.stop() 后的
      onDone/onError 会以 suppressed=false 走到 complete → JS route 推进；
   2) onInit 后 Java 重放 waiting + 又回调 __tfEngineReady，同句被 JS 发两遍。
   本守卫同时锁定 Java 侧（cancelled / pendingRestart / replayed 单通道）与
   JS 侧（__tfEngineReady 存在且只给当前 head 重发一次）。
   用法：node tests/verify_engine_restart.js */
'use strict';
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const root = path.join(__dirname, '..');
const java = fs.readFileSync(path.join(root, 'src/song/tools/tfreader/TtsBridge.java'), 'utf8');
const js = fs.readFileSync(path.join(root, 'assets/tts_bridge.js'), 'utf8');

/* ---- Java 侧 ---- */
assert.ok(/private volatile boolean pendingRestart = false;/.test(java),
  'Java: 缺少 pendingRestart 代次标志');
assert.ok(/synchronized \(live\) \{\s*cancelled\.addAll\(live\);/.test(java),
  'Java: restartEngine 未把在途 id 记为 cancelled（旧引擎 onDone 会冒充完成）');
assert.ok(/synchronized \(waiting\) \{ waiting\.clear\(\); \}/.test(java),
  'Java: restartEngine 未清空 waiting（旧请求会在 onInit 后被重放）');
assert.ok(/pendingRestart = true;/.test(java) && /boolean wasRestart = pendingRestart;/.test(java),
  'Java: restartEngine 未设置 pendingRestart，onInit 无法区分是否重建');
assert.ok(/wasRestart && !replayed/.test(java),
  'Java: onInit 同时等待 waiting 重放和 __tfEngineReady（同句双发）');

/* 只有在 waiting 没东西可重放时才允许走 __tfEngineReady */
const idx = java.indexOf('wasRestart && !replayed');
assert.ok(idx > 0, 'Java: 缺少 wasRestart && !replayed 判定');
const seg = java.slice(idx, idx + 200);
assert.ok(seg.indexOf('__tfEngineReady') >= 0,
  'Java: __tfEngineReady 必须在 wasRestart && !replayed 条件下');

/* ---- JS 侧 ---- */
assert.ok(/window\.__tfEngineReady = function \(\)/.test(js), 'JS: 缺少 __tfEngineReady 钩子');
const hook = js.slice(js.indexOf('window.__tfEngineReady = function'));
const body = hook.slice(0, hook.indexOf('window.__tfStart = function'));
assert.ok(/if \(!s\.playing \|\| !s\.queue\.length\) continue;/.test(body),
  'JS: __tfEngineReady 未判会话是否在播');
assert.ok(/var h = s\.queue\[0\];/.test(body) && /makeUtt\(s, h\.idx\)/.test(body),
  'JS: __tfEngineReady 未重发当前 head');
assert.ok(/armWatchdog\(s\);/.test(body), 'JS: __tfEngineReady 重发后未重新武装 watchdog');
assert.ok(/h\.id = u\._id;/.test(body), 'JS: __tfEngineReady 未更新 head.id（route 匹配不到）');
/* 不能在这里再全量 resetQueue/fillWindow：那会把 queued 段再发一遍 */
assert.ok(!/fillWindow\(s\)/.test(body) && !/resetQueue\(s\)/.test(body),
  'JS: __tfEngineReady 不得 fillWindow/resetQueue（会双发整窗）');

console.log('PASS  engine restart: no double-speak (Java single-channel + JS head-only)');
