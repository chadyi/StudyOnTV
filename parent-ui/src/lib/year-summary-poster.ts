import { exportFile } from './file-export';
import { activeMonthSpan, type YearSummaryData } from './year-summary';
import { withAlpha, yearPosterPalette, type YearPosterPalette } from './year-summary-poster-palette';
import { drawMonthBars, drawMonthPulse, drawSubjectBars, drawTriptych, rrect } from './year-summary-poster-rhythm';
import { DISPLAY, MONO, clipLine, drawNumberUnit, fitSize, font, setTracking } from './year-summary-poster-text';

export interface PosterCell { label: string; value: string; note: string }

export interface YearSummaryPosterOptions {
  data: YearSummaryData;
  reportTag: string;
  childName: string;
  sinceLine: string;
  titleEyebrow: string;
  titleName: string;
  titleDesc: string;
  /** 学习档案四格：累计答题、正确率、最长连胜、攻克错题 */
  cells: PosterCell[];
  monthlyHeading: string;
  journeyHeading: string;
  /** 12 项，按月份下标取用 */
  monthLabels: string[];
  countSuffix: string;
  subjectsHeading: string;
  highlights: PosterCell[];
  footerLine: string;
}

const W = 1080;
const H = 1920;
const SX = 44;
const SW = W - SX * 2;
const L = SX + 56;
const R = W - SX - 56;
const CW = R - L;

function drawHeader(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions) {
  ctx.textBaseline = 'alphabetic';
  ctx.textAlign = 'right';
  font(ctx, 600, 22, MONO);
  setTracking(ctx, 2);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, opts.reportTag, 420), W - SX - 4, 84);
  setTracking(ctx, 0);
  ctx.textAlign = 'left';
  fitSize(ctx, opts.childName, 800, 76, SW - 40, undefined, 48);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, opts.childName, SW - 40), SX + 4, 164);
  font(ctx, 500, 28);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, opts.sinceLine, SW - 40), SX + 6, 216);
}

/** 主纸页：外层灰米纸面上一张柔白档案页，只靠明度差与一层极淡投影分出层次。 */
function drawSheet(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions, top: number, bottom: number) {
  ctx.save();
  ctx.shadowColor = withAlpha(pal.ink, 0.08);
  ctx.shadowBlur = 36;
  ctx.shadowOffsetY = 8;
  rrect(ctx, SX, top, SW, bottom - top, 18, pal.sheet);
  ctx.restore();
  ctx.save();
  ctx.beginPath();
  ctx.rect(SX, top, SW, 80);
  ctx.clip();
  rrect(ctx, SX, top, SW, 120, 18, pal.wash);
  ctx.restore();
  ctx.fillStyle = pal.line;
  ctx.fillRect(SX, top + 80, SW, 1.5);
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'left';
  font(ctx, 700, 30, MONO);
  setTracking(ctx, 6);
  ctx.fillStyle = pal.amberInk;
  ctx.fillText(String(opts.data.year), L, top + 42);
  ctx.textAlign = 'right';
  font(ctx, 700, 26);
  setTracking(ctx, 4);
  ctx.fillText(clipLine(ctx, opts.titleEyebrow, 420), R, top + 42);
  setTracking(ctx, 0);
}

function drawTitle(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions, y: number): number {
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  fitSize(ctx, opts.titleName, 800, 62, CW - 80, undefined, 36);
  const tw = Math.min(CW - 40, ctx.measureText(opts.titleName).width);
  // 荧光笔只托住称号下半截，像随手划过的一道重点
  const hx = W / 2 - tw / 2 - 24;
  const hl = ctx.createLinearGradient(hx, 0, hx + tw + 48, 0);
  hl.addColorStop(0, withAlpha(pal.highlight, 0));
  hl.addColorStop(0.08, pal.highlight);
  hl.addColorStop(0.9, pal.highlight);
  hl.addColorStop(1, withAlpha(pal.highlight, 0));
  ctx.fillStyle = hl;
  ctx.fillRect(hx, y - 22, tw + 48, 28);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, opts.titleName, CW - 40), W / 2, y);
  ctx.fillStyle = pal.line;
  ctx.fillRect(W / 2 - 36, y + 38, 72, 2);
  font(ctx, 400, 28);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, opts.titleDesc, CW - 40), W / 2, y + 90);
  return y + 90;
}

function drawCells(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, cells: PosterCell[], y: number): number {
  const gap = 24;
  const cw = (CW - gap) / 2;
  const ch = 184;
  const colors = [pal.amber, pal.moss, pal.terra, pal.slate];
  cells.slice(0, 4).forEach((cell, i) => {
    const x = L + (i % 2) * (cw + gap);
    const top = y + Math.floor(i / 2) * (ch + gap);
    rrect(ctx, x, top, cw, ch, 12, withAlpha(colors[i], 0.08));
    ctx.save();
    ctx.beginPath();
    ctx.rect(x, top, cw, 4);
    ctx.clip();
    rrect(ctx, x, top, cw, 24, 12, colors[i]);
    ctx.restore();
    ctx.textAlign = 'left';
    ctx.textBaseline = 'alphabetic';
    font(ctx, 600, 19, MONO);
    setTracking(ctx, 1);
    ctx.fillStyle = pal.muted;
    ctx.fillText(`NO.0${i + 1}`, x + 26, top + 48);
    const nw = ctx.measureText(`NO.0${i + 1}`).width;
    setTracking(ctx, 0);
    font(ctx, 600, 24);
    ctx.fillStyle = pal.ink;
    ctx.fillText(clipLine(ctx, cell.label, cw - nw - 66), x + 40 + nw, top + 48);
    drawNumberUnit(ctx, cell.value, x + 24, top + 122, 68, 28, pal.ink, withAlpha(pal.ink, 0.62), cw - 48);
    ctx.fillStyle = pal.line;
    ctx.fillRect(x + 26, top + 140, cw - 52, 1.5);
    font(ctx, 500, 22, DISPLAY);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, cell.note, cw - 52), x + 26, top + 170);
  });
  return y + ch * 2 + gap;
}

function drawHeading(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, text: string, y: number) {
  ctx.textBaseline = 'alphabetic';
  ctx.textAlign = 'left';
  font(ctx, 700, 30);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, text, CW), L, y);
}

/** 在 Canvas 上绘制 1080×1920 年度学习档案长图（纯离线，零外部图片与字体依赖）。 */
export function drawYearSummaryPoster(canvas: HTMLCanvasElement, opts: YearSummaryPosterOptions): void {
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  const pal = yearPosterPalette();
  const span = activeMonthSpan(opts.data);
  const sheetTop = 262;
  const sheetBottom = 1792;
  ctx.fillStyle = pal.bg;
  ctx.fillRect(0, 0, W, H);
  drawHeader(ctx, pal, opts);
  drawSheet(ctx, pal, opts, sheetTop, sheetBottom);

  let y = drawTitle(ctx, pal, opts, sheetTop + 170) + 48;
  y = drawCells(ctx, pal, opts.cells, y);
  // 活跃月少时版面更空适当放宽间距；3 个活跃月 + 3 学科时收紧节距，防止学科条溢出纸页底边
  const gap = span.journey ? (span.active.length >= 3 ? 62 : 84) : 62;

  if (span.active.length > 0) {
    y += gap;
    drawHeading(ctx, pal, span.journey ? opts.journeyHeading : opts.monthlyHeading, y);
    if (span.journey) y = drawMonthBars(ctx, pal, span.active, opts.monthLabels, opts.countSuffix, L, y + 28, CW);
    else {
      drawMonthPulse(ctx, pal, span.range, opts.countSuffix, L, y + 10, CW, 240);
      y += 250;
    }
  }
  y = drawTriptych(ctx, pal, opts.highlights, L, y + gap - 22, CW);

  const subjects = opts.data.subjects.slice(0, 3);
  if (subjects.length > 0) {
    y += gap;
    drawHeading(ctx, pal, opts.subjectsHeading, y);
    drawSubjectBars(ctx, pal, subjects, opts.countSuffix, L, y + 26, CW);
  }

  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  font(ctx, 500, 22, DISPLAY);
  ctx.fillStyle = pal.muted;
  ctx.fillText(clipLine(ctx, opts.footerLine, SW), W / 2, 1862);
}

export async function exportYearSummaryPosterPng(canvas: HTMLCanvasElement, childName: string, year: number) {
  const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/png'));
  if (!blob) throw new Error('year-poster-blob-failed');
  const safeName = childName.replace(/[^\p{L}\p{N}_-]+/gu, '').slice(0, 16) || 'child';
  return exportFile({
    filename: `StudyOnTV-${safeName}-${year}.png`,
    mimeType: 'image/png',
    blob,
    share: true,
  });
}
