import { exportFile } from './file-export';
import { roundedRect } from './study-poster';
import { activeMonthSpan, yearSummaryMedal, type YearSummaryData } from './year-summary';
import { drawAwardMedal, drawSeal, drawSunburst, paintPaper } from './year-summary-poster-art';
import type { HighlightIcon } from './year-summary-poster-emblem';
import { drawHeading, drawHighlights, drawMetrics, drawSubjects } from './year-summary-poster-sections';
import { withAlpha, yearPosterPalette, type YearPosterPalette } from './year-summary-poster-palette';
import { drawJourney, drawMonthlyCurve } from './year-summary-poster-rhythm';
import { DISPLAY, clipLine, drawWrapped, fitSize, font, setTracking } from './year-summary-poster-text';

export interface YearSummaryPosterOptions {
  data: YearSummaryData;
  brandName: string;
  reportTag: string;
  childName: string;
  subtitleLine: string;
  titleEyebrow: string;
  titleName: string;
  titleDesc: string;
  activeDaysBadge: string;
  metrics: [
    { label: string; value: string },
    { label: string; value: string },
    { label: string; value: string },
    { label: string; value: string },
  ];
  monthlyHeading: string;
  monthlyPeakNote: string;
  /** 12 项，按月份下标取用 */
  monthLabels: string[];
  journeyHeading: string;
  /** 12 项「打卡 x 天 · 正确率 y%」，按月份下标取用 */
  monthRowNotes: string[];
  subjectsHeading: string;
  subjectsEmpty: string;
  subjectCountSuffix: string;
  highlights: { label: string; value: string; note: string; icon: HighlightIcon }[];
  footerSite: string;
}

const W = 1080;
const H = 1920;
const L = 80;
const R = W - 80;

function drawMasthead(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions) {
  ctx.textAlign = 'left';
  ctx.textBaseline = 'middle';
  font(ctx, 700, 30);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, opts.brandName, 440), L, 82);

  font(ctx, 700, 23);
  setTracking(ctx, 2);
  const tag = clipLine(ctx, opts.reportTag, 380);
  const tw = ctx.measureText(tag).width;
  roundedRect(ctx, R - tw - 40, 60, tw + 40, 44, 22);
  ctx.strokeStyle = withAlpha(pal.deep, 0.55);
  ctx.lineWidth = 2;
  ctx.stroke();
  ctx.fillStyle = pal.deep;
  ctx.textAlign = 'center';
  ctx.fillText(tag, R - (tw + 40) / 2 + 1, 83);
  setTracking(ctx, 0);

  // 年份大字做一道错位描边，模仿套色印刷的纪念画报感
  const year = String(opts.data.year);
  ctx.textAlign = 'left';
  ctx.textBaseline = 'alphabetic';
  font(ctx, 800, 200, DISPLAY);
  setTracking(ctx, -8);
  ctx.strokeStyle = pal.accent;
  ctx.lineWidth = 3;
  ctx.strokeText(year, L - 4 + 7, 318 + 7);
  ctx.fillStyle = pal.deep;
  ctx.fillText(year, L - 4, 318);
  setTracking(ctx, 0);

  ctx.textBaseline = 'top';
  fitSize(ctx, opts.childName, 800, 72, 520, undefined, 52);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, opts.childName, 520), L, 350);
  font(ctx, 500, 28);
  ctx.fillStyle = pal.muted;
  drawWrapped(ctx, opts.subtitleLine, L, 446, 520, 40, 2);
}

function drawTitleBand(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions, mark: string) {
  ctx.fillStyle = pal.deep;
  ctx.fillRect(L, 546, R - L, 3);
  ctx.fillStyle = pal.line;
  ctx.fillRect(L, 555, R - L, 1.5);
  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  font(ctx, 700, 24);
  setTracking(ctx, 6);
  ctx.fillStyle = pal.deep;
  ctx.fillText(clipLine(ctx, opts.titleEyebrow, 600), L, 590);
  setTracking(ctx, 0);
  fitSize(ctx, opts.titleName, 800, 84, 660, undefined, 48);
  ctx.fillStyle = pal.ink;
  ctx.fillText(clipLine(ctx, opts.titleName, 660), L - 2, 628);
  font(ctx, 400, 28);
  ctx.fillStyle = pal.muted;
  drawWrapped(ctx, opts.titleDesc, L, 734, 660, 40, 2);
  drawSeal(ctx, pal, 902, 676, 132, String(opts.data.year), mark, opts.data.year);
}

function drawFooter(ctx: CanvasRenderingContext2D, pal: YearPosterPalette, opts: YearSummaryPosterOptions) {
  const top = 1840;
  ctx.beginPath();
  ctx.moveTo(0, top);
  for (let x = 0; x <= W; x += 20) ctx.lineTo(x, top + Math.sin((x / W) * Math.PI * 3) * 7);
  ctx.lineTo(W, H);
  ctx.lineTo(0, H);
  ctx.closePath();
  ctx.fillStyle = pal.deep;
  ctx.fill();
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'right';
  font(ctx, 700, 22);
  ctx.fillStyle = withAlpha(pal.paper, 0.9);
  const tag = clipLine(ctx, opts.reportTag, 300);
  ctx.fillText(tag, R, 1884);
  ctx.textAlign = 'left';
  font(ctx, 500, 22);
  ctx.fillStyle = withAlpha(pal.paper, 0.85);
  ctx.fillText(opts.footerSite, L, 1884);
}

/** 在 Canvas 上绘制 1080×1920 年度学习纪念长图（纯离线，零外部图片与字体依赖）。 */
export function drawYearSummaryPoster(canvas: HTMLCanvasElement, opts: YearSummaryPosterOptions): void {
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  const pal = yearPosterPalette(opts.data.titleId);
  const medal = yearSummaryMedal(opts.data);
  paintPaper(ctx, pal, W, H, opts.data.year * 31 + opts.data.totalAnswered);
  drawSunburst(ctx, pal, 826, 266, 330);
  drawMasthead(ctx, pal, opts);
  drawAwardMedal(ctx, opts.data.titleId, pal, 826, 266, 112, opts.activeDaysBadge);
  // 启程称号的勋章数字就是年份尾数，印章里已有年份，换成星标避免重复
  drawTitleBand(ctx, pal, opts, opts.data.titleId === 'fresh_start' ? '★' : medal.mark);
  drawMetrics(ctx, pal, opts);

  const span = activeMonthSpan(opts.data);
  const box = { x: L, y: 1232, w: R - L, h: 252 };
  if (span.active.length === 0) {
    // 全年零答题时不留大片空白，用虚线框收住版面并复述开启信息
    drawHeading(ctx, pal, opts.journeyHeading, '', 1200);
    ctx.save();
    ctx.setLineDash([6, 8]);
    ctx.strokeStyle = pal.line;
    ctx.lineWidth = 2;
    roundedRect(ctx, L, box.y + 40, R - L, box.h - 80, 24);
    ctx.stroke();
    ctx.restore();
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    font(ctx, 600, 26);
    ctx.fillStyle = pal.muted;
    ctx.fillText(clipLine(ctx, opts.subtitleLine, R - L - 80), W / 2, box.y + box.h / 2);
  } else if (span.journey) {
    drawHeading(ctx, pal, opts.journeyHeading, span.active.length > 1 ? opts.monthlyPeakNote : '', 1200);
    drawJourney(ctx, pal, span.active, opts.monthLabels, opts.monthRowNotes, opts.subjectCountSuffix, opts.data.firstActiveDay, box);
  } else {
    drawHeading(ctx, pal, opts.monthlyHeading, opts.monthlyPeakNote, 1200);
    drawMonthlyCurve(ctx, pal, span.range, opts.monthLabels, box);
  }
  drawSubjects(ctx, pal, opts, 1534);
  drawHighlights(ctx, pal, opts, 1708);
  drawFooter(ctx, pal, opts);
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
