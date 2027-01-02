import { exportFile } from './file-export';
import type { BadgeProgress, MedalShape, MedalTone } from './study-badges';

export interface StudyPosterOptions {
  brandName: string;
  childName: string;
  dateText: string;
  heroBadge: BadgeProgress;
  heroTitle: string;
  heroSubtitle: string;
  stats: [
    { label: string; value: string },
    { label: string; value: string },
    { label: string; value: string },
  ];
  unlockedBadges: { badge: BadgeProgress; title: string }[];
  footerSlogan: string;
  footerSite: string;
  unlockedSummary: string;
}

const W = 1080;
const H = 1440;

export function readCssToken(name: string, fallback: string): string {
  if (typeof window === 'undefined' || typeof document === 'undefined') return fallback;
  const val = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  return val || fallback;
}

export function medalColors(tone: MedalTone, unlocked: boolean) {
  if (!unlocked) {
    return {
      hi: readCssToken('--medal-locked-hi', 'rgb(203,213,225)'),
      mid: readCssToken('--medal-locked', 'rgb(148,163,184)'),
      lo: readCssToken('--medal-locked-lo', 'rgb(100,116,139)'),
      well: readCssToken('--medal-well', 'rgb(22,25,34)'),
    };
  }
  return {
    hi: readCssToken(`--medal-${tone}-hi`, 'rgb(254,240,138)'),
    mid: readCssToken(`--medal-${tone}`, 'rgb(234,179,8)'),
    lo: readCssToken(`--medal-${tone}-lo`, 'rgb(161,98,7)'),
    well: readCssToken('--medal-well', 'rgb(22,25,34)'),
  };
}

export function roundedRect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number) {
  const rr = Math.min(r, w / 2, h / 2);
  ctx.beginPath();
  ctx.moveTo(x + rr, y);
  ctx.lineTo(x + w - rr, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + rr);
  ctx.lineTo(x + w, y + h - rr);
  ctx.quadraticCurveTo(x + w, y + h, x + w - rr, y + h);
  ctx.lineTo(x + rr, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - rr);
  ctx.lineTo(x, y + rr);
  ctx.quadraticCurveTo(x, y, x + rr, y);
  ctx.closePath();
}

export function traceShape(ctx: CanvasRenderingContext2D, shape: MedalShape, cx: number, cy: number, r: number) {
  ctx.beginPath();
  if (shape === 'circle') {
    ctx.arc(cx, cy, r, 0, Math.PI * 2);
  } else if (shape === 'rosette') {
    const n = 12;
    const rVal = r * 0.88;
    const rCtrl = r * 1.03;
    for (let i = 0; i < n; i++) {
      const a0 = (i * 2 * Math.PI) / n - Math.PI / 2;
      const am = ((i + 0.5) * 2 * Math.PI) / n - Math.PI / 2;
      const a1 = (((i + 1) % n) * 2 * Math.PI) / n - Math.PI / 2;
      const x0 = cx + rVal * Math.cos(a0);
      const y0 = cy + rVal * Math.sin(a0);
      const xm = cx + rCtrl * Math.cos(am);
      const ym = cy + rCtrl * Math.sin(am);
      const x1 = cx + rVal * Math.cos(a1);
      const y1 = cy + rVal * Math.sin(a1);
      if (i === 0) ctx.moveTo(x0, y0);
      ctx.quadraticCurveTo(xm, ym, x1, y1);
    }
  } else if (shape === 'hexagon') {
    for (let i = 0; i < 6; i++) {
      const a = (Math.PI / 3) * i - Math.PI / 2;
      const px = cx + Math.cos(a) * r;
      const py = cy + Math.sin(a) * r;
      if (i === 0) ctx.moveTo(px, py);
      else ctx.lineTo(px, py);
    }
  } else if (shape === 'octagon') {
    const k = r * 0.42;
    const pts: [number, number][] = [
      [-k, -r], [k, -r], [r, -k], [r, k],
      [k, r], [-k, r], [-r, k], [-r, -k],
    ];
    pts.forEach(([dx, dy], idx) => {
      if (idx === 0) ctx.moveTo(cx + dx, cy + dy);
      else ctx.lineTo(cx + dx, cy + dy);
    });
  } else {
    ctx.moveTo(cx, cy - r);
    ctx.lineTo(cx + r * 0.88, cy - r * 0.72);
    ctx.lineTo(cx + r * 0.78, cy + r * 0.14);
    ctx.quadraticCurveTo(cx + r * 0.7, cy + r * 0.72, cx, cy + r);
    ctx.quadraticCurveTo(cx - r * 0.7, cy + r * 0.72, cx - r * 0.78, cy + r * 0.14);
    ctx.lineTo(cx - r * 0.88, cy - r * 0.72);
  }
  ctx.closePath();
}

function drawMedal(ctx: CanvasRenderingContext2D, badge: BadgeProgress, cx: number, cy: number, radius: number) {
  const c = medalColors(badge.tone, badge.unlocked);
  const grad = ctx.createLinearGradient(cx - radius, cy - radius, cx + radius, cy + radius);
  grad.addColorStop(0, c.hi);
  grad.addColorStop(0.5, c.mid);
  grad.addColorStop(1, c.lo);

  ctx.save();
  ctx.shadowColor = 'rgba(0,0,0,0.42)';
  ctx.shadowBlur = radius * 0.28;
  ctx.shadowOffsetY = radius * 0.1;
  traceShape(ctx, badge.shape, cx, cy, radius);
  ctx.fillStyle = grad;
  ctx.fill();
  ctx.restore();

  traceShape(ctx, badge.shape === 'rosette' ? 'circle' : badge.shape, cx, cy, badge.shape === 'rosette' ? radius * 0.77 : radius * 0.84);
  ctx.fillStyle = c.well;
  ctx.fill();
  ctx.strokeStyle = grad;
  ctx.lineWidth = Math.max(2, radius * 0.03);
  ctx.stroke();

  ctx.save();
  ctx.beginPath();
  ctx.setLineDash([radius * 0.07, radius * 0.055]);
  ctx.arc(cx, cy, radius * (badge.shape === 'rosette' ? 0.64 : 0.68), 0, Math.PI * 2);
  ctx.strokeStyle = c.hi;
  ctx.globalAlpha = 0.45;
  ctx.lineWidth = Math.max(1.5, radius * 0.022);
  ctx.stroke();
  ctx.restore();

  if (badge.id === 'community') {
    const rr = radius * 0.27;
    const dx = radius * 0.16;
    const lw = Math.max(2.6, radius * 0.11);
    ctx.save();
    ctx.lineCap = 'round';
    ctx.strokeStyle = grad;
    ctx.lineWidth = lw;
    ctx.beginPath();
    ctx.arc(cx + dx, cy, rr, 0, Math.PI * 2);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(cx - dx, cy, rr, 0, Math.PI * 2);
    ctx.stroke();
    // 顶部左环压右环、底部右环压左环
    ctx.strokeStyle = c.well;
    ctx.lineWidth = lw * 1.65;
    ctx.beginPath();
    ctx.arc(cx - dx, cy, rr, -1.4, -0.4);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(cx + dx, cy, rr, Math.PI - 1.4, Math.PI - 0.4);
    ctx.stroke();
    ctx.strokeStyle = grad;
    ctx.lineWidth = lw;
    ctx.beginPath();
    ctx.arc(cx - dx, cy, rr, -1.4, -0.4);
    ctx.stroke();
    ctx.beginPath();
    ctx.arc(cx + dx, cy, rr, Math.PI - 1.4, Math.PI - 0.4);
    ctx.stroke();
    ctx.restore();
    return;
  }

  const prevBaseline = ctx.textBaseline;
  ctx.save();
  ctx.fillStyle = grad;
  ctx.font = `700 ${Math.round(radius * 0.44)}px system-ui, -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif`;
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(badge.mark, cx, cy + radius * 0.03);
  ctx.restore();
  ctx.textBaseline = prevBaseline;
}

/** 在给定 Canvas 上绘制 1080×1440 战绩徽章海报（纯离线，零外部图片依赖）。 */
export function drawStudyPoster(canvas: HTMLCanvasElement, opts: StudyPosterOptions): void {
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;

  const bg = readCssToken('--poster-bg', 'rgb(17,22,34)');
  const card = readCssToken('--poster-card', 'rgb(26,33,51)');
  const ink = readCssToken('--poster-ink', 'rgb(248,250,252)');
  const muted = readCssToken('--poster-muted', 'rgb(148,163,184)');
  const border = readCssToken('--poster-border', 'rgba(255,255,255,0.12)');
  const heroPalette = medalColors(opts.heroBadge.tone, opts.heroBadge.unlocked);
  const sans = 'system-ui, -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif';

  ctx.fillStyle = bg;
  ctx.fillRect(0, 0, W, H);

  // 顶部细金属色条，呼应主角奖牌色阶
  const accentGrad = ctx.createLinearGradient(72, 0, W - 72, 0);
  accentGrad.addColorStop(0, heroPalette.lo);
  accentGrad.addColorStop(0.5, heroPalette.hi);
  accentGrad.addColorStop(1, heroPalette.mid);
  ctx.fillStyle = accentGrad;
  ctx.fillRect(0, 0, W, 10);

  // 顶栏：品牌名 + 日期
  ctx.fillStyle = ink;
  ctx.font = `600 34px ${sans}`;
  ctx.textAlign = 'left';
  ctx.textBaseline = 'top';
  ctx.fillText(opts.brandName, 76, 68);

  ctx.fillStyle = muted;
  ctx.font = `500 28px ${sans}`;
  ctx.textAlign = 'right';
  ctx.fillText(opts.dateText, W - 76, 72);

  // 孩子姓名与成就摘要
  ctx.fillStyle = ink;
  ctx.font = `700 58px ${sans}`;
  ctx.textAlign = 'left';
  ctx.fillText(opts.childName, 76, 148);

  ctx.fillStyle = muted;
  ctx.font = `500 30px ${sans}`;
  ctx.fillText(opts.unlockedSummary, 76, 224);

  // 主角奖牌卡片
  roundedRect(ctx, 64, 294, W - 128, 490, 36);
  ctx.fillStyle = card;
  ctx.fill();
  ctx.strokeStyle = border;
  ctx.lineWidth = 2;
  ctx.stroke();

  drawMedal(ctx, opts.heroBadge, W / 2, 470, 140);

  ctx.fillStyle = ink;
  ctx.font = `700 46px ${sans}`;
  ctx.textAlign = 'center';
  ctx.fillText(opts.heroTitle, W / 2, 650);

  ctx.fillStyle = muted;
  ctx.font = `400 28px ${sans}`;
  ctx.fillText(opts.heroSubtitle, W / 2, 712);

  // 三项核心数据
  const statW = (W - 128 - 40) / 3;
  opts.stats.forEach((st, i) => {
    const sx = 64 + i * (statW + 20);
    roundedRect(ctx, sx, 816, statW, 184, 28);
    ctx.fillStyle = card;
    ctx.fill();
    ctx.strokeStyle = border;
    ctx.lineWidth = 2;
    ctx.stroke();

    ctx.fillStyle = ink;
    ctx.font = `700 52px ${sans}`;
    ctx.textAlign = 'center';
    ctx.fillText(st.value, sx + statW / 2, 876);

    ctx.fillStyle = muted;
    ctx.font = `500 26px ${sans}`;
    ctx.fillText(st.label, sx + statW / 2, 944);
  });

  // 已点亮徽章陈列条
  roundedRect(ctx, 64, 1032, W - 128, 210, 28);
  ctx.fillStyle = card;
  ctx.fill();
  ctx.strokeStyle = border;
  ctx.lineWidth = 2;
  ctx.stroke();

  const shown = opts.unlockedBadges.slice(0, 6);
  const count = Math.max(1, shown.length);
  const slotW = (W - 176) / count;
  shown.forEach((item, idx) => {
    const mx = 88 + slotW * idx + slotW / 2;
    drawMedal(ctx, item.badge, mx, 1118, 44);
    ctx.fillStyle = ink;
    ctx.font = `500 22px ${sans}`;
    ctx.textAlign = 'center';
    ctx.fillText(item.title, mx, 1188);
  });

  // 底部标语与官网地址
  ctx.fillStyle = ink;
  ctx.font = `600 28px ${sans}`;
  ctx.textAlign = 'left';
  ctx.fillText(opts.footerSlogan, 76, 1304);

  ctx.fillStyle = muted;
  ctx.font = `400 24px ${sans}`;
  ctx.fillText(opts.footerSite, 76, 1352);
}

export async function exportStudyPosterPng(canvas: HTMLCanvasElement, childName: string) {
  const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/png'));
  if (!blob) throw new Error('poster-blob-failed');
  const safeName = childName.replace(/[^\p{L}\p{N}_-]+/gu, '').slice(0, 16) || 'child';
  const day = new Date().toISOString().slice(0, 10);
  return exportFile({
    filename: `StudyOnTV-${safeName}-${day}.png`,
    mimeType: 'image/png',
    blob,
    share: true,
  });
}
