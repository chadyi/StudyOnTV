(function () {
  'use strict';
  var app = window.SOTVApp;
  var $ = app.$;
  var state = app.state;

  // 严格 ES5：兼容 Android 5/6 系统 WebView，且不依赖 CSS 变量（老版 WebView 不支持 SVG 内 var()）
  var MEDALS = [
    {
      id: 'starter',
      hi: '#FDBA74', mid: '#D97706', lo: '#92400E',
      outer: '<path d="M31 7 L69 7 L93 31 L93 69 L69 93 L31 93 L7 69 L7 31 Z" fill="url(#qb-r-starter)" stroke="url(#qb-b-starter)" stroke-width="2.4" stroke-linejoin="round"/>',
      inner: '<path d="M34 13 L66 13 L87 34 L87 66 L66 87 L34 87 L13 66 L13 34 Z" fill="#161922" stroke="url(#qb-r-starter)" stroke-width="1.4" stroke-linejoin="round"/>',
      emblem: '<path d="M50 24 L56.5 40.5 L74 42 L60.5 53.5 L64.8 71 L50 61.5 L35.2 71 L39.5 53.5 L26 42 L43.5 40.5 Z" fill="url(#qb-r-starter)" stroke="url(#qb-r-starter)" stroke-width="1.8" stroke-linejoin="round"/>'
    },
    {
      id: 'streak7',
      hi: '#FDE68A', mid: '#F59E0B', lo: '#B45309',
      outer: '<path d="M50 5 L90 27.5 L90 72.5 L50 95 L10 72.5 L10 27.5 Z" fill="url(#qb-r-streak7)" stroke="url(#qb-b-streak7)" stroke-width="2.4" stroke-linejoin="round"/>',
      inner: '<path d="M50 12 L83.5 31 L83.5 69 L50 88 L16.5 69 L16.5 31 Z" fill="#161922" stroke="url(#qb-r-streak7)" stroke-width="1.4" stroke-linejoin="round"/>',
      emblem: '<path d="M55 21 L33 52 L48 52 L44 79 L68 46 L52 46 Z" fill="url(#qb-r-streak7)" stroke="url(#qb-r-streak7)" stroke-width="1.8" stroke-linejoin="round"/>'
    },
    {
      id: 'accuracy90',
      hi: '#93C5FD', mid: '#2563EB', lo: '#1D4ED8',
      outer: '<circle cx="50" cy="50" r="44" fill="url(#qb-r-accuracy90)" stroke="url(#qb-b-accuracy90)" stroke-width="2.4"/>',
      inner: '<circle cx="50" cy="50" r="37" fill="#161922" stroke="url(#qb-r-accuracy90)" stroke-width="1.4"/>',
      emblem: '<g fill="none" stroke="url(#qb-r-accuracy90)"><circle cx="50" cy="50" r="21" stroke-width="3.8"/><circle cx="50" cy="50" r="12" stroke-width="3.2" opacity="0.9"/><circle cx="50" cy="50" r="4.8" fill="url(#qb-r-accuracy90)" stroke="none"/><path d="M50 22 L50 30 M50 70 L50 78 M22 50 L30 50 M70 50 L78 50" stroke-width="2.8" stroke-linecap="round"/></g>'
    },
    {
      id: 'century',
      hi: '#FEF08A', mid: '#EAB308', lo: '#A16207',
      outer: '<path d="M50 5 L89 18 L85 56 C83 74 69 87 50 95 C31 87 17 74 15 56 L11 18 Z" fill="url(#qb-r-century)" stroke="url(#qb-b-century)" stroke-width="2.4" stroke-linejoin="round"/>',
      inner: '<path d="M50 12 L82 23 L78.5 55 C76.8 70 65 81 50 88 C35 81 23.2 70 21.5 55 L18 23 Z" fill="#161922" stroke="url(#qb-r-century)" stroke-width="1.4" stroke-linejoin="round"/>',
      emblem: '<g><path d="M27 62 L31 37 L42 48 L50 31 L58 48 L69 37 L73 62 Z" fill="url(#qb-r-century)" stroke="url(#qb-r-century)" stroke-width="2" stroke-linejoin="round"/><rect x="29" y="66" width="42" height="5.5" rx="2.75" fill="url(#qb-r-century)"/></g>'
    },
    {
      id: 'wrongClear',
      hi: '#C4B5FD', mid: '#7C3AED', lo: '#5B21B6',
      outer: '<path d="M50 5 L90 27.5 L90 72.5 L50 95 L10 72.5 L10 27.5 Z" fill="url(#qb-r-wrongClear)" stroke="url(#qb-b-wrongClear)" stroke-width="2.4" stroke-linejoin="round"/>',
      inner: '<path d="M50 12 L83.5 31 L83.5 69 L50 88 L16.5 69 L16.5 31 Z" fill="#161922" stroke="url(#qb-r-wrongClear)" stroke-width="1.4" stroke-linejoin="round"/>',
      emblem: '<path d="M32 51 L44 63 L69 36" fill="none" stroke="url(#qb-r-wrongClear)" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"/>'
    }
  ];

  var remoteCache = { childId: null, totalAnswered: 0, weekAnswered: 0, weekAccuracy: null, fetchedAt: 0, inflight: false, unavailable: false };
  var lastRenderStamp = '';
  var prevUnlockedByChild = {};
  var lastAnsweredByChild = {};

  function clampInt(val) {
    var n = Number(val);
    return isFinite(n) && n > 0 ? Math.floor(n) : 0;
  }

  function evaluateKidBadges(study, remote) {
    var s = study || {};
    var r = remote || {};
    var streak = clampInt(s.streakDays);
    var todayAns = clampInt(s.todayAnswered);
    var todayCor = clampInt(s.todayCorrect);
    var mastered = clampInt(s.masteredCount);
    var wrong = clampInt(s.wrongCount);
    var weekAns = Math.max(clampInt(r.weekAnswered), todayAns);
    var total = Math.max(clampInt(r.totalAnswered), weekAns, todayAns, mastered);
    var acc = 0;
    if (r.weekAnswered > 0 && r.weekAccuracy !== null && r.weekAccuracy !== undefined && isFinite(Number(r.weekAccuracy))) {
      acc = Math.max(0, Math.min(100, Math.round(Number(r.weekAccuracy))));
    } else if (todayAns > 0) {
      acc = Math.max(0, Math.min(100, Math.round(todayCor * 100 / todayAns)));
    }
    var unlocked = [];
    if (total >= 10) unlocked.push('starter');
    if (streak >= 7) unlocked.push('streak7');
    if (weekAns >= 10 && acc >= 90) unlocked.push('accuracy90');
    if (total >= 100 || mastered >= 50) unlocked.push('century');
    if (total >= 5 && wrong === 0) unlocked.push('wrongClear');
    return unlocked;
  }

  function medalSvg(def) {
    return '<svg viewBox="0 0 100 100" width="100%" height="100%" aria-hidden="true">' +
      '<defs>' +
      '<linearGradient id="qb-r-' + def.id + '" x1="0%" y1="0%" x2="100%" y2="100%">' +
      '<stop offset="0%" stop-color="' + def.hi + '"/>' +
      '<stop offset="50%" stop-color="' + def.mid + '"/>' +
      '<stop offset="100%" stop-color="' + def.lo + '"/>' +
      '</linearGradient>' +
      '<linearGradient id="qb-b-' + def.id + '" x1="0%" y1="100%" x2="100%" y2="0%">' +
      '<stop offset="0%" stop-color="' + def.lo + '"/>' +
      '<stop offset="55%" stop-color="' + def.mid + '"/>' +
      '<stop offset="100%" stop-color="' + def.hi + '"/>' +
      '</linearGradient>' +
      '</defs>' +
      def.outer +
      def.inner +
      '<circle cx="50" cy="50" r="30.5" fill="none" stroke="url(#qb-r-' + def.id + ')" stroke-width="1.2" stroke-dasharray="3 2.5" opacity="0.52"/>' +
      def.emblem +
      '</svg>';
  }

  function findDef(id) {
    for (var i = 0; i < MEDALS.length; i++) {
      if (MEDALS[i].id === id) return MEDALS[i];
    }
    return null;
  }

  function renderBadges() {
    var box = $('quizBadges');
    if (!box) return;
    var childKey = String(state.activeChild || '');
    var remote = remoteCache.childId === childKey ? remoteCache : null;
    var unlocked = evaluateKidBadges(state.study, remote);
    var stamp = childKey + ':' + unlocked.join(',');
    if (stamp === lastRenderStamp) return;
    lastRenderStamp = stamp;

    var hadPrev = Object.prototype.hasOwnProperty.call(prevUnlockedByChild, childKey);
    var prevList = hadPrev ? prevUnlockedByChild[childKey] : [];
    prevUnlockedByChild[childKey] = unlocked.slice();

    if (!unlocked.length) {
      box.innerHTML = '';
      return;
    }
    var html = '';
    for (var i = 0; i < unlocked.length; i++) {
      var id = unlocked[i];
      var def = findDef(id);
      if (!def) continue;
      var isNew = hadPrev && prevList.indexOf(id) < 0;
      html += '<span class="quiz-badge' + (isNew ? ' is-new' : '') + '" data-badge="' + id + '">' + medalSvg(def) + '</span>';
    }
    box.innerHTML = html;
  }

  function fetchRemoteBadges(childKey) {
    if (remoteCache.inflight || remoteCache.unavailable) return;
    remoteCache.inflight = true;
    app.request('/api/runtime-ext/device/badges', null, function (error, result) {
      remoteCache.inflight = false;
      if (error || !result || result.ok === false) {
        if (error && String(error).indexOf('404') >= 0) remoteCache.unavailable = true;
        return;
      }
      var resChild = String(result.childId || '');
      if (resChild !== String(state.activeChild || '')) return;
      remoteCache.childId = resChild;
      remoteCache.totalAnswered = clampInt(result.totalAnswered);
      remoteCache.weekAnswered = clampInt(result.weekAnswered);
      remoteCache.weekAccuracy = (result.weekAccuracy === null || result.weekAccuracy === undefined) ? null : Number(result.weekAccuracy);
      remoteCache.fetchedAt = Date.now();
      renderBadges();
    });
  }

  function syncQuizBadges(forceFetch) {
    var childKey = String(state.activeChild || '');
    var todayAns = clampInt(state.study && state.study.todayAnswered);
    var childChanged = remoteCache.childId !== childKey;
    var answeredChanged = lastAnsweredByChild[childKey] !== undefined && lastAnsweredByChild[childKey] !== todayAns;
    lastAnsweredByChild[childKey] = todayAns;

    if (childChanged) {
      remoteCache.childId = null;
      remoteCache.totalAnswered = 0;
      remoteCache.weekAnswered = 0;
      remoteCache.weekAccuracy = null;
      remoteCache.fetchedAt = 0;
    }
    renderBadges();
    var stale = !remoteCache.fetchedAt || (Date.now() - remoteCache.fetchedAt > 60000);
    if (forceFetch || childChanged || answeredChanged || stale) {
      fetchRemoteBadges(childKey);
    }
  }

  app.syncQuizBadges = syncQuizBadges;
  window.SOTV_EVAL_QUIZ_BADGES = evaluateKidBadges;
})();
