/* v1.3.9 verification: "后台播放" (formerly 息屏播放 / 黑屏朗读).
 * Run: node tests/verify_blackout.js
 *
 * Three things Song reported, each pinned to real shipped code:
 *   1. Normal reading must NOT black out -> default keeps the screen on.
 *   2. The old 息屏播放 toggle did nothing visible -> now the native switch
 *      really covers the screen AND holds a partial wake lock so sound keeps
 *      going; the in-page button and the toolbar button stay in sync.
 *   3. 新概念英语 / 有声书库 (self-player pages) had NO toggle and DID black
 *      out -> the native toolbar switch is global, and MEDIA_WATCH_JS reports
 *      <audio> playback to the activity on pages where no bridge is injected.
 *
 * MEDIA_WATCH_JS is extracted from the REAL Java source and executed in a VM,
 * so a broken/renamed injected script fails here instead of on the phone.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const R = (p) => fs.readFileSync(path.join(__dirname, '..', p), 'utf8');
const main = R('src/song/tools/tfreader/MainActivity.java');
const bridgeJava = R('src/song/tools/tfreader/TtsBridge.java');
const js = R('assets/tts_bridge.js');
const manifest = R('AndroidManifest.xml');

/* ---------- 1. one global switch, on every page ---------- */
assert.ok(/btnBlackout = addButton\(bar, I18n\.t\(R\.string\.btn_blackout\),/.test(main),
  'toolbar must expose a localized background-playback button (visible on reading AND self-player pages)');
assert.ok(/btnBlackout\.setText\(on \? I18n\.t\(R\.string\.btn_blackout_on\) : I18n\.t\(R\.string\.btn_blackout\)\)/.test(main),
  'switch must show its localized on/off state');
/* Comments legitimately quote the OLD name when explaining the regression, so
   only assert on what the user can actually see on screen. */
const stringsZh = R('res/values-zh-rCN/strings.xml');
assert.ok(js.indexOf('>息屏播放</button>') < 0 &&
          js.indexOf("'息屏播放 ✓'") < 0 &&
          main.indexOf('"息屏播放"') < 0 &&
          /<string name="btn_blackout">后台播放<\/string>/.test(stringsZh),
  'old 息屏播放 wording must be gone, localized 后台播放 resource present');
assert.ok(/setBlackoutMode\(!blackoutMode\)/.test(main), 'button must toggle the mode');
assert.ok(/if \(blackoutMode\) \{ setBlackoutMode\(false\); return; \}/.test(main),
  'Back must wake the screen first instead of exiting the book');
assert.ok(/v\.setBackgroundColor\(0xFF000000\)/.test(main) &&
          /decor\.addView\(v,/.test(main),
  'switch must really cover the screen, not just clear FLAG_KEEP_SCREEN_ON');

/* ---------- 2. keep playing after the screen turns off ---------- */
assert.ok(/android\.os\.PowerManager\.PARTIAL_WAKE_LOCK/.test(main),
  '后台播放 must hold a partial wake lock so audio/TTS survives screen-off');
assert.ok(/android\.permission\.WAKE_LOCK/.test(manifest),
  'WAKE_LOCK permission missing from manifest');
assert.ok(/holdPlaybackWakeLock\(false\);/.test(main) &&
          main.indexOf('holdPlaybackWakeLock(false);', main.indexOf('protected void onDestroy()')) > 0,
  'wake lock must be released on destroy');
/* 2026-12-08: the per-page keep-on request is LATCHED while a session is
   playing (so a TTS-Server 401 retry flap cannot momentarily drop the flag and
   sleep the screen mid-reading). The latch still obeys the global blackout
   switch -- `!blackout` remains the decisive override. Accept either the
   original `keepOn && !blackout` or the latched `(readingLatched || keepOn) && !blackout`. */
assert.ok(
  /effective = \(readingLatched \|\| keepOn\) && !blackout/.test(bridgeJava) ||
  /effective = keepOn && !blackout/.test(bridgeJava),
  'TtsBridge effective keep-on must be gated by !blackout (latch ok, blackout always wins)');
assert.ok(/if \(effective\) w\.addFlags/.test(bridgeJava),
  'TtsBridge must let the global switch override per-page keep-on requests');
assert.ok(/readingLatched/.test(bridgeJava) && /engineIdle\(\)/.test(bridgeJava),
  'keep-on latch must only release when the engine has no live utterance (401-retry flap safe)');
assert.ok(/@JavascriptInterface\s+public void setBlackout\(boolean on\)/.test(bridgeJava),
  'setBlackout must be reachable from the injected bridge button');
assert.ok(/window\.__tfSetBlackout = function \(on\)/.test(js) &&
          /AndroidTts\.setBlackout/.test(js),
  'in-page button must call the same native switch');
assert.ok(/__tfSetBlackout&&window\.__tfSetBlackout\(/.test(main),
  'native switch must mirror its state back into the in-page button');
assert.ok(/UI_TXT\.blackoutOn : UI_TXT\.blackout/.test(js), 'in-page button label must use the localized labels');
assert.ok(/setScreenLock\(playing\)/.test(js),
  'page must only report playback state; the native switch decides the flag');

/* ---------- 3. self-player pages report audio playback ---------- */
assert.ok(/MEDIA_WATCH_JS/.test(main) && /safeJs\(MEDIA_WATCH_JS\)/.test(main),
  'media watcher must be injected on every finished page');
assert.ok(/onPageFinished[\s\S]{0,900}safeJs\(MEDIA_WATCH_JS\)/.test(main),
  'media watcher must be injected from onPageFinished');

const start = main.indexOf('private static final String MEDIA_WATCH_JS');
assert.ok(start > 0, 'MEDIA_WATCH_JS constant not found');
const stop = main.indexOf('\n    private ', start + 10);
assert.ok(stop > start, 'MEDIA_WATCH_JS block end not found');
const block = main.slice(start, stop);
const parts = Array.from(block.matchAll(/"((?:[^"\\]|\\.)*)"/g))
  .map((m) => m[1].replace(/\\"/g, '"').replace(/\\\\/g, '\\'));
const injected = parts.join('');
assert.ok(injected.length > 200, 'MEDIA_WATCH_JS extraction produced too little JS');
assert.ok(injected.indexOf('self-player') >= 0, 'watcher must gate on self-player meta');
assert.ok(injected.indexOf('setScreenLock') >= 0, 'watcher must report to AndroidTts');
assert.ok(!/=>|\bconst\b|\blet\b/.test(injected),
  'watcher must stay ES5 for the Chromium 33 legacy phone');

function runWatcher(meta, audios) {
  const calls = [];
  const bound = [];
  const sandbox = {
    document: {
      querySelector: function () { return meta ? {} : null; },
      getElementsByTagName: function (t) { return t === 'audio' ? audios : []; }
    },
    AndroidTts: { setScreenLock: function (v) { calls.push(v); } },
    setInterval: function () { return 0; }
  };
  sandbox.window = sandbox;
  for (const a of audios) {
    a.addEventListener = function (ev) { bound.push(ev); };
  }
  vm.runInNewContext(injected, sandbox, { filename: 'MEDIA_WATCH_JS' });
  return { calls, bound };
}

let r = runWatcher(false, [{ paused: false, ended: false }]);
assert.deepStrictEqual(r.calls, [],
  'watcher must be a no-op on ordinary reading pages (would fight the TTS bridge)');
console.log('PASS  watcher is inert on non-self-player pages');

r = runWatcher(true, [{ paused: false, ended: false }]);
assert.deepStrictEqual(r.calls, [true],
  'playing audio on a self-player page must request keep-screen-on');
assert.ok(r.bound.indexOf('play') >= 0 && r.bound.indexOf('pause') >= 0 &&
          r.bound.indexOf('ended') >= 0,
  'watcher must listen to play/pause/ended (capture, media events do not bubble)');
console.log('PASS  self-player playback keeps the screen on');

r = runWatcher(true, [{ paused: true, ended: false }]);
assert.deepStrictEqual(r.calls, [false],
  'paused audio must release keep-screen-on');
console.log('PASS  paused audio releases the screen lock');

/* ---------- 4. version ---------- */
const VC = (manifest.match(/android:versionCode="([0-9]+)"/) || [])[1];
const VN = (manifest.match(/android:versionName="([^"]+)"/) || [])[1];
/* The three-language, follow-along feature set landed in 1.5.0; later releases
   are allowed, older ones are not. Pin the FLOOR, never one exact string --
   otherwise every future bump breaks an unrelated guard. */
const _vm = (VN || '').split('.').map(Number);
const _atLeast150 = _vm[0] > 1 || (_vm[0] === 1 && _vm[1] >= 5);
assert.ok(VC && Number(VC) >= 29 && _atLeast150,
  `version must be at least 1.5.0 (got ${VN} / vc ${VC})`);
console.log(`PASS  manifest is ${VN} / versionCode ${VC}`);

console.log('\nALL PASS');
