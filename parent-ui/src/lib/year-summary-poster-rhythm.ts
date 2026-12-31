import { roundedRect } from './study-poster';
import type { YearSummaryMonth } from './year-summary';
import { withAlpha, type YearPosterPalette } from './year-summary-poster-palette';
import { DISPLAY, clipLine, drawNumberUnit, font } from './year-summary-poster-text';

export interface PosterBox { x: number; y: number; w: number; h: number }

function peakOf(months: YearSummaryMonth[]) {
  return months.reduce((b, c) => (c.answered > b.answered ? c : b), months[0]);
}

/** 活跃 ≥4 个月：只画首个到最后一个活跃月之间的平滑面积曲线，并给峰值月打标签。 */
export function drawMonthlyCurve(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, months: YearSummaryMonth[], labels: string[], box: PosterBox,
) {
  const n = months.length;
  if (n === 0) return;
  const base = box.y + box.h - 46;
  const top = box.y + 64;
  const chartH = base - top;
  const maxV = Math.max(1, ...months.map(m => m.answered));
  const pad = 36;
  const step = n > 1 ? (box.w - pad * 2) / (n - 1) : 0;
  const pts = months.map((m, i) => ({
    x: n > 1 ? box.x + pad + step * i : box.x + box.w / 2,
    y: base - (m.answered > 0 ? Math.max(8, (m.answered / maxV) * chartH) : 0),
  }));
  const peak = peakOf(months);

  ctx.save();
  ctx.setLineDash([4, 8]);
  ctx.strokeStyle = pal.line;
  ctx.lineWidth = 1.5;
  [0, 0.5, 1].forEach(k => {
    const gy = top + chartH * k;
    ctx.beginPath();
    ctx.moveTo(box.x, gy);
    ctx.lineTo(box.x + box.w, gy);
    ctx.stroke();
  });
  ctx.restore();

  const trace = () => {
    ctx.moveTo(pts[0].x, pts[0].y);
    for (let i = 0; i < n - 1; i++) {
      const p0 = pts[Math.max(0, i - 1)];
      const p1 = pts[i];
      const p2 = pts[i + 1];
      const p3 = pts[Math.min(n - 1, i + 2)];
      const c1y = Math.min(base, Math.max(top - 10, p1.y + (p2.y - p0.y) / 6));
      const c2y = Math.min(base, Math.max(top - 10, p2.y - (p3.y - p1.y) / 6));
      ctx.bezierCurveTo(p1.x + (p2.x - p0.x) / 6, c1y, p2.x - (p3.x - p1.x) / 6, c2y, p2.x, p2.y);
    }
  };
  const area = ctx.createLinearGradient(0, top, 0, base);
  area.addColorStop(0, withAlpha(pal.accent, 0.5));
  area.addColorStop(1, withAlpha(pal.wash, 0.08));
  ctx.beginPath();
  ctx.moveTo(pts[0].x, base);
  ctx.lineTo(pts[0].x, pts[0].y);
  trace();
  ctx.lineTo(pts[n - 1].x, base);
  ctx.closePath();
  ctx.fillStyle = area;
  ctx.fill();
  ctx.beginPath();
  trace();
  ctx.strokeStyle = pal.deep;
  ctx.lineWidth = 5;
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  ctx.stroke();

  months.forEach((m, i) => {
    const p = pts[i];
    const isPeak = m.month === peak.month && peak.answered > 0;
    if (isPeak) {
      ctx.save();
      ctx.setLineDash([3, 6]);
      ctx.strokeStyle = withAlpha(pal.deep, 0.45);
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(p.x, p.y);
      ctx.lineTo(p.x, base);
      ctx.stroke();
      ctx.restore();
      ctx.fillStyle = withAlpha(pal.accent, 0.3);
      ctx.beginPath();
      ctx.arc(p.x, p.y, 22, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = pal.deep;
      ctx.beginPath();
      ctx.arc(p.x, p.y, 11, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = pal.paper;
      ctx.beginPath();
      ctx.arc(p.x, p.y, 4, 0, Math.PI * 2);
      ctx.fill();
      font(ctx, 800, 26, DISPLAY);
      const tag = String(m.answered);
      const tw = ctx.measureText(tag).width + 36;
      const tx = Math.min(box.x + box.w - tw, Math.max(box.x, p.x - tw / 2));
      const ty = p.y - 30 - 44;
      roundedRect(ctx, tx, ty, tw, 44, 22);
      ctx.fillStyle = pal.deep;
      ctx.fill();
      ctx.beginPath();
      ctx.moveTo(p.x - 8, ty + 43);
      ctx.lineTo(p.x + 8, ty + 43);
      ctx.lineTo(p.x, ty + 54);
      ctx.closePath();
      ctx.fill();
      ctx.fillStyle = pal.paper;
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(tag, tx + tw / 2, ty + 23);
    } else {
      ctx.beginPath();
      ctx.arc(p.x, p.y, 7, 0, Math.PI * 2);
      ctx.fillStyle = pal.paper;
      ctx.fill();
      ctx.strokeStyle = pal.deep;
      ctx.lineWidth = 3.5;
      ctx.stroke();
      if (n <= 8 && m.answered > 0) {
        font(ctx, 700, 19, DISPLAY);
        ctx.fillStyle = pal.muted;
        ctx.textAlign = 'center';
        ctx.textBaseline = 'bottom';
        ctx.fillText(String(m.answered), p.x, p.y - 14);
      }
    }
    font(ctx, isPeak ? 800 : 600, 22);
    ctx.fillStyle = isPeak ? pal.deep : pal.muted;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'top';
    ctx.fillText(labels[m.month - 1] || String(m.month), p.x, base + 16);
  });
}

function drawFlag(ctx: CanvasRenderingContext2D, cx: number, cy: number, color: string) {
  ctx.strokeStyle = color;
  ctx.fillStyle = color;
  ctx.lineWidth = 2.6;
  ctx.lineCap = 'round';
  ctx.beginPath();
  ctx.moveTo(cx - 5, cy + 9);
  ctx.lineTo(cx - 5, cy - 10);
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(cx - 4, cy - 10);
  ctx.lineTo(cx + 9, cy - 5);
  ctx.lineTo(cx - 4, cy);
  ctx.closePath();
  ctx.fill();
}

/**
 * 活跃 ≤3 个月：以「相遇日 → 每个活跃月」的纵向足迹呈现，只画真实有数据的月份，
 * 避免 12 根柱子里 10 根趴在零线上。
 */
export function drawJourney(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, months: YearSummaryMonth[], labels: string[], notes: string[],
  countSuffix: string, startDate: string, box: PosterBox,
) {
  const withStart = Boolean(startDate) && months.length <= 2;
  const rows = months.length + (withStart ? 1 : 0);
  if (rows === 0) return;
  const rowH = Math.min(92, box.h / rows);
  const oy = box.y + (box.h - rowH * rows) / 2;
  const nodeX = box.x + 18;
  const firstY = oy + rowH / 2;
  const lastY = oy + rowH * (rows - 1) + rowH / 2;
  if (rows > 1) {
    ctx.save();
    ctx.setLineDash([2, 9]);
    ctx.lineCap = 'round';
    ctx.strokeStyle = withAlpha(pal.deep, 0.5);
    ctx.lineWidth = 3;
    ctx.beginPath();
    ctx.moveTo(nodeX, firstY);
    ctx.lineTo(nodeX, lastY);
    ctx.stroke();
    ctx.restore();
  }
  let row = 0;
  if (withStart) {
    ctx.fillStyle = pal.wash;
    ctx.beginPath();
    ctx.arc(nodeX, firstY, 18, 0, Math.PI * 2);
    ctx.fill();
    drawFlag(ctx, nodeX + 1, firstY, pal.deep);
    font(ctx, 700, 28, DISPLAY);
    ctx.fillStyle = pal.ink;
    ctx.textAlign = 'left';
    ctx.textBaseline = 'middle';
    ctx.fillText(startDate, box.x + 56, firstY);
    row = 1;
  }
  const maxV = Math.max(1, ...months.map(m => m.answered));
  const peak = months.length ? peakOf(months) : null;
  const barX = box.x + 230;
  const barW = box.w - 230 - 200;
  months.forEach(m => {
    const cy = oy + rowH * row + rowH / 2;
    row++;
    const isPeak = peak !== null && m.month === peak.month && months.length > 1;
    ctx.fillStyle = pal.deep;
    ctx.beginPath();
    ctx.arc(nodeX, cy, 13, 0, Math.PI * 2);
    ctx.fill();
    ctx.fillStyle = pal.paper;
    ctx.beginPath();
    ctx.arc(nodeX, cy, 5, 0, Math.PI * 2);
    ctx.fill();

    font(ctx, 800, 36);
    ctx.fillStyle = isPeak ? pal.deep : pal.ink;
    ctx.textAlign = 'left';
    ctx.textBaseline = 'middle';
    ctx.fillText(clipLine(ctx, labels[m.month - 1] || String(m.month), 160), box.x + 56, cy);

    roundedRect(ctx, barX, cy - 20, barW, 16, 8);
    ctx.fillStyle = withAlpha(pal.wash, 0.9);
    ctx.fill();
    const fw = Math.max(24, (m.answered / maxV) * barW);
    const g = ctx.createLinearGradient(barX, 0, barX + fw, 0);
    g.addColorStop(0, pal.deep);
    g.addColorStop(1, pal.accent);
    roundedRect(ctx, barX, cy - 20, fw, 16, 8);
    ctx.fillStyle = g;
    ctx.fill();
    font(ctx, 500, 21);
    ctx.fillStyle = pal.muted;
    ctx.textBaseline = 'top';
    ctx.fillText(clipLine(ctx, notes[m.month - 1] || '', barW), barX, cy + 8);

    drawNumberUnit(ctx, `${m.answered}${countSuffix}`, box.x + box.w, cy + 14, 42, 22, pal.ink, pal.muted, 'right');
  });
}
