import type { YearSummaryMonth, YearSummarySubject } from './year-summary';
import { withAlpha, type YearPosterPalette } from './year-summary-poster-palette';
import { DISPLAY, clipLine, fitSize, font } from './year-summary-poster-text';

export function rrect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number, color: string) {
  if (w <= 0 || h <= 0) return;
  const rr = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + rr, y);
  ctx.arcTo(x + w, y, x + w, y + h, rr);
  ctx.arcTo(x + w, y + h, x, y + h, rr);
  ctx.arcTo(x, y + h, x, y, rr);
  ctx.arcTo(x, y, x + w, y, rr);
  ctx.closePath();
  ctx.fillStyle = color;
  ctx.fill();
}

function peakMonth(months: YearSummaryMonth[]) {
  return months.reduce((b, c) => (c.answered > b.answered ? c : b), months[0]);
}

function monthAccuracy(m: YearSummaryMonth) {
  return m.answered > 0 ? Math.round((Math.min(m.correct, m.answered) * 100) / m.answered) : 0;
}

/** 活跃 ≥4 个月：细圆角竖条的月度脉搏，只点亮峰值月，不画网格和坐标轴。 */
export function drawMonthPulse(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, months: YearSummaryMonth[], countSuffix: string,
  x: number, y: number, w: number, h: number,
) {
  const n = months.length;
  if (n === 0) return;
  const step = w / n;
  const barW = Math.min(22, step * 0.3);
  const base = y + h - 40;
  const top = y + 44;
  const maxV = Math.max(1, ...months.map(m => m.answered));
  const peak = peakMonth(months);
  ctx.fillStyle = pal.line;
  ctx.fillRect(x, base, w, 2);
  months.forEach((m, i) => {
    const cx = x + step * i + step / 2;
    const isPeak = m.month === peak.month && peak.answered > 0;
    const bh = m.answered > 0 ? Math.max(10, (m.answered / maxV) * (base - top)) : 4;
    rrect(ctx, cx - barW / 2, base - bh, barW, bh, 6, isPeak ? pal.amber : m.answered > 0 ? withAlpha(pal.moss, 0.75) : pal.track);
    if (isPeak) {
      font(ctx, 700, 26, DISPLAY);
      ctx.fillStyle = pal.amberInk;
      ctx.textAlign = cx > x + w - 60 ? 'right' : 'center';
      ctx.textBaseline = 'alphabetic';
      ctx.fillText(`${m.answered}${countSuffix}`, ctx.textAlign === 'right' ? cx + barW / 2 : cx, base - bh - 14);
    }
    font(ctx, isPeak ? 700 : 500, 24, DISPLAY);
    ctx.fillStyle = isPeak ? pal.ink : pal.muted;
    ctx.textAlign = 'center';
    ctx.fillText(String(m.month), cx, base + 34);
  });
}

/** 名称在条内左侧、数据在条内右侧的全宽横条，月份行与学科行共用。 */
function drawLabeledBar(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, x: number, y: number, w: number, h: number,
  ratio: number, fill: string, label: string, value: string, labelSize: number,
) {
  rrect(ctx, x, y, w, h, h * 0.24, pal.track);
  rrect(ctx, x, y, Math.max(h * 1.6, ratio * w), h, h * 0.24, fill);
  const mid = y + h / 2;
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'right';
  font(ctx, 600, labelSize - 2, DISPLAY);
  ctx.fillStyle = withAlpha(pal.ink, 0.72);
  const vw = ctx.measureText(value).width;
  ctx.fillText(value, x + w - 22, mid + 1);
  ctx.textAlign = 'left';
  font(ctx, 600, labelSize);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, label, w - vw - 72), x + 22, mid + 1);
}

/** 活跃 ≤3 个月：只列真实活跃的月份，避免一两个月的新家庭面对一排空柱子。 */
export function drawMonthBars(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, months: YearSummaryMonth[], labels: string[],
  countSuffix: string, x: number, y: number, w: number,
): number {
  const maxV = Math.max(1, ...months.map(m => m.answered));
  const peak = peakMonth(months);
  months.forEach((m, i) => {
    const isPeak = m.month === peak.month;
    drawLabeledBar(ctx, pal, x, y + i * 92, w, 66, m.answered / maxV, isPeak ? withAlpha(pal.amber, 0.82) : withAlpha(pal.amber, 0.34),
      labels[m.month - 1] || String(m.month), `${m.answered}${countSuffix} · ${monthAccuracy(m)}%`, 28);
  });
  return y + months.length * 92 - 26;
}

export function drawSubjectBars(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, subjects: YearSummarySubject[], countSuffix: string,
  x: number, y: number, w: number,
): number {
  const maxV = Math.max(1, subjects[0]?.answered || 1);
  const alphas = [0.62, 0.4, 0.26];
  subjects.forEach((s, i) => {
    drawLabeledBar(ctx, pal, x, y + i * 60, w, 46, s.answered / maxV, withAlpha(pal.moss, alphas[i] ?? 0.26),
      s.subject, `${s.answered}${countSuffix} · ${s.accuracy}%`, 26);
  });
  return y + subjects.length * 60 - 14;
}

/** 三联细线分栏：最高产日、最常时段、兑换时长各占一栏，零图标。 */
export function drawTriptych(
  ctx: CanvasRenderingContext2D, pal: YearPosterPalette, items: { label: string; value: string; note: string }[],
  x: number, y: number, w: number,
): number {
  const list = items.slice(0, 3);
  if (list.length === 0) return y;
  const h = 150;
  rrect(ctx, x, y, w, h, 14, pal.wash);
  const colW = w / list.length;
  list.forEach((item, i) => {
    const cx = x + colW * i + colW / 2;
    if (i > 0) {
      ctx.fillStyle = pal.line;
      ctx.fillRect(x + colW * i, y + 30, 1.5, h - 60);
    }
    ctx.textAlign = 'center';
    ctx.textBaseline = 'alphabetic';
    font(ctx, 500, 22);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, item.label, colW - 28), cx, y + 46);
    fitSize(ctx, item.value, 700, 32, colW - 28, undefined, 20);
    ctx.fillStyle = pal.ink;
    ctx.fillText(clipLine(ctx, item.value, colW - 28), cx, y + 94);
    font(ctx, 500, 21, DISPLAY);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, item.note, colW - 28), cx, y + 128);
  });
  return y + h;
}
