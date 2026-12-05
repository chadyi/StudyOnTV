/**
 * StudyOnTV Generative Luminous Stage
 * 3D projected origami book + aurora veil + curved starlight trails + collision water ripples.
 * Pure Canvas 2D with zero external dependencies, theme-aware (dark/light), reduced-motion safe.
 */
(function () {
  'use strict';

  var canvas = document.getElementById('luminous-canvas');
  if (!canvas || !canvas.getContext) return;
  var ctx = canvas.getContext('2d');
  if (!ctx) return;

  var root = document.documentElement;
  var motionBtn = document.getElementById('motion-toggle');
  var reduceMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  var width = 0;
  var height = 0;
  var dpr = 1;
  var running = !reduceMotion;
  var inView = true;
  var rafId = 0;
  var lastTime = 0;
  var elapsed = 0;

  var pointer = {
    x: 0.65,
    y: 0.45,
    tx: 0.65,
    ty: 0.45,
    active: false
  };

  var particles = [];
  var droplets = [];
  var ripples = [];

  var PALETTES = {
    dark: {
      aurora1: [164, 245, 92],   // electric scholar lime
      aurora2: [72, 214, 198],   // jade cyan
      aurora3: [122, 168, 255],  // twilight indigo-blue
      pageStroke: 'rgba(220, 246, 205, ',
      pageFill: 'rgba(130, 224, 182, ',
      spineGlow: 'rgba(216, 244, 92, ',
      ripple: 'rgba(232, 248, 224, ',
      rippleAccent: 'rgba(216, 244, 92, ',
      starA: [216, 244, 92],
      starB: [130, 238, 220],
      starC: [248, 250, 238],
      blend: 'lighter'
    },
    light: {
      aurora1: [42, 152, 118],   // mineral jade
      aurora2: [56, 138, 196],   // clear sky ink
      aurora3: [152, 186, 48],   // warm moss lime
      pageStroke: 'rgba(24, 72, 56, ',
      pageFill: 'rgba(46, 132, 108, ',
      spineGlow: 'rgba(116, 164, 24, ',
      ripple: 'rgba(28, 76, 62, ',
      rippleAccent: 'rgba(92, 148, 38, ',
      starA: [46, 136, 98],
      starB: [42, 122, 178],
      starC: [126, 168, 28],
      blend: 'source-over'
    }
  };

  function isDark() {
    return root.getAttribute('data-theme') !== 'light';
  }

  function pal() {
    return isDark() ? PALETTES.dark : PALETTES.light;
  }

  function resize() {
    var rect = canvas.parentElement ? canvas.parentElement.getBoundingClientRect() : { width: window.innerWidth, height: 680 };
    width = Math.max(320, Math.floor(rect.width));
    height = Math.max(420, Math.floor(rect.height));
    dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = Math.floor(width * dpr);
    canvas.height = Math.floor(height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    if (!particles.length) seedParticles();
  }

  function bookCenter() {
    var compact = width < 860;
    return {
      x: compact ? width * 0.5 : width * 0.72,
      y: compact ? height * 0.50 : height * 0.34,
      scale: compact ? Math.min(width, height) * 0.23 : Math.min(width * 0.20, height * 0.30),
      waterY: compact ? height * 0.68 : height * 0.59
    };
  }

  function makeParticle(fromBook) {
    var c = bookCenter();
    var pick = Math.random();
    var kind = pick < 0.42 ? 0 : pick < 0.78 ? 1 : 2;
    var angle = (Math.random() - 0.5) * Math.PI * 1.35;
    var spread = fromBook ? (0.15 + Math.random() * 0.85) * c.scale : Math.random() * width * 0.5;
    var x = fromBook ? c.x + Math.cos(angle) * spread : Math.random() * width;
    var y = fromBook ? c.y + Math.sin(angle) * spread * 0.35 : Math.random() * height;
    return {
      x: x,
      y: y,
      vx: (Math.random() - 0.5) * 14,
      vy: -(12 + Math.random() * 28),
      size: 0.9 + Math.random() * 2.1,
      life: Math.random() * 6,
      maxLife: 4.5 + Math.random() * 5.5,
      phase: Math.random() * Math.PI * 2,
      kind: kind,
      star: Math.random() < 0.16,
      trail: []
    };
  }

  function seedParticles() {
    particles.length = 0;
    var count = width < 720 ? 58 : 108;
    for (var i = 0; i < count; i++) {
      particles.push(makeParticle(i < count * 0.65));
    }
    ripples.length = 0;
    var c = bookCenter();
    spawnRipple(c.x, c.waterY, 1.0, true);
  }

  function spawnRipple(x, y, intensity, accent) {
    ripples.push({
      x: x,
      y: y,
      r: 8,
      maxR: (95 + Math.random() * 95) * (intensity || 1),
      alpha: 0.75 * Math.min(1.25, intensity || 1),
      speed: 44 + Math.random() * 22,
      accent: !!accent
    });
    if (ripples.length > 18) ripples.shift();
  }

  function spawnBurst(x, y, count) {
    for (var i = 0; i < count; i++) {
      var a = (Math.PI * 2 * i) / count + (Math.random() - 0.5) * 0.3;
      var spd = 34 + Math.random() * 68;
      particles.push({
        x: x,
        y: y,
        vx: Math.cos(a) * spd,
        vy: Math.sin(a) * spd - 24,
        size: 1.2 + Math.random() * 2.2,
        life: 0,
        maxLife: 2.2 + Math.random() * 2.2,
        phase: Math.random() * Math.PI * 2,
        kind: i % 3,
        star: i % 4 === 0,
        trail: []
      });
    }
    var maxCap = width < 720 ? 90 : 155;
    if (particles.length > maxCap) particles.splice(0, particles.length - maxCap);
  }

  function spawnDroplet() {
    var c = bookCenter();
    droplets.push({
      x: c.x + (Math.random() - 0.5) * c.scale * 1.4,
      y: c.y + c.scale * 0.12,
      vy: 30 + Math.random() * 24,
      alpha: 0.85
    });
  }

  // 3D rotation + perspective projection for the kinetic origami book
  function project(x, y, z, rotX, rotY, rotZ, cx, cy, scale) {
    // Rotate Z
    var cz = Math.cos(rotZ), sz = Math.sin(rotZ);
    var x1 = x * cz - y * sz;
    var y1 = x * sz + y * cz;
    var z1 = z;
    // Rotate Y
    var cyr = Math.cos(rotY), syr = Math.sin(rotY);
    var x2 = x1 * cyr + z1 * syr;
    var z2 = -x1 * syr + z1 * cyr;
    var y2 = y1;
    // Rotate X
    var cxr = Math.cos(rotX), sxr = Math.sin(rotX);
    var y3 = y2 * cxr - z2 * sxr;
    var z3 = y2 * sxr + z2 * cxr;
    var x3 = x2;

    var fov = 4.2;
    var persp = fov / (fov + z3 + 1.8);
    return {
      x: cx + x3 * scale * persp,
      y: cy + y3 * scale * persp,
      z: z3,
      p: persp
    };
  }

  function drawAurora(t, p) {
    var dark = isDark();
    ctx.save();
    ctx.globalCompositeOperation = p.blend;

    var curtains = [
      { rgb: p.aurora1, yBase: height * 0.24, amp: 58, freq: 0.0032, speed: 0.38, h: height * 0.42, alpha: dark ? 0.16 : 0.11 },
      { rgb: p.aurora2, yBase: height * 0.34, amp: 74, freq: 0.0024, speed: -0.28, h: height * 0.46, alpha: dark ? 0.14 : 0.09 },
      { rgb: p.aurora3, yBase: height * 0.18, amp: 46, freq: 0.0039, speed: 0.22, h: height * 0.34, alpha: dark ? 0.12 : 0.07 }
    ];

    var step = Math.max(18, Math.floor(width / 46));
    for (var c = 0; c < curtains.length; c++) {
      var cur = curtains[c];
      ctx.beginPath();
      for (var x = -step; x <= width + step; x += step) {
        var wave = Math.sin(x * cur.freq + t * cur.speed + c * 1.4) * cur.amp
                 + Math.cos(x * cur.freq * 0.55 - t * cur.speed * 0.7) * cur.amp * 0.45;
        var py = cur.yBase + wave + (pointer.y - 0.5) * 32;
        if (x === -step) ctx.moveTo(x, py);
        else ctx.lineTo(x, py);
      }
      ctx.lineTo(width + step, cur.yBase + cur.h);
      ctx.lineTo(-step, cur.yBase + cur.h);
      ctx.closePath();

      var grad = ctx.createLinearGradient(0, cur.yBase - cur.amp, 0, cur.yBase + cur.h);
      grad.addColorStop(0, 'rgba(' + cur.rgb.join(',') + ',0)');
      grad.addColorStop(0.32, 'rgba(' + cur.rgb.join(',') + ',' + cur.alpha + ')');
      grad.addColorStop(0.7, 'rgba(' + cur.rgb.join(',') + ',' + (cur.alpha * 0.35) + ')');
      grad.addColorStop(1, 'rgba(' + cur.rgb.join(',') + ',0)');
      ctx.fillStyle = grad;
      ctx.fill();
    }

    ctx.restore();
  }

  function drawOrigamiBook(t, p) {
    var c = bookCenter();
    var floatY = Math.sin(t * 1.15) * 9;
    var cx = c.x + (pointer.x - 0.5) * 18;
    var cy = c.y + floatY + (pointer.y - 0.5) * 12;
    var scale = c.scale;

    var rotX = 0.54 + Math.sin(t * 0.55) * 0.06 + (pointer.y - 0.5) * 0.18;
    var rotY = -0.34 + Math.cos(t * 0.42) * 0.12 + (pointer.x - 0.65) * 0.34;
    var rotZ = -0.09 + Math.sin(t * 0.35) * 0.04;

    var dark = isDark();
    ctx.save();

    // Soft glowing aura behind the open book spine
    var aura = ctx.createRadialGradient(cx, cy, scale * 0.05, cx, cy, scale * 1.55);
    aura.addColorStop(0, p.spineGlow + (dark ? '0.26)' : '0.16)'));
    aura.addColorStop(0.45, p.pageFill + (dark ? '0.10)' : '0.07)'));
    aura.addColorStop(1, 'rgba(0,0,0,0)');
    ctx.fillStyle = aura;
    ctx.beginPath();
    ctx.arc(cx, cy, scale * 1.55, 0, Math.PI * 2);
    ctx.fill();

    // Draw fanned geometric pages (5 left + 5 right + 1 continuously turning page)
    var pageLayers = [];
    for (var i = 0; i < 5; i++) {
      var spreadL = 0.16 + i * 0.11 + Math.sin(t * 1.3 + i * 0.5) * 0.025;
      pageLayers.push({ side: -1, tilt: spreadL, weight: i === 0 ? 1 : 0.42 - i * 0.06 });
      var spreadR = 0.16 + i * 0.11 + Math.cos(t * 1.2 + i * 0.5) * 0.025;
      pageLayers.push({ side: 1, tilt: spreadR, weight: i === 0 ? 1 : 0.42 - i * 0.06 });
    }

    // Smoothly turning page oscillating from right to left across the spine
    var turnPhase = (t * 0.36) % 1;
    var turnAngle = Math.PI * (0.1 + 0.8 * (0.5 - 0.5 * Math.cos(turnPhase * Math.PI)));
    pageLayers.push({ turning: true, angle: turnAngle, weight: 0.92 });

    var segs = 9;
    var halfH = 0.68;

    for (var l = 0; l < pageLayers.length; l++) {
      var layer = pageLayers[l];
      var topPts = [];
      var botPts = [];
      var midPts = [];

      for (var s = 0; s <= segs; s++) {
        var u = s / segs; // 0 at spine, 1 at outer page edge
        var px, py, pz;
        if (layer.turning) {
          var a = layer.angle;
          var arch = Math.sin(u * Math.PI) * 0.18;
          px = Math.cos(a) * u * 1.02;
          pz = Math.sin(a) * u * 1.02 + arch;
          py = -Math.sin(u * Math.PI * 0.8) * 0.06;
        } else {
          var lift = Math.sin(u * Math.PI * 0.82) * (0.28 + layer.tilt * 0.42);
          px = layer.side * u * (1.06 - layer.tilt * 0.16);
          pz = lift + layer.tilt * 0.18;
          py = -layer.tilt * 0.08 * u;
        }
        topPts.push(project(px, py - halfH, pz, rotX, rotY, rotZ, cx, cy, scale));
        midPts.push(project(px, py, pz + 0.02, rotX, rotY, rotZ, cx, cy, scale));
        botPts.push(project(px, py + halfH, pz, rotX, rotY, rotZ, cx, cy, scale));
      }

      // Translucent luminous sheet fill
      ctx.beginPath();
      ctx.moveTo(topPts[0].x, topPts[0].y);
      for (var k = 1; k <= segs; k++) ctx.lineTo(topPts[k].x, topPts[k].y);
      for (var k2 = segs; k2 >= 0; k2--) ctx.lineTo(botPts[k2].x, botPts[k2].y);
      ctx.closePath();
      ctx.fillStyle = p.pageFill + (layer.turning ? (dark ? '0.11)' : '0.09)') : (dark ? (0.045 * layer.weight) + ')' : (0.04 * layer.weight) + ')'));
      ctx.fill();

      // Razor-fine outer page contour
      ctx.strokeStyle = layer.turning
        ? p.spineGlow + (dark ? '0.78)' : '0.68)')
        : p.pageStroke + (dark ? (0.58 * layer.weight) + ')' : (0.48 * layer.weight) + ')');
      ctx.lineWidth = layer.turning ? 1.35 : (layer.weight > 0.8 ? 1.2 : 0.75);
      ctx.stroke();

      // Delicate typographic "text lines" on the top visible pages
      if (layer.weight > 0.8 || layer.turning) {
        ctx.beginPath();
        for (var r = 1; r <= 3; r++) {
          var frac = r / 4;
          var idx1 = 2;
          var idx2 = segs - 1;
          var xA = topPts[idx1].x + (botPts[idx1].x - topPts[idx1].x) * frac;
          var yA = topPts[idx1].y + (botPts[idx1].y - topPts[idx1].y) * frac;
          var xB = topPts[idx2].x + (botPts[idx2].x - topPts[idx2].x) * frac;
          var yB = topPts[idx2].y + (botPts[idx2].y - topPts[idx2].y) * frac;
          ctx.moveTo(xA, yA);
          ctx.lineTo(xB, yB);
        }
        ctx.strokeStyle = p.pageStroke + (dark ? '0.18)' : '0.16)');
        ctx.lineWidth = 0.7;
        ctx.stroke();
      }
    }

    // Luminous center spine beam
    var spineTop = project(0, -halfH * 1.05, 0.04, rotX, rotY, rotZ, cx, cy, scale);
    var spineBot = project(0, halfH * 1.05, 0.04, rotX, rotY, rotZ, cx, cy, scale);
    ctx.beginPath();
    ctx.moveTo(spineTop.x, spineTop.y);
    ctx.lineTo(spineBot.x, spineBot.y);
    ctx.strokeStyle = p.spineGlow + (dark ? '0.92)' : '0.78)');
    ctx.lineWidth = 2;
    ctx.stroke();

    ctx.restore();
  }

  function drawRipples(dt, p) {
    var c = bookCenter();
    var dark = isDark();

    // Subtle resting concentric water rings directly under the floating book
    ctx.save();
    for (var base = 0; base < 3; base++) {
      var phase = ((elapsed * 0.24 + base / 3) % 1);
      var rx = 28 + phase * c.scale * 1.55;
      var ry = rx * 0.26;
      var a = (1 - phase) * (dark ? 0.24 : 0.18);
      ctx.beginPath();
      ctx.ellipse(c.x, c.waterY, rx, ry, 0, 0, Math.PI * 2);
      ctx.strokeStyle = p.ripple + a.toFixed(3) + ')';
      ctx.lineWidth = 0.9;
      ctx.stroke();
    }

    // Dynamic physics-triggered & click-triggered ripples
    for (var i = ripples.length - 1; i >= 0; i--) {
      var rp = ripples[i];
      rp.r += rp.speed * dt;
      var progress = rp.r / rp.maxR;
      if (progress >= 1) {
        ripples.splice(i, 1);
        continue;
      }
      var fade = (1 - progress) * (1 - progress) * rp.alpha;
      ctx.beginPath();
      ctx.ellipse(rp.x, rp.y, rp.r, rp.r * 0.28, 0, 0, Math.PI * 2);
      ctx.strokeStyle = (rp.accent ? p.rippleAccent : p.ripple) + fade.toFixed(3) + ')';
      ctx.lineWidth = rp.accent ? 1.35 : 0.95;
      ctx.stroke();

      // Secondary inner echo ring
      if (rp.r > 22) {
        ctx.beginPath();
        ctx.ellipse(rp.x, rp.y, rp.r * 0.68, rp.r * 0.68 * 0.28, 0, 0, Math.PI * 2);
        ctx.strokeStyle = p.ripple + (fade * 0.45).toFixed(3) + ')';
        ctx.lineWidth = 0.65;
        ctx.stroke();
      }
    }
    ctx.restore();
  }

  function drawDroplets(dt, p) {
    var c = bookCenter();
    var dark = isDark();
    ctx.save();
    for (var i = droplets.length - 1; i >= 0; i--) {
      var d = droplets[i];
      d.vy += 120 * dt; // gravity
      d.y += d.vy * dt;

      // Falling luminous streak
      ctx.beginPath();
      ctx.moveTo(d.x, d.y - 10);
      ctx.lineTo(d.x, d.y);
      ctx.strokeStyle = p.spineGlow + (dark ? '0.68)' : '0.52)');
      ctx.lineWidth = 1.2;
      ctx.stroke();

      // Collision callback: on(bounce) => ripple()
      if (d.y >= c.waterY) {
        spawnRipple(d.x, c.waterY, 0.85, Math.random() < 0.4);
        droplets.splice(i, 1);
      }
    }
    ctx.restore();
  }

  function drawStar(x, y, r, color) {
    ctx.save();
    ctx.translate(x, y);
    ctx.fillStyle = color;
    ctx.beginPath();
    for (var i = 0; i < 4; i++) {
      var a = (i * Math.PI) / 2;
      ctx.lineTo(Math.cos(a) * r * 2.3, Math.sin(a) * r * 2.3);
      ctx.lineTo(Math.cos(a + Math.PI / 4) * r * 0.45, Math.sin(a + Math.PI / 4) * r * 0.45);
    }
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }

  function drawParticles(dt, t, p) {
    var dark = isDark();
    var px = pointer.x * width;
    var py = pointer.y * height;

    ctx.save();
    ctx.globalCompositeOperation = p.blend;

    for (var i = 0; i < particles.length; i++) {
      var pt = particles[i];
      pt.life += dt;
      if (pt.life >= pt.maxLife || pt.y < -30 || pt.x < -40 || pt.x > width + 40) {
        particles[i] = makeParticle(true);
        continue;
      }

      // Smooth harmonic orbital curl field
      var curlX = Math.sin(pt.y * 0.008 + t * 0.9 + pt.phase) * 18;
      var curlY = Math.cos(pt.x * 0.006 - t * 0.7 + pt.phase) * 8;

      // Gentle pointer swirl
      if (pointer.active) {
        var dx = pt.x - px;
        var dy = pt.y - py;
        var distSq = dx * dx + dy * dy;
        if (distSq < 26000 && distSq > 4) {
          var dist = Math.sqrt(distSq);
          var force = (1 - dist / 162) * 70;
          pt.vx += (-dy / dist) * force * dt * 0.8 + (dx / dist) * force * dt * 0.35;
          pt.vy += (dx / dist) * force * dt * 0.8 - force * dt * 0.3;
        }
      }

      pt.vx *= Math.pow(0.96, dt * 60);
      pt.vy += (-16 - pt.vy) * dt * 0.45;
      pt.x += (pt.vx + curlX) * dt;
      pt.y += (pt.vy + curlY) * dt;

      pt.trail.push({ x: pt.x, y: pt.y });
      if (pt.trail.length > 7) pt.trail.shift();

      var lifeRatio = pt.life / pt.maxLife;
      var fade = Math.sin(lifeRatio * Math.PI);
      var rgb = pt.kind === 0 ? p.starA : pt.kind === 1 ? p.starB : p.starC;
      var alpha = fade * (dark ? 0.82 : 0.56);

      // Curved luminous trajectory tail
      if (pt.trail.length > 2) {
        ctx.beginPath();
        ctx.moveTo(pt.trail[0].x, pt.trail[0].y);
        for (var j = 1; j < pt.trail.length; j++) {
          ctx.lineTo(pt.trail[j].x, pt.trail[j].y);
        }
        ctx.strokeStyle = 'rgba(' + rgb.join(',') + ',' + (alpha * 0.42).toFixed(3) + ')';
        ctx.lineWidth = pt.size * 0.65;
        ctx.stroke();
      }

      var fillColor = 'rgba(' + rgb.join(',') + ',' + alpha.toFixed(3) + ')';
      if (pt.star) {
        drawStar(pt.x, pt.y, pt.size, fillColor);
      } else {
        ctx.fillStyle = fillColor;
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, pt.size, 0, Math.PI * 2);
        ctx.fill();
      }
    }

    ctx.restore();
  }

  var nextDropAt = 0.8;

  function renderFrame(dt) {
    elapsed += dt;
    pointer.x += (pointer.tx - pointer.x) * Math.min(1, dt * 4.5);
    pointer.y += (pointer.ty - pointer.y) * Math.min(1, dt * 4.5);

    if (elapsed >= nextDropAt) {
      spawnDroplet();
      nextDropAt = elapsed + 1.4 + Math.random() * 1.8;
    }

    var p = pal();
    ctx.clearRect(0, 0, width, height);
    drawAurora(elapsed, p);
    drawRipples(dt, p);
    drawDroplets(dt, p);
    drawOrigamiBook(elapsed, p);
    drawParticles(dt, elapsed, p);
  }

  function tick(now) {
    if (!running || !inView) {
      rafId = 0;
      return;
    }
    var dt = lastTime ? Math.min(0.05, (now - lastTime) / 1000) : 0.016;
    lastTime = now;
    renderFrame(dt);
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

  function syncMotionButton() {
    if (!motionBtn) return;
    var isEn = (root.lang || '').toLowerCase().indexOf('en') === 0;
    motionBtn.setAttribute('aria-pressed', String(!running));
    motionBtn.textContent = running
      ? (isEn ? 'Pause Motion' : '暂停光幕')
      : (isEn ? 'Play Motion' : '开启光幕');
  }

  if (motionBtn) {
    motionBtn.addEventListener('click', function () {
      running = !running;
      syncMotionButton();
      if (running) start();
      else stop();
    });
    syncMotionButton();
  }

  var heroSection = canvas.parentElement;
  if (heroSection) {
    heroSection.addEventListener('pointermove', function (e) {
      var rect = heroSection.getBoundingClientRect();
      pointer.tx = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
      pointer.ty = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height));
      pointer.active = true;
    }, { passive: true });

    heroSection.addEventListener('pointerleave', function () {
      pointer.active = false;
      pointer.tx = 0.65;
      pointer.ty = 0.45;
    }, { passive: true });

    heroSection.addEventListener('click', function (e) {
      if (e.target.closest('a, button')) return;
      var rect = heroSection.getBoundingClientRect();
      var x = e.clientX - rect.left;
      var y = e.clientY - rect.top;
      spawnRipple(x, y, 1.15, true);
      spawnBurst(x, y, 14);
      if (!running) renderFrame(0.016);
    });
  }

  // React to correct answers from the interactive TV quiz demo!
  window.addEventListener('sotv:ripple', function (e) {
    var c = bookCenter();
    var intensity = (e && e.detail && e.detail.intensity) || 1.25;
    spawnRipple(c.x, c.waterY, intensity, true);
    spawnBurst(c.x, c.y, 18);
  });

  if ('IntersectionObserver' in window) {
    var io = new IntersectionObserver(function (entries) {
      inView = !!(entries[0] && entries[0].isIntersecting);
      if (inView && running) start();
      else stop();
    }, { threshold: 0.02 });
    io.observe(canvas);
  }

  if ('MutationObserver' in window) {
    new MutationObserver(function () {
      if (!running) renderFrame(0.001);
    }).observe(root, { attributes: true, attributeFilter: ['data-theme'] });
  }

  window.addEventListener('resize', function () {
    resize();
    if (!running) renderFrame(0.001);
  });

  resize();
  // Pre-warm a few frames so the initial still frame looks lush even under reduced-motion
  for (var w = 0; w < 12; w++) renderFrame(0.04);
  if (running) start();
}());
