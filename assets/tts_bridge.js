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
  var RATES = [0.8, 1.0, 1.25, 1.5, 1.75];
  var RATE_LABELS = ['0.8×', '1.0×', '1.25×', '1.5×', '1.75×'];
  var LABEL = {
    zh: { play: '读中文', pause: '暂停', resume: '续读', restart: '重读', stop: '停止', done: '已读完' },
    en: { play: 'Read English', pause: 'Pause', resume: 'Resume', restart: 'Re-read', stop: 'Stop', done: 'Finished' }
  };

  function textOf(el) { return (el.textContent || '').replace(/\s+/g, ' ').trim(); }
  function detectLang(text) {
    var cjk = 0, latin = 0, i, ch;
    for (i = 0; i < text.length; i++) {
      ch = text.charAt(i);
      if (ch >= '\u4e00' && ch <= '\u9fff') cjk++;
      else if (ch >= '\u3400' && ch <= '\u4dbf') cjk++;
      else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) latin++;
    }
    if (cjk + latin < 4) return 'zh';
    return cjk > latin ? 'zh' : 'en';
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
      else if (buf.length >= MAXLEN) { out.push(buf); buf = ''; }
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
      var chunks = splitText(t);
      var target = detectLang(t) === 'en' ? en : zh;
      for (var j = 0; j < chunks.length; j++) target.push({ text: chunks[j], el: el });
    }
    if (!zh.length && !en.length) {
      /* Arbitrary HTML ebook: no semantic paragraph tags. Fall back to plain text. */
      var txt = (root.innerText || root.textContent || '').replace(/\s+/g, ' ').trim();
      var parts = splitText(txt);
      for (var m = 0; m < parts.length; m++) {
        var t2 = detectLang(parts[m]) === 'en' ? en : zh;
        t2.push({ text: parts[m], el: null });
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
  }
  function pauseSession() { killEngine(); render(); notifyState(); }

  function makeUtt(s, idx) {
    var u = new Utterance(s.chunks[idx].text);
    u.lang = s.lang === 'zh' ? 'zh-CN' : 'en-US';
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
    var s = S[lang];
    if (!s.chunks.length) return;
    if (fromStart || s.idx >= s.chunks.length) s.idx = 0;
    s.playing = true; s.gen++;
    resetQueue(s);
    fillWindow(s);
    if (!s.queue.length) { finish(s); return; }
    markNow(s);
    render(); notifyState();
  }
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
  function markNow(s) {
    /* Highlight the CURRENT sentence (one or more wrapped <span class="__tf_sent">),
       not the whole paragraph. Several sentences share a paragraph block, so we
       track by chunk index and only touch the DOM when it actually changes. */
    var idx = s.queue.length ? s.queue[0].idx : s.idx;
    if (s.lastMarkIdx === idx) return;
    clearMark(s);
    s.lastMarkIdx = idx;
    var ch = s.chunks[idx];
    if (!ch) return;
    var els = (ch.sentEls && ch.sentEls.length) ? ch.sentEls
            : (ch.el ? [ch.el] : null);
    s.lastEls = els;
    if (!els) return;
    for (var i = 0; i < els.length; i++) {
      if (els[i] && els[i].className != null) {
        els[i].className = String(els[i].className) + ' __tf_active';
      }
    }
  }
  function finish(s) {
    s.playing = false; s.queue = []; clearStuck(s); clearMark(s);
    render(); notifyState();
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
  function setRate(idx) { rateIdx = idx; replayCurrent(); }
  function setVoice(name) {
    voiceName = name;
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
    var txt = s ? ('朗读中 · ' + (s.lang === 'zh' ? '中文' : 'English') +
                   ' · ' + RATE_LABELS[rateIdx])
                 : '朗读已停止';
    if (txt === lastStateText) return;
    lastStateText = txt;
    try { window.AndroidTts.onState(txt); } catch (e) {}
  }

  /* ===================== 3b. per-sentence spans + click-to-read ========== */
  /* Wrap each collected sentence in a clickable <span class="__tf_sent"> so a tap
     starts reading from that exact sentence. The span carries the final chunk
     index, so the click handler can jump straight to it. Wrapping is best-effort:
     any failure on a block is swallowed and that block simply stays un-clickable. */
  function collapsedRangeToRaw(nodeVal, targetStart, targetEnd) {
    /* Map a [start,end) range in the *collapsed* (whitespace→single-space) view of
       nodeVal back to raw offsets within nodeVal. Returns [rawStart, rawEnd]. */
    var ci = 0, raw = 0, rs = -1, re = -1;
    while (raw <= nodeVal.length) {
      if (rs < 0 && ci >= targetStart) rs = raw;
      if (ci >= targetEnd) { re = raw; break; }
      if (raw >= nodeVal.length) break;
      var ch = nodeVal.charAt(raw);
      if (/\s/.test(ch)) {
        var j = raw;
        while (j < nodeVal.length && /\s/.test(nodeVal.charAt(j))) j++;
        if (ci > 0) ci += 1;
        raw = j;
      } else { ci += 1; raw += 1; }
    }
    if (rs < 0) rs = 0;
    if (re < 0) re = nodeVal.length;
    return [rs, re];
  }
  function normToRaw(str, target) {
    var ci = 0, raw = 0;
    while (raw < str.length) {
      if (ci >= target) break;
      var ch = str.charAt(raw);
      if (/\s/.test(ch)) {
        var j = raw;
        while (j < str.length && /\s/.test(str.charAt(j))) j++;
        if (ci > 0) ci += 1;
        raw = j;
      } else { ci += 1; raw += 1; }
    }
    return raw;
  }
  function wrapNode(node, arr) {
    var val = node.nodeValue;
    if (val == null || val.length === 0) return;
    var parts = [], cursor = 0, i;
    for (i = 0; i < arr.length; i++) {
      var iv = arr[i];
      if (iv.ls > cursor) parts.push(document.createTextNode(val.slice(cursor, iv.ls)));
      var span = document.createElement('span');
      span.className = '__tf_sent';
      span.setAttribute('data-tf-idx', String(iv.idx));
      span.textContent = val.slice(iv.ls, iv.le);
      parts.push(span);
      if (iv.ch.sentEls) iv.ch.sentEls.push(span);
      cursor = iv.le;
    }
    if (cursor < val.length) parts.push(document.createTextNode(val.slice(cursor)));
    var parent = node.parentNode;
    if (!parent) return;
    for (i = 0; i < parts.length; i++) parent.insertBefore(parts[i], node);
    parent.removeChild(node);
  }
  function wrapBlock(elx, items) {
    var walker = document.createTreeWalker(elx, NodeFilter.SHOW_TEXT, null, false);
    var segs = [], rpos = 0, n;
    while ((n = walker.nextNode())) {
      if (n.nodeValue == null || n.nodeValue.length === 0) continue;
      segs.push({ node: n, rStart: rpos, rEnd: rpos + n.nodeValue.length, raw: n.nodeValue });
      rpos += n.nodeValue.length;
    }
    if (!segs.length) return;
    var Traw = '', k;
    for (k = 0; k < segs.length; k++) Traw += segs[k].raw;
    var Tnorm = Traw.replace(/\s+/g, ' ');
    var cursor = 0;
    var byNode = new Map();
    for (k = 0; k < items.length; k++) {
      var it = items[k];
      var norm = it.ch.text.replace(/\s+/g, ' ');
      var cs = Tnorm.indexOf(norm, cursor);
      if (cs < 0) cs = cursor;
      var ce = cs + norm.length;
      cursor = ce;
      var gStart = normToRaw(Traw, cs);
      var gEnd = normToRaw(Traw, ce);
      for (var m = 0; m < segs.length; m++) {
        var sg = segs[m];
        if (sg.rEnd <= gStart || sg.rStart >= gEnd) continue;
        var ls = Math.max(sg.rStart, gStart) - sg.rStart;
        var le = Math.min(sg.rEnd, gEnd) - sg.rStart;
        if (le <= ls) continue;
        var pair = collapsedRangeToRaw(sg.raw, ls, le);
        ls = pair[0]; le = pair[1];
        if (le <= ls) continue;
        var arr = byNode.get(sg.node);
        if (!arr) { arr = []; byNode.set(sg.node, arr); }
        arr.push({ ls: ls, le: le, idx: it.idx, ch: it.ch });
      }
    }
    byNode.forEach(function (arr, node) {
      arr.sort(function (a, b) { return a.ls - b.ls; });
      wrapNode(node, arr);
    });
  }
  function applySentenceSpans() {
    ['zh', 'en'].forEach(function (lang) {
      var s = S[lang];
      if (!s.chunks.length) return;
      var map = new Map();
      var groups = [];
      s.chunks.forEach(function (ch, idx) {
        ch._idx = idx; ch._lang = lang; ch.sentEls = ch.sentEls || [];
        if (!ch.el) return;
        var g = map.get(ch.el);
        if (!g) { g = { el: ch.el, items: [] }; map.set(ch.el, g); groups.push(g); }
        g.items.push({ ch: ch, idx: idx });
      });
      groups.forEach(function (g) {
        try { wrapBlock(g.el, g.items); } catch (e) {}
      });
    });
  }
  function onSentenceClick(e) {
    var t = e.target;
    if (!t || !t.closest) return;
    /* Don't hijack taps on links, form controls, or our own bar. */
    if (t.closest('a, button, select, input, textarea, #__tf_tts_bar')) return;
    var span = t.closest('.__tf_sent');
    if (!span) return;
    var idx = parseInt(span.getAttribute('data-tf-idx'), 10);
    if (isNaN(idx)) return;
    var lang = null;
    if (S.zh.chunks[idx] && S.zh.chunks[idx]._lang === 'zh') lang = 'zh';
    else if (S.en.chunks[idx] && S.en.chunks[idx]._lang === 'en') lang = 'en';
    if (!lang) return;
    var s = S[lang];
    if (!s.chunks.length || idx < 0 || idx >= s.chunks.length) return;
    s.idx = idx;
    begin(lang, false);
  }

  /* ===================== 4. blog-style reading bar ===================== */
  var CSS =
    '#__tf_tts_bar{position:fixed;left:0;right:0;bottom:0;z-index:2147483647;' +
    'background:#f7f4ee;border-top:1px solid #d9d0bd;box-shadow:0 -2px 12px rgba(30,40,55,.14);' +
    'font:14px/1.5 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;' +
    'color:#2b3440;padding:8px 10px 10px;overflow:visible;touch-action:pan-y}' +
    '#__tf_tts_bar *{box-sizing:border-box}' +
    '.__tf_ctl{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:6px}' +
    '.__tf_ctl label{font-size:12px;color:#6b6152;white-space:nowrap}' +
    '.__tf_ctl select{font-size:13px;padding:3px 6px;border:1px solid #c9bfa8;' +
      'border-radius:4px;background:#fff;color:#2b3440;max-width:44vw}' +
    '.__tf_sess{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin:4px 0}' +
    '.__tf_play,.__tf_stop{font:13px/1.2 inherit;padding:6px 12px;border-radius:5px;' +
      'cursor:pointer;border:1px solid #c9bfa8;background:#fff;color:#2b3440}' +
    '.__tf_play{background:#e9e0cc;color:#2f4a63;min-width:104px;font-weight:600}' +
    '.__tf_stop{background:#f3ece0}' +
    '.__tf_prog{flex:1;min-width:56px;height:6px;background:#e5ddcb;border-radius:3px;overflow:hidden}' +
    '.__tf_prog i{display:block;height:100%;width:0;background:#8b6f47}' +
    '.__tf_now{font-size:12px;color:#7a715f;flex:1 1 100%;white-space:nowrap;' +
      'overflow:hidden;text-overflow:ellipsis}' +
    '.__tf_active{background:#fdf3d8!important;box-shadow:inset 3px 0 0 #b4402f}' +
    '.__tf_sent{cursor:pointer}' +
    /* No !important here: pages with their own fixed-height body (NCE-style
       readers) must keep their layout instead of being forced into ours. */
    'body{padding-bottom:96px}';

  /* Only a bar that actually rendered counts. A page may reference blog-tts.js
     that 404s on the TF card; in that case we must still provide our own bar. */
  function pageHasOwnTts() {
    return document.querySelector('.tts-bar, .tts-btn-group, #__tf_tts_bar') !== null;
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
    var cur = sel.value;
    var html = '<option value="">自动 / Auto</option>';
    if (zh.length) html += '<optgroup label="中文 zh">' + optItems(zh) + '</optgroup>';
    if (en.length) html += '<optgroup label="English en">' + optItems(en) + '</optgroup>';
    if (other.length) html += '<optgroup label="其他 / Other">' + optItems(other) + '</optgroup>';
    sel.innerHTML = html;
    if (cur) { try { sel.value = cur; } catch (e) {} }
  }

  function buildBar() {
    if (pageHasOwnTts()) return false;
    if (document.body && document.body.getAttribute('data-tf-dir') === '1') return false;
    var head = document.head || document.documentElement;
    var style = document.createElement('style');
    style.id = '__tf_tts_style';
    style.textContent = CSS;
    head.appendChild(style);

    var bar = document.createElement('div');
    bar.id = '__tf_tts_bar';
    var html = '<div class="__tf_ctl">' +
      '<label for="__tf_speed">语速 / Speed</label><select id="__tf_speed">';
    for (var i = 0; i < RATES.length; i++) {
      html += '<option value="' + i + '"' + (i === rateIdx ? ' selected' : '') + '>' + RATE_LABELS[i] + '</option>';
    }
    html += '</select><label for="__tf_voice">音色 / Voice</label><select id="__tf_voice">' +
            '<option value="">自动 / Auto</option></select></div>';

    var keys = ['zh', 'en'];
    for (var k = 0; k < keys.length; k++) {
      var lang = keys[k];
      if (!S[lang].chunks.length) continue;
      html += '<div class="__tf_sess" data-lang="' + lang + '">' +
        '<button type="button" class="__tf_play">' + LABEL[lang].play + '</button>' +
        '<span class="__tf_prog"><i></i></span>' +
        '<button type="button" class="__tf_stop">' + LABEL[lang].stop + '</button>' +
        '<span class="__tf_now"></span></div>';
    }
    bar.innerHTML = html;
    document.body.appendChild(bar);

    var speedSel = bar.querySelector('#__tf_speed');
    speedSel.addEventListener('change', function () {
      setRate(parseInt(speedSel.value, 10));
    });

    var voiceSel = bar.querySelector('#__tf_voice');
    voiceSel.addEventListener('change', function () { setVoice(voiceSel.value); });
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
    return true;
  }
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
    if (fromStart) s.idx = 0;
    s.playing = true; s.gen++;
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
    if (!active) { render(); return; }
    active.playing = false; active.queue = []; clearStuck(active); clearMark(active);
    render(); notifyState();
  }
  window.__nativeReadPage = function () { window.__tfStart('zh'); };
  window.__nativeReadStop = function () { stopAll(); };

  function init() {
    if (document.body && document.body.getAttribute('data-tf-dir') === '1') return;
    var root = document.querySelector('.post-content') ||
               document.querySelector('article') ||
               document.querySelector('main') || document.body;
    if (!root || !document.body) return;
    var collected = collect(root);
    S.zh.chunks = collected.zh;
    S.en.chunks = collected.en;
    if (!S.zh.chunks.length && !S.en.chunks.length) return;
    if (!pageHasOwnTts()) {
      /* Wrap each sentence in a clickable span so a tap starts reading from it.
         Skipped when the page ships its own blog-tts.js bar (it manages its own
         spans and we must not mutate its DOM). */
      applySentenceSpans();
      document.addEventListener('click', onSentenceClick);
    }
    barReady = buildBar();
    if (barReady) render();
  }
  /* Give an in-page blog-tts.js time to render its own bar before we decide. */
  function boot() { if (!pageHasOwnTts()) init(); }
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
