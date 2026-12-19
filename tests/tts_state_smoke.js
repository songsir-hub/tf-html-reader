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

/* 2026-12-09：WINDOW 2→3（卡顿修复②）；2026-12-16：3→1（重复朗读根治，串行发段）。
   守卫这里必须与源码同步，否则"断言通过"和"实际行为"会脱节。
   若以后再调 WINDOW，只改这一个数字。 */
const WINDOW = 1;

function el(extra) {
  const o = {
    id: '', textContent: '', innerHTML: '', className: '', value: '',
    style: {}, _attrs: {}, _ev: {},
    appendChild: function () {},
    setAttribute: function (k, v) { o._attrs[k] = v; },
    getAttribute: function (k) {
      return o._attrs[k] === undefined ? null : o._attrs[k];
    },
    hasAttribute: function (k) { return o._attrs[k] !== undefined; },
    removeAttribute: function (k) { delete o._attrs[k]; },
    parentElement: null,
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
  el({ textContent: '这是第三段中文内容，用来验证序列朗读能否自动切换到英文。', className: 'p4' }),
  /* 2026-12-09：WINDOW 提到 3 后，中文段数必须 > WINDOW，否则"排满窗口"和
     "补一句"这两个断言就没有余量可验证（一次全排完，onend 后无处可补）。 */
  el({ textContent: '这是第四段中文内容，用来验证窗口补位是否继续推进。', className: 'p5' }),
  el({ textContent: '这是第五段中文内容，用来验证长段落朗读不会中途断开。', className: 'p6' }),
  el({ textContent: 'This is an English paragraph for the second session.', className: 'p3' })
];

/* A teaser <p> that duplicates the body's second paragraph must be skipped so
   the same sentence is not read twice. Nest it under a plain wrapper and mark
   the parent as already collected by the walk. */
const bodyDup = el({ textContent: '这是第二段中文内容，用来验证停止按钮是否真的有效。', className: 'dup' });
const teaserParent = el();
teaserParent.setAttribute('data-tf-collected', '1');
bodyDup.parentElement = teaserParent;
/* 2026-12-09：这里原来是手工列举 paragraphs[0..3]，一旦 paragraphs 增删，
   索引就会错位（本轮加中文段后英文段被挤出列表，导致 en 会话零 chunk）。
   改为"全部段落，但把重复的 teaser 插在第二位"——与原来的语义一致
   （teaser 紧跟在首段之后，用于验证去重），且不再依赖硬编码下标。 */
const allParagraphs = [paragraphs[0], bodyDup].concat(paragraphs.slice(1));

const body = el({
  innerText: paragraphs.map(function (p) { return p.textContent; }).join(' '),
  querySelectorAll: function () { return allParagraphs; }
});

const docListeners = {};
const document = {
  readyState: 'complete',
  head: el(),
  body: body,
  documentElement: { clientHeight: 800 },
  createElement: function (tag) { return tag === 'div' ? bar : el(); },
  getElementById: function (id) { return id === '__tf_tts_bar' ? bar : null; },
  getElementsByTagName: function () { return []; },
  querySelector: function () { return null; },
  querySelectorAll: function () { return []; },
  addEventListener: function (t, fn) { docListeners[t] = fn; }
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

/* 2026-12-09：测试体改为 async，因为 setRate 现在带 300ms 防抖，
   语速相关断言必须等防抖落地。sleep 用真定时器即可（本测试本来就在
   setTimeout 里跑，不追求零等待）。 */
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

setTimeout(async function () {
  try {
    assert.strictEqual(typeof sandbox.__tfStart, 'function', 'bridge hooks missing');
    assert.strictEqual(typeof sandbox.__tfStopAll, 'function', 'stop hook missing');
    assert.ok(sandbox.speechSynthesis, 'speechSynthesis shim missing');

    /* v1.3.4: a single tap must never start reading -- it belongs to links and
       TOC jumps. The bridge registers its click listener in the capture phase. */
    const beforeTap = calls.speak.length;
    if (typeof docListeners.click === 'function') {
      docListeners.click({ target: { closest: () => null }, clientX: 12, clientY: 12 });
    }
    assert.strictEqual(calls.speak.length, beforeTap,
                       'a single tap must not start reading');

    /* start: a whole WINDOW is queued in one go */
    sandbox.__tfStart('zh');
    assert.strictEqual(calls.speak.length, WINDOW,
                       'start must queue a full window, not one sentence');
    const firstId = calls.speak[0].id;
    assert.ok(/中文|验证|这是/.test(calls.speak[0].text), 'zh session reads zh text');
    /* 2026-12-16 Song: default rate tier changed 1.0x -> 2.0x (RATES index 5). */
    assert.strictEqual(calls.speak[0].rate, 2.0, 'default rate is 2.0x');
    /* Fewer sentences = fewer JS<->Java round trips = no audible gaps. */
    assert.ok(/这是第一段中文内容，/.test(calls.speak[0].text),
              'a comma must not split one paragraph into two utterances');

    /* head finishes: route() shifts it and tops the window back up to WINDOW.
       Because fillWindow() targets a total of WINDOW in flight, the total
       number of enqueued utterances is UNCHANGED (3 stays 3, but the 3rd one
       was just enqueued in the shift+top-up, not the 2nd original). */
    const statesBefore = calls.states.length;
    const beforeOnend = calls.speak.length;
    sandbox.__ttsEvent(firstId, 'end');
    assert.strictEqual(calls.speak.length, beforeOnend + 1,
                       'onend shifts the head and tops up one more sentence');
    assert.strictEqual(calls.states.length, statesBefore,
                       'native status must not be re-sent on every sentence');
    const thirdId = calls.speak[calls.speak.length - 1].id;

    /* unknown / non-head callbacks are ignored */
    const beforeUnknown = calls.speak.length;
    sandbox.__ttsEvent('unknown-id', 'end');
    assert.strictEqual(calls.speak.length, beforeUnknown,
                       'unknown utterance id must be ignored');

    /* stop: engine cancelled, queue cleared. A callback for a top-up buffer
       sentence (no longer the head) must NOT advance or resurrect playback. */
    const cancelsBefore = calls.cancels;
    sandbox.__tfStopAll();
    assert.ok(calls.cancels > cancelsBefore, 'stop must cancel the native engine');
    const afterStop = calls.speak.length;
    sandbox.__ttsEvent(thirdId, 'end');
    assert.strictEqual(calls.speak.length, afterStop,
                       'non-head onend after stop must NOT advance');
    sandbox.__tfStopAll();
    assert.strictEqual(calls.speak.length, afterStop, 'stop must be idempotent');

    /* restart from the beginning */
    sandbox.__tfStart('zh');
    assert.strictEqual(calls.speak.length, afterStop + WINDOW,
                       'restart re-queues a full window');
    assert.strictEqual(calls.speak[afterStop].text, calls.speak[0].text,
                       'restart goes back to the first sentence');

    /* 2026-12-12 Song: "点了不出声但正文一直往下滚"回归守卫。
       合成失败/被 cancel（type='error'）不得推进进度、不得 top-up 下一句，
       否则引擎没出声、高亮和滚动却一路狂奔。error 应交由 watchdog 处理。 */
    const errHeadId = calls.speak[afterStop].id;
    const beforeErr = calls.speak.length;
    sandbox.__ttsEvent(errHeadId, 'error', 'synthesis-failed');
    assert.strictEqual(calls.speak.length, beforeErr,
                       'onError must NOT advance the queue (no silent scrolling)');

    /* speed change rebuilds the window at the new rate (must be done while the
       session is playing, since replayCurrent only re-fills an active session).
       2026-12-09：setRate 改为 300ms 防抖（scheduleReplay），所以这里必须
       等防抖窗口过去再断言。整个测试体已改为 async（见文件末尾的 main()）。 */
    const beforeRate = calls.speak.length;
    speedSel.value = '2';
    speedSel._ev.change();
    await sleep(450);
    assert.strictEqual(calls.speak.length, beforeRate + WINDOW,
                       'speed change rebuilds the whole window');
    assert.strictEqual(calls.speak[beforeRate].rate, 1.25, 'rate index 2 -> 1.25x');
    assert.strictEqual(calls.speak[beforeRate].text, calls.speak[beforeRate - WINDOW].text,
                       'speed change re-reads the current sentence');

    /* duplicate <p> must not be queued: the teaser <p> shares its text with p2
       but its parent is marked collected, so only the 2 unique zh paragraphs
       fill a window. No repeated text within the restart window. */
    const restartWindow = calls.speak.slice(afterStop, afterStop + WINDOW);
    const seen = {};
    for (const c of restartWindow) {
      if (c.lang === 'zh-CN') seen[c.text] = (seen[c.text] || 0) + 1;
    }
    const dupFound = Object.keys(seen).filter(k => seen[k] > 1);
    assert.strictEqual(dupFound.length, 0,
                       'the duplicated teaser paragraph must not be re-queued in one pass; got: ' + JSON.stringify(dupFound));
    /* 2026-12-09：原来这里写死 "2 个唯一句"（当时只有 2 段中文）。
       加了第 4/5 段之后，窗口内唯一句数随 WINDOW 变化。断言的真正意图是
       **窗口内句句不重复**（上面 dupFound 已覆盖），这里再核一次
       「唯一句数 == 窗口内中文句总数」，即零重复、零空洞。
       同时守住下限：窗口填满时唯一句数必须等于实际排入的中文句数。 */
    const zhInWindow = restartWindow.filter(c => c.lang === 'zh-CN').length;
    assert.strictEqual(Object.keys(seen).length, zhInWindow,
                       'every zh sentence in the restart window must be unique '
                       + '(unique=' + Object.keys(seen).length + ', zh=' + zhInWindow + ')');
    assert.ok(zhInWindow <= WINDOW,
              'the restart window cannot hold more than WINDOW zh sentences');

    /* stop everything before the sequence test */
    sandbox.__tfStopAll();
    /* 2026-12-09：等一拍再启 en 会话。setRate 的防抖定时器可能仍在路上，
       若它恰好在 __tfStart('en') 之后触发，会重建 zh 队列并抢到队尾，
       导致"最后一条 speak 是 zh"的取法误判。 */
    await sleep(400);

    /* english session is separate (only 1 chunk -> a window of 1) */
    const beforeEn = calls.speak.length;
    sandbox.__tfStart('en');
    const enSlice = calls.speak.slice(beforeEn);
    assert.ok(enSlice.length > 0, 'en session must enqueue at least one utterance');
    const enCall = enSlice[0];
    assert.strictEqual(enCall.lang, 'en-US', 'en session uses en-US');
    assert.ok(/English|paragraph/.test(enCall.text), 'en session reads en text');

    /* top toolbar "朗读" reads BOTH languages in sequence: zh window first,
       then zh finishes -> auto-advances to en, no manual second press. */
    sandbox.__tfStopAll();
    const beforeSeq = calls.speak.length;
    sandbox.__tfReadAll();
    assert.strictEqual(calls.speak.length, beforeSeq + WINDOW,
                       'readAll starts with a zh window');
    const seqZhs = calls.speak.slice(beforeSeq);
    assert.ok(seqZhs[0].lang === 'zh-CN' && seqZhs[seqZhs.length - 1].lang === 'zh-CN',
              'readAll begins with the zh session');
    /* Drain in enqueue order: fire 'end' on each queued id in turn. Because
       fillWindow appends top-ups at the very next array slot, walking the array
       sequentially always hits the current head, so the zh window drains,
       advances into en, and stops — exactly like the on-device callback stream. */
    let pos = 0, guard = 0;
    while (guard++ < 400) {
      if (beforeSeq + pos >= calls.speak.length) break;
      sandbox.__ttsEvent(calls.speak[beforeSeq + pos].id, 'end');
      pos++;
    }
    const afterSeq = calls.speak.length;
    const seqTail = calls.speak.slice(beforeSeq);
    assert.ok(seqTail.some(c => c.lang === 'en-US'),
              'readAll advances into the en session once zh is exhausted');
    const enTail = seqTail.filter(c => c.lang === 'en-US');
    assert.strictEqual(enTail.length, 1, 'en session has a single chunk, then stops');

    /* 2026-12-19 Song: 停止后按「朗读」（顶栏按钮 → __tfReadAll）要续读。
       验证：__tfReadAll 起读 → 念掉两句 → 停止 → 再按朗读，应从断点续，
       不是从章头 chunks[0] 重来。 */
    sandbox.__tfStopAll();
    const resumeBase = calls.speak.length;
    sandbox.__tfReadAll();
    assert.strictEqual(calls.speak.length, resumeBase + WINDOW,
                       'readAll queues a window');
    const r0 = calls.speak[resumeBase];
    assert.strictEqual(r0.text, calls.speak[beforeSeq].text,
                       'fresh readAll (no stop) still starts from chapter head');
    /* advance two sentences */
    sandbox.__ttsEvent(r0.id, 'end');
    const r1 = calls.speak[calls.speak.length - 1];
    sandbox.__ttsEvent(r1.id, 'end');
    const r2 = calls.speak[calls.speak.length - 1];
    /* stop mid-way: records the break point but does NOT reset it to 0 */
    sandbox.__tfStopAll();
    const afterStop2 = calls.speak.length;
    /* press 朗读 again -> must resume from where we stopped (r2), not head */
    sandbox.__tfReadAll();
    const resumed = calls.speak[afterStop2];
    assert.ok(resumed, 'resume queues a sentence');
    assert.strictEqual(resumed.text, r2.text,
                       'stop then 朗读 must resume at the break point, not restart');
    sandbox.__ttsEvent(resumed.id, 'end');
    sandbox.__ttsEvent(calls.speak[calls.speak.length - 1].id, 'end');

    /* Clear the watchdog so the Node process exits immediately. */
    sandbox.__tfStopAll();

    /* ---- scenario 2: the device ships no speech engine -------------------
       The host then stops injecting the bridge entirely, but a stale page or a
       manual injection could still load it. The bridge must bail out BEFORE it
       publishes any hook, so no bar is built and nothing is ever spoken. */
    const calls2 = { speak: 0, created: 0 };
    const doc2 = {
      readyState: 'complete',
      head: el(),
      body: el({ innerText: '正文', querySelectorAll: function () { return []; } }),
      createElement: function () { calls2.created++; return el(); },
      getElementById: function () { return null; },
      getElementsByTagName: function () { return []; },
      querySelector: function () { return null; },
      querySelectorAll: function () { return []; },
      addEventListener: function () {}
    };
    const enginelessTts = {
      speak: function () { calls2.speak++; },
      cancel: function () {}, pause: function () {}, resume: function () {},
      getVoices: function () { return '[]'; }, setVoice: function () {},
      onState: function () {},
      isEnginePresent: function () { return false; }
    };
    const sandbox2 = {
      document: doc2, console: console, JSON: JSON, Math: Math,
      setTimeout: setTimeout, clearTimeout: clearTimeout,
      addEventListener: function () {},
      AndroidTts: enginelessTts
    };
    sandbox2.window = sandbox2;
    vm.runInNewContext(src, sandbox2, { filename: 'tts_bridge.js' });
    assert.strictEqual(typeof sandbox2.__ttsEvent, 'undefined',
                       'no-engine: the bridge must not publish its event hook');
    assert.strictEqual(typeof sandbox2.__tfReadAll, 'undefined',
                       'no-engine: the bridge must not expose 朗读 to the toolbar');
    assert.strictEqual(calls2.created, 0, 'no-engine: no reading bar is built');
    assert.strictEqual(calls2.speak, 0, 'no-engine: nothing is spoken');

    /* ---- scenario 3: the host flag is already set ---------------------- */
    const sandbox3 = {
      document: doc2, console: console, JSON: JSON, Math: Math,
      setTimeout: setTimeout, clearTimeout: clearTimeout,
      addEventListener: function () {},
      AndroidTts: AndroidTts,
      __tfTtsUnavailable: 'no-engine'
    };
    sandbox3.window = sandbox3;
    vm.runInNewContext(src, sandbox3, { filename: 'tts_bridge.js' });
    assert.strictEqual(typeof sandbox3.__ttsEvent, 'undefined',
                       'flag set: the bridge must not start either');

    console.log('PASS: reader state machine (window=' + WINDOW +
                ') | speaks=' + calls.speak.length +
                ' cancels=' + calls.cancels +
                ' states=' + calls.states.length +
                ' (dedupe + seq covered)');
  } catch (e) {
    console.error('FAIL:', e.message);
    process.exit(1);
  }
}, 700);
