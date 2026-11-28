/* Injected into every HTML page by LocalHttpServer.
   Two layers:
   1) A Web Speech API compatible shim over Android's native TextToSpeech, so a
      page that already ships blog-tts.js keeps working without modification.
   2) A blog-style reading bar (zh / en sessions, speed, voice, progress).

   Design rule: ONE utterance is ever in flight. Starting, pausing and stopping
   are idempotent state flips guarded by a generation token, never an attempt
   to revoke N already-queued utterances. */
(function () {
  'use strict';
  if (!window.AndroidTts) return;

  /* 0. no-engine guard: when the device ships no speech engine the host stops
     injecting this file at all and hides the read buttons. These two checks are
     belt-and-braces for paths that inject by hand or serve a cached page. */
  try {
    if (window.__tfTtsUnavailable) return;
    if (typeof window.AndroidTts.isEnginePresent === 'function' &&
        window.AndroidTts.isEnginePresent() === false) return;
  } catch (e) {}

  /* ============ 0. legacy WebView shims (Android 4.4 / Chromium 30-33) ======
     Android 4.4.4's WebView has no Element.closest / Element.matches, but the
     collectors, TOC binding and caret handling all rely on closest(). Without
     these shims one call would throw and silently kill the whole bridge. Only
     installed when the native method is missing, so modern devices are untouched. */
  if (typeof Element !== 'undefined' && !Element.prototype.matches) {
    Element.prototype.matches =
      Element.prototype.msMatchesSelector ||
      Element.prototype.webkitMatchesSelector ||
      function (sel) {
        var n = this, all, i;
        if (!n || n.nodeType !== 1) return false;
        try { all = (n.parentNode || document).querySelectorAll(sel); }
        catch (e) { return false; }
        for (i = 0; i < all.length; i++) { if (all[i] === n) return true; }
        return false;
      };
  }
  if (typeof Element !== 'undefined' && !Element.prototype.closest) {
    Element.prototype.closest = function (sel) {
      var el = this;
      while (el && el.nodeType === 1) {
        if (el.matches && el.matches(sel)) return el;
        el = el.parentNode;
      }
      return null;
    };
  }
  /* Does this WebView understand CSS custom properties? Android 4.4 does not.
     The reading-bar CSS below is written as var(--tf-*, fallback); without
     custom-property support every such declaration is dropped and the bar
     renders unstyled. */
  function cssVarSupported() {
    try {
      return !!(window.CSS && typeof window.CSS.supports === 'function' &&
                window.CSS.supports('color', 'var(--tf-probe)'));
    } catch (e) { return false; }
  }
  /* Rewrite var(--x, fallback) to the literal fallback for engines that lack
     custom properties. A var() with no fallback becomes 'inherit'. */
  function inlineCssVars(css) {
    if (cssVarSupported()) return css;
    return css
      .replace(/var\(\s*--[A-Za-z0-9_-]+\s*,\s*([^)]*)\)/g, '$1')
      .replace(/var\(\s*--[A-Za-z0-9_-]+\s*\)/g, 'inherit');
  }

  /* ===================== 1. Web Speech API shim ===================== */
  var map = {}, seq = 0, currentId = null, pausedU = null;

  function Utterance(text) {
    this.text = String(text == null ? '' : text);
    this.lang = 'zh-CN'; this.rate = 1; this.pitch = 1; this.volume = 1;
    this.voice = null;
    this.onstart = null; this.onend = null; this.onerror = null;
    this.onboundary = null; this.onpause = null; this.onresume = null;
    this._id = 'u' + (++seq);
    this._started = false;
  }
  window.SpeechSynthesisUtterance = Utterance;

  function fireStart(u) {
    if (!u || u._started) return;
    u._started = true;
    if (typeof u.onstart === 'function') { try { u.onstart({}); } catch (e) {} }
  }
  function fire(u, name, arg) {
    if (!u) return;
    var fn = u[name];
    if (typeof fn === 'function') { try { fn(arg); } catch (e) {} }
  }
  function nativeVoices() {
    try {
      var arr = JSON.parse(window.AndroidTts.getVoices() || '[]');
      if (arr && arr.length) return arr;
    } catch (e) {}
    return [];
  }

  var synth = {
    speaking: false, pending: false, paused: false, onvoiceschanged: null,
    getVoices: function () { return nativeVoices().slice(); },
    speak: function (u) {
      if (!(u instanceof Utterance)) return;
      map[u._id] = u;
      synth.speaking = true; synth.pending = false;
      fireStart(u);
      try { window.AndroidTts.speak(u._id, u.text, u.lang || 'zh-CN', u.rate || 1); }
      catch (e) { fire(u, 'onerror', { error: 'synthesis-failed' }); }
    },
    cancel: function () {
      try { window.AndroidTts.cancel(); } catch (e) {}
      for (var k in map) {
        if (Object.prototype.hasOwnProperty.call(map, k)) {
          fire(map[k], 'onerror', { error: 'interrupted' });
        }
      }
      map = {}; currentId = null; pausedU = null;
      synth.speaking = false; synth.pending = false; synth.paused = false;
    },
    pause: function () {
      synth.paused = true;
      pausedU = currentId ? map[currentId] : null;
      try { window.AndroidTts.pause(); } catch (e) {}
    },
    resume: function () {
      synth.paused = false;
      try { window.AndroidTts.resume(); } catch (e) {}
      if (pausedU) {
        var src = pausedU; delete map[src._id];
        var u = new Utterance(src.text);
        u.lang = src.lang; u.rate = src.rate; u.pitch = src.pitch;
        synth.speak(u); pausedU = null;
      }
    }
  };
  try {
    Object.defineProperty(window, 'speechSynthesis', {
      configurable: true, writable: true, value: synth
    });
  } catch (e) { window.speechSynthesis = synth; }

  window.__ttsEvent = function (id, type, err) {
    var u = map[id];
    if (!u) return;
    if (type === 'start') { currentId = id; fireStart(u); return; }
    delete map[id];
    if (currentId === id) currentId = null;
    synth.speaking = false;
    for (var k in map) {
      if (Object.prototype.hasOwnProperty.call(map, k)) { synth.speaking = true; break; }
    }
    if (type === 'end') fire(u, 'onend', {});
    else fire(u, 'onerror', { error: err || 'synthesis-failed' });
    route(id, type);
  };

  /* ===================== 2. text collection (same rules as blog-tts.js) ==== */
  /* Native TextToSpeech has no Chrome Web Speech's ~15s utterance cutoff, so we
     can read much longer spans. Every sentence costs one JS->Java->TTS->Java->JS
     round trip (including runOnUiThread + evaluateJavascript); cutting at every
     comma produced audible gaps. Split only at sentence-ending punctuation. */
  var MAXLEN = 300;
  var END_PUNCT = '\u3002\uFF1F\uFF01\uFF1B\u003B\u0021\u003F';
  var SOFT_PUNCT = '\u3001\uFF0C\u002C';
var UI_LANG = 'zh-CN';
try { if (window.AndroidTts && typeof window.AndroidTts.getUiLanguage === 'function') { UI_LANG = window.AndroidTts.getUiLanguage() || 'zh-CN'; } } catch (e) {}
var UI_DICT = {
  'zh-CN': {
    playZh: "读中文",
    pause: "暂停",
    resume: "续读",
    restart: "重读",
    stop: "停止",
    done: "已读完",
    stateReading: "朗读中 · ",
    stateStopped: "双击正文朗读 · 朗读已停止",
    optAuto: "自动 / Auto",
    groupZh: "中文 zh",
    groupOther: "其他 / Other",
    labelSpeed: "语速 / Speed",
    labelVoice: "音色 / Voice",
    blackout: "后台播放",
    blackoutOn: "后台播放 ✓",
    blackoutTitle: "默认朗读时屏幕常亮；开启后进入后台播放，可黑屏继续听，点屏幕唤醒",
    sessions: "种语言",
    langZh: "中文",
    langEn: "English"
  },
  'en': {
    playZh: "Read Chinese",
    pause: "Pause",
    resume: "Resume",
    restart: "Re-read",
    stop: "Stop",
    done: "Finished",
    stateReading: "Reading · ",
    stateStopped: "Double-tap text to read · Reading stopped",
    optAuto: "Auto",
    groupZh: "Chinese zh",
    groupOther: "Other",
    labelSpeed: "Speed",
    labelVoice: "Voice",
    blackout: "Background playback",
    blackoutOn: "Background playback ✓",
    blackoutTitle: "Screen stays on while reading by default; when on, audio continues with the screen off. Tap the screen to wake.",
    sessions: " languages",
    langZh: "Chinese",
    langEn: "English"
  },
  'zh-TW': {
    playZh: "讀中文",
    pause: "暫停",
    resume: "續讀",
    restart: "重讀",
    stop: "停止",
    done: "已讀完",
    stateReading: "朗讀中 · ",
    stateStopped: "點兩下內文朗讀 · 朗讀已停止",
    optAuto: "自動 / Auto",
    groupZh: "中文 zh",
    groupOther: "其他 / Other",
    labelSpeed: "語速 / Speed",
    labelVoice: "音色 / Voice",
    blackout: "後台播放",
    blackoutOn: "後台播放 ✓",
    blackoutTitle: "預設朗讀時螢幕常亮；開啟後進入後台播放，可關閉螢幕繼續聽，點螢幕喚醒。",
    sessions: "種語言",
    langZh: "中文",
    langEn: "English"
  },
};
var UI_TXT = UI_DICT[UI_LANG] || UI_DICT['zh-CN'];

  var RATES = [0.8, 1.0, 1.25, 1.5, 1.75, 2.0];
  var RATE_LABELS = ['0.8×', '1.0×', '1.25×', '1.5×', '1.75×', '2.0×'];
  var LABEL = {
    zh: { play: UI_TXT.playZh, pause: UI_TXT.pause, resume: UI_TXT.resume, restart: UI_TXT.restart, stop: UI_TXT.stop, done: UI_TXT.done },
    en: { play: 'Read English', pause: 'Pause', resume: 'Resume', restart: 'Re-read', stop: 'Stop', done: 'Finished' }
  };

  /* Per-language play-button label. The reading bar groups every non-Chinese
     script (Japanese / Korean / Cyrillic / Greek / Latin) into one bucket, so the
     label reflects whatever locales that bucket actually contains instead of a
     hard-coded "English". */
  var LANG_NAME = {
    'zh-CN': UI_TXT.playZh, 'en-US': 'Read English', 'ja-JP': '日本語', 'ko-KR': '한국어',
    'fr-FR': 'Français', 'de-DE': 'Deutsch', 'ru-RU': 'Русский',
    'es-ES': 'Español', 'el-GR': 'Ελληνικά'
  };
  function sessLabel(lang) {
    var chunks = S[lang].chunks, seen = {}, order = [], i;
    for (i = 0; i < chunks.length; i++) {
      var l = chunks[i].lang || (lang === 'zh' ? 'zh-CN' : 'en-US');
      if (!seen[l]) { seen[l] = true; order.push(l); }
    }
    if (order.length === 1) return LANG_NAME[order[0]] || (lang === 'zh' ? UI_TXT.playZh : 'Read');
    return (lang === 'zh' ? '读 ' : 'Read ') + order.length + UI_TXT.sessions;
  }

  function textOf(el) { return (el.textContent || '').replace(/\s+/g, ' ').trim(); }
  /* Detect the dominant script of a paragraph and return a BCP-47 locale tag so
     the native TTS engine can pick the matching voice. Japanese / Korean / Cyrillic
     / Greek each get their own tag; Latin falls back to en-US. A Chinese paragraph
     that merely contains a Latin word still reads as zh-CN. */
  function detectLocale(text) {
    var hira = 0, kana = 0, hang = 0, cjk = 0, cyr = 0, gre = 0, lat = 0, i, ch, c;
    for (i = 0; i < text.length; i++) {
      ch = text.charAt(i); c = text.charCodeAt(i);
      if (c >= 0x3040 && c <= 0x309f) hira++;            /* hiragana */
      else if (c >= 0x30a0 && c <= 0x30ff) kana++;        /* katakana */
      else if (c >= 0xac00 && c <= 0xd7a3) hang++;        /* hangul syllables */
      else if ((c >= 0x4e00 && c <= 0x9fff) || (c >= 0x3400 && c <= 0x4dbf)) cjk++;
      else if (c >= 0x0400 && c <= 0x04ff) cyr++;         /* cyrillic */
      else if (c >= 0x0370 && c <= 0x03ff) gre++;         /* greek */
      else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) lat++;
    }
    if (hira + kana > 0) return 'ja-JP';
    if (hang > 0) return 'ko-KR';
    if (cyr > 0) return 'ru-RU';
    if (gre > 0) return 'el-GR';
    if (cjk > lat) return 'zh-CN';
    if (lat > 0) return 'en-US';
    if (cjk > 0) return 'zh-CN';
    return 'zh-CN';
  }
  function hardSplit(s) {
    var out = [], buf = '', i, ch;
    for (i = 0; i < s.length; i++) {
      ch = s.charAt(i); buf += ch;
      /* Break at a sentence-ending stop first, then at a CLAUSE boundary
         (comma / 、 / ；) once the buffer is long enough. Cutting at a natural
         pause reads far more smoothly than the old fixed 180-char mid-word cut,
         which is what made certain long paragraphs sound like they stalled. */
      if (END_PUNCT.indexOf(ch) >= 0 && buf.length > 24) { out.push(buf); buf = ''; }
      else if (SOFT_PUNCT.indexOf(ch) >= 0 && buf.length >= 100) { out.push(buf); buf = ''; }
      else if (buf.length >= MAXLEN) {
        /* Break on a WORD boundary, never mid-word. Find the last space in the
           buffer and cut there; the remainder (after the space) carries into the
           next segment. Long English sentences with no comma hit MAXLEN here, and
           cutting on the space keeps the TTS engine from stumbling on a clipped
           word -- which previously read as a pause/stall. A single token longer
           than MAXLEN has no space, so the hard cut is still the only option. */
        var sp = buf.lastIndexOf(' ');
        if (sp >= 120) { out.push(buf.slice(0, sp)); buf = buf.slice(sp + 1); }
        else { out.push(buf); buf = ''; }
      }
    }
    if (buf) out.push(buf);
    return out;
  }
  function splitText(t) {
    /* Commas stay inside a sentence; only full stops / questions / exclamations
       end one. Long runs are still broken by hardSplit as a safety net. */
    var rough = t.match(/[^。！？!?；;]+[。！？!?；;]?/g) || [t];
    var out = [];
    for (var i = 0; i < rough.length; i++) {
      var s = rough[i].trim();
      if (!s) continue;
      if (s.length <= MAXLEN) out.push(s);
      else out = out.concat(hardSplit(s));
    }
    return out;
  }
  /* Dedupe in three passes, strongest first:
     1. identical element + text kept back-to-back (re-collected node).
     2. the opening block repeats at the head of the list (some pages render the
        lead summary and the full text, so the first N chunks mirror the next N).
     3. the SAME element was pushed twice anywhere (a lead/teaser <p> that is
        also present in the body) -- keep only the first occurrence. */
  function dedupeChunks(arr) {
    var out = [], i;
    for (i = 0; i < arr.length; i++) {
      if (out.length && arr[i].text === out[out.length - 1].text &&
          arr[i].el === out[out.length - 1].el) continue;
      out.push(arr[i]);
    }
    var n = out.length;
    for (var L = 1; L <= Math.floor(n / 2); L++) {
      var ok = true;
      for (var k = 0; k < L; k++) {
        if (out[k].text !== out[L + k].text) { ok = false; break; }
      }
      if (ok) { out = out.slice(0, L).concat(out.slice(2 * L)); break; }
    }
    if (out.length > 1) {
      var seenEl = {}, final = [], m;
      for (m = 0; m < out.length; m++) {
        if (out[m].el && seenEl[elKey(out[m].el)] === out[m].text) continue;
        if (out[m].el) seenEl[elKey(out[m].el)] = out[m].text;
        final.push(out[m]);
      }
      out = final;
    }
    return out;
  }
  /* Stable id per DOM node so the third dedupe pass can key on the element
     without retaining a global registry across pages. */
  var _elSeq = 0;
  function elKey(el) {
    if (el._tfElKey == null) el._tfElKey = 'e' + (++_elSeq);
    return el._tfElKey;
  }

  function collect(root) {
    var zh = [], en = [];
    var SEL = 'p, h1, h2, h3, h4, h5, li, blockquote';
    var SKIP = 'pre, code, figure, script, style, nav, footer, header, .tts-bar, .tts-voice-row, #__tf_tts_bar';
    var nodes = root.querySelectorAll(SEL);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.querySelector && el.querySelector(SKIP)) continue;
      /* v1.3.3: a DOCX TOC is a <nav data-tf-toc>. Checking only DESCENDANTS
         above is not enough -- the TOC entries are <a>/<span>, and any <p>
         inside a nav (e.g. a hand-written HTML book TOC) would still be
         collected and read aloud as if it were body text. */
      /* Old WebViews may reject the selector list inside closest(); a thrown
         exception here would abort collection for the whole page. */
      try {
        if (el.closest && el.closest('nav, [data-tf-toc], .__tf_toc')) continue;
      } catch (e) {}
      /* Dedupe nested collection: if any SELECTED ancestor of this node has
         already been collected, its textOf already contains this node's text,
         so skipping here is what actually prevents "first paragraph twice"
         (a lead/teaser <p> that duplicates a body <p>). */
      var dup = false, a = el.parentElement;
      while (a && a !== root) {
        if (a.hasAttribute && a.hasAttribute('data-tf-collected')) { dup = true; break; }
        a = a.parentElement;
      }
      if (dup) continue;
      var t = textOf(el);
      if (t.length < 2) continue;
      el.setAttribute('data-tf-collected', '1');
      el._tfIsCollected = true;
      var chunks = splitText(t);
      var loc = detectLocale(t);
      var target = (loc === 'zh-CN') ? zh : en;
      var _pos = 0;
      for (var j = 0; j < chunks.length; j++) {
        var _ct = chunks[j];
        var _cstart = _pos, _cend = _pos + _ct.length;
        _pos = _cend;
        target.push({ text: _ct, el: el, _el: el, _start: _cstart, _end: _cend, lang: loc });
      }
    }
    if (!zh.length && !en.length) {
      /* Arbitrary HTML ebook: no semantic paragraph tags. Fall back to plain text. */
      var txt = (root.innerText || root.textContent || '').replace(/\s+/g, ' ').trim();
      var parts = splitText(txt);
      for (var m = 0; m < parts.length; m++) {
        var loc2 = detectLocale(parts[m]);
        var t2 = (loc2 === 'zh-CN') ? zh : en;
        t2.push({ text: parts[m], el: null, lang: loc2 });
      }
    }
    return { zh: dedupeChunks(zh), en: dedupeChunks(en) };
  }

  /* ===================== 3. reader state machine ===================== */
  /* WINDOW keeps N sentences queued INSIDE the native TTS engine. onDone must
     travel through runOnUiThread + evaluateJavascript, which waits behind every
     scroll and repaint on the main thread. With a buffer already in the engine,
     a delayed callback can no longer drain the audio queue into silence. */
  var WINDOW = 2;

  function newSession(lang) {
    return { lang: lang, chunks: [], idx: 0, playing: false,
             gen: 0, timer: null, lastEl: null, view: null,
             queue: [], nextIdx: 0, _isSeq: false, _seqPos: 0,
             lastEls: null, lastMarkIdx: -1 };
  }
  var S = { zh: newSession('zh'), en: newSession('en') };
  var rateIdx = 1, voiceName = '', barReady = false;

  /* Restore the reading setup (voice + speed) saved by the native bridge. TTS
     Server voices are engine-provided, so the saved name is only applied by the
     native layer if the current engine still exposes it; otherwise it silently
     falls back to Auto. This is why we keep the name here as well: the dropdown
     below needs it to preselect the right <option>. */
  (function restoreReadingSetup() {
    try {
      if (!window.AndroidTts) return;
      if (typeof window.AndroidTts.getSavedVoice === 'function') {
        var v = window.AndroidTts.getSavedVoice();
        if (v) voiceName = v;
      }
      if (typeof window.AndroidTts.getSavedRate === 'function') {
        var r = window.AndroidTts.getSavedRate();
        if (typeof r === 'number' && r >= 0 && r < RATES.length) rateIdx = r;
      }
    } catch (e) {}
  })();
  function persistRate() {
    try { if (window.AndroidTts && window.AndroidTts.saveRate) window.AndroidTts.saveRate(rateIdx); }
    catch (e) {}
  }

  function clearStuck(s) {
    if (s.timer) { clearTimeout(s.timer); s.timer = null; }
  }
  function resetQueue(s) { s.queue = []; s.nextIdx = s.idx; }
  function killEngine() {
    var keys = ['zh', 'en'];
    for (var i = 0; i < keys.length; i++) {
      var s = S[keys[i]];
      s.playing = false; s.gen++; clearStuck(s); s.queue = [];
    }
    try { window.AndroidTts.cancel(); } catch (e) {}
    try { synth.cancel(); } catch (e) {}
  }
  function stopAll() {
    killEngine();
    S.zh.idx = 0; S.en.idx = 0;
    S.zh.nextIdx = 0; S.en.nextIdx = 0;
    clearMark(S.zh); clearMark(S.en);
    render(); notifyState();
    applyScreenLock();
    hideBar();
  }
  function pauseSession() { killEngine(); applyScreenLock(); render(); notifyState(); }

  function makeUtt(s, idx) {
    var u = new Utterance(s.chunks[idx].text);
    /* Per-chunk locale wins: a Japanese / Korean / Russian sentence routed into
       the non-English bucket still speaks with its own voice, not zh-CN. */
    u.lang = s.chunks[idx].lang || (s.lang === 'zh' ? 'zh-CN' : 'en-US');
    u.rate = RATES[rateIdx];
    return u;
  }
  /* A single watchdog guards the HEAD of the queue. If the engine ever goes
     completely silent, rebuild the window from current progress. */
  function armWatchdog(s) {
    clearStuck(s);
    if (!s.playing || !s.queue.length) return;
    var head = s.queue[0], gen = s.gen;
    var ms = Math.max(30000, head.text.length * 500 + 8000);
    s.timer = setTimeout(function () {
      if (!s.playing || s.gen !== gen || !s.queue.length ||
          s.queue[0].id !== head.id) return;
      try { window.AndroidTts.cancel(); } catch (e) {}
      try { synth.cancel(); } catch (e) {}
      s.queue = []; s.nextIdx = s.idx;
      fillWindow(s);
    }, ms);
  }
  function fillWindow(s) {
    if (!s.playing) return;
    while (s.queue.length < WINDOW && s.nextIdx < s.chunks.length) {
      var idx = s.nextIdx++;
      var u = makeUtt(s, idx);
      s.queue.push({ id: u._id, idx: idx, el: s.chunks[idx].el, text: u.text });
      synth.speak(u);
    }
    armWatchdog(s);
  }
  function begin(lang, fromStart) {
    killEngine();
    applyScreenLock();
    showBar();
    var s = S[lang];
    if (!s.chunks.length) { applyScreenLock(); return; }
    if (fromStart || s.idx >= s.chunks.length) s.idx = 0;
    s.playing = true; s.gen++;
    applyScreenLock();
    resetQueue(s);
    fillWindow(s);
    if (!s.queue.length) { finish(s); return; }
    markNow(s);
    render(); notifyState();
  }
  /* v1.4.0: follow-along highlight + auto-scroll.
     followOn defaults true. The native side may later flip it through a toolbar
     switch; keeping it here means one place controls the behavior. */
  var followOn = true;

  function clearMark(s) {
    if (s.lastEls) {
      for (var i = 0; i < s.lastEls.length; i++) {
        var ex = s.lastEls[i];
        if (ex && ex.className != null) {
          ex.className = String(ex.className).replace(/\s*__tf_active/g, '');
        }
      }
    }
    s.lastEls = null; s.lastMarkIdx = -1;
  }

  /* Fallback pages (no <p>/<h>/<li>) store chunks with el=null. Find the DOM
     block holding this sentence by matching its text, so highlighting and
     scrolling still work on plain-text / poorly-structured ebooks. */
  function findElByText(ch) {
    if (!ch || !ch.text) return null;
    var probe = ch.text.replace(/\s+/g, '').slice(0, 24);
    if (probe.length < 6) return null;
    var nodes = document.querySelectorAll ?
        document.querySelectorAll('p, h1, h2, h3, h4, h5, li, blockquote, div') : null;
    if (!nodes || !nodes.length) return null;
    for (var i = 0; i < nodes.length; i++) {
      var t = (nodes[i].textContent || '').replace(/\s+/g, '');
      if (t.indexOf(probe) >= 0) return nodes[i];
    }
    return null;
  }

  /* Scroll the highlighted block into view without yanking the page on every
     sentence: only act when the block is actually near/outside the viewport. */
  function followScroll(el) {
    if (!followOn || !el || !el.getBoundingClientRect) return;
    try {
      var r = el.getBoundingClientRect();
      var vh = window.innerHeight || document.documentElement.clientHeight || 0;
      var topLimit = vh * 0.18;
      /* The bottom TTS bar is position:fixed and its height changes when its
         controls wrap on narrow screens. Measure it live instead of assuming
         a fixed 82% viewport line, otherwise the active line hides under it. */
      var barH = 0;
      var bar = document.getElementById ? document.getElementById('__tf_tts_bar') : null;
      if (bar && bar.getBoundingClientRect) {
        try { barH = bar.getBoundingClientRect().height || 0; } catch (e) { barH = 0; }
      }
      var botLimit = barH > 0 ? (vh - barH - 6) : (vh * 0.82);
      /* Judge the block's BOTTOM edge: a multi-line paragraph whose top is
         still in view can already run under the bar. */
      var rBottom = (typeof r.bottom === 'number') ? r.bottom : (r.top + (r.height || 0));
      if (r.top < topLimit || rBottom > botLimit) {
        if (el.scrollIntoView) {
          try { el.scrollIntoView({ block: 'center', behavior: 'smooth' }); }
          catch (e) { el.scrollIntoView(); }
        }
      }
    } catch (e) {}
  }

  function markNow(s) {
    /* Highlight the whole block (paragraph / heading / list item) that holds the
       current sentence. Per-sentence highlight required wrapping nested text in
       <span>s, which silently failed on paragraphs with nested tags; paragraph
       granularity is reliable across every kind of content. */
    var idx = s.queue.length ? s.queue[0].idx : s.idx;
    if (s.lastMarkIdx === idx) return;
    clearMark(s);
    s.lastMarkIdx = idx;
    var ch = s.chunks[idx];
    if (!ch) return;
    var el = ch.el || findElByText(ch);
    if (!el) return;
    s.lastEls = [el];
    if (el.className != null) el.className = String(el.className) + ' __tf_active';
    followScroll(el);
  }
  function finish(s) {
    s.playing = false; s.queue = []; clearStuck(s); clearMark(s);
    render(); notifyState();
    applyScreenLock();
    hideBar();
  }
  /* Only the head advances. killEngine() empties the queue, so a late callback
     from a cancelled utterance can never match and resurrect playback. */
  function route(id) {
    var keys = ['zh', 'en'];
    for (var i = 0; i < keys.length; i++) {
      var s = S[keys[i]];
      if (!s.playing || !s.queue.length || s.queue[0].id !== id) continue;
      var head = s.queue.shift();
      s.idx = s.queue.length ? s.queue[0].idx : head.idx + 1;
      fillWindow(s);
      markNow(s);
      render(); notifyState();
      if (!s.queue.length) {
        /* Current language's window drained: advance the zh->en sequence if in
           sequence mode, otherwise finish. */
        if (s._isSeq && advanceSequence()) return;
        finishDefault();
      }
      return;
    }
  }
  function onPlayClick(lang) {
    var s = S[lang];
    if (!s.chunks.length) return;
    if (s.playing) pauseSession();
    else begin(lang, s.idx === 0 || s.idx >= s.chunks.length);
  }
  function setRate(idx) { rateIdx = idx; persistRate(); replayCurrent(); }
  function setVoice(name) {
    voiceName = name;
    /* The native setVoice() persists the name; no duplicate write needed here. */
    try { window.AndroidTts.setVoice(name); } catch (e) {}
    replayCurrent();
  }
  function replayCurrent() {
    var keys = ['zh', 'en'], active = null, i;
    for (i = 0; i < keys.length; i++) if (S[keys[i]].playing) active = S[keys[i]];
    if (!active) { render(); return; }
    killEngine();
    active.playing = true; active.gen++;
    resetQueue(active);
    fillWindow(active);
    render(); notifyState();
  }
  var lastStateText = null;
  function notifyState() {
    if (!window.AndroidTts || !window.AndroidTts.onState) return;
    var s = S.zh.playing ? S.zh : (S.en.playing ? S.en : null);
    /* Progress already lives in the injected bar. Keeping the native status
       line constant means the JS->Java bridge + TextView relayout happens once
       per session instead of once per sentence. */
    var txt = s ? (UI_TXT.stateReading + (s.lang === 'zh' ? UI_TXT.langZh : UI_TXT.langEn) +
                   ' · ' + RATE_LABELS[rateIdx])
                 : UI_TXT.stateStopped;
    if (txt === lastStateText) return;
    lastStateText = txt;
    try { window.AndroidTts.onState(txt); } catch (e) {}
  }

  /* =============== 3b. double-tap-to-read via caret position ============== */
  /* v1.3.4: a SINGLE tap belongs to links and TOC jumps and must never start
     reading. Only a deliberate double tap reads from the sentence under the
     caret. We keep the caret-resolution machinery (caretPositionFromPoint /
     caretRangeFromPoint) because it works with nested <b>/<i>/<a> tags without
     mutating the DOM. We time the two taps ourselves instead of using 'dblclick':
     Android WebView does not reliably fire dblclick for touch input, and the
     native side now disables double-tap zoom so the gesture is ours. */
  var _tap = { t: 0, x: -9999, y: -9999 };
  function isDoubleTap(e) {
    var now = Date.now ? Date.now() : (new Date()).getTime();
    var x = e.clientX, y = e.clientY;
    var ok = (now - _tap.t <= 320)
          && Math.abs(x - _tap.x) <= 36
          && Math.abs(y - _tap.y) <= 36;
    _tap.t = now; _tap.x = x; _tap.y = y;
    return ok;
  }
  function resetTap() { _tap.t = 0; }

  function buildNormMap(R) {
    /* Map every raw index of R to its index in the whitespace-collapsed view
       (same collapse as textOf: runs of whitespace -> one space, ends trimmed). */
    var map = new Array(R.length + 1);
    var normi = 0, prevSpace = true, rawi;
    for (rawi = 0; rawi < R.length; rawi++) {
      map[rawi] = normi;
      if (/\s/.test(R.charAt(rawi))) {
        if (!prevSpace) { normi++; prevSpace = true; }
      } else { normi++; prevSpace = false; }
    }
    map[R.length] = normi;
    return map;
  }
  function rawOffsetInEl(el, node, offset) {
    /* Raw character offset of (node, offset) within el's concatenated text. */
    var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
    var raw = 0, n;
    while ((n = walker.nextNode())) {
      if (n === node) return raw + offset;
      raw += (n.nodeValue || '').length;
    }
    return -1;
  }
  function chunkForClick(hit, normOffset) {
    /* Global chunk index to start from, or null. Picks the chunk of `hit` whose
       normalized span contains the tap; if the tap lands in whitespace, falls
       back to the first chunk of `hit`. */
    var langs = ['zh', 'en'], k, lang, best = -1, fallback = -1;
    for (k = 0; k < langs.length; k++) {
      lang = langs[k];
      var arr = S[lang].chunks, i;
      for (i = 0; i < arr.length; i++) {
        var ch = arr[i];
        if (ch.el !== hit) continue;
        if (fallback < 0) fallback = i;
        if (normOffset >= ch._start && normOffset < ch._end) { best = i; break; }
      }
      if (best >= 0) return { lang: lang, idx: best };
    }
    if (fallback >= 0) {
      for (k = 0; k < langs.length; k++) {
        lang = langs[k];
        if (S[lang].chunks[fallback] && S[lang].chunks[fallback].el === hit)
          return { lang: lang, idx: fallback };
      }
    }
    return null;
  }
  function onCaretClick(e) {
    var t = e.target;
    if (!t || !t.closest) { resetTap(); return; }
    /* Single tap on links, form controls, our own bar or a TOC: leave the
       browser alone so the jump happens. Reset the tap clock too, otherwise
       "tap a link, then tap body text" would look like a double tap. */
    if (t.closest('a, button, select, input, textarea, #__tf_tts_bar, '
                  + 'nav, [data-tf-toc], .__tf_toc')) { resetTap(); return; }
    if (!window.AndroidTts) { resetTap(); return; }
    /* First tap does NOTHING. That is the point: clicking a paragraph used to
       read it aloud, which caused constant accidental reads and stole the
       single tap from TOC navigation. */
    if (!isDoubleTap(e)) return;
    var x = e.clientX, y = e.clientY;
    var node = null, off = 0;
    if (document.caretPositionFromPoint) {
      var cp = document.caretPositionFromPoint(x, y);
      if (cp) { node = cp.offsetNode; off = cp.offset; }
    } else if (document.caretRangeFromPoint) {
      var cr = document.caretRangeFromPoint(x, y);
      if (cr) { node = cr.startContainer; off = cr.startOffset; }
    }
    if (!node) return;
    /* Walk up to the nearest element we actually collected. */
    var hit = null, a = (node.nodeType === 3) ? node.parentElement : node;
    while (a && a !== document.body) {
      if (a._tfIsCollected || a.hasAttribute('data-tf-collected')) { hit = a; break; }
      a = a.parentElement;
    }
    if (!hit) return;
    var raw = rawOffsetInEl(hit, node, off);
    if (raw < 0) return;
    var map = buildNormMap(hit.textContent || '');
    var normOffset = (raw < map.length) ? map[raw] : map[map.length - 1];
    var found = chunkForClick(hit, normOffset);
    if (!found) return;
    var s = S[found.lang];
    if (!s.chunks.length || found.idx < 0 || found.idx >= s.chunks.length) return;
    s.idx = found.idx;
    begin(found.lang, false);
  }

  /* v1.3.4: make every TOC entry a real SINGLE-tap jump. Resolved entries carry
     href="#tf-sec-N" and the browser handles them natively. Two cases still
     need help: (a) the converter could not resolve a target and emitted an <a>
     without href; (b) the href points at an id that is not in the DOM. In both
     cases match the entry text against document headings and scroll the best
     one into view. This never reads aloud -- onCaretClick excludes the nav. */
  function tocLabelKey(s) {
    return (s || '').replace(/[.…·]{2,}[\s\S]*$/, '')
                    .replace(/\s+\d+\s*$/, '')
                    .replace(/\s+/g, ' ').trim();
  }
  function tfScrollTo(el) {
    if (!el || !el.scrollIntoView) return;
    try { el.scrollIntoView({ block: 'start' }); }
    catch (err) { el.scrollIntoView(); }
  }
  /* v1.3.9: a TOC jump must be a REAL history step. v1.3.8 used
     replaceState(), which updates the hash without adding a back entry -- so
     WebView.canGoBack() was false and the FIRST Back press skipped straight to
     the library instead of returning to the table of contents. pushState()
     creates the entry; popstate restores the scroll position saved on the
     entry we are returning to. Chromium's own scroll restoration is a bonus,
     not something we rely on. */
  var tfTocBackBound = false;
  function tfScrollY() {
    return window.pageYOffset || document.documentElement.scrollTop ||
           document.body.scrollTop || 0;
  }
  function tfJump(el, href) {
    var y = tfScrollY();
    try {
      history.replaceState({ __tfTocReturn: y }, '', location.href);
      history.pushState({ __tfTocAt: 1 }, '', href || '#__tf_toc_back');
    } catch (err) {}
    tfScrollTo(el);
  }
  function tfBindTocBack() {
    if (tfTocBackBound || !window.addEventListener) return;
    tfTocBackBound = true;
    window.addEventListener('popstate', function (e) {
      var st = e && e.state;
      if (st && typeof st.__tfTocReturn === 'number') {
        try { window.scrollTo(0, st.__tfTocReturn); } catch (err) {}
      }
    }, false);
  }
  function bindTocClicks() {
    tfBindTocBack();
    if (!document.querySelectorAll) return;   /* minimal DOM stubs / old hosts */
    var navs = document.querySelectorAll('[data-tf-toc]');
    for (var i = 0; i < navs.length; i++) {
      (function (nav) {
        nav.addEventListener('click', function (e) {
          var t = e.target;
          var a = (t && t.closest) ? t.closest('a') : null;
          if (!a || !nav.contains(a)) return;
          var href = a.getAttribute('href') || '';
          if (href.charAt(0) === '#') {
            var dest = document.getElementById(href.slice(1));
            if (dest) {
              /* v1.3.8: perform the jump ourselves on ONE plain tap. In Word a
                 TOC link needs Ctrl+click; here it must be a single tap with no
                 modifier and no second tap. Doing it in JS also survives
                 WebViews that swallow native fragment navigation. */
              e.preventDefault();
              tfJump(dest, href);
              return;
            }
          } else if (href) {
            return;
          }
          /* Unresolved entry: match its label against a real paragraph. The
             v1.3.8 converter gives unstyled headings ids too, but still cover
             hand-written HTML / older converted pages. */
          var key = tocLabelKey(a.textContent);
          if (key.length < 2) return;
          var hs = document.querySelectorAll(
            'h1,h2,h3,h4,h5,h6,[id^="tf-sec-"],p,li');
          var best = null, bestScore = 0, j, hd, score;
          for (j = 0; j < hs.length; j++) {
            if (nav.contains(hs[j])) continue;
            hd = tocLabelKey(hs[j].textContent);
            if (hd.length < 2 || hd.length > 60) continue;
            score = (hd === key) ? 1000
                  : (hd.indexOf(key) === 0 || key.indexOf(hd) === 0)
                      ? 100 + Math.min(hd.length, key.length)
                  : (hd.indexOf(key) >= 0) ? 50 : 0;
            if (score > bestScore) { bestScore = score; best = hs[j]; }
          }
          /* A loose substring hit (50) is not good enough to move the page. */
          if (!best || bestScore < 100) return;
          e.preventDefault();
          tfJump(best, null);
        }, true);
      })(navs[i]);
    }
  }

  /* ===================== 4. blog-style reading bar ===================== */
  var CSS =
    '#__tf_tts_bar{position:fixed;left:0;right:0;bottom:0;z-index:2147483647;' +
    'background:var(--tf-bar-bg,#f7f4ee);border-top:1px solid var(--tf-line,#d9d0bd);box-shadow:0 -2px 12px rgba(30,40,55,.14);' +
    'font:14px/1.5 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;' +
    'color:var(--tf-bar-fg,#2b3440);padding:8px 10px 10px;overflow:visible;touch-action:pan-y}' +
    '#__tf_tts_bar *{box-sizing:border-box}' +
    '.__tf_ctl{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:6px}' +
    '.__tf_ctl label{font-size:12px;color:var(--tf-bar-fg,#6b6152);white-space:nowrap}' +
    '.__tf_ctl select{font-size:13px;padding:3px 6px;border:1px solid var(--tf-line,#c9bfa8);' +
      'border-radius:4px;background:var(--tf-btn,#fff);color:var(--tf-bar-fg,#2b3440);max-width:44vw}' +
    '.__tf_sess{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin:4px 0}' +
    '.__tf_play,.__tf_stop{font:13px/1.2 inherit;padding:6px 12px;border-radius:5px;' +
      'cursor:pointer;border:1px solid var(--tf-line,#c9bfa8);background:var(--tf-btn,#fff);color:var(--tf-bar-fg,#2b3440)}' +
    '.__tf_play{background:var(--tf-accent,#e9e0cc);color:var(--tf-bar-fg,#2f4a63);min-width:104px;font-weight:600}' +
    '.__tf_stop{background:var(--tf-btn,#f3ece0)}' +
    '.__tf_prog{flex:1;min-width:56px;height:6px;background:var(--tf-line,#e5ddcb);border-radius:3px;overflow:hidden}' +
    '.__tf_prog i{display:block;height:100%;width:0;background:var(--tf-fg,#8b6f47)}' +
    '.__tf_now{font-size:12px;color:var(--tf-bar-fg,#7a715f);flex:1 1 100%;white-space:nowrap;' +
      'overflow:hidden;text-overflow:ellipsis}' +
    '.__tf_active{background:var(--tf-hl,#ffe9a8)!important;box-shadow:inset 4px 0 0 #c0392b,' +
      'inset 0 0 0 1px rgba(192,57,43,.28)!important;border-radius:3px}' +
    '.__tf_scoff{font:12px/1.2 inherit;padding:4px 9px;border-radius:5px;cursor:pointer;' +
      'border:1px solid var(--tf-line,#c9bfa8);background:var(--tf-btn,#fff);' +
      'color:var(--tf-bar-fg,#2b3440);white-space:nowrap;margin-left:2px}' +
    '.__tf_scoff.on{background:var(--tf-accent,#e9e0cc);color:var(--tf-bar-fg,#2f4a63);font-weight:600}';

  /* Only a bar that actually rendered counts. A page may reference blog-tts.js
     that 404s on the TF card; in that case we must still provide our own bar. */
  function pageHasOwnTts() {
    if (document.querySelector('.tts-bar, .tts-btn-group, #__tf_tts_bar') !== null) return true;
    /* Generic fallback for pages that did not declare the meta opt-out: a
       complete built-in player means BOTH an <audio> element and a speed
       control (e.g. NCE's #speedSelect). Requiring BOTH avoids false
       positives on blog posts that merely embed one reading-audio clip.
       Keep these selectors CSS2/3-safe: the attribute-selector `i` flag is
       unsupported on old WebViews and would throw SyntaxError out of boot(). */
    if (!document.querySelector('audio')) return false;
    return document.querySelector(
      '#speedSelect, .speed-select, select[name*="speed"], select[name*="rate"], [data-tf-rate]'
    ) !== null;
  }
  function optItems(names) {
    var s = '';
    for (var i = 0; i < names.length; i++) {
      var v = String(names[i]).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/"/g, '&quot;');
      s += '<option value="' + v + '">' + v + '</option>';
    }
    return s;
  }
  function escapeText(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  }

  /* (Re)build the voice <select> from a real voice list. Empty list => only the
     "Auto" option, so the user never sees a fake, unapplicable choice. */
  function populateVoiceSel(voices) {
    var sel = document.getElementById('__tf_voice');
    if (!sel) return;
    var zh = [], en = [], other = [], i, v;
    for (i = 0; i < (voices || []).length; i++) {
      v = voices[i];
      var vl = ((v && v.lang) || '').toLowerCase();
      var nm = (v && v.name) || '';
      if (!nm) continue;
      if (vl.indexOf('zh') === 0) zh.push(nm);
      else if (vl.indexOf('en') === 0) en.push(nm);
      else other.push(nm);
    }
    /* Preferred order: whatever is currently selected, else the voice restored
       from persistent storage at startup. This makes the last-picked neural voice
       reappear after an app restart without any flash of "Auto". */
    var cur = sel.value || voiceName;
    var html = '<option value="">' + UI_TXT.optAuto + '</option>';
    if (zh.length) html += '<optgroup label="' + UI_TXT.groupZh + '">' + optItems(zh) + '</optgroup>';
    if (en.length) html += '<optgroup label="English en">' + optItems(en) + '</optgroup>';
    if (other.length) html += '<optgroup label="' + UI_TXT.groupOther + '">' + optItems(other) + '</optgroup>';
    sel.innerHTML = html;
    if (cur) { try { sel.value = cur; } catch (e) {} }
  }

  function buildBar() {
    if (pageHasOwnTts()) return false;
    if (document.body && document.body.getAttribute('data-tf-dir') === '1') return false;
    var head = document.head || document.documentElement;
    var style = document.createElement('style');
    style.id = '__tf_tts_style';
    style.textContent = inlineCssVars(CSS);
    head.appendChild(style);

    var bar = document.createElement('div');
    bar.id = '__tf_tts_bar';
    var html = '<div class="__tf_ctl">' +
      '<label for="__tf_speed">' + UI_TXT.labelSpeed + '</label><select id="__tf_speed">';
    for (var i = 0; i < RATES.length; i++) {
      html += '<option value="' + i + '"' + (i === rateIdx ? ' selected' : '') + '>' + RATE_LABELS[i] + '</option>';
    }
    html += '</select><label for="__tf_voice">' + UI_TXT.labelVoice + '</label><select id="__tf_voice">' +
            '<option value="">' + UI_TXT.optAuto + '</option></select>' +
            '<button type="button" id="__tf_screenoff" class="__tf_scoff" ' +
            'title="' + UI_TXT.blackoutTitle + '">' + UI_TXT.blackout + '</button></div>';

    var keys = ['zh', 'en'];
    for (var k = 0; k < keys.length; k++) {
      var lang = keys[k];
      if (!S[lang].chunks.length) continue;
      html += '<div class="__tf_sess" data-lang="' + lang + '">' +
        '<button type="button" class="__tf_play">' + sessLabel(lang) + '</button>' +
        '<span class="__tf_prog"><i></i></span>' +
        '<button type="button" class="__tf_stop">' + LABEL[lang].stop + '</button>' +
        '<span class="__tf_now"></span></div>';
    }
    bar.innerHTML = html;
    document.body.appendChild(bar);
    /* v1.3.7: the bar starts hidden and is only shown while a session is reading
       (showBar). Its on-screen geometry is computed in layoutBar(), so we reserve
       no space here. */
    bar.style.display = 'none';

    var speedSel = bar.querySelector('#__tf_speed');
    speedSel.addEventListener('change', function () {
      setRate(parseInt(speedSel.value, 10));
    });

    var voiceSel = bar.querySelector('#__tf_voice');
    voiceSel.addEventListener('change', function () { setVoice(voiceSel.value); });
    var screenBtn = bar.querySelector('#__tf_screenoff');
    if (screenBtn) screenBtn.addEventListener('click', screenOffClick);
    /* The native TTS engine initializes asynchronously, so voices are usually not
       ready when this bar is first built. Fill now (possibly empty), refresh when
       the engine reports ready, and poll briefly in case init is still pending. */
    populateVoiceSel(nativeVoices());
    window.__tfRefreshVoices = function () { populateVoiceSel(nativeVoices()); };
    var _vTries = 0;
    (function pollVoices() {
      var live = nativeVoices();
      if (live.length) { populateVoiceSel(live); return; }
      if (_vTries++ < 6) setTimeout(pollVoices, 500);
    })();

    var sessEls = bar.querySelectorAll('.__tf_sess');
    for (var n = 0; n < sessEls.length; n++) {
      (function (host) {
        var lang = host.getAttribute('data-lang');
        host.querySelector('.__tf_play').addEventListener('click', function () { onPlayClick(lang); });
        host.querySelector('.__tf_stop').addEventListener('click', function () { stopAll(); });
      })(sessEls[n]);
    }
    hideBar();
    return true;
  }
  /* v1.3.7: the bar is hidden by default. layoutBar() stacks it above the chapter
     nav when present; showBar() reveals it and runs layoutBar; hideBar() hides it
     and shrinks the body's bottom padding back to just the chapter-nav height (or
     0 when there is none). */
  function layoutBar() {
    var bar = document.getElementById('__tf_tts_bar');
    if (!bar) return;
    var chap = document.getElementById('__tf_chapnav');
    var chH = chap ? (chap.offsetHeight || 58) : 0;
    bar.style.bottom = chH + 'px';
    document.body.style.paddingBottom = (chH + (bar.offsetHeight || 96)) + 'px';
  }
  function showBar() {
    var bar = document.getElementById('__tf_tts_bar');
    if (!bar) return;
    bar.style.display = 'block';
    layoutBar();
    if (window.requestAnimationFrame) {
      window.requestAnimationFrame(function () {
        var b = document.getElementById('__tf_tts_bar');
        if (b && b.style.display !== 'none') layoutBar();
      });
    }
  }
  function resetBodyPad() {
    var chap = document.getElementById('__tf_chapnav');
    document.body.style.paddingBottom = chap ? (chap.offsetHeight || 58) + 'px' : '0px';
  }
  function hideBar() {
    var bar = document.getElementById('__tf_tts_bar');
    if (bar) bar.style.display = 'none';
    resetBodyPad();
  }
  /* ===================== 3c. keep-screen-on during reading =====================
     Default: while a session is reading, the screen stays on so the user can follow
     along (FLAG_KEEP_SCREEN_ON on the activity window). The "息屏播放" (screen-off
     playback) toggle lets the user allow the screen to turn off while listening
     only; tapping the screen wakes it again (system-native behaviour). */
  var screenOffPlayback = false;
  function applyScreenLock() {
    /* v1.3.9: the native "黑屏朗读" switch is the single source of truth. The
       page only reports whether a session is playing; TtsBridge decides
       whether to actually keep the screen on. The old code merely cleared
       FLAG_KEEP_SCREEN_ON here, which never made the screen go black -- Song's
       "按了息屏开关不息屏". */
    var playing = S.zh.playing || S.en.playing;
    try {
      if (window.AndroidTts && window.AndroidTts.setScreenLock)
        window.AndroidTts.setScreenLock(playing);
    } catch (e) {}
  }
  function paintScreenBtn() {
    var btn = document.getElementById('__tf_screenoff');
    if (btn) {
      btn.textContent = screenOffPlayback ? UI_TXT.blackoutOn : UI_TXT.blackout;
      btn.className = screenOffPlayback ? '__tf_scoff on' : '__tf_scoff';
    }
  }
  function setBlackout(on, fromNative) {
    screenOffPlayback = !!on;
    paintScreenBtn();
    if (!fromNative) {
      try {
        if (window.AndroidTts && window.AndroidTts.setBlackout)
          window.AndroidTts.setBlackout(screenOffPlayback);
      } catch (e) {}
    }
    applyScreenLock();
  }
  function screenOffClick() { setBlackout(!screenOffPlayback, false); }
  /* MainActivity calls this after its toolbar button changes, so the native
     switch and the in-page button can never disagree. */
  window.__tfSetBlackout = function (on) { setBlackout(on, true); };
  /* Write to the DOM only when the value actually changed. Rewriting innerHTML
     on every sentence invalidates layout and shows up as scroll jank. */
  function put(node, prop, val, cache, key) {
    if (!node || cache[key] === val) return;
    cache[key] = val;
    try { node[prop] = val; } catch (e) {}
  }
  function render() {
    if (!barReady) return;
    var bar = document.getElementById('__tf_tts_bar');
    if (!bar) return;
    var hosts = bar.querySelectorAll('.__tf_sess');
    for (var i = 0; i < hosts.length; i++) {
      var host = hosts[i], lang = host.getAttribute('data-lang'), s = S[lang], l = LABEL[lang];
      if (!s.view) s.view = {};
      var v = s.view, btnHtml;
      if (s.playing) btnHtml = '&#10073;&#10073; ' + l.pause;
      else if (s.idx >= s.chunks.length && s.idx > 0) btnHtml = '&#9654; ' + l.restart;
      else if (s.idx > 0) btnHtml = '&#9654; ' + l.resume;
      else btnHtml = '&#9654; ' + l.play;
      put(host.querySelector('.__tf_play'), 'innerHTML', btnHtml, v, 'btn');
      var total = s.chunks.length || 1;
      put(host.querySelector('.__tf_prog i').style, 'width',
          Math.round(100 * Math.min(s.idx, total) / total) + '%', v, 'prog');
      var txt = '';
      if (s.playing && s.idx < s.chunks.length) {
        var t = s.chunks[s.idx].text;
        txt = escapeText(t.length > 30 ? t.slice(0, 30) + '…' : t);
      } else if (s.idx >= s.chunks.length && s.idx > 0) txt = l.done;
      put(host.querySelector('.__tf_now'), 'innerHTML', txt, v, 'now');
    }
  }

  /* ===================== 5. public hooks for the Java layer ===================== */
  window.__tfStopAll = function () { stopAll(); };
  window.__tfStart = function (lang) {
    var key = lang === 'en' ? 'en' : 'zh';
    if (barReady) { begin(key, true); return; }
    /* Page ships its own blog-tts.js bar: drive its buttons instead. */
    var btns = document.querySelectorAll('.tts-btn');
    var target = btns[key === 'en' ? 1 : 0] || btns[0];
    if (target) target.click();
  };
  /* Top toolbar "朗读": read both languages in sequence (zh first, then en),
     playing whichever sessions actually have text. EN stays single-language. */
  window.__tfReadAll = function () {
    if (barReady) { beginSequence(true); return; }
    window.__tfStart('zh');
  };
  var _seqLangs = ['zh', 'en'], _seqPos = 0;
  function beginSequence(fromStart) {
    var i, lang, total = 0;
    for (i = 0; i < _seqLangs.length; i++) total += S[_seqLangs[i]].chunks.length;
    if (!total) return;
    _seqPos = 0;
    playSeqStep(fromStart);
  }
  function playSeqStep(fromStart) {
    while (_seqPos < _seqLangs.length && !S[_seqLangs[_seqPos]].chunks.length) _seqPos++;
    if (_seqPos >= _seqLangs.length) { stopAll(); return; }
    var lang = _seqLangs[_seqPos];
    var s = S[lang];
    killEngine();
    showBar();
    if (fromStart) s.idx = 0;
    s.playing = true; s.gen++;
    applyScreenLock();
    s._isSeq = true; s._seqPos = _seqPos;
    resetQueue(s);
    fillWindow(s);
    markNow(s);
    render(); notifyState();
  }
  /* Advance the zh->en sequence to the next language with text, or stop.
     Returns true when a next language was started. */
  function advanceSequence() {
    var active = S.zh._isSeq ? S.zh : (S.en._isSeq ? S.en : null);
    if (!active) return false;
    active._isSeq = false; active.playing = false;
    active.queue = []; clearStuck(active); clearMark(active);
    _seqPos = active._seqPos + 1;
    var started = false;
    while (_seqPos < _seqLangs.length) {
      var nxt = S[_seqLangs[_seqPos]];
      if (nxt.chunks.length) { playSeqStep(_seqPos === 0); started = true; break; }
      _seqPos++;
    }
    if (!started) { stopAll(); }
    return started;
  }
  function finishDefault() {
    var active = S.zh.playing ? S.zh : (S.en.playing ? S.en : null);
    if (!active) { render(); applyScreenLock(); hideBar(); return; }
    active.playing = false; active.queue = []; clearStuck(active); clearMark(active);
    render(); notifyState();
    applyScreenLock();
    hideBar();
  }
  window.__nativeReadPage = function () { window.__tfStart('zh'); };
  window.__nativeReadStop = function () { stopAll(); };

  function init() {
    /* Old WebViews can throw on any of the DOM APIs above; never let that
       exception escape and abort the host page's own scripts. */
    try {
      if (document.body && document.body.getAttribute('data-tf-dir') === '1') return;
    /* Prefer the blog article body, then the ebook <main> (which holds the
       foreword paragraphs that live as direct children BEFORE the first
       <article>), then a bare <article>, then the whole document. The old order
       picked <article> first and silently dropped the foreword <p>s that sit
       outside it. */
    var root = document.querySelector('.post-content') ||
               document.querySelector('main') ||
               document.querySelector('article') || document.body;
    if (!root || !document.body) return;
    /* v1.3.8: bind TOC navigation BEFORE the "nothing to read aloud" early
       return. A document consisting of a TOC plus short headings yields no
       chunks, so the old order left its TOC lines with no click handler. */
    if (!pageHasOwnTts()) bindTocClicks();
    var collected = collect(root);
    S.zh.chunks = collected.zh;
    S.en.chunks = collected.en;
    if (!S.zh.chunks.length && !S.en.chunks.length) return;
    if (!pageHasOwnTts()) {
      /* v1.3.4: double-tap-to-read, still registered in the capture phase so a
         page's own bubble-phase handler cannot swallow it. Single taps are
         ignored, leaving links and TOC entries to jump natively. */
      document.addEventListener('click', onCaretClick, true);
    }
    barReady = buildBar();
    if (barReady) render();
    } catch (e) { /* legacy WebView: keep the host page alive */ }
  }
  /* Give an in-page blog-tts.js time to render its own bar before we decide. */
  function boot() {
    if (!pageHasOwnTts()) init();
    else bindTocClicks();   /* TOC jumps must work even on pages with their own TTS */
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', function () { setTimeout(boot, 500); });
  } else { setTimeout(boot, 500); }

  window.addEventListener('beforeunload', function () {
    try { window.AndroidTts.cancel(); } catch (e) {}
  });
  setTimeout(function () {
    if (typeof synth.onvoiceschanged === 'function') {
      try { synth.onvoiceschanged({}); } catch (e) {}
    }
  }, 0);
})();
