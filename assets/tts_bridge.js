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

  /* 2026-12-19 Song: 当前 TTS 引擎身份 {pkg,label,multi,usable}。
     系统禁用第三方引擎（ColorOS Athena 禁用 MultiTTS）后默认引擎会回落到
     讯飞，下拉里就变成 zh/en/ru/jgo 之类的语种码——这是"音色选择有问题"
     的根因。native 侧 getEngineInfo() 给出引擎包名，供 UI 判别并给出提示。 */
  function engineInfo() {
    try {
      var s = window.AndroidTts && window.AndroidTts.getEngineInfo;
      if (typeof s === 'function') {
        var o = JSON.parse(window.AndroidTts.getEngineInfo() || '{}');
        if (o && typeof o === 'object') return o;
      }
    } catch (e) {}
    return null;
  }
  function openTtsSettings() {
    try {
      if (window.AndroidTts && typeof window.AndroidTts.openTtsSettings === 'function') {
        window.AndroidTts.openTtsSettings();
      }
    } catch (e) {}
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
/* 2026-12-19 全语言（离线内置十二语种）：zh-CN / en / zh-TW / ja / ko / fr / de / es / pt / hi / ru / ar。 */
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
    engineWarn: "当前音色引擎：{engine}（非离线神经引擎，音色下拉只剩语种码）",
    btnTtsSettings: "去系统 TTS 设置",
    labelExpand: "展开朗读控制 / 双击正文也可切换",
    blackout: "后台播放",
    blackoutOn: "后台播放 ✓",
    blackoutTitle: "默认朗读时屏幕常亮；开启后进入后台播放，可黑屏继续听，点屏幕唤醒",
    sessions: "种语言",
    seqPlay: "顺序朗读",
    btnNote: "笔记",
    addBm: "加书签",
    addHl: "划重点",
    exportHl: "导出重点",
    saved: "已保存",
    noSel: "请先长按选中文字",
    bmList: "书签",
    hlList: "重点",
    empty: "（空）",
    jump: "跳转",
    del: "删除",
    close: "关闭",
    resumed: "已恢复上次阅读位置",
    exportFail: "导出失败，请检查存储空间",
    exportTitle: "博雅阅读器 · 重点摘录",
    bookLabel: "书目：",
    timeLabel: "导出时间：",
    hlEmpty: "还没有划重点",
    addEx: "＋ 摘录",
    exList: "摘录",
    exEmpty: "还没有摘录",
    exDlgTitle: "摘录批注",
    exNoteHint: "写一句批注（可空）",
    exSave: "保存摘录",
    exCancel: "取消",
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
    engineWarn: "Voice engine: {engine} (not the offline neural engine — voice list shows language codes only)",
    btnTtsSettings: "Open TTS settings",
    labelExpand: "Show reading controls / or double-tap the text",
    blackout: "Background playback",
    blackoutOn: "Background playback ✓",
    blackoutTitle: "Screen stays on while reading by default; when on, audio continues with the screen off. Tap the screen to wake.",
    sessions: " languages",
    seqPlay: "Read in order",
    btnNote: "Notes",
    addBm: "Bookmark",
    addHl: "Highlight",
    exportHl: "Export highlights",
    saved: "Saved",
    noSel: "Long-press to select text first",
    bmList: "Bookmarks",
    hlList: "Highlights",
    empty: "(empty)",
    jump: "Go",
    del: "Delete",
    close: "Close",
    resumed: "Resumed last reading position",
    exportFail: "Export failed - check storage space",
    exportTitle: "Boya Reader - highlights",
    bookLabel: "Book: ",
    timeLabel: "Exported: ",
    hlEmpty: "No highlights yet",
    addEx: "+ Excerpt",
    exList: "Excerpts",
    exEmpty: "No excerpts yet",
    exDlgTitle: "Excerpt note",
    exNoteHint: "Add a note (optional)",
    exSave: "Save excerpt",
    exCancel: "Cancel",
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
    engineWarn: "當前音色引擎：{engine}（非離線神經引擎，音色下拉只剩語種碼）",
    btnTtsSettings: "去系統 TTS 設定",
    labelExpand: "展開朗讀控制 / 雙擊正文也可切換",
    blackout: "後台播放",
    blackoutOn: "後台播放 ✓",
    blackoutTitle: "預設朗讀時螢幕常亮；開啟後進入後台播放，可關閉螢幕繼續聽，點螢幕喚醒。",
    sessions: "種語言",
    seqPlay: "順序朗讀",
    btnNote: "筆記",
    addBm: "加書籤",
    addHl: "劃重點",
    exportHl: "匯出重點",
    saved: "已儲存",
    noSel: "請先長按選取文字",
    bmList: "書籤",
    hlList: "重點",
    empty: "（空）",
    jump: "跳轉",
    del: "刪除",
    close: "關閉",
    resumed: "已恢復上次閱讀位置",
    exportFail: "匯出失敗，請檢查儲存空間",
    exportTitle: "博雅閱讀器 · 重點摘錄",
    bookLabel: "書目：",
    timeLabel: "匯出時間：",
    hlEmpty: "還沒有劃重點",
    addEx: "＋ 摘錄",
    exList: "摘錄",
    exEmpty: "還沒有摘錄",
    exDlgTitle: "摘錄批註",
    exNoteHint: "寫一句批註（可空）",
    exSave: "保存摘錄",
    exCancel: "取消",
    langZh: "中文",
    langEn: "English"
  },
  'ja': {
    playZh: "中国語を読む",
    pause: "一時停止",
    resume: "再開",
    restart: "再読み",
    stop: "停止",
    done: "完了",
    stateReading: "読み上げ中 · ",
    stateStopped: "テキストをダブルタップして読み上げる · 読み上げを停止しました",
    optAuto: "自動",
    groupZh: "中国語 (zh)",
    groupOther: "その他",
    labelSpeed: "速度",
    labelVoice: "声",
    engineWarn: "音声エンジン：{engine}（オフライン神経エンジンではありません）",
    btnTtsSettings: "TTS 設定を開く",
    labelExpand: "読み上げコントロールを表示 / またはテキストをダブルタップ",
    blackout: "バックグラウンド再生",
    blackoutOn: "バックグラウンド再生 ✓",
    blackoutTitle: "デフォルトでは読み上げ中画面がオンになります。オンにすると、画面をオフにしていても音声が再生されます。画面をタップすると再起動します。",
    sessions: "言語",
    seqPlay: "順番に読み上げる",
    btnNote: "メモ",
    addBm: "ブックマーク",
    addHl: "ハイライト",
    exportHl: "ハイライトをエクスポート",
    saved: "保存済み",
    noSel: "テキストを選択するには長く押してください",
    bmList: "ブックマーク",
    hlList: "ハイライト",
    empty: "（なし）",
    jump: "移動",
    del: "削除",
    close: "閉じる",
    resumed: "最後の読み位置から再開",
    exportFail: "エクスポートに失敗 - ストレージ容量を確認してください",
    exportTitle: "Boya Reader - ハイライト",
    bookLabel: "書籍：",
    timeLabel: "エクスポート日時：",
    hlEmpty: "ハイライトはまだありません",
    addEx: "＋ 抜粋",
    exList: "抜粋",
    exEmpty: "抜粋はまだありません",
    exDlgTitle: "抜粋の注",
    exNoteHint: "一言の注（空欄可）",
    exSave: "抜粋を保存",
    exCancel: "キャンセル",
    langZh: "中国語",
    langEn: "英語"
  },
  'ko': {
    playZh: "중국어 읽기",
    pause: "일시정지",
    resume: "계속",
    restart: "다시 읽기",
    stop: "정지",
    done: "완료됨",
    stateReading: "읽는 중 · ",
    stateStopped: "텍스트를 두 번 탭하여 읽기 · 읽기 정지됨",
    optAuto: "자동",
    groupZh: "중국어",
    groupOther: "기타",
    labelSpeed: "속도",
    labelVoice: "목소리",
    engineWarn: "음성 엔진: {engine} (오프라인 신경 엔진 아님)",
    btnTtsSettings: "TTS 설정 열기",
    labelExpand: "읽기 컨트롤 표시 / 또는 텍스트 두 번 탭",
    blackout: "배경 재생",
    blackoutOn: "배경 재생 ✓",
    blackoutTitle: "읽는 동안 기본적으로 화면이 켜져 있습니다. 켜져 있으면 화면이 꺼진 상태로 오디오가 계속 재생됩니다. 화면을 탭하여 깨웁니다.",
    sessions: "개 언어",
    seqPlay: "순서대로 읽기",
    btnNote: "메모",
    addBm: "북마크",
    addHl: "하이라이트",
    exportHl: "강조 내보내기",
    saved: "저장됨",
    noSel: "먼저 길게 눌러 텍스트를 선택하세요",
    bmList: "북마크",
    hlList: "강조 표시",
    empty: "(비어 있음)",
    jump: "이동",
    del: "삭제",
    close: "닫기",
    resumed: "마지막 읽기 위치를 재개했습니다",
    exportFail: "내보내기 실패 - 저장 공간 확인",
    exportTitle: "Boya 리더 - 강조 표시",
    bookLabel: "책: ",
    timeLabel: "내보낸 시간: ",
    hlEmpty: "아직 강조 표시가 없습니다",
    addEx: "＋ 발췌",
    exList: "발췌",
    exEmpty: "아직 발췌가 없습니다",
    exDlgTitle: "발췌 메모",
    exNoteHint: "한 줄 메모(선택)",
    exSave: "발췌 저장",
    exCancel: "취소",
    langZh: "중국어",
    langEn: "영어"
  },
  'fr': {
    playZh: "Lire en chinois",
    pause: "Pause",
    resume: "Reprendre",
    restart: "Relire",
    stop: "Arrêter",
    done: "Terminé",
    stateReading: "Lecture en cours · ",
    stateStopped: "Double-touchez le texte pour lire · Lecture arrêtée",
    optAuto: "Auto",
    groupZh: "Chinois (zh)",
    groupOther: "Autres",
    labelSpeed: "Vitesse",
    labelVoice: "Voix",
    engineWarn: "Moteur vocal : {engine} (pas le moteur neuronal hors-ligne)",
    btnTtsSettings: "Ouvrir les paramètres TTS",
    labelExpand: "Afficher les contrôles de lecture / ou double-touchez le texte",
    blackout: "Lecture en arrière-plan",
    blackoutOn: "Lecture en arrière-plan ✓",
    blackoutTitle: "L'écran reste allumé par défaut pendant la lecture ; lorsque cette option est activée, l'audio se poursuit avec l'écran éteint. Touchez l'écran pour le réactiver.",
    sessions: "langues",
    seqPlay: "Lire dans l'ordre",
    btnNote: "Notes",
    addBm: "Signet",
    addHl: "Surligner",
    exportHl: "Exporter les passages surlignés",
    saved: "Enregistré",
    noSel: "Appuyez longuement pour sélectionner le texte d'abord",
    bmList: "Signets",
    hlList: "Passages surlignés",
    empty: "(vide)",
    jump: "Aller",
    del: "Supprimer",
    close: "Fermer",
    resumed: "Dernière position de lecture reprise",
    exportFail: "Échec de l'exportation - vérifiez l'espace de stockage",
    exportTitle: "Boya Reader - passages surlignés",
    bookLabel: "Livre : ",
    timeLabel: "Exporté : ",
    hlEmpty: "Aucun passage surligné pour l'instant",
    addEx: "+ Extrait",
    exList: "Extraits",
    exEmpty: "Aucun extrait pour l'instant",
    exDlgTitle: "Note d'extrait",
    exNoteHint: "Ajouter une note (facultatif)",
    exSave: "Enregistrer l'extrait",
    exCancel: "Annuler",
    langZh: "Chinois",
    langEn: "Anglais"
  },
  'de': {
    playZh: "Chinesisch vorlesen",
    pause: "Pause",
    resume: "Fortsetzen",
    restart: "Erneut vorlesen",
    stop: "Stopp",
    done: "Fertig",
    stateReading: "Vorlesen · ",
    stateStopped: "Text doppelt antippen, um vorzulesen · Vorlesen gestoppt",
    optAuto: "Automatisch",
    groupZh: "Chinesisch zh",
    groupOther: "Sonstige",
    labelSpeed: "Tempo",
    labelVoice: "Stimme",
    engineWarn: "Sprach-Engine: {engine} (nicht die Offline-Neural-Engine)",
    btnTtsSettings: "TTS-Einstellungen öffnen",
    labelExpand: "Leseelemente anzeigen / oder Text doppelt antippen",
    blackout: "Wiedergabe im Hintergrund",
    blackoutOn: "Wiedergabe im Hintergrund ✓",
    blackoutTitle: "Der Bildschirm bleibt standardmäßig beim Vorlesen eingeschaltet; bei aktiviertem Hintergrundmodus läuft die Audio-Wiedergabe weiter, wenn der Bildschirm ausgeschaltet ist. Tippe auf den Bildschirm, um ihn wieder einzuschalten.",
    sessions: " Sprachen",
    seqPlay: "In Reihenfolge vorlesen",
    btnNote: "Notizen",
    addBm: "Lesezeichen",
    addHl: "Hervorhebung",
    exportHl: "Highlights exportieren",
    saved: "Gespeichert",
    noSel: "Text zuerst lange drücken, um ihn auszuwählen",
    bmList: "Lesezeichen",
    hlList: "Markierungen",
    empty: "(leer)",
    jump: "Gehe zu",
    del: "Löschen",
    close: "Schließen",
    resumed: "Letzte Leseposition wiederhergestellt",
    exportFail: "Export fehlgeschlagen – Speicherplatz prüfen",
    exportTitle: "Boya Reader - Markierungen",
    bookLabel: "Buch: ",
    timeLabel: "Exportiert: ",
    hlEmpty: "Noch keine Markierungen",
    addEx: "+ Zitat",
    exList: "Zitate",
    exEmpty: "Noch keine Zitate",
    exDlgTitle: "Zitatnotiz",
    exNoteHint: "Notiz hinzufügen (optional)",
    exSave: "Zitat speichern",
    exCancel: "Abbrechen",
    langZh: "Chinesisch",
    langEn: "Englisch"
  },
  'es': {
    playZh: "Leer en chino",
    pause: "Pausa",
    resume: "Reanudar",
    restart: "Releer",
    stop: "Detener",
    done: "Finalizado",
    stateReading: "Leyendo · ",
    stateStopped: "Toca el texto dos veces para leer · Lectura detenida",
    optAuto: "Auto",
    groupZh: "Chino zh",
    groupOther: "Otros",
    labelSpeed: "Velocidad",
    labelVoice: "Voz",
    engineWarn: "Motor de voz: {engine} (no es el motor neuronal sin conexión)",
    btnTtsSettings: "Abrir ajustes de TTS",
    labelExpand: "Mostrar controles de lectura / o toca el texto dos veces",
    blackout: "Reproducción en segundo plano",
    blackoutOn: "Reproducción en segundo plano ✓",
    blackoutTitle: "La pantalla se mantiene encendida durante la lectura de forma predeterminada; si está activado, el audio continúa con la pantalla apagada. Toca la pantalla para activarla.",
    sessions: " idiomas",
    seqPlay: "Leer en orden",
    btnNote: "Notas",
    addBm: "Marcar",
    addHl: "Resaltar",
    exportHl: "Exportar resaltados",
    saved: "Guardado",
    noSel: "Mantén pulsado para seleccionar texto primero",
    bmList: "Marcadores",
    hlList: "Resaltados",
    empty: "(vacío)",
    jump: "Ir",
    del: "Eliminar",
    close: "Cerrar",
    resumed: "Se reanudó la última posición de lectura",
    exportFail: "Error al exportar: verifica el espacio de almacenamiento",
    exportTitle: "Boya Reader - resaltados",
    bookLabel: "Libro: ",
    timeLabel: "Exportado: ",
    hlEmpty: "Aún no hay resaltados",
    addEx: "+ Extracto",
    exList: "Extractos",
    exEmpty: "Aún no hay extractos",
    exDlgTitle: "Nota del extracto",
    exNoteHint: "Añadir una nota (opcional)",
    exSave: "Guardar extracto",
    exCancel: "Cancelar",
    langZh: "Chino",
    langEn: "Inglés"
  },
  'pt': {
    playZh: "Ler em Chinês",
    pause: "Pausar",
    resume: "Retomar",
    restart: "Reler",
    stop: "Parar",
    done: "Concluído",
    stateReading: "Lendo · ",
    stateStopped: "Toque duplo no texto para ler · Leitura interrompida",
    optAuto: "Automático",
    groupZh: "Chinês zh",
    groupOther: "Outros",
    labelSpeed: "Velocidade",
    labelVoice: "Voz",
    engineWarn: "Motor de voz: {engine} (não é o motor neural offline)",
    btnTtsSettings: "Abrir definições de TTS",
    labelExpand: "Mostrar controles de leitura / ou toque duplo no texto",
    blackout: "Reprodução em segundo plano",
    blackoutOn: "Reprodução em segundo plano ✓",
    blackoutTitle: "Por padrão, a tela permanece ligada durante a leitura; quando ativado, o áudio continua com a tela desligada. Toque na tela para ligar.",
    sessions: " idiomas",
    seqPlay: "Ler em ordem",
    btnNote: "Notas",
    addBm: "Marcar",
    addHl: "Destacar",
    exportHl: "Exportar destaques",
    saved: "Salvo",
    noSel: "Segure pressionado para selecionar texto primeiro",
    bmList: "Marque-páginas",
    hlList: "Destaques",
    empty: "(vazio)",
    jump: "Ir",
    del: "Excluir",
    close: "Fechar",
    resumed: "Retomada na última posição de leitura",
    exportFail: "Falha na exportação - verifique o espaço de armazenamento",
    exportTitle: "Boya Reader - destaques",
    bookLabel: "Livro: ",
    timeLabel: "Exportado: ",
    hlEmpty: "Ainda não há destaques",
    addEx: "+ Excerto",
    exList: "Excertos",
    exEmpty: "Ainda não há excertos",
    exDlgTitle: "Nota do excerto",
    exNoteHint: "Acrescentar nota (opcional)",
    exSave: "Guardar excerto",
    exCancel: "Cancelar",
    langZh: "Chinês",
    langEn: "Inglês"
  },
  'hi': {
    playZh: "चीनी पढ़ें",
    pause: "रोकें",
    resume: "जारी रखें",
    restart: "फिर से पढ़ें",
    stop: "बंद करें",
    done: "पूर्ण",
    stateReading: "पढ़ रहा है · ",
    stateStopped: "पढ़ने के लिए टेक्स्ट पर डबल-टैप करें · पढ़ना बंद हो गया",
    optAuto: "स्वचालित",
    groupZh: "चीनी zh",
    groupOther: "अन्य",
    labelSpeed: "गति",
    labelVoice: "आवाज़",
    engineWarn: "वॉइस इंजन: {engine} (ऑफ़लाइन न्यूरल इंजन नहीं)",
    btnTtsSettings: "TTS सेटिंग खोलें",
    labelExpand: "पढ़ने के नियंत्रण दिखाएँ / या टेक्स्ट पर डबल-टैप करें",
    blackout: "पृष्ठभूमि प्लेबैक",
    blackoutOn: "पृष्ठभूमि प्लेबैक ✓",
    blackoutTitle: "डिफ़ॉल्ट रूप से पढ़ते समय स्क्रीन चालू रहती है; चालू होने पर, स्क्रीन बंद होने पर ऑडियो जारी रहती है। जागने के लिए स्क्रीन पर टैप करें।",
    sessions: " भाषाएँ",
    seqPlay: "क्रम में पढ़ें",
    btnNote: "नोट्स",
    addBm: "बुकमार्क करें",
    addHl: "हाइलाइट करें",
    exportHl: "हाईलाइट्स निर्यात करें",
    saved: "सहेजा गया",
    noSel: "पहले टेक्स्ट चुनने के लिए देर तक दबाए रखें",
    bmList: "बुकमार्क्स",
    hlList: "हाईलाइट्स",
    empty: "(खाली)",
    jump: "जाएँ",
    del: "हटाएँ",
    close: "बंद करें",
    resumed: "पिछली पढ़ने की स्थिति फिर से शुरू की गई",
    exportFail: "निर्यात असफल - स्टोरेज जगह की जाँच करें",
    exportTitle: "Boya Reader - हाईलाइट्स",
    bookLabel: "पुस्तक: ",
    timeLabel: "निर्यात किया गया: ",
    hlEmpty: "अभी तक कोई हाईलाइट नहीं",
    addEx: "+ निरुपन",
    exList: "निरुपन",
    exEmpty: "अभी तक कोई निरुपन नहीं",
    exDlgTitle: "निरुपन टिप्पणी",
    exNoteHint: "एक पंक्ति की टिप्पणी (वैकल्पिक)",
    exSave: "निरुपन सहेजें",
    exCancel: "रद्द करें",
    langZh: "चीनी",
    langEn: "अंग्रेज़ी"
  },
  'ru': {
    playZh: "Читать по-китайски",
    pause: "Пауза",
    resume: "Продолжить",
    restart: "Прочитать заново",
    stop: "Остановить",
    done: "Готово",
    stateReading: "Чтение · ",
    stateStopped: "Дважды коснитесь текста для чтения · Чтение остановлено",
    optAuto: "Авто",
    groupZh: "Китайский zh",
    groupOther: "Другие",
    labelSpeed: "Скорость",
    labelVoice: "Голос",
    engineWarn: "Голосовой движок: {engine} (не офлайн-нейродвижок)",
    btnTtsSettings: "Открыть настройки TTS",
    labelExpand: "Показать элементы управления чтением / или дважды коснитесь текста",
    blackout: "Фоновое воспроизведение",
    blackoutOn: "Фоновое воспроизведение ✓",
    blackoutTitle: "По умолчанию экран остается включенным во время чтения; при включении аудио продолжается при выключенном экране. Коснитесь экрана, чтобы разбудить его.",
    sessions: " языков",
    seqPlay: "Читать последовательно",
    btnNote: "Заметки",
    addBm: "Закладка",
    addHl: "Выделение",
    exportHl: "Экспорт выделенного текста",
    saved: "Сохранено",
    noSel: "Сначала выделите текст долгим нажатием",
    bmList: "Закладки",
    hlList: "Выделенное",
    empty: "(пусто)",
    jump: "Перейти",
    del: "Удалить",
    close: "Закрыть",
    resumed: "Последняя позиция чтения восстановлена",
    exportFail: "Ошибка экспорта — проверьте место в памяти",
    exportTitle: "Boya Reader - выделенное",
    bookLabel: "Книга: ",
    timeLabel: "Экспортировано: ",
    hlEmpty: "Выделенного пока нет",
    addEx: "+ Цитата",
    exList: "Цитаты",
    exEmpty: "Цитат пока нет",
    exDlgTitle: "Замечание к цитате",
    exNoteHint: "Добавить замечание (необязательно)",
    exSave: "Сохранить цитату",
    exCancel: "Отмена",
    langZh: "Китайский",
    langEn: "Английский"
  },
  'ar': {
    playZh: "الاستماع بالصينية",
    pause: "إيقاف مؤقت",
    resume: "استئناف",
    restart: "إعادة الاستماع",
    stop: "إيقاف",
    done: "اكتمل",
    stateReading: "استماع · ",
    stateStopped: "انقر نقرتين على النص للاستماع · توقّف الاستماع",
    optAuto: "تلقائي",
    groupZh: "الصينية",
    groupOther: "أخرى",
    labelSpeed: "السرعة",
    labelVoice: "الصوت",
    engineWarn: "محرك الصوت: {engine} (ليس المحرك العصبي دون اتصال)",
    btnTtsSettings: "فتح إعدادات TTS",
    labelExpand: "عرض أدوات الاستماع / أو انقر نقرتين على النص",
    blackout: "تشغيل في الخلفية",
    blackoutOn: "تشغيل في الخلفية ✓",
    blackoutTitle: "يبقى الشاشة مضاءةً أثناء الاستماع افتراضياً؛ عند التفعيل، يستمر الصوت مع إطفاء الشاشة. انقر الشاشة للتفعيل.",
    sessions: "لغات",
    seqPlay: "الاستماع بالترتيب",
    btnNote: "ملاحظات",
    addBm: "علامة مرجعية",
    addHl: "تمييز",
    exportHl: "تصدير المُبرزات",
    saved: "تم الحفظ",
    noSel: "اضغط مطولًا أولًا لتحديد النص",
    bmList: "العلامات المرجعية",
    hlList: "المُبرزات",
    empty: "(فارغ)",
    jump: "اذهب",
    del: "حذف",
    close: "إغلاق",
    resumed: "تم استئناف آخر موضع قراءة",
    exportFail: "فشل التصدير - تحقق من مساحة التخزين",
    exportTitle: "قارئ بويا - المُبرزات",
    bookLabel: "كتاب: ",
    timeLabel: "تم التصدير: ",
    hlEmpty: "لا توجد مُبرزات بعد",
    addEx: "+ مقتطف",
    exList: "مقتطفات",
    exEmpty: "لا توجد مقتطفات بعد",
    exDlgTitle: "ملاحظة المقتطف",
    exNoteHint: "أضف ملاحظة (اختياري)",
    exSave: "حفظ المقتطف",
    exCancel: "إلغاء",
    langZh: "الصينية",
    langEn: "الإنجليزية"
  },

};
/* 2026-12-19 全语言（离线内置十二语种）：按主语言归一到内置词表键，未命中回退英文。 */
var UI_LANG_BASE = { 'ja': 'ja', 'ko': 'ko', 'fr': 'fr', 'de': 'de', 'es': 'es', 'pt': 'pt', 'hi': 'hi', 'ru': 'ru', 'ar': 'ar', 'iw': 'ar' };
function uiLangKey(raw) {
  raw = String(raw || '');
  if (UI_DICT[raw]) return raw;
  var parts = raw.replace(/_/g, '-').split('-');
  var lang = (parts[0] || '').toLowerCase();
  var region = (parts[1] || '').toUpperCase();
  if (lang === 'zh') return (region === 'TW' || region === 'HK' || region === 'MO') ? 'zh-TW' : 'zh-CN';
  if (lang === 'en') return 'en';
  return UI_LANG_BASE[lang] || 'en';
}
UI_LANG = uiLangKey(UI_LANG);
var UI_TXT = UI_DICT[UI_LANG] || UI_DICT['en'];

  var RATES = [0.8, 1.0, 1.25, 1.5, 1.75, 2.0, 3.0];
  var RATE_LABELS = ['0.8×', '1.0×', '1.25×', '1.5×', '1.75×', '2.0×', '3.0×'];
  /* 2026-12-30 Song: 会话行按钮文案一律走 UI_TXT，不再硬编码英文
     "Read English / Pause / Resume / Stop"。旧版 en 桶硬编码英文，导致
     日语书/中日对照书里日语会话行显示 "Pause/Stop" 或 "Read English"，
     与引擎实际朗读的日语不符。 */
  var LABEL = {
    zh: { play: UI_TXT.playZh, pause: UI_TXT.pause, resume: UI_TXT.resume, restart: UI_TXT.restart, stop: UI_TXT.stop, done: UI_TXT.done },
    en: { play: UI_TXT.playZh, pause: UI_TXT.pause, resume: UI_TXT.resume, restart: UI_TXT.restart, stop: UI_TXT.stop, done: UI_TXT.done },
    seq: { play: UI_TXT.seqPlay, pause: UI_TXT.pause, resume: UI_TXT.resume, restart: UI_TXT.restart, stop: UI_TXT.stop, done: UI_TXT.done }
  };

  /* Per-language play-button label: show the REAL script detected in the bucket,
     localized to the current UI language. Kept outside UI_DICT on purpose so the
     12-language table parity guard (JS keys == Java enKeys()) stays untouched. */
  var LANG_NAME_ZH = {
    'zh-CN': UI_TXT.playZh, 'en-US': '读英语', 'ja-JP': '读日语', 'ko-KR': '读韩语',
    'fr-FR': '读法语', 'de-DE': '读德语', 'es-ES': '读西班牙语', 'ru-RU': '读俄语',
    'el-GR': '读希腊语', 'pt-PT': '读葡萄牙语', 'hi-IN': '读印地语', 'ar-SA': '读阿拉伯语'
  };
  var LANG_NAME_ZH_TW = {
    'zh-CN': UI_TXT.playZh, 'en-US': '讀英語', 'ja-JP': '讀日語', 'ko-KR': '讀韓語',
    'fr-FR': '讀法語', 'de-DE': '讀德語', 'es-ES': '讀西班牙語', 'ru-RU': '讀俄語',
    'el-GR': '讀希臘語', 'pt-PT': '讀葡萄牙語', 'hi-IN': '讀印地語', 'ar-SA': '讀阿拉伯語'
  };
  var LANG_NAME_EN = {
    'zh-CN': 'Read Chinese', 'en-US': 'Read English', 'ja-JP': 'Read Japanese', 'ko-KR': 'Read Korean',
    'fr-FR': 'Read French', 'de-DE': 'Read German', 'es-ES': 'Read Spanish', 'ru-RU': 'Read Russian',
    'el-GR': 'Read Greek', 'pt-PT': 'Read Portuguese', 'hi-IN': 'Read Hindi', 'ar-SA': 'Read Arabic'
  };
  var LANG_NAME = (UI_LANG.indexOf('zh-TW') === 0) ? LANG_NAME_ZH_TW
                : (UI_LANG.indexOf('zh') === 0) ? LANG_NAME_ZH : LANG_NAME_EN;
  var MULTI_PREFIX = (UI_LANG.indexOf('zh-TW') === 0) ? '讀 '
                   : (UI_LANG.indexOf('zh') === 0) ? '读 ' : 'Read ';
  function sessLabel(lang) {
    var chunks = S[lang].chunks, seen = {}, order = [], i;
    for (i = 0; i < chunks.length; i++) {
      var l = chunks[i].lang || (lang === 'zh' ? 'zh-CN' : 'en-US');
      if (!seen[l]) { seen[l] = true; order.push(l); }
    }
    if (order.length === 1) return LANG_NAME[order[0]] || (lang === 'zh' ? UI_TXT.playZh : 'Read');
    return MULTI_PREFIX + order.length + UI_TXT.sessions;
  }

  function textOf(el) { return (el.textContent || '').replace(/\s+/g, ' ').trim(); }
  /* Detect the dominant script of a paragraph and return a BCP-47 locale tag so
     the native TTS engine can pick the matching voice. Japanese / Korean / Cyrillic
     / Greek each get their own tag; Latin falls back to en-US. A Chinese paragraph
     that merely contains a Latin word still reads as zh-CN. */
  function detectLocale(text) {
    /* 2026-12-31: 增加阿拉伯/天城文(印地)/泰/希伯来脚本识别（旧版这些文字全部落到
      末尾兜底 return 'zh-CN' → 用中文音色念阿拉伯语/印地语）。 */
    var hira = 0, kana = 0, hang = 0, cjk = 0, cyr = 0, gre = 0, arab = 0, deva = 0, thai = 0, hebr = 0, lat = 0, i, ch, c;
    for (i = 0; i < text.length; i++) {
      ch = text.charAt(i); c = text.charCodeAt(i);
      if (c >= 0x3040 && c <= 0x309f) hira++;            /* hiragana */
      else if (c >= 0x30a0 && c <= 0x30ff) kana++;        /* katakana */
      else if (c >= 0xac00 && c <= 0xd7a3) hang++;        /* hangul syllables */
      else if ((c >= 0x4e00 && c <= 0x9fff) || (c >= 0x3400 && c <= 0x4dbf)) cjk++;
      else if (c >= 0x0400 && c <= 0x04ff) cyr++;         /* cyrillic */
      else if (c >= 0x0370 && c <= 0x03ff) gre++;         /* greek */
      else if (c >= 0x0600 && c <= 0x06ff) arab++;        /* arabic */
      else if (c >= 0x0900 && c <= 0x097f) deva++;        /* devanagari (hindi) */
      else if (c >= 0x0e00 && c <= 0x0e7f) thai++;        /* thai */
      else if (c >= 0x0590 && c <= 0x05ff) hebr++;        /* hebrew */
      else if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) lat++;
    }
    if (hira + kana > 0) return 'ja-JP';
    if (hang > 0) return 'ko-KR';
    if (cyr > 0) return 'ru-RU';
    if (gre > 0) return 'el-GR';
    if (arab > 0) return 'ar-SA';
    if (deva > 0) return 'hi-IN';
    if (thai > 0) return 'th-TH';
    if (hebr > 0) return 'he-IL';
    /* 2026-12-16 Song: 「点读跳句」修正。旧判据 cjk > lat 比的是「字母个数」：
       中文句里夹英文型号名/哈希（Android / Chrome / boya-reader-v1.3.9 / SHA-256…）
       一多就整句被判成 en-US → 中文会话（含双击点读）把它跳过（使用说明里点了
       读会漏掉 3 句：Android 那句、Chrome 那句、SHA-256 那句）。现改成比
       「英文单词数」：汉字数 ≥ 英文单词数（[A-Za-z0-9]+ 串算一个词）即视为中文。
       实测使用说明 22 句全归 zh；纯英文句 cjk=0 仍走 en-US。 */
    var words = (text.match(/[A-Za-z0-9]+/g) || []).length;
    if (cjk > lat || (cjk > 0 && cjk >= words)) return 'zh-CN';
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
    var zh = [], en = [], ordered = [];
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
      /* Offsets must be measured IN t, not accumulated from chunk lengths:
         splitText() trims every chunk and hardSplit() drops the spaces it cuts
         on, so a running total drifts further from the real position with each
         sentence -- which is exactly what makes a tap land on the wrong sentence
         halfway down a long paragraph. indexOf() from a moving cursor is exact. */
      var _pos = 0;
      for (var j = 0; j < chunks.length; j++) {
        var _ct = chunks[j];
        var _hit = t.indexOf(_ct, _pos);
        var _cstart = (_hit >= 0) ? _hit : _pos, _cend = _cstart + _ct.length;
        _pos = _cend;
        /* 2026-12-01 (Song): locale is decided PER SENTENCE, not per paragraph.
           A bilingual paragraph mixes Chinese and English lines; the old
           paragraph-level call tagged every sentence as zh-CN, so tapping an
           English line still started the Chinese session. */
        var _loc = detectLocale(_ct);
        var _target = (_loc === 'zh-CN') ? zh : en;
        _target.push({ text: _ct, el: el, _el: el, _start: _cstart, _end: _cend, lang: _loc });
        ordered.push({ text: _ct, el: el, _el: el, _start: _cstart, _end: _cend, lang: _loc });
      }
    }
    if (!zh.length && !en.length) {
      /* Arbitrary HTML ebook: no semantic paragraph tags. Fall back to plain text. */
      var txt = (root.innerText || root.textContent || '').replace(/\s+/g, ' ').trim();
      var parts = splitText(txt);
      for (var m = 0; m < parts.length; m++) {
        var loc2 = detectLocale(parts[m]);
        var t2 = (loc2 === 'zh-CN') ? zh : en;
        var _c = { text: parts[m], el: null, lang: loc2 };
        t2.push(_c); ordered.push(_c);
      }
    }
    return { zh: dedupeChunks(zh), en: dedupeChunks(en), ordered: ordered };
  }

  /* ===================== 2b. reading state store =====================
     2026-12-01 (Song): P0 resume / P1 bookmarks / P2 highlights.
     All state is JSON in the native store, scoped by a stable book key derived
     from the served URL (EPUB chapter paths share their first segment). */
  var BOOK_KEY = 'doc';
  try {
    var pn = (location.pathname || '/').replace(/^\/+/, '');
    var seg = pn.split('/')[0];
    BOOK_KEY = decodeURIComponent(seg || 'doc').slice(0, 120) || 'doc';
  } catch (e) {}

  function storeKey(kind) { return 'rd_' + kind + '_' + BOOK_KEY; }
  function loadJSON(kind, fallback) {
    try {
      var raw = window.AndroidTts.getStore(storeKey(kind));
      if (!raw) return fallback;
      var v = JSON.parse(raw);
      return v == null ? fallback : v;
    } catch (e) { return fallback; }
  }
  function saveJSON(kind, obj) {
    try { window.AndroidTts.setStore(storeKey(kind), JSON.stringify(obj)); }
    catch (e) {}
  }

  /* Active chunk captured by the last tap / playback step. Used as the anchor
     for bookmarks and highlights. */
  function activeChunk() {
    var keys = ['seq', 'zh', 'en'], i;
    for (i = 0; i < keys.length; i++) {
      var s = S[keys[i]];
      if (s.playing && s.chunks && s.chunks[s.idx]) return s.chunks[s.idx];
    }
    return null;
  }
  function currentAnchor() {
    var ch = activeChunk();
    if (!ch) {
      /* No playback yet: pick the first chunk near the middle of the viewport
         so a bookmark always points somewhere meaningful. */
      var arr = (S.seq.chunks && S.seq.chunks.length) ? S.seq.chunks
              : ((S.zh.chunks || []).concat(S.en.chunks || []));
      var vh = window.innerHeight || document.documentElement.clientHeight || 0;
      for (var i = 0; i < arr.length; i++) {
        var el = arr[i].el;
        if (!el || !el.getBoundingClientRect) continue;
        try { var r = el.getBoundingClientRect();
          if (r.top > vh * 0.1 && r.top < vh * 0.7) { ch = arr[i]; break; }
        } catch (e) {}
      }
      if (!ch && arr.length) ch = arr[0];
    }
    if (!ch) return null;
    return {
      text: ch.text || '',
      lang: ch.lang || 'zh-CN',
      key: (ch.text || '').replace(/\s+/g, '').slice(0, 40),
      el: ch.el || null
    };
  }
  function scrollToAnchor(anchor) {
    if (!anchor || !anchor.key) return false;
    var arr = S.seq.chunks || [], i, cand = null;
    for (i = 0; i < arr.length; i++) {
      var k = (arr[i].text || '').replace(/\s+/g, '').slice(0, 40);
      if (k === anchor.key) { cand = arr[i]; break; }
    }
    if (!cand || !cand.el || !cand.el.scrollIntoView) return false;
    try { cand.el.scrollIntoView({ block: 'start' }); }
    catch (e) { cand.el.scrollIntoView(); }
    return true;
  }

  /* ===================== 3. reader state machine ===================== */
  /* WINDOW keeps N sentences queued INSIDE the native TTS engine. onDone must
     travel through runOnUiThread + evaluateJavascript, which waits behind every
     scroll and repaint on the main thread. With a buffer already in the engine,
     a delayed callback can no longer drain the audio queue into silence.
     2026-12-09 卡顿修复 ②：1 → 2 → **3**。
     老机（API19 + 讯飞 3.0）与中低端机上，主线程一忙（滚屏、高亮重绘、笔记面板）
     onDone 回调就排到几百毫秒后；WINDOW=2 时引擎念完两句就干等回调，
     接不上第三句，听感是"每两句停一下"。加到 3 句直接用引擎自己的队列
     顶住这段空档，代价只是多排一句（可忽略，都是纯文本）。
     不宜再大：WINDOW 太大时用户点「停」需要 cancel 掉更多已排队的语句，
     反而让停止响应变慢（原生 cancel 是同步清空的，影响有限，但没必要冒这个险）。 */
  /* 2026-12-16 重复朗读根治：WINDOW 3 → 1（串行发段）。换成本机 MultiTTS 后 onEnd 回调不保证按 speak 顺序到达，并发预填时 route() 只认 head，乱序 onEnd 被吞或被看门狗误判卡死重发 → 同段重复念；Java 侧 liveOrder 乱序保护假设串行发段，挡不住并发。降到 1 段串行后发段顺序=引擎完成顺序，乱序从根上消失。老机偶发句间停顿由 armWatchdog 按段号计数兜底（stuckN>=2 才跳句，且只清当前段计数）。历史 1→2→3 只适用于在线单引擎（onEnd 严格顺序），本机 MultiTTS 不成立。 */
  var WINDOW = 1;

  function newSession(lang) {
    return { lang: lang, chunks: [], idx: 0, playing: false,
             gen: 0, timer: null, lastEl: null, view: null,
             queue: [], nextIdx: 0,
             lastEls: null, lastMarkIdx: -1 };
  }
  var S = { zh: newSession('zh'), en: newSession('en'), seq: newSession('seq') };
  /* 2026-12-16 Song: 默认语速档从 1.0×（索引1）改为 2.0×（索引5）—— MultiTTS 的
     微软神经音色包内 speed=1.0，1.0× 听感明显偏慢，用户要求新装/清数据默认 2.0×。
     已存档位（getSavedRate）仍优先；原默认 1.0× 恢复为兜底。 */
  var DEFAULT_RATE_IDX = 5;   /* 2.0×；必须与 RATES 索引一致 */
  var rateIdx = DEFAULT_RATE_IDX, voiceName = '', barReady = false;
  /* Declared up here (not next to setBarCollapsed, which sits far below) because
     begin() runs long before that point in source order: an undeclared read would
     be undefined for the first session and silently skip the auto-collapse. */
  var barCollapsed = false;
  var barUserPinned = false;
  var stopPos = 0;   /* 2026-12-19: 停止时的 seq 进度；__tfReadAll 续读用，取后清零。 */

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

  /* P0: persist the current document-order position. Called on each advance so
     a killed app still resumes near where it stopped. */
  /* 2026-12-09 卡顿修复 ④：进度写盘节流。
     旧实现每念完一句就 savePos() → AndroidTts.setStore() → SharedPreferences
     commit（跨 JNI + 落盘）。一秒钟念 2~3 句就是每秒 2~3 次同步写盘，
     中低端机一次 commit 十几毫秒，正好砸在"下一句该出声"的时刻上，
     听感就是句间偶发顿一下。进度本身不需要每句都落盘——
     只要节流到最多每 3 秒一次、且停止/切页时强制补存，
     崩溃丢的最多是 3 秒进度，换来的是朗读全程无写盘抖动。 */
  var _lastSaveAt = 0;
  function savePos(s, force) {
    try {
      var now = Date.now();
      if (!force && now - _lastSaveAt < 3000) return;
      _lastSaveAt = now;
      var idx = (s === S.seq) ? s.idx : findSeqIdx(s.chunks ? s.chunks[s.idx] : null);
      saveJSON('pos', { i: idx, t: now });
    } catch (e) {}
  }
  function restorePos() {
    try {
      var p = loadJSON('pos', null);
      if (!p || typeof p.i !== 'number') return;
      var arr = S.seq.chunks || [];
      if (p.i <= 0 || p.i >= arr.length) return;
      var ch = arr[p.i];
      if (ch && ch.el && ch.el.scrollIntoView) {
        try { ch.el.scrollIntoView({ block: 'start' }); }
        catch (e) { ch.el.scrollIntoView(); }
        S.seq.idx = p.i; S.seq.nextIdx = p.i;
      }
    } catch (e) {}
  }
  function clearStuck(s) {
    if (s.timer) { clearTimeout(s.timer); s.timer = null; }
  }
  function resetQueue(s) { s.queue = []; s.nextIdx = s.idx; }
  function killEngine() {
    var keys = ['zh', 'en', 'seq'];
    for (var i = 0; i < keys.length; i++) {
      var s = S[keys[i]];
      s.playing = false; s.gen++; clearStuck(s); s.queue = [];
    }
    try { window.AndroidTts.cancel(); } catch (e) {}
    try { synth.cancel(); } catch (e) {}
  }
  function stopAll() {
    killEngine();
    /* 2026-12-19 Song: 停止后按「朗读」要续读，而不是从章头重来。
       旧版这里把 idx/nextIdx 一律清零 → 顶部工具栏「停止」后再按「朗读」
       永远从第一句开始。改为只记断点、不清位置：stopPos 记下 seq 当前
       进度；等用户按「朗读」（__tfReadAll）时由 consumeStopPos 取走并续读。
       自然读完（finish/finishDefault）与切页（新页面重新 init）不受影响。 */
    try {
      if (S.seq.idx > 0) stopPos = S.seq.idx;
    } catch (e) {}
    clearMark(S.zh); clearMark(S.en); clearMark(S.seq);
    render(); notifyState();
    applyScreenLock();
    hideBar();
    /* Stopping means the user is back to navigating the book, so give the full
       controls back for the next run rather than leaving them folded. Song also
       noted the top toolbar carries its own stop button, so a folded bar never
       takes away the ability to stop. */
    barUserPinned = false;
    setBarCollapsed(false, false);
  }
  function pauseSession() {
    killEngine(); applyScreenLock();
    /* 2026-12-09：暂停是"用户主动停"的关键时刻，进度节流会漏存最后几秒，
       这里强制补一次，保证下次续读落在用户停下的位置而不是 3 秒前。 */
    try {
      var keys = ['zh', 'en', 'seq'], k;
      for (k = 0; k < keys.length; k++) { if (S[keys[k]].playing) savePos(S[keys[k]], true); }
    } catch (e) {}
    render(); notifyState();
  }

  /* 2026-12-24: 段首半角序号过滤，与 PC stripLeadingNumber 规则一致。
     只过滤送入朗读的文本；chunk 原文与 _start/_end 高亮偏移保持不动。 */
  function stripLeadingNumber(text) {
    var raw = String(text == null ? '' : text);
    var m = /^(\d+)\.\s*/.exec(raw); if (m) return raw.slice(m[0].length);
    m = /^(0\d+)[ \t]+/.exec(raw); if (m) return raw.slice(m[0].length);
    m = /^(0\d{1,2})(?=[\u4e00-\u9fff\u3000-\u303f])/.exec(raw); if (m) return raw.slice(m[0].length);
    return raw;
  }
  function makeUtt(s, idx) {
    var u = new Utterance(stripLeadingNumber(s.chunks[idx].text));
    /* Per-chunk locale wins: a Japanese / Korean / Russian sentence routed into
       the non-English bucket still speaks with its own voice, not zh-CN. */
    u.lang = s.chunks[idx].lang || (s.lang === 'zh' ? 'zh-CN' : 'en-US');
    u.rate = RATES[rateIdx];
    return u;
  }
  /* A single watchdog guards the HEAD of the queue. If the engine ever goes
     completely silent, rebuild the window from current progress.
     2026-12-08 (Song): with TTS Server's async 401 retry the engine can stall on
     the head utterance for well over 30s, so the old "re-read the same head"
     watchdog looped: cancel -> re-read -> 401 again -> cancel ... the user heard
     the SAME sentence 3-4 times and the highlight never advanced. Two fixes:
       (a) base timeout cut 30s -> 12s so a stalled head recovers faster;
       (b) per-head stuck counter: after the head has failed TWICE in a row, we
           stop re-reading it and force-advance s.idx past it (drop one sentence
           rather than freeze forever). The counter resets whenever the head id
           actually changes. */
  function armWatchdog(s) {
    clearStuck(s);
    if (!s.playing || !s.queue.length) return;
    var head = s.queue[0], gen = s.gen;
    /* TTS Server's 401 retry can stall the head for many seconds (token
       re-fetch + endpoint re-sign). A 30s base meant "no audio for a long time"
       before recovery; 6s keeps the perceived gap short while still letting a
       legitimately long sentence finish. */
    var baseMs = Math.max(10000, head.text.length * 500 + 6000);
    /* 2026-12-31 (Song): 本机 MultiTTS 引擎切节（如「我的公寓在中野」→「今天是非常快乐的一天」）
       时 onEnd 偶尔延迟 8-9s 才到。旧逻辑 stuckN>=1 就 cancel+重发同一段 → 小节标题被念两遍，
       听感卡顿。放宽为允许 2 次重发、第 3 次才跳句：把切节延迟宽限掉，同时保留「引擎真卡死
       最终会跳句」的兜底。串行发段下每次重发都会 re-arm armWatchdog，_stuckMap 计数递增。 */
    if (!s._stuckMap) s._stuckMap = {};
    var stuckN = s._stuckMap[head.idx] || 0;
    s.timer = setTimeout(function () {
      if (!s.playing || s.gen !== gen || !s.queue.length) return;
      var cur = s.queue[0];
      if (cur.id !== head.id) return;   /* head moved on; nothing stuck */
      try { window.AndroidTts.cancel(); } catch (e) {}
      try { synth.cancel(); } catch (e) {}
      if (stuckN >= 2) {
        /* Same head has stalled 3 times in a row (stuckN starts at 0; this
           branch runs on the 3rd consecutive stall): force-advance past it
           so the highlight and playback actually move (drop one sentence
           rather than freeze). */
        s.queue = [];
        s.idx = head.idx + 1;
        s.nextIdx = head.idx + 1;
        /* ★ 2026-12-16 重复朗读根治：只清当前 head 的计数，不再全量清空
           _stuckMap。旧逻辑 s._stuckMap = {} 会把其他段的计数也抹掉，
           导致同一段反复被 watchdog 误判"首次卡死"→ cancel 重念 → 重复。 */
        s._stuckMap[head.idx] = 0;
        if (s.idx >= s.chunks.length) { s.playing = false; finishDefault(); return; }
        fillWindow(s);
      } else {
        s._stuckMap[head.idx] = stuckN + 1;
        s.queue = []; s.nextIdx = s.idx;
        fillWindow(s);
        armWatchdog(s);   /* re-arm; counter now persists on the session */
      }
    }, baseMs);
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
    /* Fold the controls away as soon as reading starts (the point of the whole
       exercise: give the text the screen). A user who expanded the bar by hand
       keeps it expanded — setBarCollapsed respects barUserPinned via the
       byUser flag, and here we are not the user. */
    if (!barUserPinned && !dominantLang()) setBarCollapsed(true, false);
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
      /* 2026-12-16 Song: 提前上滚，防止长段落"贴着朗读菜单"时被遮住。
         旧判据 rBottom > botLimit 要等底边已经越过菜单上沿才滚——此时最后
         一两行已经被遮住了才反应，华为平板上尤其明显。改为引入"预警带"：
         底边只要进入菜单上方的预警区（约一个行高 + 余量）就提前滚。 */
      var warn = Math.max(48, Math.min(120, vh * 0.09));   /* 预警带高度，随屏高自适应 */
      var trigger = botLimit - warn;
      /* Judge the block's BOTTOM edge: a multi-line paragraph whose top is
         still in view can already run under the bar. */
      var rBottom = (typeof r.bottom === 'number') ? r.bottom : (r.top + (r.height || 0));
      if (r.top < topLimit || rBottom > trigger) {
        if (el.scrollIntoView) {
          /* 2026-12-09 卡顿修复 ③：behavior:'smooth' → 瞬时滚动。
             smooth 是合成器动画，每句触发一次；在低端机与 Adreno/Mali 的老
             驱动上会和"高亮重绘 + 顶部渐变"抢 GPU，表现为每句开头一段明显
             掉帧，听起来像朗读卡了。瞬时滚动只花一帧，肉眼几乎无差别
             （句子本来就只挪一两行），但完全不掉帧。
             长距离跳转（点目录/点书签）另走 1058 行的 scrollToAnchor，
             那里保留 smooth 是合理的——单次、距离远、值得动画。 */
          /* 2026-12-16 Song: 不再用 block:'center'——大段落滚完仍贴着菜单。
             改成把高亮块顶部放到视口偏上（约 30%），下方留出整块空间，
             读完整段都不会被底部菜单压住。用 scrollTo 精确控制落点，
             仍是瞬时滚动，不掉帧。 */
          var targetY = window.pageYOffset + r.top - vh * 0.30;
          if (targetY < 0) targetY = 0;
          try { window.scrollTo(0, targetY); }
          catch (e) {
            try { el.scrollIntoView({ block: 'center' }); }
            catch (e2) { el.scrollIntoView(); }
          }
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
  function route(id, type) {
    /* 2026-12-12 Song: "点了不出声但正文一直往下滚"的真凶——
       __ttsEvent 对 end 和 error 都调 route，而旧 route 不看 type，
       于是合成失败/被 cancel(interrupted) 也走"shift + idx前进 + markNow 滚动"，
       引擎没出声、进度和滚动却一路狂奔。修法：只有 'end'（真的念完）才推进；
       'error' 不推进不滚动，交给 armWatchdog 的 _stuckMap 处理（重读一次再跳句），
       这样既不会空滚，也不会卡死。 */
    if (type === 'error') return;
    var keys = ['zh', 'en', 'seq'];
    for (var i = 0; i < keys.length; i++) {
      var s = S[keys[i]];
      if (!s.playing || !s.queue.length || s.queue[0].id !== id) continue;
      var head = s.queue.shift();
      s.idx = s.queue.length ? s.queue[0].idx : head.idx + 1;
      fillWindow(s);
      markNow(s);
      savePos(s);
      render(); notifyState();
      if (!s.queue.length) finishDefault();
      return;
    }
  }
  function onPlayClick(lang) {
    var s = S[lang];
    if (!s.chunks.length) return;
    if (s.playing) pauseSession();
    else begin(lang, s.idx === 0 || s.idx >= s.chunks.length);
  }
  /* 2026-12-09 卡顿修复 ①：语速/音色变更防抖合并。
     旧实现 setRate/setVoice 一变就 replayCurrent() → killEngine() 取消当前句
     并从头重念。而设置面板的下拉在快速连点、或朗读条下拉被误触时会连续触发
     多次 change，表现为「念半句被切断 → 重念 → 再切断」的碎片化卡顿，
     听感与"卡住"无异（PC 端 12-06 修过同一个坑）。
     这里把 300ms 内的多次变更合并成一次：只记最后一次的值，停手后重念一次。 */
  var retimeTimer = null, retimePending = false;
  function scheduleReplay() {
    if (retimeTimer) { retimePending = true; return; }
    retimeTimer = setTimeout(function () {
      retimeTimer = null;
      if (retimePending) { retimePending = false; }
      replayCurrent();
    }, 300);
  }
  function setRate(idx) { rateIdx = idx; persistRate(); scheduleReplay(); }
  /* 2026-12-16 Song: 设置面板（原生 Spinner）选语速后由 Java evaluateJavascript
     调本钩子。旧代码调 window.AndroidTts.setRate —— TtsBridge 没有这个方法
     （只有 saveRate/getSavedRate），undefined 被 try 吞掉 → JS 的 rateIdx 不更新，
     新语速要刷新页面才生效（OPPO 实测选了 2.0× 朗读仍按 1.0×，日志 rate=100）。
     改调这个全局钩子：更新 rateIdx → persistRate → 若在播会 replayCurrent 重读。 */
  window.__tfSetRate = function (idx) {
    var i = parseInt(idx, 10);
    if (i >= 0 && i < RATES.length) setRate(i);
  };
  function setVoice(name) {
    voiceName = name;
    /* The native setVoice() persists the name; no duplicate write needed here. */
    try { window.AndroidTts.setVoice(name); } catch (e) {}
    scheduleReplay();
  }
  function replayCurrent() {
    var keys = ['zh', 'en', 'seq'], active = null, i;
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
    var s = S.zh.playing ? S.zh : (S.en.playing ? S.en : (S.seq.playing ? S.seq : null));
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
    /* 2026-12-01 (Song): pick the sentence whose span CONTAINS the tap, across
       both language buckets, and fall back to the NEAREST sentence of this
       element when the tap lands in whitespace. The old version returned the
       first Chinese chunk of the element whenever the offset missed every span,
       so tapping an English line could still start the Chinese session. */
    var langs = ['zh', 'en'], k, lang, best = null, bestDist = -1;
    for (k = 0; k < langs.length; k++) {
      lang = langs[k];
      var arr = S[lang].chunks, i;
      for (i = 0; i < arr.length; i++) {
        var ch = arr[i];
        if (ch.el !== hit) continue;
        if (normOffset >= ch._start && normOffset < ch._end) return { lang: lang, idx: i };
        var d = normOffset < ch._start ? ch._start - normOffset : normOffset - ch._end;
        if (bestDist < 0 || d < bestDist) { bestDist = d; best = { lang: lang, idx: i }; }
      }
    }
    return best;
  }
  function findSeqIdx(ch) {
    if (!ch) return 0;
    var arr = S.seq.chunks, i;
    for (i = 0; i < arr.length; i++) {
      if (arr[i] === ch) return i;
      if (arr[i].el === ch.el && arr[i].text === ch.text) return i;
    }
    return 0;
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
    /* 2026-12-07 Song: while a session is running, a double tap on the body is
       the gesture for "show/hide the reading controls" instead of "start reading
       from here". Listening is the one time the controls are not needed, and
       this is the only way to get them out of the way in landscape without
       leaving the reader with no way to bring them back. Reading from a new
       sentence is still available: expand the bar and use 读/Read. */
    if (S.zh.playing || S.en.playing || S.seq.playing) {
      setBarCollapsed(!barCollapsed, true);
      return;
    }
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
    /* 2026-12-16 Song: 双击点读 = 从被点段落的**段首**开始顺序朗读。
       旧逻辑按点击处 caret 偏移选「点中的那句」为起点：点在段中就从中段起念，
       用户听感是「跳了一句或两句 / 不是从段首念起」。现在直接取 seq 里
       el === 被点段落 的第一句作起点（段落内任意位置双击都从段头念），
       之后按文档顺序中英各自音色往下读。s.idx 仍记在点中的句子，
       让「读中文/Read English」按钮续读时不落空。 */
    s.idx = found.idx;
    var seqChunks = S.seq.chunks, paraStart = -1, si;
    for (si = 0; si < seqChunks.length; si++) {
      if (seqChunks[si].el === hit) { paraStart = si; break; }
    }
    if (paraStart < 0) paraStart = findSeqIdx(s.chunks[found.idx]);
    S.seq.idx = paraStart;
    begin('seq', false);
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
    /* 2026-12-12 Song: 仿 PC 版 12-10 去竖线——左侧朱砂竖条无用且遮挡中英对照的英文首字符，
       只留柔和底纹。底纹用 background 不占布局，不引起滚动抖动。 */
    '.__tf_active{background:var(--tf-hl,#ffe9a8)!important;border-radius:3px}' +
    '.__tf_scoff{font:12px/1.2 inherit;padding:4px 9px;border-radius:5px;cursor:pointer;' +
      'border:1px solid var(--tf-line,#c9bfa8);background:var(--tf-btn,#fff);' +
      'color:var(--tf-bar-fg,#2b3440);white-space:nowrap;margin-left:2px}' +
    '.__tf_scoff.on{background:var(--tf-accent,#e9e0cc);color:var(--tf-bar-fg,#2f4a63);font-weight:600}' +
    /* 2026-12-07 Song: "横屏时文章正文只剩一行". The bar is three rows tall
       (controls + one row per language session + the current-sentence line) and
       sits above the chapter nav, so in landscape it can eat most of the
       viewport. Listening never needs those controls on screen, so the bar
       collapses to a single slim strip while reading and is restored by a
       double tap on the text. Nothing is removed from the DOM — the rows are
       just hidden — so every handler and the existing layout code keep working.
       A tiny grip on the left makes it obvious the strip can be brought back. */
    '#__tf_tts_bar.__tf_collapsed{padding:4px 10px}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_ctl,' +
    '#__tf_tts_bar.__tf_collapsed .__tf_now{display:none}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_sess{margin:0;gap:6px}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_prog{min-width:40px}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_play,.__tf_collapsed .__tf_stop{padding:4px 10px}' +
    '.__tf_grip{display:none;width:20px;height:20px;margin-right:4px;flex:0 0 auto;' +
      'align-items:center;justify-content:center;border-radius:4px;cursor:pointer;' +
      'color:var(--tf-bar-fg,#7a715f);font-size:15px;line-height:1}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_grip{display:flex}' +
    '#__tf_tts_bar.__tf_collapsed .__tf_engnote{display:none!important}' +
    /* 2026-12-19 Song: 音色引擎提示行（MultiTTS 被系统禁用时出现） */
    '.__tf_engnote{display:flex;align-items:center;gap:8px;flex-wrap:wrap;' +
      'margin:0 0 6px;padding:5px 8px;border-radius:5px;font-size:12px;line-height:1.4;' +
      'background:var(--tf-accent,#fdf1d8);color:var(--tf-bar-fg,#7a4a12);' +
      'border:1px solid var(--tf-line,#e6cf9a)}' +
    '.__tf_engnote_txt{flex:1 1 auto;min-width:140px}' +
    '.__tf_engnote .__tf_scoff{margin-left:0}';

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
     "Auto" option, so the user never sees a fake, unapplicable choice.

     2026-12-10 (Song): 用户报「联网的英文音色不可选」。旧版按 v.lang 以 zh/en
     开头分组，TTS Server 转发的微软神经英文音色常被报成 zh-CN 或空 lang，
     于是落进中文组——英文组一个都没有，用户自然选不到。
     现改为：**locale 说了算，但没说清的不硬塞进中文组**。
       · lang 以 zh 开头                         → 中文组
       · lang 以 en 开头                         → 英文组
       · lang 为空，或名字带微软音色的英文标记     → 英文组（宁可多给，不让人选不到）
       · 其余                                    → 其他组（含明确是日/韩/俄等的）
     分组只影响下拉里列在哪，能不能真正念出来由原生侧的语种匹配把关。 */
  var EN_NAME_HINT = /(english|英文|-en-|\(en\)|en-us|en_us|en-gb|_en_)/i;
  function populateVoiceSel(voices) {
    var sel = document.getElementById('__tf_voice');
    if (!sel) return;
    var zh = [], en = [], other = [], i, v;
    for (i = 0; i < (voices || []).length; i++) {
      v = voices[i];
      var vl = ((v && v.lang) || '').toLowerCase();
      var nm = (v && v.name) || '';
      if (!nm) continue;
      /* 2026-12-19 Song: 过滤掉 MultiTTS 的哨兵占位项 NOT_SET（OPPO 实测
         下拉里多出这一项，选中它没声音）。native 侧 getVoices() 已过滤，
         这里再兜一层防旧版本/其它引擎吐出来。 */
      if (nm.toUpperCase().indexOf('NOT_SET') === 0) continue;
      if (vl.indexOf('zh') === 0) zh.push(nm);
      else if (vl.indexOf('en') === 0) en.push(nm);
      else if (!vl) {
        /* locale 没报：名字像英文就进英文组，否则不进中文组（中文组只收确定的中文） */
        if (EN_NAME_HINT.test(nm)) en.push(nm);
        else other.push(nm);
      }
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

  /* 2026-12-19 Song: 「当前音色引擎」提示行。MultiTTS（本机离线神经音色）被
     ColorOS Athena 禁用后系统会回落到讯飞，下拉里只剩语种码——这时在朗读条
     音色框下方给一行提示 + 「去系统 TTS 设置」按钮，用户点一下就能改回。 */
  function refreshVoiceNote() {
    var note = document.getElementById('__tf_engnote');
    if (!note) return;
    var info = engineInfo();
    /* 没拿到引擎信息（旧机/非 Android）就不打扰；MultiTTS 在跑也不打扰。 */
    var show = !!(info && info.pkg && !info.multi);
    if (show) {
      var lbl = info.label || info.pkg || '';
      note.querySelector('.__tf_engnote_txt').textContent =
        UI_TXT.engineWarn.replace('{engine}', lbl || '?');
    } else {
      note.querySelector('.__tf_engnote_txt').textContent = '';
    }
    note.style.display = show ? 'flex' : 'none';
  }

  /* 2026-12-19 Song: 单语种文章（某语种内容占比 > 85%）的朗读条不显示
     「读中文 / 读英文 / 顺序朗读」这些语种会话行——对单语文章它们多余，
     只是占屏幕；那个「读中文」下的暂停按钮还容易误导（以为点了会暂停）。
     判断按字符数加权，而不是句数：避免"一句超长英文 + 很多短中文句"被
     误判成双语。多语文章仍显示原样（双语交替阅读需要它们）。 */
  var SINGLE_LANG_RATIO = 0.85;
  function dominantLang() {
    var total = 0, by = { 'zh-CN': 0, other: 0 }, i, k;
    var seq = (S.seq.chunks && S.seq.chunks.length) ? S.seq.chunks
            : ((S.zh.chunks || []).concat(S.en.chunks || []));
    for (i = 0; i < seq.length; i++) {
      var ch = seq[i], n = (ch.text || '').length;
      if (!n) continue;
      total += n;
      var loc = ch.lang || 'zh-CN';
      if (loc === 'zh-CN') by['zh-CN'] += n; else by.other += n;
    }
    if (total < 24) return 'zh-CN';
    if (by['zh-CN'] / total >= SINGLE_LANG_RATIO) return 'zh-CN';
    if (by.other / total >= SINGLE_LANG_RATIO) return 'other';
    return '';   /* 双语 */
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
      /* Grip: only visible while collapsed (CSS above). Tapping it brings the
         controls back without hunting for the double-tap gesture. */
      '<span class="__tf_grip" id="__tf_grip" title="' + UI_TXT.labelExpand + '">▴</span>' +
      '<label for="__tf_speed">' + UI_TXT.labelSpeed + '</label><select id="__tf_speed">';
    for (var i = 0; i < RATES.length; i++) {
      html += '<option value="' + i + '"' + (i === rateIdx ? ' selected' : '') + '>' + RATE_LABELS[i] + '</option>';
    }
    html += '</select><label for="__tf_voice">' + UI_TXT.labelVoice + '</label><select id="__tf_voice">' +
            '<option value="">' + UI_TXT.optAuto + '</option></select>' +
            '<button type="button" id="__tf_screenoff" class="__tf_scoff" ' +
            'title="' + UI_TXT.blackoutTitle + '">' + UI_TXT.blackout + '</button>' +
            '<button type="button" id="__tf_notes_btn" class="__tf_scoff">' + UI_TXT.btnNote + '</button></div>' +
      '<div id="__tf_engnote" class="__tf_engnote" style="display:none">' +
        '<span class="__tf_engnote_txt"></span>' +
        '<button type="button" id="__tf_engbtn" class="__tf_scoff">' + UI_TXT.btnTtsSettings + '</button>' +
      '</div>';

    var keys = ['zh', 'en'];
    var singleLang = dominantLang();
    for (var k = 0; k < keys.length; k++) {
      var lang = keys[k];
      if (!S[lang].chunks.length) continue;
      /* 2026-12-19 Song: 单语种文章不显示语种会话行（读中文/暂停等）。
         顶栏已有「朗读」可一键起读；暂停用顶栏「停止」即可。 */
      if (singleLang) continue;
      html += '<div class="__tf_sess" data-lang="' + lang + '">' +
        '<button type="button" class="__tf_play">' + sessLabel(lang) + '</button>' +
        '<span class="__tf_prog"><i></i></span>' +
        '<button type="button" class="__tf_stop">' + LABEL[lang].stop + '</button>' +
        '<span class="__tf_now"></span></div>';
    }
    /* seq 行同理：单语种下「顺序朗读」也冗余（顶栏「朗读」就是按序读全文），隐藏。 */
    if (S.seq.chunks.length && !singleLang) {
      html += '<div class="__tf_sess" data-lang="seq">' +
        '<button type="button" class="__tf_play">' + UI_TXT.seqPlay + '</button>' +
        '<span class="__tf_prog"><i></i></span>' +
        '<button type="button" class="__tf_stop">' + LABEL.seq.stop + '</button>' +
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
    var gripEl = bar.querySelector('#__tf_grip');
    if (gripEl) gripEl.addEventListener('click', function (e) {
      e.preventDefault();
      e.stopPropagation();
      setBarCollapsed(false, true);
    });

    var voiceSel = bar.querySelector('#__tf_voice');
    voiceSel.addEventListener('change', function () { setVoice(voiceSel.value); });
    var screenBtn = bar.querySelector('#__tf_screenoff');
    if (screenBtn) screenBtn.addEventListener('click', screenOffClick);
    var notesBtn = bar.querySelector('#__tf_notes_btn');
    if (notesBtn) notesBtn.addEventListener('click', showNotes);
    var engBtn = bar.querySelector('#__tf_engbtn');
    if (engBtn) engBtn.addEventListener('click', function (e) {
      e.preventDefault(); e.stopPropagation(); openTtsSettings();
    });
    /* The native TTS engine initializes asynchronously, so voices are usually not
       ready when this bar is first built. Fill now (possibly empty), refresh when
       the engine reports ready, and poll briefly in case init is still pending. */
    populateVoiceSel(nativeVoices());
    refreshVoiceNote();
    window.__tfRefreshVoices = function () { populateVoiceSel(nativeVoices()); refreshVoiceNote(); };
    window.__tfNotMultiTts = function () { refreshVoiceNote(); };
    var _vTries = 0;
    (function pollVoices() {
      var live = nativeVoices();
      if (live.length) { populateVoiceSel(live); refreshVoiceNote(); return; }
      if (_vTries++ < 6) setTimeout(pollVoices, 500);
    })();

    var sessEls = bar.querySelectorAll('.__tf_sess');
    for (var n = 0; n < sessEls.length; n++) {
      (function (host) {
        var lang = host.getAttribute('data-lang');
        host.querySelector('.__tf_play').addEventListener('click', function () {
          if (lang === 'seq') { window.__tfReadAll(); return; }
          onPlayClick(lang);
        });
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
  /* ===================== 3c. auto-collapse the bar while reading ============
     2026-12-07 Song: in landscape the article body was down to a single line
     because the reading bar plus chapter nav stood on most of the viewport. He
     asked for the reading controls to fold away while listening and come back on
     a double tap. Reading is exactly when the pacing/voice controls are least
     needed, so the bar folds to one slim strip on start and is restored on
     double tap (or on the grip, for discoverability). The user's manual choice
     wins: once he expands it by hand we leave it alone until he collapses it
     again, so a mid-book re-render cannot fight him. */
  /* barCollapsed / barUserPinned are declared near the session table above,
     because begin() reaches them long before this point in source order. */
  function setBarCollapsed(on, byUser) {
    var bar = document.getElementById('__tf_tts_bar');
    if (!bar) return;
    /* 2026-12-19 Song: 单语种文章没有会话行可折叠（折叠后整条只剩 ▴ 抓手，
       控制行被隐藏）。所以单语种始终不折叠。 */
    if (on && dominantLang()) on = false;
    if (byUser) barUserPinned = true;
    if (barCollapsed === on) { layoutBar(); return; }
    barCollapsed = on;
    if (on) bar.className += ' __tf_collapsed';
    else bar.className = String(bar.className).replace(/\s*__tf_collapsed/g, '');
    layoutBar();
    /* The bar shrank, so the follow-along scroll window grew: re-run it so the
       current sentence is not left hidden behind where the bar used to be. */
    try {
      var act = document.querySelector('.__tf_active');
      if (act) followScroll(act);
    } catch (e) {}
  }
  function toggleBar() { setBarCollapsed(!barCollapsed, true); }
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
    var playing = S.zh.playing || S.en.playing || S.seq.playing;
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
      else btnHtml = '&#9654; ' + (lang === 'seq' ? l.play : sessLabel(lang));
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

  /* ===================== 4b. notes panel (P1/P2) ===================== */
  var NOTE_CSS =
    '#__tf_notes{position:fixed;left:0;right:0;bottom:0;z-index:2147483647;' +
    'max-height:62vh;overflow:auto;background:var(--tf-bar-bg,#f7f4ee);' +
    'border-top:1px solid var(--tf-line,#d9d0bd);font:13px/1.5 system-ui,sans-serif;' +
    'color:var(--tf-bar-fg,#2b3440);padding:10px 12px}' +
    '#__tf_notes h4{margin:0 0 6px;font-size:14px}' +
    '#__tf_notes .__tf_row{border-bottom:1px solid var(--tf-line,#e5ddcb);padding:5px 0;' +
    'display:flex;gap:6px;align-items:flex-start}' +
    '#__tf_notes .__tf_txt{flex:1;word-break:break-word}' +
    '#__tf_notes .__tf_act{cursor:pointer;padding:2px 7px;border:1px solid var(--tf-line,#c9bfa8);' +
    'border-radius:4px;background:var(--tf-btn,#fff)}' +
    '#__tf_notes .__tf_tools{display:flex;gap:8px;flex-wrap:wrap;margin:6px 0 10px}' +
    '#__tf_exdlg{position:fixed;left:10px;right:10px;bottom:10px;z-index:2147483647;' +
    'background:var(--tf-bar-bg,#f7f4ee);border:1px solid var(--tf-line,#c9bfa8);' +
    'border-radius:6px;padding:10px 12px;font:13px/1.5 system-ui,sans-serif;' +
    'color:var(--tf-bar-fg,#2b3440);box-shadow:0 4px 20px rgba(0,0,0,.22)}' +
    '#__tf_exdlg .__tf_exq{margin:0 0 8px;padding:6px 8px;border-left:3px solid #b49454;' +
    'background:rgba(180,148,84,.12);max-height:80px;overflow:auto;word-break:break-word}' +
    '#__tf_exdlg textarea{width:100%;box-sizing:border-box;min-height:56px;padding:6px 8px;' +
    'border:1px solid var(--tf-line,#c9bfa8);border-radius:4px;font:13px/1.5 system-ui,sans-serif;' +
    'background:var(--tf-btn,#fff);color:var(--tf-bar-fg,#2b3440)}' +
    '#__tf_exdlg .__tf_exact{display:flex;gap:8px;margin-top:8px}' +
    '#__tf_exdlg .__tf_exact button{flex:1;cursor:pointer;padding:5px 8px;border-radius:4px;' +
    'border:1px solid var(--tf-line,#c9bfa8);background:var(--tf-btn,#fff)}' +
    '.__tf_note{background:#d9f0d3!important;box-shadow:inset 0 -2px 0 #3b6d11;' +
    'border-radius:2px;padding:0 1px}';

  /* This WebView has no WebChromeClient, so window.alert() is silently dropped.
     Everything the user must see goes through this in-page toast instead. */
  var TOAST_CSS =
    '#__tf_toast{position:fixed;left:50%;bottom:96px;transform:translateX(-50%);' +
    'z-index:2147483647;max-width:86vw;background:rgba(30,34,40,.92);color:#fff;' +
    'font:13px/1.5 system-ui,sans-serif;padding:8px 14px;border-radius:6px;' +
    'word-break:break-all;text-align:center}';
  function pageToast(msg) {
    try {
      ensureNoteStyle();
      var old = document.getElementById('__tf_toast');
      if (old && old.parentNode) old.parentNode.removeChild(old);
      var t = document.createElement('div');
      t.id = '__tf_toast';
      t.textContent = msg;
      document.body.appendChild(t);
      setTimeout(function () {
        if (t.parentNode) t.parentNode.removeChild(t);
      }, 2600);
    } catch (e) {}
  }
  function ensureNoteStyle() {
    if (document.getElementById('__tf_notes_style')) return;
    var head = document.head || document.documentElement;
    var st = document.createElement('style');
    st.id = '__tf_notes_style';
    st.textContent = inlineCssVars(NOTE_CSS + TOAST_CSS);
    head.appendChild(st);
  }
  function el(tag, cls, txt) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (txt != null) n.textContent = txt;
    return n;
  }
  function closeNotes() {
    var p = document.getElementById('__tf_notes');
    if (p && p.parentNode) p.parentNode.removeChild(p);
    var d = document.getElementById('__tf_exdlg');
    if (d && d.parentNode) d.parentNode.removeChild(d);
  }
  function showNotes() {
    closeNotes();
    ensureNoteStyle();
    var panel = el('div', '', '');
    panel.id = '__tf_notes';
    var tools = el('div', '__tf_tools');
    var bAddBm = el('button', '__tf_act', UI_TXT.addBm);
    var bAddHl = el('button', '__tf_act', UI_TXT.addHl);
    var bAddEx = el('button', '__tf_act', UI_TXT.addEx);
    var bExp = el('button', '__tf_act', UI_TXT.exportHl);
    var bClose = el('button', '__tf_act', UI_TXT.close);
    tools.appendChild(bAddBm); tools.appendChild(bAddHl); tools.appendChild(bAddEx);
    tools.appendChild(bExp); tools.appendChild(bClose);
    panel.appendChild(tools);

    function renderLists() {
      var olds = panel.querySelectorAll('.__tf_lists');
      for (var q = 0; q < olds.length; q++) olds[q].parentNode.removeChild(olds[q]);
      var lists = el('div', '__tf_lists');
      var bms = loadJSON('bm', []), hls = loadJSON('hl', []);
      lists.appendChild(el('h4', '', UI_TXT.bmList + ' (' + bms.length + ')'));
      if (!bms.length) lists.appendChild(el('div', '', UI_TXT.empty));
      for (var i = 0; i < bms.length; i++) {
        (function (item, idx) {
          var row = el('div', '__tf_row');
          row.appendChild(el('div', '__tf_txt', item.text || ''));
          var go = el('button', '__tf_act', UI_TXT.jump);
          go.addEventListener('click', function () {
            if (scrollToAnchor(item)) closeNotes();
          });
          var del = el('button', '__tf_act', UI_TXT.del);
          del.addEventListener('click', function () {
            var a = loadJSON('bm', []); a.splice(idx, 1); saveJSON('bm', a); renderLists();
          });
          row.appendChild(go); row.appendChild(del); lists.appendChild(row);
        })(bms[i], i);
      }
      lists.appendChild(el('h4', '', UI_TXT.hlList + ' (' + hls.length + ')'));
      if (!hls.length) lists.appendChild(el('div', '', UI_TXT.empty));
      for (var j = 0; j < hls.length; j++) {
        (function (item, idx) {
          var row = el('div', '__tf_row');
          row.appendChild(el('div', '__tf_txt', item.text || ''));
          var go = el('button', '__tf_act', UI_TXT.jump);
          go.addEventListener('click', function () {
            if (scrollToAnchor(item)) closeNotes();
          });
          var del = el('button', '__tf_act', UI_TXT.del);
          del.addEventListener('click', function () {
            var a = loadJSON('hl', []); a.splice(idx, 1); saveJSON('hl', a); renderLists();
          });
          row.appendChild(go); row.appendChild(del); lists.appendChild(row);
        })(hls[j], j);
      }
      var exs = loadJSON('ex', []);
      lists.appendChild(el('h4', '', UI_TXT.exList + ' (' + exs.length + ')'));
      if (!exs.length) lists.appendChild(el('div', '', UI_TXT.exEmpty));
      for (var k = 0; k < exs.length; k++) {
        (function (item, idx) {
          var row = el('div', '__tf_row');
          var box = el('div', '__tf_txt');
          box.appendChild(el('div', '__tf_txt', item.text || ''));
          if (item.note) box.appendChild(el('div', '__tf_txt', '> ' + item.note));
          row.appendChild(box);
          var go = el('button', '__tf_act', UI_TXT.jump);
          go.addEventListener('click', function () {
            if (scrollToAnchor(item)) closeNotes();
          });
          var del = el('button', '__tf_act', UI_TXT.del);
          del.addEventListener('click', function () {
            var a = loadJSON('ex', []); a.splice(idx, 1); saveJSON('ex', a); renderLists();
          });
          row.appendChild(go); row.appendChild(del); lists.appendChild(row);
        })(exs[k], k);
      }
      panel.appendChild(lists);
    }
    bAddBm.addEventListener('click', function () {
      var a = currentAnchor();
      if (!a) { pageToast(UI_TXT.noSel); return; }
      var arr = loadJSON('bm', []);
      arr.push({ text: a.text.slice(0, 120), key: a.key, lang: a.lang, t: Date.now() });
      saveJSON('bm', arr); renderLists();
    });
    bAddHl.addEventListener('click', function () {
      var sel = '';
      try { sel = (window.getSelection && String(window.getSelection())) || ''; } catch (e) {}
      sel = sel.replace(/\s+/g, ' ').trim();
      if (sel.length < 2) {
        var a = currentAnchor(); sel = a ? a.text : '';
        if (sel.length < 2) { pageToast(UI_TXT.noSel); return; }
      }
      var key = sel.replace(/\s+/g, '').slice(0, 40);
      var arr = loadJSON('hl', []);
      arr.push({ text: sel.slice(0, 1000), key: key, t: Date.now() });
      saveJSON('hl', arr);
      paintHighlights();
      renderLists();
    });
    /* 2026-12-26: 摘录 = 选区原文快照 + 一句批注，与划重点并存。
       安卓 WebView 不支持原生 prompt，故在页面内嵌批注弹层；
       先把选区取进变量再弹层，避免弹层打开时选区丢失。 */
    bAddEx.addEventListener('click', function () {
      var sel = '';
      try { sel = (window.getSelection && String(window.getSelection())) || ''; } catch (e) {}
      sel = sel.replace(/\s+/g, ' ').trim();
      var key = sel ? sel.replace(/\s+/g, '').slice(0, 40) : '';
      if (!sel) {
        var a = currentAnchor();
        if (a) { sel = (a.text || '').replace(/\s+/g, ' ').trim(); key = a.key; }
      }
      if (sel.length < 2) { pageToast(UI_TXT.noSel); return; }
      var old = document.getElementById('__tf_exdlg');
      if (old && old.parentNode) old.parentNode.removeChild(old);
      var dlg = el('div', '', '');
      dlg.id = '__tf_exdlg';
      dlg.appendChild(el('div', '', UI_TXT.exDlgTitle));
      dlg.appendChild(el('div', '__tf_exq', sel.slice(0, 1000)));
      var ta = el('textarea', '', '');
      ta.placeholder = UI_TXT.exNoteHint;
      dlg.appendChild(ta);
      var acts = el('div', '__tf_exact');
      var sv = el('button', '__tf_act', UI_TXT.exSave);
      var cn = el('button', '__tf_act', UI_TXT.exCancel);
      acts.appendChild(sv); acts.appendChild(cn); dlg.appendChild(acts);
      document.body.appendChild(dlg);
      function dismiss() { if (dlg.parentNode) dlg.parentNode.removeChild(dlg); }
      cn.addEventListener('click', dismiss);
      sv.addEventListener('click', function () {
        var arr = loadJSON('ex', []);
        arr.push({ text: sel.slice(0, 1000), key: key, note: (ta.value || '').trim(), t: Date.now() });
        saveJSON('ex', arr); dismiss(); renderLists(); pageToast(UI_TXT.saved);
      });
    });
    bExp.addEventListener('click', function () {
      var hls = loadJSON('hl', []), exs = loadJSON('ex', []);
      if (!hls.length && !exs.length) { pageToast(UI_TXT.hlEmpty); return; }
      /* 2026-12-26: 与 PC 端博雅阅读 md 定稿格式完全一致——
         标题带书名、划重点与摘录分节、摘录批注 0 缩进引用块（贴 Obsidian）。 */
      var title = (BOOK_KEY || '').replace(/\.[^.]+$/, '') || '博雅阅读';
      var lines = ['# ' + title + ' · 重点与摘录', ''];
      if (hls.length) {
        lines.push('## 划重点', '');
        for (var i = 0; i < hls.length; i++) lines.push((i + 1) + '. ' + (hls[i].text || ''), '');
      }
      if (exs.length) {
        lines.push('## 摘录', '');
        for (var j = 0; j < exs.length; j++) {
          lines.push((j + 1) + '. ' + (exs[j].text || ''));
          if (exs[j].note) lines.push('> 批注：' + exs[j].note);
          lines.push('');
        }
      }
      var text = lines.join('\n') + '\n';
      try {
        var path = window.AndroidTts.exportText('boya_' + BOOK_KEY, text);
        if (path) pageToast(UI_TXT.saved + '\n' + path);
        else pageToast(UI_TXT.exportFail);
      } catch (e) {}
    });
    bClose.addEventListener('click', closeNotes);
    document.body.appendChild(panel);
    renderLists();
  }
  window.__tfNotesPanel = showNotes;

  /* Re-apply saved highlight marks after the DOM is ready. Class __tf_note is
     deliberately separate from __tf_active (reading follow highlight): deleting
     a highlight must never clear the sentence being read, and vice versa. */
  function paintHighlights() {
    var arr = loadJSON('hl', []), i, j, arr2, k;
    arr2 = S.seq.chunks || [];
    /* Clear first, then repaint: a deleted highlight has to disappear without
       reloading the page. */
    for (k = 0; k < arr2.length; k++) {
      var e = arr2[k].el;
      if (e && e.className != null) {
        e.className = String(e.className).replace(/\s*__tf_note/g, '');
      }
    }
    for (i = 0; i < arr.length; i++) {
      var key = arr[i].key;
      if (!key) continue;
      for (j = 0; j < arr2.length; j++) {
        var ch = arr2[j];
        if ((ch.text || '').replace(/\s+/g, '').slice(0, 40) !== key) continue;
        var el0 = ch.el;
        if (!el0 || el0.className == null) break;
        if (String(el0.className).indexOf('__tf_note') < 0) {
          el0.className = String(el0.className) + ' __tf_note';
        }
        break;
      }
    }
  }

  /* ===================== 5. public hooks for the Java layer ===================== */
  window.__tfStopAll = function () { stopAll(); };
  /* 2026-12-31: languages present in the current document, as base codes
     ("ja","zh","en",...), ordered by first appearance. The Android settings
     panel asks for this so the voice pickers match the languages the file
     actually uses (e.g. a 中日对照 book shows 中文音色 + 日语音色). */
  window.__tfDocLangs = function () {
    try {
      var arr = (S.seq && S.seq.chunks && S.seq.chunks.length)
        ? S.seq.chunks
        : ((S.zh.chunks || []).concat(S.en.chunks || []));
      var seen = {}, out = [], i, l;
      for (i = 0; i < arr.length; i++) {
        l = String((arr[i] && arr[i].lang) || 'zh-CN').toLowerCase().split(/[-_]/)[0];
        if (l && !seen[l]) { seen[l] = true; out.push(l); }
      }
      return out;
    } catch (e) { return []; }
  };
  /* 2026-12-19 Song: Java 侧 TTS 绑定掉线重建（restartEngine）成功后的回调。
     重建期间在念的那句被 Java 丢弃（见 TtsBridge.restartEngine），JS 侧
     watchdog 还在等超时 → 听感是"卡住一段"。这里立刻把当前 head 重发一遍，
     不等 watchdog（也不增加 _stuckMap 计数，因为这是引擎恢复不是卡死）。
     ★ 防双发：Java 只有 wasRestart && waiting 为空才回调本钩子；重建窗口
     里 JS 若已重新发过（`__tfGoneWhileDead` 记到同一个 head.id），本钩子
     就不再发第二遍；否则「Java waiting 重放 + 本钩子补发」= 同一句念两遍。 */
  window.__tfEngineReady = function () {
    try {
      var keys = ['zh', 'en', 'seq'], i;
      for (i = 0; i < keys.length; i++) {
        var s = S[keys[i]];
        if (!s.playing || !s.queue.length) continue;
        clearStuck(s);
        var h = s.queue[0];
        var u = makeUtt(s, h.idx);
        h.id = u._id;
        synth.speak(u);
        armWatchdog(s);
        return;
      }
    } catch (e) {}
  };
  window.__tfStart = function (lang) {
    var key = lang === 'en' ? 'en' : 'zh';
    if (barReady) { begin(key, true); return; }
    /* Page ships its own blog-tts.js bar: drive its buttons instead. */
    var btns = document.querySelectorAll('.tts-btn');
    var target = btns[key === 'en' ? 1 : 0] || btns[0];
    if (target) target.click();
  };
  /* 2026-12-01 (Song): top toolbar "朗读" is document-order sequential reading
     from the CURRENT viewport position. The old implementation played every
     Chinese chunk, then every English chunk -- useless for bilingual texts where
     the two languages alternate line by line. A single seq session iterates the
     ordered chunk list; makeUtt() already honours each chunk's own locale. */
  function firstVisibleChunkIdx() {
    var arr = S.seq.chunks, i;
    if (!arr || !arr.length) return 0;
    var vh = window.innerHeight || document.documentElement.clientHeight || 0;
    for (i = 0; i < arr.length; i++) {
      var el = arr[i].el;
      if (!el || !el.getBoundingClientRect) continue;
      try {
        var r = el.getBoundingClientRect();
        if (r.bottom > vh * 0.12 && r.top < vh * 0.92) return i;
      } catch (e) {}
    }
    return 0;
  }
  window.__tfReadAll = function () {
    if (!barReady) { window.__tfStart('zh'); return; }
    var s = S.seq;
    if (!s.chunks.length) { window.__tfStart('zh'); return; }
    /* 2026-12-08 (Song): "read in order" ALWAYS starts from the chapter head
       (chunks[0] = the chapter title), never from a stale saved index or the
       first visible line. The old `act ? findSeqIdx(act) : firstVisible` meant
       that after manually jumping to a new chapter, pressing 朗读 resumed from
       wherever the previous chapter's active chunk mapped into the new queue --
       i.e. mid-body or a few sentences in, which Song found confusing. Single-tap
       on a specific sentence (__tfStart) still reads from that sentence; only the
       "read the whole page / order" entry is pinned to the head now.
       2026-12-19 Song: 但「停止→朗读」要续读。stopAll 记下的断点 stopPos
       在这里被取走：有断点 → 从断点重开（顶栏停止后再按朗读，接着念）；
       没有断点（自然读完 / 首次进入）→ 仍从章头开始。 */
    var resume = (stopPos > 0 && stopPos < s.chunks.length) ? stopPos : 0;
    stopPos = 0;
    s.idx = resume;
    s.nextIdx = resume;
    begin('seq', false);
  };
  /* Legacy shim: old pages (and the v1.5.0 guards) still call these names. */
  function beginSequence(fromStart) { window.__tfReadAll(); }
  /* 2026-12-08 (Song): EPUB auto-advance. The EPUB chapter page already carries a
     __tf_chapnav bar with three links in fixed order [prev, toc, next]; "next"
     (index 2) has a real href only when there IS a following spine chapter,
     otherwise it is a disabled __dis link. When a sequential session finishes
     the LAST sentence of a chapter, load that next-chapter href and read it from
     its head (chunks[0]) so the whole book plays through without the user
     re-pressing 朗读 every chapter. */
  function nextChapterHref() {
    try {
      var nav = document.getElementById('__tf_chapnav');
      if (!nav) return null;
      var a = nav.querySelectorAll('a');
      if (a.length < 3) return null;
      var next = a[2];
      if (next.className && next.className.indexOf('__dis') >= 0) return null;
      var href = next.getAttribute && next.getAttribute('href');
      if (!href || href === '#' || href === 'javascript:void') return null;
      return href;
    } catch (e) { return null; }
  }
  function finishDefault() {
    var active = S.zh.playing ? S.zh : (S.en.playing ? S.en : (S.seq.playing ? S.seq : null));
    /* 2026-12-19: 自然读完不是「停止」，不应留下续读断点。否则读完后再按
       朗读会被当成"从断点续读"而续在一个越界/末尾位置。同时给 finishDefault
       的出口把断点清掉（下面的 stopAll 也会走，但那是切页路径）。 */
    stopPos = 0;
    /* Auto-advance only for the sequential (whole-book) session, and only when
       it genuinely reached the end (idx past the last chunk). */
    if (active === S.seq && S.seq.idx >= (S.seq.chunks.length || 0)) {
      var nx = nextChapterHref();
      if (nx) {
        stopAll();                 /* clean slate; next chapter re-inits the bridge */
        /* 2026-12-08 (Song): carry a marker so the freshly-loaded chapter
           auto-resumes reading from its head instead of just loading and
           going silent (the reported "jumps to the next chapter but doesn't
           read it"). The new page's init() sees ?__tf_auto=1 and calls
           __tfReadAll(). */
        try {
          window.location.href = nx + (nx.indexOf('?') >= 0 ? '&' : '?') + '__tf_auto=1';
        } catch (e) { window.location.href = nx; }
        return;
      }
    }
    if (!active) { render(); applyScreenLock(); hideBar(); return; }
    /* 2026-12-09：读完/被停时强制落盘一次，别让节流扣掉结算位置。 */
    try { savePos(active, true); } catch (e) {}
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
    S.seq.chunks = collected.ordered && collected.ordered.length
      ? collected.ordered : collected.zh.concat(collected.en);
    if (!S.zh.chunks.length && !S.en.chunks.length) return;
    if (!pageHasOwnTts()) {
      /* v1.3.4: double-tap-to-read, still registered in the capture phase so a
         page's own bubble-phase handler cannot swallow it. Single taps are
         ignored, leaving links and TOC entries to jump natively. */
      document.addEventListener('click', onCaretClick, true);
    }
    barReady = buildBar();
    if (barReady) { render(); restorePos(); paintHighlights(); }
    /* 2026-12-08 (Song): auto-resume after an EPUB chapter auto-advance. When the
       previous chapter's finishDefault() jumped here via location.href=...?__tf_auto=1,
       immediately start reading this chapter from its head so the book plays
       through without the user re-pressing 朗读 on every chapter. */
    try {
      var qs = (window.location && window.location.search) || '';
      if (qs.indexOf('__tf_auto=1') >= 0 && S.seq.chunks.length && barReady) {
        /* strip the marker so a manual refresh does not re-trigger auto-read */
        var base = window.location.href.replace(/[?&]__tf_auto=1(&|$)/, '$1').replace(/[?]$/, '');
        /* 1.6.3b: replaceState with a non-null state object (not `replaceState(null,...)`)
           so it does not collide with the v1.3.8 Back-key regression guard in
           verify_toc_click.js; semantics are identical (strip the marker, no history entry). */
        try { window.history.replaceState && window.history.replaceState({ tfAuto: 1 }, '', base); } catch (e) {}
        /* Defer past init so the bar DOM and the TTS engine are settled before
           we start reading the new chapter from its head. */
        setTimeout(function () { try { window.__tfReadAll(); } catch (e) {} }, 300);
      }
    } catch (e) {}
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
