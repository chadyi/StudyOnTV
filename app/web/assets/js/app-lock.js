(function () {
  'use strict';
  var app = window.SOTVApp;
  var $ = app.$;
  var state = app.state;
  var T = function (k, p) { return window.SOTV_T ? window.SOTV_T(k, p) : k; };
  var REST_DEFAULT_IMAGE = 'assets/img/rest-vista.jpg';
  var restLoadedUrl = '';
  var restPendingSeq = 0;

  function restBackdropEl() {
    var el = $('restBackdrop');
    if (el) return el;
    el = document.createElement('div');
    el.id = 'restBackdrop';
    el.className = 'rest-backdrop';
    el.setAttribute('aria-hidden', 'true');
    var bg = document.querySelector('.bg');
    if (bg && bg.parentNode) bg.parentNode.insertBefore(el, bg.nextSibling);
    else document.body.insertBefore(el, document.body.firstChild);
    return el;
  }

  function setRestVisualClass(on) {
    var cls = document.body.className || '';
    var has = (' ' + cls + ' ').indexOf(' on-rest-visual ') >= 0;
    if (on && !has) document.body.className = (cls ? cls + ' ' : '') + 'on-rest-visual';
    else if (!on && has) document.body.className = (' ' + cls + ' ').replace(' on-rest-visual ', ' ').replace(/^\s+|\s+$/g, '');
  }

  function clearRestVisual() {
    restPendingSeq++;
    setRestVisualClass(false);
    var el = $('restBackdrop');
    if (el) el.style.display = 'none';
  }

  function resolveRestImageUrl() {
    var cfg = state.config || {};
    var mode = cfg.restImageMode || 'vista';
    if (mode === 'none') return '';
    if (mode === 'custom') {
      var custom = cfg.restImage || '';
      if (custom.indexOf('/api/media/') === 0) return custom;
    }
    return REST_DEFAULT_IMAGE;
  }

  function applyRestVisual() {
    var url = resolveRestImageUrl();
    if (!url) { clearRestVisual(); return; }
    var el = restBackdropEl();
    if (restLoadedUrl === url && el.style.backgroundImage) {
      el.style.display = 'block';
      setRestVisualClass(true);
      return;
    }
    var seq = ++restPendingSeq;
    var probe = new Image();
    probe.onload = function () {
      if (seq !== restPendingSeq || state.screen !== 'lock' || state.lockReason !== 'rest') return;
      restLoadedUrl = url;
      el.style.backgroundImage = 'url("' + url.replace(/"/g, '%22') + '")';
      el.style.display = 'block';
      setRestVisualClass(true);
    };
    probe.onerror = function () {
      if (seq !== restPendingSeq) return;
      if (url !== REST_DEFAULT_IMAGE) {
        var fallbackSeq = ++restPendingSeq;
        var fb = new Image();
        fb.onload = function () {
          if (fallbackSeq !== restPendingSeq || state.screen !== 'lock' || state.lockReason !== 'rest') return;
          restLoadedUrl = REST_DEFAULT_IMAGE;
          el.style.backgroundImage = 'url("' + REST_DEFAULT_IMAGE + '")';
          el.style.display = 'block';
          setRestVisualClass(true);
        };
        fb.onerror = function () {
          if (fallbackSeq === restPendingSeq) clearRestVisual();
        };
        fb.src = REST_DEFAULT_IMAGE;
        return;
      }
      clearRestVisual();
    };
    probe.src = url;
  }

  function lock(reason) {
    app.rt.startGen = (app.rt.startGen || 0) + 1;
    app.nativeCall('stopReading');
    if (app.isPureStudyMode() && reason !== 'settings' && reason !== 'app_restricted') { app.renderHub(); return; }
    if (app.hideFeedback) app.hideFeedback();
    state.busy = false;
    var alreadyRest = reason === 'rest' && state.screen === 'lock' && state.lockReason === 'rest';
    state.lockReason = reason;
    if (alreadyRest) {
      $('lockTitle').textContent = T('lock.restTitle');
      $('lockDesc').textContent = T('lock.restDesc', { minutes: Math.ceil((state.learning.restSeconds || 0) / 60) });
      $('lockNote').textContent = T('lock.restNote');
      applyRestVisual();
      return;
    }
    app.show('lock'); state.round = null; app.clearRound();
    if (reason === 'feedback') { app.start(); return; }
    if (reason === 'rest') {
      $('lockTitle').textContent = T('lock.restTitle');
      $('lockDesc').textContent = T('lock.restDesc', { minutes: Math.ceil((state.learning.restSeconds || 0) / 60) });
      $('lockNote').textContent = T('lock.restNote'); $('lockActions').innerHTML = '';
      applyRestVisual();
      app.focusDefault(); return;
    }
    if (reason === 'settings') {
      app.setTopNav('', '');
      $('lockTitle').textContent = T('lock.settingsTitle');
      $('lockDesc').textContent = T('lock.settingsDesc');
      $('lockNote').textContent = '';
      $('lockActions').innerHTML = '<button class="btn btn-primary focusable" data-action="return-learning">' + T('lock.returnLearning') + '</button>' +
        (app.canUnlockSettings() ? '<button class="btn btn-ghost focusable" data-action="settings-unlock">' + T('lock.settingsUnlockBtn') + '</button>' : '');
      appendUnlockButton();
      app.focusDefault(); return;
    }
    if (reason === 'app_restricted') {
      app.setTopNav('', '');
      var restricted = state.restrictedApp || {};
      var appName = restricted.name ? restricted.name : '';
      if (restricted.reason === 'daily_limit') {
        var limitMin = Number(restricted.limitMinutes) || 0;
        $('lockTitle').textContent = T('lock.appLimitTitle');
        $('lockDesc').textContent = appName && limitMin > 0
          ? T('lock.appLimitDescNamed', { app: appName, minutes: limitMin })
          : T('lock.appLimitDesc');
      } else {
        $('lockTitle').textContent = T('lock.appRestrictedTitle');
        $('lockDesc').textContent = appName ? T('lock.appRestrictedDescNamed', { app: appName }) : T('lock.appRestrictedDesc');
      }
      $('lockNote').textContent = '';
      $('lockActions').innerHTML = '<button class="btn btn-primary focusable" data-action="go-home">' + T('lock.goHome') + '</button>';
      appendUnlockButton();
      app.focusDefault(); return;
    }
    if (reason === 'locked') {
      var ov = state.learning.override || {};
      $('lockTitle').textContent = T('lock.pausedTitle');
      $('lockDesc').textContent = ov.remainingSeconds > 0 ? T('lock.pausedAutoResume', { left: app.left2(ov.remainingSeconds) }) : T('lock.pausedAskParent');
      $('lockNote').textContent = '';
      $('lockActions').innerHTML = '';
      appendUnlockButton();
      app.focusDefault(); return;
    }
    $('lockTitle').textContent = reason === 'schedule' ? T('lock.scheduleTitle') : reason === 'rounds' ? T('lock.roundsTitle') : reason === 'quota' ? T('lock.quotaTitle') : T('lock.timeupTitle');
    var when = '';
    if (state.learning.nextAvailableAt) {
      // 服务端按家长设置的时区算好文案，设备时区不对时也能和规则对得上
      when = state.learning.nextAtText || '';
      if (!when) {
        // 和服务端同一个口径：今明两天说「今天 / 明天」，再远显示日期（Issue #147）
        var date = new Date(state.learning.nextAvailableAt);
        var hm = ('0' + date.getHours()).slice(-2) + ':' + ('0' + date.getMinutes()).slice(-2);
        var today = new Date(); today.setHours(0, 0, 0, 0);
        var days = Math.round((new Date(date.getFullYear(), date.getMonth(), date.getDate()) - today) / 86400000);
        when = days === 0 ? T('lock.todayAt', { hm: hm }) : days === 1 ? T('lock.tomorrowAt', { hm: hm }) : T('lock.dateAt', { month: date.getMonth() + 1, day: date.getDate(), hm: hm });
      }
    }
    $('lockDesc').textContent = when ? T('lock.nextAvailable', { when: when }) : reason === 'timeup' ? T('lock.timeupDesc') : T('common.unavailable');
    $('lockNote').textContent = state.config.allDay ? '' : (app.scheduleText() ? T('lock.scheduleNote', { schedule: app.scheduleText() }) : '');
    if (reason === 'timeup' && (state.children || []).length > 1) {
      // 多个孩子时用「开始学习 · 名字」代替「开始答题」：谁开始就记在谁头上
      app.setTopNav('', '');
      state.choosingChild = true;
      state.chosen = false;
      $('lockActions').innerHTML = '';
      app.appendChildChooser(true);
      $('lockNote').textContent = T('lock.chooseChildNote');
    } else {
      $('lockActions').innerHTML = reason === 'timeup' ? '<button class="btn btn-primary focusable" data-action="start-quiz">' + T('lock.startQuiz') + '</button>' : '';
    }
    appendUnlockButton();
    renderExemptApps();
    app.focusDefault();
  }

  function clearExemptApps() {
    var box = $('lockExempt');
    if (box) { box.innerHTML = ''; box.style.display = 'none'; }
  }

  function renderExemptApps() {
    var box = $('lockExempt');
    if (!box) return;
    var allowReason = state.lockReason === 'timeup' || state.lockReason === 'quota' || state.lockReason === 'rounds' || state.lockReason === 'schedule';
    var list = state.exemptApps || [];
    if (state.screen !== 'lock' || !allowReason || !list.length) {
      clearExemptApps();
      return;
    }
    box.innerHTML = '';
    var title = document.createElement('div');
    title.className = 'lock-exempt-title';
    title.textContent = T('lock.exemptAppsTitle');
    box.appendChild(title);
    var row = document.createElement('div');
    row.className = 'lock-exempt-list';
    for (var i = 0; i < list.length; i++) {
      var item = list[i];
      if (!item || !item.packageName) continue;
      var btn = document.createElement('button');
      btn.className = 'btn btn-ghost focusable lock-exempt-btn';
      btn.setAttribute('data-action', 'launch-exempt-app');
      btn.setAttribute('data-pkg', String(item.packageName));
      btn.textContent = item.label || item.packageName;
      row.appendChild(btn);
    }
    if (!row.childNodes.length) { clearExemptApps(); return; }
    box.appendChild(row);
    box.style.display = '';
  }

  function launchExemptApp(pkg) {
    if (!pkg) return;
    var reply = null;
    try {
      reply = JSON.parse(app.nativeCall('runtimeCall', ['launchExemptApp', JSON.stringify({ packageName: pkg })]) || 'null');
    } catch (e) {}
    if (!reply || !reply.ok) app.toast(T('lock.exemptAppFailed'));
  }

  /**
   * 锁定页的「家长验证解锁」（Issue #201）：家长直接用遥控器输密码临时解锁 30 分钟，
   * 不必再切到手机面板。只有家长在设置里打开 allowQuizUnlock 才显示，默认关闭。
   */
  function appendUnlockButton() {
    if (!state.config.allowQuizUnlock || !app.canUnlock()) return;
    var button = document.createElement('button');
    button.className = 'btn btn-ghost focusable';
    button.setAttribute('data-action', 'parent-unlock');
    button.textContent = T('lock.parentUnlockBtn');
    $('lockActions').appendChild(button);
  }

  function pair() {
    var raw = app.nativeCall('lanInfo'), info;
    try { info = JSON.parse(raw); } catch (e) {}
    if (!info) { if (app.openParent) app.openParent(); else app.nativeCall('openParent'); return; }
    app.show('pair');
    var port = info.port || window.location.port || 8080;
    var localUrl = 'http://127.0.0.1:' + port + '/admin/';
    var lanUrl = info.ip ? ('http://' + info.ip + ':' + port + '/admin/') : '';
    var displayUrl = lanUrl || localUrl;
    state.pairUrl = displayUrl;
    state.pairLocalUrl = localUrl;
    var urlEl = $('pairUrl');
    if (urlEl) {
      urlEl.textContent = displayUrl;
      if (urlEl.tagName === 'A') urlEl.setAttribute('href', localUrl);
    }
    if (!lanUrl) {
      $('pairQr').textContent = T('pair.noWifi');
    } else {
      var qr = window.qrcode(0, 'M'); qr.addData(lanUrl); qr.make(); $('pairQr').innerHTML = qr.createImgTag(8, 8);
    }
    var restoreBtn = $('pairRestoreIcon');
    if (restoreBtn) {
      var hiddenIcon = app.nativeCall('isLauncherHidden') === true;
      restoreBtn.style.display = hiddenIcon ? '' : 'none';
      if (hiddenIcon) restoreBtn.classList.add('focusable');
      else restoreBtn.classList.remove('focusable');
    }
    app.focusDefault();
  }

  function restoreLauncherIcon() {
    var ok = app.nativeCall('restoreLauncherIcon') === true;
    if (ok) {
      var restoreBtn = $('pairRestoreIcon');
      if (restoreBtn) {
        restoreBtn.style.display = 'none';
        restoreBtn.classList.remove('focusable');
      }
      app.toast('桌面图标已恢复');
      app.focusDefault();
    } else {
      app.toast('恢复桌面图标失败');
    }
  }

  function openLocalAdmin() {
    window.location.href = state.pairLocalUrl || '/admin/';
  }

  function copyPairUrl() {
    var copyTarget = state.pairUrl || state.pairLocalUrl || '';
    if (!copyTarget) { app.toast(T('pair.noCopyUrl')); return; }
    var copied = app.nativeCall('copyText', [copyTarget]);
    if (copied === true) app.toast(T('pair.copiedUrl', { url: copyTarget }));
    else app.toast(T('pair.copyFailed'));
  }

  function requestParentUnlock() {
    if (!app.canUnlock()) { app.toast(T('lock.unlockUnsupported')); return; }
    state.unlockPending = true;
    state.unlockPendingAt = Date.now();
    var pendingAt = state.unlockPendingAt;
    // 原生页没打开 / 用户一直没提交时不能让标记一直挂着，否则下一次答题输入会被当成密码
    window.setTimeout(function () {
      if (state.unlockPendingAt === pendingAt) { state.unlockPending = false; state.unlockPendingAt = 0; }
    }, 180000);
    if (app.openRuntimeTextInput) {
      app.openRuntimeTextInput({ draft: '', prompt: '', passwordMode: true, unlockMode: 'parent-unlock' }, function () { app.nativeCall('askParentPassword'); });
    } else {
      app.nativeCall('askParentPassword');
    }
  }

  function requestSettingsUnlock() {
    if (!app.canUnlockSettings()) { app.toast(T('lock.verifyUnsupported')); return; }
    state.settingsUnlockPending = true;
    state.settingsUnlockPendingAt = Date.now();
    var settingsPendingAt = state.settingsUnlockPendingAt;
    window.setTimeout(function () {
      if (state.settingsUnlockPendingAt === settingsPendingAt) { state.settingsUnlockPending = false; state.settingsUnlockPendingAt = 0; }
    }, 180000);
    if (app.openRuntimeTextInput) {
      app.openRuntimeTextInput({ draft: '', prompt: '', passwordMode: true, unlockMode: 'settings-unlock' }, function () { app.nativeCall('askSettingsPassword'); });
    } else {
      app.nativeCall('askSettingsPassword');
    }
  }

  function handleUnlockInput(result) {
    if (state.settingsUnlockPending) {
      state.settingsUnlockPending = false;
      state.settingsUnlockPendingAt = 0;
      var sPass = (result && result.text) || '';
      if (!sPass) { app.toast(T('lock.verifyCanceled')); return true; }
      var sReply = null;
      try { sReply = JSON.parse(app.nativeCall('settingsUnlock', [sPass]) || 'null'); } catch (e) {}
      if (sReply && sReply.ok) {
        state.settingsGate = false;
        state.lockReason = '';
        app.toast(T('lock.settingsGranted'));
        return true;
      }
      app.toast(sReply && sReply.error === 'wrong' ? T('lock.wrongPwd') : T('lock.verifyFailed'));
      app.focusDefault();
      return true;
    }
    // 家长解锁：回传的是密码，不能写进答题草稿
    if (state.unlockPending) {
      state.unlockPending = false;
      state.unlockPendingAt = 0;
      var pass = (result && result.text) || '';
      if (!pass) { app.toast(T('lock.unlockCanceled')); return true; }
      var reply = null;
      try { reply = JSON.parse(app.nativeCall('quizUnlock', [pass]) || 'null'); } catch (e) {}
      if (reply && reply.ok) {
        var wasRestricted = !!(state.restrictedGate || state.restrictedApp || state.lockReason === 'app_restricted');
        if (reply.status) state.learning = reply.status;
        state.lockReason = '';
        state.choosingChild = false;
        state.restrictedApp = null;
        state.restrictedGate = false;
        app.nativeCall('runtimeCall', ['notifyParentUnlock', '']);
        if (wasRestricted && window.history && typeof window.history.replaceState === 'function') {
          try { window.history.replaceState(null, '', '#/quiz'); } catch (e) {}
        }
        app.toast(T('lock.unlocked30m'));
        app.nativeCall('resumePrevious');
        if (!wasRestricted) app.route();
        return true;
      }
      app.toast(reply && reply.error === 'wrong' ? T('lock.wrongPwd') : T('lock.unlockFailed'));
      app.focusDefault();
      return true;
    }
    return false;
  }

  app.lock = lock;
  app.clearRestVisual = clearRestVisual;
  app.appendUnlockButton = appendUnlockButton;
  app.renderExemptApps = renderExemptApps;
  app.launchExemptApp = launchExemptApp;
  app.pair = pair;
  app.restoreLauncherIcon = restoreLauncherIcon;
  app.openLocalAdmin = openLocalAdmin;
  app.copyPairUrl = copyPairUrl;
  app.requestParentUnlock = requestParentUnlock;
  app.requestSettingsUnlock = requestSettingsUnlock;
  app.handleUnlockInput = handleUnlockInput;
})();
