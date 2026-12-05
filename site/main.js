(function () {
  'use strict';

  var root = document.documentElement;
  var menuButton = document.getElementById('menu-toggle');
  var nav = document.getElementById('site-nav');
  var themeButton = document.getElementById('theme-toggle');
  var isEn = (root.lang || '').toLowerCase().indexOf('en') === 0;

  function syncTheme() {
    var dark = root.getAttribute('data-theme') !== 'light';
    if (themeButton) {
      var label = dark
        ? (isEn ? 'Switch to light theme' : '切换到浅色模式')
        : (isEn ? 'Switch to dark theme' : '切换到深色模式');
      themeButton.setAttribute('aria-label', label);
      themeButton.setAttribute('title', label);
    }
    var lightMeta = document.getElementById('theme-color-light');
    var darkMeta = document.getElementById('theme-color-dark');
    if (lightMeta) lightMeta.setAttribute('content', dark ? '#08090a' : '#ffffff');
    if (darkMeta) darkMeta.setAttribute('content', dark ? '#08090a' : '#ffffff');
  }

  if (themeButton) {
    themeButton.addEventListener('click', function () {
      var next = root.getAttribute('data-theme') === 'light' ? 'dark' : 'light';
      root.setAttribute('data-theme', next);
      root.style.colorScheme = next;
      try { localStorage.setItem('studyontv-theme', next); } catch (error) {}
      syncTheme();
    });
  }
  syncTheme();

  function closeMenu() {
    if (!menuButton) return;
    menuButton.setAttribute('aria-expanded', 'false');
    document.body.classList.remove('nav-open');
  }

  if (menuButton && nav) {
    menuButton.addEventListener('click', function () {
      var open = menuButton.getAttribute('aria-expanded') !== 'true';
      menuButton.setAttribute('aria-expanded', String(open));
      document.body.classList.toggle('nav-open', open);
    });
    nav.addEventListener('click', function (e) {
      if (e.target.closest('a')) closeMenu();
    });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') closeMenu();
    });
    window.addEventListener('resize', function () {
      if (window.innerWidth > 720) closeMenu();
    });
  }

  // Generic accessible tab groups (Hero Showcase + Feature Loop)
  function initTabs(groupSelector, btnSelector, panelSelector) {
    var group = document.querySelector(groupSelector);
    if (!group) return;
    var buttons = group.querySelectorAll(btnSelector);
    var panels = group.querySelectorAll(panelSelector);
    var titleEl = group.querySelector('[data-window-title]');

    Array.prototype.forEach.call(buttons, function (btn) {
      btn.addEventListener('click', function () {
        var target = btn.getAttribute('data-tab');
        Array.prototype.forEach.call(buttons, function (b) {
          var active = b === btn;
          b.classList.toggle('is-active', active);
          b.setAttribute('aria-selected', String(active));
        });
        Array.prototype.forEach.call(panels, function (p) {
          p.classList.toggle('is-active', p.getAttribute('data-panel') === target);
        });
        if (titleEl && btn.getAttribute('data-title')) {
          titleEl.textContent = btn.getAttribute('data-title');
        }
      });
    });
  }

  initTabs('#hero-showcase', '.tab-btn', '.showcase-panel');
  initTabs('#feature-loop', '.loop-tab', '.loop-panel');

  var year = document.getElementById('year');
  if (year) year.textContent = String(new Date().getFullYear());
}());
