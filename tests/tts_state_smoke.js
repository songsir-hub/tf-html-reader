/* Node smoke test for assets/tts_bridge.js.
   Run: node tests/tts_state_smoke.js
   Mocks just enough DOM to prove the invariants that matter on device:
     1. the native engine keeps a WINDOW of sentences queued, so audio
        continuity does NOT depend on the UI thread delivering onDone promptly
     2. stop is idempotent and immediately silences the engine
     3. late / unknown onend callbacks cannot advance or resurrect playback
     4. restart, speed changes and language sessions still behave
*/
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const WINDOW = 2;

function el(extra) {
  const o = {
    id: '', textContent: '', innerHTML: '', className: '', value: '',
    style: {}, _attrs: {}, _ev: {},
    appendChild: function () {},
    setAttribute: function (k, v) { o._attrs[k] = v; },
    getAttribute: function (k) {
      return o._attrs[k] === undefined ? null : o._attrs[k];
    },
    addEventListener: function (t, fn) { o._ev[t] = fn; },
    querySelector: function () { return null; },
    querySelectorAll: function () { return []; }
  };
  Object.assign(o, extra || {});
  return o;
}

function makeHost(lang) {
  const play = el(), stopBtn = el(), prog = el(), now = el();
  return el({
    _attrs: { 'data-lang': lang },
    querySelector: function (s) {
      if (s === '.__tf_play') return play;
      if (s === '.__tf_stop') return stopBtn;
      if (s === '.__tf_prog i') return prog;
      if (s === '.__tf_now') return now;
      return el();
    }
  });
}

const hosts = [makeHost('zh'), makeHost('en')];
const speedSel = el({ value: '1' });
const voiceSel = el({ value: '' });
const bar = el({
  querySelector: function (s) {
    if (s === '#__tf_speed') return speedSel;
    if (s === '#__tf_voice') return voiceSel;
    return el();
  },
  querySelectorAll: function (s) { return s === '.__tf_sess' ? hosts : []; }
});

const paragraphs = [
  el({ textContent: '这是第一段中文内容，用来验证朗读状态机能否逐句推进。', className: 'p1' }),
  el({ textContent: '这是第二段中文内容，用来验证停止按钮是否真的有效。', className: 'p2' }),
  el({ textContent: 'This is an English paragraph for the second session.', className: 'p3' })
];

const body = el({
  innerText: paragraphs.map(function (p) { return p.textContent; }).join(' '),
  querySelectorAll: function () { return paragraphs; }
});

const document = {
  readyState: 'complete',
  head: el(),
  body: body,
  createElement: function (tag) { return tag === 'div' ? bar : el(); },
  getElementById: function (id) { return id === '__tf_tts_bar' ? bar : null; },
  getElementsByTagName: function () { return []; },
  querySelector: function () { return null; },
  addEventListener: function () {}
};

const calls = { speak: [], cancels: 0, states: [] };
const AndroidTts = {
  speak: function (id, text, lang, rate) { calls.speak.push({ id: id, text: text, lang: lang, rate: rate }); },
  cancel: function () { calls.cancels++; },
  pause: function () {}, resume: function () {},
  getVoices: function () { return '[]'; },
  setVoice: function () {},
  onState: function (s) { calls.states.push(s); }
};

const sandbox = {
  document: document, console: console, JSON: JSON, Math: Math,
  setTimeout: setTimeout, clearTimeout: clearTimeout,
  addEventListener: function () {},
  AndroidTts: AndroidTts
};
sandbox.window = sandbox;

const src = fs.readFileSync(path.join(__dirname, '..', 'assets', 'tts_bridge.js'), 'utf8');
vm.runInNewContext(src, sandbox, { filename: 'tts_bridge.js' });

setTimeout(function () {
  try {
    assert.strictEqual(typeof sandbox.__tfStart, 'function', 'bridge hooks missing');
    assert.strictEqual(typeof sandbox.__tfStopAll, 'function', 'stop hook missing');
    assert.ok(sandbox.speechSynthesis, 'speechSynthesis shim missing');

    /* start: a whole WINDOW is queued in one go */
    sandbox.__tfStart('zh');
    assert.strictEqual(calls.speak.length, WINDOW,
                       'start must queue a full window, not one sentence');
    const firstId = calls.speak[0].id;
    const secondId = calls.speak[1].id;
    assert.ok(/中文|验证|这是/.test(calls.speak[0].text), 'zh session reads zh text');
    assert.strictEqual(calls.speak[0].rate, 1.0, 'default rate is 1.0x');
    /* Fewer sentences = fewer JS<->Java round trips = no audible gaps. */
    assert.ok(/第二段/.test(calls.speak[1].text),
              'a comma must not split one paragraph into two utterances');

    /* head finishes: the buffer is already in the engine, no new speak needed */
    const statesBefore = calls.states.length;
    sandbox.__ttsEvent(firstId, 'end');
    assert.strictEqual(calls.speak.length, WINDOW,
                       'onend tops up the window, it must not add a third sentence');
    assert.strictEqual(calls.states.length, statesBefore,
                       'native status must not be re-sent on every sentence');

    /* unknown / non-head callbacks are ignored */
    const beforeUnknown = calls.speak.length;
    sandbox.__ttsEvent('unknown-id', 'end');
    assert.strictEqual(calls.speak.length, beforeUnknown,
                       'unknown utterance id must be ignored');

    /* stop: engine cancelled, queue cleared */
    const cancelsBefore = calls.cancels;
    sandbox.__tfStopAll();
    assert.ok(calls.cancels > cancelsBefore, 'stop must cancel the native engine');
    const afterStop = calls.speak.length;

    /* late callback must not resurrect playback */
    sandbox.__ttsEvent(secondId, 'end');
    assert.strictEqual(calls.speak.length, afterStop,
                       'late onend must NOT advance after stop');
    sandbox.__tfStopAll();
    assert.strictEqual(calls.speak.length, afterStop, 'stop must be idempotent');

    /* restart from the beginning */
    sandbox.__tfStart('zh');
    assert.strictEqual(calls.speak.length, afterStop + WINDOW,
                       'restart re-queues a full window');
    assert.strictEqual(calls.speak[afterStop].text, calls.speak[0].text,
                       'restart goes back to the first sentence');

    /* speed change rebuilds the window at the new rate */
    const beforeRate = calls.speak.length;
    speedSel.value = '2';
    speedSel._ev.change();
    assert.strictEqual(calls.speak.length, beforeRate + WINDOW,
                       'speed change rebuilds the whole window');
    assert.strictEqual(calls.speak[beforeRate].rate, 1.25, 'rate index 2 -> 1.25x');
    assert.strictEqual(calls.speak[beforeRate].text, calls.speak[beforeRate - WINDOW].text,
                       'speed change re-reads the current sentence');

    /* english session is separate (only 1 chunk -> a window of 1) */
    sandbox.__tfStart('en');
    const enCall = calls.speak[calls.speak.length - 1];
    assert.strictEqual(enCall.lang, 'en-US', 'en session uses en-US');
    assert.ok(/English|paragraph/.test(enCall.text), 'en session reads en text');

    /* Clear the watchdog so the Node process exits immediately. */
    sandbox.__tfStopAll();

    console.log('PASS: reader state machine (window=' + WINDOW + ') | speaks=' +
                calls.speak.length + ' cancels=' + calls.cancels +
                ' states=' + calls.states.length);
  } catch (e) {
    console.error('FAIL:', e.message);
    process.exit(1);
  }
}, 700);
