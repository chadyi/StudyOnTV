import { roundedRect, traceShape } from './study-poster';
import type { YearSummaryTitleId } from './year-summary';
import { withAlpha, type YearPosterPalette } from './year-summary-poster-palette';
import { DISPLAY, clipLine, font, setTracking } from './year-summary-poster-text';
import { emblemPath } from './year-summary-poster-emblem';

/** 确定性伪随机：同一份数据每次导出纹理完全一致。 */
function seeded(seed: number) {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** 象牙纸底 + 顶部称号色晕染 + 细微纸纹，替代原来的深色后台底。 */
export function paintPaper(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, w: number, h: number, seed: number) {
  ctx.fillStyle = pal.paper;
  ctx.fillRect(0, 0, w, h);
  const glow = ctx.createRadialGradient(w * 0.78, 240, 40, w * 0.78, 240, 760);
  glow.addColorStop(0, withAlpha(pal.wash, 0.95));
  glow.addColorStop(0.55, withAlpha(pal.wash, 0.35));
  glow.addColorStop(1, withAlpha(pal.wash, 0));
  ctx.fillStyle = glow;
  ctx.fillRect(0, 0, w, h * 0.6);
  const low = ctx.createLinearGradient(0, h * 0.55, 0, h);
  low.addColorStop(0, withAlpha(pal.paperDeep, 0));
  low.addColorStop(1, withAlpha(pal.paperDeep, 0.7));
  ctx.fillStyle = low;
  ctx.fillRect(0, h * 0.55, w, h * 0.45);
  const rnd = seeded(seed);
  for (let i = 0; i < 2600; i++) {
    ctx.fillStyle = withAlpha(pal.ink, 0.015 + rnd() * 0.035);
    const s = 1 + rnd() * 1.6;
    ctx.fillRect(rnd() * w, rnd() * h, s, s);
  }
}

/** 勋章背后的放射光芒与点状同心环，营造颁奖仪式感。 */
export function drawSunburst(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, cx: number, cy: number, r: number) {
  ctx.save();
  const fade = ctx.createRadialGradient(cx, cy, r * 0.2, cx, cy, r);
  fade.addColorStop(0, withAlpha(pal.accent, 0.22));
  fade.addColorStop(1, withAlpha(pal.accent, 0));
  ctx.fillStyle = fade;
  const n = 28;
  for (let i = 0; i < n; i++) {
    const a0 = (i / n) * Math.PI * 2;
    const a1 = a0 + (Math.PI / n) * 0.9;
    ctx.beginPath();
    ctx.moveTo(cx, cy);
    ctx.arc(cx, cy, r, a0, a1);
    ctx.closePath();
    ctx.fill();
  }
  ctx.setLineDash([2, 10]);
  ctx.lineCap = 'round';
  ctx.lineWidth = 3;
  ctx.strokeStyle = withAlpha(pal.deep, 0.3);
  ctx.beginPath();
  ctx.arc(cx, cy, r * 0.46, 0, Math.PI * 2);
  ctx.stroke();
  ctx.restore();
}

function drawRibbonTail(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, angle: number, r: number) {
  ctx.save();
  ctx.rotate(angle);
  const w = r * 0.44;
  const len = r * 1.6;
  ctx.beginPath();
  ctx.moveTo(-w / 2, 0);
  ctx.lineTo(w / 2, 0);
  ctx.lineTo(w / 2, len);
  ctx.lineTo(0, len - w * 0.42);
  ctx.lineTo(-w / 2, len);
  ctx.closePath();
  const g = ctx.createLinearGradient(-w / 2, 0, w / 2, 0);
  g.addColorStop(0, pal.deep);
  g.addColorStop(0.5, withAlpha(pal.deep, 0.86));
  g.addColorStop(1, pal.deep);
  ctx.fillStyle = g;
  ctx.fill();
  ctx.fillStyle = withAlpha(pal.paper, 0.85);
  ctx.fillRect(-w * 0.08, 0, w * 0.16, len - w * 0.5);
  ctx.restore();
}

/** 称号专属勋章：丝带 + 扇贝外环 + 象牙内圈 + 主题徽记，底部横幅写打卡与通关。 */
export function drawAwardMedal(
  ctx: CanvasRenderingContext2D, id: YearSummaryTitleId, pal: YearPosterPalette, cx: number, cy: number, r: number, banner: string,
) {
  ctx.save();
  ctx.translate(cx, cy);
  drawRibbonTail(ctx, pal, 0.36, r);
  drawRibbonTail(ctx, pal, -0.36, r);
  ctx.restore();

  const ring = ctx.createLinearGradient(cx - r, cy - r, cx + r, cy + r);
  ring.addColorStop(0, pal.accent);
  ring.addColorStop(0.55, pal.deep);
  ring.addColorStop(1, pal.deep);
  ctx.save();
  ctx.shadowColor = withAlpha(pal.deep, 0.35);
  ctx.shadowBlur = r * 0.35;
  ctx.shadowOffsetY = r * 0.12;
  traceShape(ctx, 'rosette', cx, cy, r);
  ctx.fillStyle = ring;
  ctx.fill();
  ctx.restore();

  ctx.beginPath();
  ctx.arc(cx, cy, r * 0.8, 0, Math.PI * 2);
  ctx.fillStyle = pal.paper;
  ctx.fill();
  const core = ctx.createRadialGradient(cx - r * 0.2, cy - r * 0.25, r * 0.05, cx, cy, r * 0.72);
  core.addColorStop(0, pal.accent);
  core.addColorStop(1, pal.deep);
  ctx.beginPath();
  ctx.arc(cx, cy, r * 0.71, 0, Math.PI * 2);
  ctx.fillStyle = core;
  ctx.fill();
  ctx.save();
  ctx.setLineDash([r * 0.04, r * 0.05]);
  ctx.strokeStyle = withAlpha(pal.paper, 0.55);
  ctx.lineWidth = Math.max(1.5, r * 0.018);
  ctx.beginPath();
  ctx.arc(cx, cy, r * 0.62, 0, Math.PI * 2);
  ctx.stroke();
  ctx.restore();

  ctx.save();
  ctx.translate(cx, cy - r * 0.04);
  ctx.scale(r * 0.36, r * 0.36);
  emblemPath(ctx, id, pal.paper, pal.wash);
  ctx.restore();

  ctx.save();
  ctx.beginPath();
  ctx.arc(cx, cy, r * 0.71, Math.PI * 1.05, Math.PI * 1.55);
  ctx.strokeStyle = withAlpha(pal.paper, 0.35);
  ctx.lineWidth = r * 0.03;
  ctx.lineCap = 'round';
  ctx.stroke();
  ctx.restore();

  if (!banner) return;
  font(ctx, 700, 22);
  const text = clipLine(ctx, banner, 330);
  const bw = ctx.measureText(text).width + 56;
  const by = cy + r * 0.86;
  const bh = 50;
  const fold = 26;
  ctx.fillStyle = withAlpha(pal.deep, 0.75);
  [-1, 1].forEach(dir => {
    const ex = cx + (dir * bw) / 2;
    ctx.beginPath();
    ctx.moveTo(ex - dir * 6, by + 10);
    ctx.lineTo(ex + dir * fold, by + 10);
    ctx.lineTo(ex + dir * (fold - 12), by + 10 + bh / 2);
    ctx.lineTo(ex + dir * fold, by + 10 + bh);
    ctx.lineTo(ex - dir * 6, by + 10 + bh);
    ctx.closePath();
    ctx.fill();
  });
  roundedRect(ctx, cx - bw / 2, by, bw, bh, 6);
  ctx.fillStyle = pal.deep;
  ctx.fill();
  ctx.strokeStyle = withAlpha(pal.paper, 0.45);
  ctx.lineWidth = 1.5;
  roundedRect(ctx, cx - bw / 2 + 6, by + 6, bw - 12, bh - 12, 4);
  ctx.stroke();
  ctx.fillStyle = pal.paper;
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(text, cx, by + bh / 2 + 1);
}

/** 朱红印章：年份 + 勋章数字，轻微旋转并带斑驳留白，像盖在纪念册上。 */
export function drawSeal(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, cx: number, cy: number, size: number, top: string, main: string, seed: number) {
  ctx.save();
  ctx.translate(cx, cy);
  ctx.rotate(-0.16);
  ctx.globalAlpha = 0.9;
  ctx.strokeStyle = pal.seal;
  ctx.fillStyle = pal.seal;
  ctx.lineWidth = 5;
  roundedRect(ctx, -size / 2, -size / 2, size, size, 14);
  ctx.stroke();
  ctx.lineWidth = 2;
  roundedRect(ctx, -size / 2 + 9, -size / 2 + 9, size - 18, size - 18, 8);
  ctx.stroke();
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  font(ctx, 700, size * 0.17, DISPLAY);
  setTracking(ctx, size * 0.03);
  ctx.fillText(top, 0, -size * 0.2);
  setTracking(ctx, 0);
  let s = size * 0.36;
  font(ctx, 800, s, DISPLAY);
  while (s > 18 && ctx.measureText(main).width > size - 30) {
    s -= 2;
    font(ctx, 800, s, DISPLAY);
  }
  ctx.fillText(main, 0, size * 0.14);
  const rnd = seeded(seed + 7);
  ctx.globalAlpha = 1;
  ctx.fillStyle = pal.paper;
  for (let i = 0; i < 90; i++) {
    ctx.globalAlpha = 0.25 + rnd() * 0.5;
    const d = 1 + rnd() * 2.6;
    ctx.fillRect(-size / 2 + rnd() * size, -size / 2 + rnd() * size, d, d);
  }
  ctx.restore();
}
