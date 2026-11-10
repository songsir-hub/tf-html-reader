/* Injected into every HTML page by the local server.
   Provides a Web Speech API compatible facade over Android's native TextToSpeech,
   so existing page scripts (e.g. blog-tts.js) work without modification. */
(function () {
  'use strict';
  if (!window.AndroidTts) return;

  var map = {};
  var seq = 0;
  var currentId = null;
  var pausedU = null;

  var voices = [
    { name: 'Android 中文语音', lang: 'zh-CN', voiceURI: 'native:zh-CN', 'default': true, localService: true },
    { name: 'Android English', lang: 'en-US', voiceURI: 'native:en-US', 'default': false, localService: true }
  ];

  function Utterance(text) {
    this.text = String(text == null ? '' : text);
    this.lang = 'zh-CN';
    this.rate = 1;
    this.pitch = 1;
    this.volume = 1;
    this.voice = null;
    this.onstart = null;
    this.onend = null;
    this.onerror = null;
    this.onboundary = null;
    this.onpause = null;
    this.onresume = null;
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

  var synth = {
    speaking: false,
    pending: false,
    paused: false,
    onvoiceschanged: null,
    getVoices: function () { return voices.slice(); },
    speak: function (u) {
      if (!(u instanceof Utterance)) return;
      map[u._id] = u;
      synth.speaking = true;
      synth.pending = false;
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
      map = {};
      currentId = null;
      pausedU = null;
      synth.speaking = false;
      synth.pending = false;
      synth.paused = false;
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
        var src = pausedU;
        delete map[src._id];
        var u = new Utterance(src.text);
        u.lang = src.lang; u.rate = src.rate; u.pitch = src.pitch;
        synth.speak(u);
        pausedU = null;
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
    for (var k in map) { if (Object.prototype.hasOwnProperty.call(map, k)) { synth.speaking = true; break; } }
    if (type === 'end') fire(u, 'onend', {});
    else fire(u, 'onerror', { error: err || 'synthesis-failed' });
  };

  /* App-level "read this page" button: chunk body text into short utterances. */
  window.__nativeReadPage = function (text) {
    var s = String(text == null ? '' : text).replace(/\s+/g, ' ').trim();
    if (!s) return;
    var rough = s.match(/[^。！？；，、,.!?;]+[。！？；，、,.!?;]?/g) || [s];
    var chunks = [], buf = '';
    for (var i = 0; i < rough.length; i++) {
      buf += rough[i];
      if (buf.length >= 70) { chunks.push(buf); buf = ''; }
    }
    if (buf) chunks.push(buf);
    try { window.AndroidTts.cancel(); } catch (e) {}
    map = {}; currentId = null; pausedU = null;
    synth.paused = false;
    var cjk = 0, latin = 0;
    for (var j = 0; j < s.length && j < 400; j++) {
      var c = s.charAt(j);
      if (c >= '\u4e00' && c <= '\u9fff') cjk++;
      else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) latin++;
    }
    var lang = cjk > latin ? 'zh-CN' : 'en-US';
    for (var m = 0; m < chunks.length; m++) {
      var u = new Utterance(chunks[m]);
      u.lang = lang;
      synth.speak(u);
    }
  };
  window.__nativeReadStop = function () { synth.cancel(); };

  setTimeout(function () {
    if (typeof synth.onvoiceschanged === 'function') {
      try { synth.onvoiceschanged({}); } catch (e) {}
    }
  }, 0);
})();
