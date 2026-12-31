import { roundedRect } from './study-poster';
import type { YearSummaryPosterOptions } from './year-summary-poster';
import { drawHighlightIcon } from './year-summary-poster-emblem';
import { withAlpha, type YearPosterPalette } from './year-summary-poster-palette';
import { DISPLAY, clipLine, drawNumberUnit, fitSize, font, setTracking } from './year-summary-poster-text';

const W = 1080;
const L = 80;
const R = W - 80;

export function drawHeading(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, text: string, note: string, y: number) {
  roundedRect(ctx, L, y - 15, 8, 30, 4);
  ctx.fillStyle = pal.deep;
  ctx.fill();
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'right';
  font(ctx, 600, 22);
  ctx.fillStyle = pal.muted;
  const noteText = note ? clipLine(ctx, note, 380) : '';
  const noteW = noteText ? ctx.measureText(noteText).width + 24 : 0;
  if (noteText) ctx.fillText(noteText, R, y + 1);
  ctx.textAlign = 'left';
  font(ctx, 800, 30);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, text, R - L - 24 - noteW), L + 24, y);
}

/** 核心四项：累计答题做主视觉大数字，正确率用刻度环，连胜与攻克错题作副数据。 */
export function drawMetrics(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions) {
  const [answered, accuracy, streak, conquered] = opts.metrics;
  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  font(ctx, 600, 24);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, answered.label, 560), L, 836);
  let size = 156;
  while (size > 80) {
    font(ctx, 800, size, DISPLAY);
    if (ctx.measureText(answered.value).width + size * 0.2 <= 580) break;
    size -= 6;
  }
  drawNumberUnit(ctx, answered.value, L - 4, 990, size, 44, pal.deep, pal.ink);
  ctx.fillStyle = pal.line;
  ctx.fillRect(L, 1018, 560, 1.5);
  [streak, conquered].forEach((m, idx) => {
    const x = L + idx * 290;
    drawNumberUnit(ctx, m.value, x, 1096, 62, 26, pal.ink, pal.muted);
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    font(ctx, 500, 22);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, m.label, 260), x, 1110);
  });

  const cx = 852;
  const cy = 962;
  const r = 104;
  ctx.save();
  ctx.strokeStyle = pal.line;
  ctx.lineWidth = 2;
  for (let i = 0; i < 60; i++) {
    const a = (i / 60) * Math.PI * 2;
    const r0 = r + 20;
    const r1 = r + (i % 5 === 0 ? 30 : 25);
    ctx.beginPath();
    ctx.moveTo(cx + Math.cos(a) * r0, cy + Math.sin(a) * r0);
    ctx.lineTo(cx + Math.cos(a) * r1, cy + Math.sin(a) * r1);
    ctx.stroke();
  }
  ctx.restore();
  ctx.lineWidth = 20;
  ctx.lineCap = 'round';
  ctx.strokeStyle = withAlpha(pal.wash, 0.95);
  ctx.beginPath();
  ctx.arc(cx, cy, r, 0, Math.PI * 2);
  ctx.stroke();
  const pct = opts.data.totalAnswered > 0 ? opts.data.accuracy / 100 : 0;
  if (pct > 0) {
    const g = ctx.createLinearGradient(cx - r, cy + r, cx + r, cy - r);
    g.addColorStop(0, pal.accent);
    g.addColorStop(1, pal.deep);
    ctx.strokeStyle = g;
    ctx.beginPath();
    ctx.arc(cx, cy, r, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * pct);
    ctx.stroke();
  }
  ctx.lineCap = 'butt';
  drawNumberUnit(ctx, accuracy.value, cx, cy + 22, 64, 30, pal.ink, pal.muted, 'center');
  ctx.textAlign = 'center';
  ctx.textBaseline = 'top';
  font(ctx, 600, 22);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, accuracy.label, 300), cx, cy + r + 40);
}

export function drawSubjects(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions, y: number) {
  drawHeading(ctx, pal, opts.subjectsHeading, '', y);
  const top = y + 38;
  const list = opts.data.subjects.slice(0, 3);
  if (list.length === 0) {
    ctx.save();
    ctx.setLineDash([6, 8]);
    ctx.strokeStyle = pal.line;
    ctx.lineWidth = 2;
    roundedRect(ctx, L, top, R - L, 104, 20);
    ctx.stroke();
    ctx.restore();
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    font(ctx, 500, 24);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, opts.subjectsEmpty, R - L - 60), W / 2, top + 52);
    return;
  }
  const gap = 40;
  const colW = (R - L - gap * (list.length - 1)) / list.length;
  const maxS = Math.max(1, list[0].answered);
  list.forEach((s, idx) => {
    const x = L + idx * (colW + gap);
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    font(ctx, 800, 22, DISPLAY);
    setTracking(ctx, 2);
    ctx.fillStyle = idx === 0 ? pal.deep : pal.muted;
    ctx.fillText(`0${idx + 1}`, x, top);
    setTracking(ctx, 0);
    font(ctx, 800, 32);
    ctx.fillStyle = pal.ink;
    ctx.fillText(clipLine(ctx, s.subject, colW - 8), x, top + 28);
    font(ctx, 500, 22);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, `${s.answered}${opts.subjectCountSuffix} · ${s.accuracy}%`, colW - 8), x, top + 70);
    roundedRect(ctx, x, top + 104, colW, 8, 4);
    ctx.fillStyle = withAlpha(pal.wash, 0.95);
    ctx.fill();
    roundedRect(ctx, x, top + 104, Math.max(16, (s.answered / maxS) * colW), 8, 4);
    ctx.fillStyle = idx === 0 ? pal.deep : pal.accent;
    ctx.fill();
  });
}

export function drawHighlights(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions, y: number) {
  const list = opts.highlights.slice(0, 3);
  roundedRect(ctx, L - 20, y, R - L + 40, 112, 28);
  ctx.fillStyle = withAlpha(pal.wash, 0.6);
  ctx.fill();
  const colW = (R - L + 40) / Math.max(1, list.length);
  list.forEach((item, idx) => {
    const x = L - 20 + idx * colW;
    if (idx > 0) {
      ctx.fillStyle = withAlpha(pal.deep, 0.14);
      ctx.fillRect(x, y + 24, 1.5, 64);
    }
    ctx.fillStyle = pal.paper;
    ctx.beginPath();
    ctx.arc(x + 52, y + 56, 30, 0, Math.PI * 2);
    ctx.fill();
    drawHighlightIcon(ctx, item.icon, x + 52, y + 57, 13, pal.deep);
    const tx = x + 96;
    const tw = colW - 108;
    ctx.textAlign = 'left';
    ctx.textBaseline = 'top';
    font(ctx, 500, 19);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, item.label, tw), tx, y + 16);
    fitSize(ctx, item.value, 800, 30, tw, undefined, 22);
    ctx.fillStyle = pal.ink;
    ctx.fillText(clipLine(ctx, item.value, tw), tx, y + 41);
    font(ctx, 500, 18);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, item.note, tw), tx, y + 80);
  });
}
