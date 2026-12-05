/**
 * StudyOnTV Kinetic Unlock Stage
 * Original project-specific generative visual:
 * Interactive TV screen frame + orbital learning progress ring + D-pad signal pulses
 * + knowledge glyphs that visibly charge & unlock screen time on click/tap or demo answer.
 *
 * Mobile-first performance:
 * - Strictly scoped to the visual card (NOT full-viewport behind backdrop-filter)
 * - DPR capped at 1.0 on mobile (<768px) and 1.5 on desktop
 * - Zero per-frame gradient allocations, zero heavy blend overdraw
 * - Auto-pauses when offscreen or under prefers-reduced-motion
 */
(function () {
  'use strict';

  var canvas = document.getElementById('unlock-canvas');
  if (!canvas || !canvas.getContext) return;
  var ctx = canvas.getContext('2d', { alpha: true });
  if (!ctx) return;

  var root = document.documentElement;
  var isEn = (root.lang || '').toLowerCase().indexOf('en') === 0;
  var reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  var triggerBtn = document.getElementById('stage-charge-btn');
  var statusEl = document.getElementById('stage-status-pill');
  var motionBtn = document.getElementById('motion-toggle');

  var width = 0;
  var height = 0;
  var dpr = 1;
  var isMobile = false;
  var running = !reduceMotion;
  var inView = true;
  var rafId = 0;
  var lastTime = 0;
  var elapsed = 0;

  // Interactive unlock progress state: 0 -> 3 solved questions -> UNLOCKED (+20 min)!
  var solved = 1;
  var targetProgress = 1 / 3;
  var displayProgress = 1 / 3;
  var unlockGlow = 0;
  var unlockTimer = 0;
  var pointer = { x: 0, y: 0, tx: 0, ty: 0 };

  var glyphs = ['3/4', '∑', 'π', 'A✓', '★', 'x²', 'FSRS', 'Δ', 'OK'];
  var nodes = [];
  var sparks = [];
  var pulses = [];

  var PAL = {
    dark: {
      grid: 'rgba(216, 244, 92, 0.06)',
      frameStroke: 'rgba(243, 241, 234, 0.22)',
      frameFill: 'rgba(11, 18, 14, 0.88)',
      frameUnlocked: 'rgba(20, 40, 28, 0.92)',
      ringTrack: 'rgba(243, 241, 234, 0.10)',
      lime: '#d8f45c',
      jade: '#48d6c6',
      ink: '#f3f1ea',
      muted: 'rgba(243, 241, 234, 0.45)',
      glyph: 'rgba(216, 244, 92, 0.55)',
      glyphUnlocked: 'rgba(72, 214, 198, 0.78)'
    },
    light: {
      grid: 'rgba(20, 82, 58, 0.07)',
      frameStroke: 'rgba(20, 42, 32, 0.20)',
      frameFill: 'rgba(255, 253, 248, 0.92)',
      frameUnlocked: 'rgba(232, 246, 237, 0.95)',
      ringTrack: 'rgba(20, 42, 32, 0.10)',
      lime: '#1f7a52',
      jade: '#157c94',
      ink: '#141e18',
      muted: 'rgba(20, 30, 24, 0.48)',
      glyph: 'rgba(31, 122, 82, 0.52)',
      glyphUnlocked: 'rgba(21, 124, 148, 0.72)'
    }
  };

  function pal() {
    return root.getAttribute('data-theme') === 'light' ? PAL.light : PAL.dark;
  }

  function resize() {
    var box = canvas.parentElement ? canvas.parentElement.getBoundingClientRect() : { width: 480, height: 360 };
    width = Math.max(260, Math.floor(box.width));
    height = Math.max(220, Math.floor(box.height));
    isMobile = window.innerWidth < 768;
    // Balanced mobile DPR (1.5x on a compact 330x248 box = ~180k px, sharp text & silky smooth)
    dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    canvas.width = Math.floor(width * dpr);
    canvas.height = Math.floor(height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    seedNodes();
  }

  function seedNodes() {
    nodes.length = 0;
    var count = isMobile ? 12 : 20;
    var cx = width * 0.5;
    var cy = height * 0.5;
    var maxR = Math.min(width, height) * 0.46;
    for (var i = 0; i < count; i++) {
      var a = (Math.PI * 2 * i) / count + (Math.random() - 0.5) * 0.2;
      var dist = maxR * (0.58 + Math.random() * 0.36);
      nodes.push({
        angle: a,
        dist: dist,
        speed: (0.12 + Math.random() * 0.16) * (i % 2 === 0 ? 1 : -1),
        label: glyphs[i % glyphs.length],
        size: i % 3 === 0 ? 11 : 9,
        phase: Math.random() * Math.PI * 2,
        x: cx + Math.cos(a) * dist,
        y: cy + Math.sin(a) * dist
      });
    }
  }

  function updateStatusUI() {
    if (!statusEl) return;
    if (solved >= 3) {
      statusEl.textContent = isEn ? 'UNLOCKED · +20 MIN' : '已解锁 · +20 分钟';
      statusEl.classList.add('is-unlocked');
    } else {
      statusEl.textContent = isEn
        ? 'STUDYING · ' + solved + ' / 3 DONE'
        : '答题解锁中 · ' + solved + ' / 3';
      statusEl.classList.remove('is-unlocked');
    }
  }

  function emitSparks(cx, cy, count) {
    var cap = isMobile ? 16 : 36;
    for (var i = 0; i < count; i++) {
      var a = (Math.PI * 2 * i) / count + (Math.random() - 0.5) * 0.3;
      var spd = 45 + Math.random() * 95;
      sparks.push({
        x: cx,
        y: cy,
        vx: Math.cos(a) * spd,
        vy: Math.sin(a) * spd,
        life: 0,
        maxLife: 0.55 + Math.random() * 0.45,
        size: 1.5 + Math.random() * 2.2
      });
    }
    if (sparks.length > cap) sparks.splice(0, sparks.length - cap);
  }

  function emitPulse(accent) {
    pulses.push({
      r: Math.min(width, height) * 0.22,
      maxR: Math.min(width, height) * 0.52,
      alpha: accent ? 0.85 : 0.5,
      accent: !!accent
    });
    if (pulses.length > 5) pulses.shift();
  }

  function advanceUnlock() {
    if (solved >= 3) {
      solved = 1;
      unlockTimer = 0;
    } else {
      solved += 1;
    }
    targetProgress = solved / 3;
    emitPulse(solved >= 3);
    emitSparks(width * 0.5, height * 0.5, solved >= 3 ? (isMobile ? 14 : 26) : (isMobile ? 8 : 14));
    if (solved >= 3) {
      unlockTimer = 4.2;
    }
    updateStatusUI();
    if (!running) renderFrame(0.016);
  }

  function roundRect(x, y, w, h, r) {
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.lineTo(x + w - r, y);
    ctx.quadraticCurveTo(x + w, y, x + w, y + r);
    ctx.lineTo(x + w, y + h - r);
    ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
    ctx.lineTo(x + r, y + h);
    ctx.quadraticCurveTo(x, y + h, x, y + h - r);
    ctx.lineTo(x, y + r);
    ctx.quadraticCurveTo(x, y, x + r, y);
    ctx.closePath();
  }

  function renderFrame(dt) {
    elapsed += dt;
    pointer.x += (pointer.tx - pointer.x) * Math.min(1, dt * 6);
    pointer.y += (pointer.ty - pointer.y) * Math.min(1, dt * 6);

    // Smoothly cycle unlocked state back to next study round after showcase pause
    if (solved >= 3 && unlockTimer > 0) {
      unlockTimer -= dt;
      if (unlockTimer <= 0) {
        solved = 1;
        targetProgress = 1 / 3;
        updateStatusUI();
      }
    }

    displayProgress += (targetProgress - displayProgress) * Math.min(1, dt * 5.5);
    var targetGlow = solved >= 3 ? 1 : 0;
    unlockGlow += (targetGlow - unlockGlow) * Math.min(1, dt * 4.5);

    var p = pal();
    var cx = width * 0.5 + pointer.x * 8;
    var cy = height * 0.5 + pointer.y * 6;
    var minDim = Math.min(width, height);
    var ringR = minDim * 0.41;

    ctx.clearRect(0, 0, width, height);

    // 1. Subtle architectural signal grid (pre-spaced dots, ultra cheap)
    var step = isMobile ? 34 : 30;
    ctx.fillStyle = p.grid;
    for (var gx = step * 0.5; gx < width; gx += step) {
      for (var gy = step * 0.5; gy < height; gy += step) {
        ctx.fillRect(gx, gy, 1.5, 1.5);
      }
    }

    // 2. Concentric orbital guide tracks + D-pad cardinal ticks
    ctx.strokeStyle = p.ringTrack;
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.arc(cx, cy, ringR, 0, Math.PI * 2);
    ctx.stroke();

    ctx.beginPath();
    ctx.setLineDash([3, 7]);
    ctx.arc(cx, cy, ringR * 0.84, elapsed * 0.15, elapsed * 0.15 + Math.PI * 2);
    ctx.stroke();
    ctx.setLineDash([]);

    // 4 Cardinal D-pad direction markers around outer ring
    var dirs = [
      { a: -Math.PI / 2, sym: '▲' },
      { a: 0, sym: '▶' },
      { a: Math.PI / 2, sym: '▼' },
      { a: Math.PI, sym: '◀' }
    ];
    ctx.font = '600 10px ui-monospace, SFMono-Regular, Menlo, monospace';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    for (var d = 0; d < dirs.length; d++) {
      var dr = ringR + 12;
      var dx = cx + Math.cos(dirs[d].a) * dr;
      var dy = cy + Math.sin(dirs[d].a) * dr;
      ctx.fillStyle = unlockGlow > 0.4 ? p.lime : p.muted;
      ctx.fillText(dirs[d].sym, dx, dy);
    }

    // 3. Expanding energy pulses on solve / unlock
    for (var pi = pulses.length - 1; pi >= 0; pi--) {
      var pl = pulses[pi];
      pl.r += 110 * dt;
      var frac = pl.r / pl.maxR;
      if (frac >= 1) {
        pulses.splice(pi, 1);
        continue;
      }
      ctx.save();
      ctx.globalAlpha = (1 - frac) * pl.alpha;
      ctx.strokeStyle = pl.accent ? p.lime : p.jade;
      ctx.lineWidth = pl.accent ? 2 : 1.2;
      ctx.beginPath();
      ctx.arc(cx, cy, pl.r, 0, Math.PI * 2);
      ctx.stroke();
      ctx.restore();
    }

    // 4. Active Learning Progress Arc (rotates smoothly as questions are solved)
    var startA = -Math.PI / 2;
    var sweep = Math.PI * 2 * Math.max(0.06, displayProgress);
    ctx.strokeStyle = unlockGlow > 0.5 ? p.jade : p.lime;
    ctx.lineWidth = 3.2;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.arc(cx, cy, ringR, startA, startA + sweep);
    ctx.stroke();

    // Orbiting signal bead at the tip of the progress arc
    var tipX = cx + Math.cos(startA + sweep) * ringR;
    var tipY = cy + Math.sin(startA + sweep) * ringR;
    ctx.fillStyle = unlockGlow > 0.5 ? p.jade : p.lime;
    ctx.beginPath();
    ctx.arc(tipX, tipY, 4.5, 0, Math.PI * 2);
    ctx.fill();

    // 5. Orbiting Knowledge Glyphs & subtle constellation tethers
    ctx.font = '600 10px ui-monospace, SFMono-Regular, Menlo, monospace';
    for (var ni = 0; ni < nodes.length; ni++) {
      var nd = nodes[ni];
      nd.angle += nd.speed * dt;
      var wobble = Math.sin(elapsed * 1.4 + nd.phase) * 5;
      nd.x = cx + Math.cos(nd.angle) * (nd.dist + wobble);
      nd.y = cy + Math.sin(nd.angle) * (nd.dist * 0.78 + wobble);

      ctx.fillStyle = unlockGlow > 0.5 ? p.glyphUnlocked : p.glyph;
      ctx.fillText(nd.label, nd.x, nd.y);
    }

    // 6. Central Architectural TV Frame (the Living-Room Screen)
    var tvW = Math.min(width * 0.60, minDim * 0.92);
    var tvH = tvW * 0.58;
    var tvX = cx - tvW * 0.5;
    var tvY = cy - tvH * 0.5;

    // Frame shadow/bezel
    roundRect(tvX, tvY, tvW, tvH, 14);
    ctx.fillStyle = unlockGlow > 0.5 ? p.frameUnlocked : p.frameFill;
    ctx.fill();
    ctx.strokeStyle = unlockGlow > 0.5 ? p.lime : p.frameStroke;
    ctx.lineWidth = unlockGlow > 0.5 ? 2 : 1.4;
    ctx.stroke();

    // Minimal TV stand stem under frame
    ctx.strokeStyle = p.frameStroke;
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.moveTo(cx - tvW * 0.14, tvY + tvH + 8);
    ctx.lineTo(cx + tvW * 0.14, tvY + tvH + 8);
    ctx.moveTo(cx, tvY + tvH);
    ctx.lineTo(cx, tvY + tvH + 8);
    ctx.stroke();

    // Inside the TV screen: live minimalist UI state (Quiz Gate -> Unlocked Timer)
    var pad = tvW * 0.08;
    ctx.textAlign = 'left';
    ctx.font = '600 ' + Math.max(9, Math.floor(tvW * 0.044)) + 'px ui-monospace, SFMono-Regular, Menlo, monospace';
    ctx.fillStyle = unlockGlow > 0.5 ? p.jade : p.lime;
    ctx.fillText(
      unlockGlow > 0.5
        ? (isEn ? '● SCREEN UNLOCKED' : '● 屏幕已解锁')
        : (isEn ? '● LEARN FIRST · Q' + solved + '/3' : '● 先学后看 · 第 ' + solved + '/3 题'),
      tvX + pad,
      tvY + pad * 1.15
    );

    if (unlockGlow > 0.5) {
      // Unlocked celebration state: clean countdown + glowing play bars
      ctx.textAlign = 'center';
      ctx.fillStyle = p.ink;
      ctx.font = '700 ' + Math.max(20, Math.floor(tvW * 0.15)) + 'px ui-monospace, SFMono-Regular, Menlo, monospace';
      ctx.fillText('+20:00', cx, cy + tvH * 0.04);

      ctx.fillStyle = p.muted;
      ctx.font = '500 ' + Math.max(10, Math.floor(tvW * 0.048)) + 'px sans-serif';
      ctx.fillText(isEn ? 'Enjoy TV time · Auto-locks when done' : '奖励时间已到账 · 到时自动切回学习', cx, cy + tvH * 0.25);
    } else {
      // Studying state: crisp equation + 2x2 D-pad option pills inside TV
      ctx.textAlign = 'left';
      ctx.fillStyle = p.ink;
      ctx.font = '700 ' + Math.max(13, Math.floor(tvW * 0.075)) + 'px ui-monospace, SFMono-Regular, Menlo, monospace';
      var qText = solved === 1 ? '3/4 + 1/6 = ?' : '7 × 8 − 14 = ?';
      ctx.fillText(qText, tvX + pad, tvY + tvH * 0.43);

      var optW = (tvW - pad * 2 - 8) * 0.5;
      var optH = Math.max(18, tvH * 0.18);
      var optLabels = solved === 1 ? ['A. 11/12', 'B. 4/10', 'C. 5/12', 'D. 7/12'] : ['A. 42', 'B. 46', 'C. 38', 'D. 44'];
      var activeIdx = Math.floor(elapsed * 0.9) % 4;

      for (var oi = 0; oi < 4; oi++) {
        var col = oi % 2;
        var row = oi >> 1;
        var ox = tvX + pad + col * (optW + 8);
        var oy = tvY + tvH * 0.54 + row * (optH + 6);
        var isFocus = oi === activeIdx;
        roundRect(ox, oy, optW, optH, 6);
        ctx.fillStyle = isFocus ? (root.getAttribute('data-theme') === 'light' ? 'rgba(31,122,82,0.14)' : 'rgba(216,244,92,0.16)') : 'rgba(128,128,128,0.08)';
        ctx.fill();
        ctx.strokeStyle = isFocus ? p.lime : p.ringTrack;
        ctx.lineWidth = isFocus ? 1.3 : 1;
        ctx.stroke();

        ctx.fillStyle = isFocus ? p.ink : p.muted;
        ctx.font = '600 ' + Math.max(9, Math.floor(tvW * 0.044)) + 'px ui-monospace, SFMono-Regular, Menlo, monospace';
        ctx.fillText(optLabels[oi], ox + 8, oy + optH * 0.54);
      }
    }

    // 7. Crisp geometric sparks on answer / unlock
    for (var si = sparks.length - 1; si >= 0; si--) {
      var sp = sparks[si];
      sp.life += dt;
      if (sp.life >= sp.maxLife) {
        sparks.splice(si, 1);
        continue;
      }
      sp.vx *= 0.94;
      sp.vy *= 0.94;
      sp.x += sp.vx * dt;
      sp.y += sp.vy * dt;
      ctx.save();
      ctx.globalAlpha = 1 - sp.life / sp.maxLife;
      ctx.fillStyle = si % 2 === 0 ? p.lime : p.jade;
      ctx.fillRect(sp.x - sp.size * 0.5, sp.y - sp.size * 0.5, sp.size, sp.size);
      ctx.restore();
    }
  }

  function tick(now) {
    if (!running || !inView) {
      rafId = 0;
      return;
    }
    // Cap mobile frame rate gently to ~30fps if needed, smooth 60fps on desktop
    var dt = lastTime ? (now - lastTime) / 1000 : 0.016;
    if (isMobile && dt < 0.028) {
      rafId = window.requestAnimationFrame(tick);
      return;
    }
    lastTime = now;
    renderFrame(Math.min(0.05, dt));
    rafId = window.requestAnimationFrame(tick);
  }

  function start() {
    if (!running || !inView || rafId) return;
    lastTime = 0;
    rafId = window.requestAnimationFrame(tick);
  }

  function stop() {
    if (rafId) {
      window.cancelAnimationFrame(rafId);
      rafId = 0;
    }
  }

  if (triggerBtn) {
    triggerBtn.addEventListener('click', advanceUnlock);
  }
  canvas.addEventListener('click', advanceUnlock);

  if (motionBtn) {
    var syncMotion = function () {
      motionBtn.setAttribute('aria-pressed', String(!running));
      motionBtn.textContent = running
        ? (isEn ? 'Pause' : '暂停动效')
        : (isEn ? 'Play' : '开启动效');
    };
    motionBtn.addEventListener('click', function () {
      running = !running;
      syncMotion();
      if (running) start();
      else stop();
    });
    syncMotion();
  }

  // Only bind pointer parallax on non-touch desktop screens
  if (window.matchMedia && window.matchMedia('(pointer: fine)').matches) {
    canvas.addEventListener('pointermove', function (e) {
      var rect = canvas.getBoundingClientRect();
      pointer.tx = ((e.clientX - rect.left) / rect.width - 0.5) * 2;
      pointer.ty = ((e.clientY - rect.top) / rect.height - 0.5) * 2;
    }, { passive: true });
    canvas.addEventListener('pointerleave', function () {
      pointer.tx = 0;
      pointer.ty = 0;
    }, { passive: true });
  }

  // Sync with the lower interactive TV demo when the user answers a question right!
  window.addEventListener('sotv:ripple', function () {
    advanceUnlock();
  });

  if ('IntersectionObserver' in window) {
    var io = new IntersectionObserver(function (entries) {
      inView = !!(entries[0] && entries[0].isIntersecting);
      if (inView && running) start();
      else stop();
    }, { threshold: 0.05 });
    io.observe(canvas);
  }

  if ('MutationObserver' in window) {
    new MutationObserver(function () {
      if (!running) renderFrame(0.001);
    }).observe(root, { attributes: true, attributeFilter: ['data-theme'] });
  }

  var resizeTimer = 0;
  window.addEventListener('resize', function () {
    clearTimeout(resizeTimer);
    resizeTimer = setTimeout(function () {
      resize();
      if (!running) renderFrame(0.001);
    }, 120);
  });

  resize();
  updateStatusUI();
  renderFrame(0.016);
  if (running) start();
}());
