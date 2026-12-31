import { roundedRect } from './study-poster';
import type { YearSummaryTitleId } from './year-summary';

export type HighlightIcon = 'day' | 'clock' | 'time' | 'calendar';

/** 六种称号的专属徽记，坐标归一化到 [-1, 1]，调用方负责平移缩放。 */
export function emblemPath(ctx: CanvasRenderingContext2D, id: YearSummaryTitleId, fill: string, spot: string) {
  ctx.fillStyle = fill;
  ctx.strokeStyle = fill;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.beginPath();
  if (id === 'streak_master') {
    ctx.moveTo(0, -1);
    ctx.bezierCurveTo(0.35, -0.55, 0.75, -0.25, 0.7, 0.25);
    ctx.bezierCurveTo(0.66, 0.72, 0.33, 1, 0, 1);
    ctx.bezierCurveTo(-0.33, 1, -0.66, 0.72, -0.7, 0.25);
    ctx.bezierCurveTo(-0.72, -0.1, -0.5, -0.3, -0.38, -0.5);
    ctx.bezierCurveTo(-0.34, -0.25, -0.2, -0.1, -0.08, -0.08);
    ctx.bezierCurveTo(-0.12, -0.45, -0.05, -0.75, 0, -1);
    ctx.fill();
    ctx.fillStyle = spot;
    ctx.beginPath();
    ctx.moveTo(0, 0.1);
    ctx.bezierCurveTo(0.18, 0.3, 0.34, 0.48, 0.3, 0.66);
    ctx.bezierCurveTo(0.27, 0.85, 0.14, 0.92, 0, 0.92);
    ctx.bezierCurveTo(-0.14, 0.92, -0.27, 0.85, -0.3, 0.66);
    ctx.bezierCurveTo(-0.33, 0.48, -0.15, 0.32, 0, 0.1);
    ctx.fill();
  } else if (id === 'precision_star') {
    ctx.lineWidth = 0.09;
    ctx.arc(0, 0, 0.9, 0, Math.PI * 2);
    ctx.stroke();
    [[0, -1.12, 0, -0.72], [0, 0.72, 0, 1.12], [-1.12, 0, -0.72, 0], [0.72, 0, 1.12, 0]].forEach(([a, b, c, d]) => {
      ctx.beginPath();
      ctx.moveTo(a, b);
      ctx.lineTo(c, d);
      ctx.stroke();
    });
    ctx.beginPath();
    for (let i = 0; i < 10; i++) {
      const rr = i % 2 === 0 ? 0.6 : 0.26;
      const a = (Math.PI / 5) * i - Math.PI / 2;
      if (i === 0) ctx.moveTo(Math.cos(a) * rr, Math.sin(a) * rr);
      else ctx.lineTo(Math.cos(a) * rr, Math.sin(a) * rr);
    }
    ctx.closePath();
    ctx.fill();
  } else if (id === 'wrong_conqueror') {
    ctx.moveTo(-1, 0.78);
    ctx.lineTo(-0.38, -0.12);
    ctx.lineTo(-0.12, 0.2);
    ctx.lineTo(0.28, -0.46);
    ctx.lineTo(1, 0.78);
    ctx.closePath();
    ctx.fill();
    ctx.lineWidth = 0.08;
    ctx.beginPath();
    ctx.moveTo(0.28, -0.46);
    ctx.lineTo(0.28, -1.04);
    ctx.stroke();
    ctx.fillStyle = spot;
    ctx.beginPath();
    ctx.moveTo(0.3, -1.04);
    ctx.lineTo(0.74, -0.9);
    ctx.lineTo(0.3, -0.74);
    ctx.closePath();
    ctx.fill();
  } else if (id === 'quiz_marathon') {
    ctx.moveTo(0.18, -1);
    ctx.lineTo(-0.56, 0.14);
    ctx.lineTo(-0.04, 0.14);
    ctx.lineTo(-0.2, 1);
    ctx.lineTo(0.58, -0.2);
    ctx.lineTo(0.06, -0.2);
    ctx.closePath();
    ctx.fill();
  } else if (id === 'rising_scholar') {
    [1, -1].forEach(dir => {
      ctx.beginPath();
      ctx.moveTo(0.04 * dir, 0);
      ctx.bezierCurveTo(0.3 * dir, -0.2, 0.7 * dir, -0.2, 0.98 * dir, -0.06);
      ctx.lineTo(0.98 * dir, 0.8);
      ctx.bezierCurveTo(0.7 * dir, 0.66, 0.3 * dir, 0.66, 0.04 * dir, 0.86);
      ctx.closePath();
      ctx.fill();
    });
    ctx.fillStyle = spot;
    ctx.beginPath();
    for (let i = 0; i < 8; i++) {
      const rr = i % 2 === 0 ? 0.42 : 0.12;
      const a = (Math.PI / 4) * i - Math.PI / 2;
      const px = Math.cos(a) * rr;
      const py = -0.6 + Math.sin(a) * rr;
      if (i === 0) ctx.moveTo(px, py);
      else ctx.lineTo(px, py);
    }
    ctx.closePath();
    ctx.fill();
  } else {
    ctx.lineWidth = 0.1;
    ctx.moveTo(0, 0.88);
    ctx.quadraticCurveTo(0.04, 0.3, 0, -0.14);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(0, -0.06);
    ctx.bezierCurveTo(-0.16, -0.56, -0.62, -0.74, -0.96, -0.58);
    ctx.bezierCurveTo(-0.86, -0.18, -0.46, 0.06, 0, -0.06);
    ctx.fill();
    ctx.fillStyle = spot;
    ctx.beginPath();
    ctx.moveTo(0.02, -0.18);
    ctx.bezierCurveTo(0.12, -0.76, 0.56, -1.02, 0.98, -0.92);
    ctx.bezierCurveTo(0.92, -0.42, 0.52, -0.1, 0.02, -0.18);
    ctx.fill();
    ctx.strokeStyle = fill;
    ctx.beginPath();
    ctx.moveTo(-0.5, 0.9);
    ctx.quadraticCurveTo(0, 0.78, 0.5, 0.9);
    ctx.stroke();
  }
}

/** 高光时刻线性图标（日历 / 时钟 / 电视），统一 2px 圆头描边。 */
export function drawHighlightIcon(ctx: CanvasRenderingContext2D, kind: HighlightIcon, cx: number, cy: number, s: number, color: string) {
  ctx.save();
  ctx.translate(cx, cy);
  ctx.strokeStyle = color;
  ctx.fillStyle = color;
  ctx.lineWidth = 2.6;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  if (kind === 'clock') {
    ctx.beginPath();
    ctx.arc(0, 0, s, 0, Math.PI * 2);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(0, -s * 0.55);
    ctx.lineTo(0, 0);
    ctx.lineTo(s * 0.42, s * 0.3);
    ctx.stroke();
  } else if (kind === 'time') {
    roundedRect(ctx, -s, -s * 0.72, s * 2, s * 1.3, 4);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(-s * 0.4, s * 0.95);
    ctx.lineTo(s * 0.4, s * 0.95);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(-s * 0.22, -s * 0.36);
    ctx.lineTo(s * 0.34, -s * 0.07);
    ctx.lineTo(-s * 0.22, s * 0.22);
    ctx.closePath();
    ctx.fill();
  } else {
    roundedRect(ctx, -s, -s * 0.78, s * 2, s * 1.78, 4);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(-s, -s * 0.3);
    ctx.lineTo(s, -s * 0.3);
    ctx.moveTo(-s * 0.45, -s * 1.05);
    ctx.lineTo(-s * 0.45, -s * 0.6);
    ctx.moveTo(s * 0.45, -s * 1.05);
    ctx.lineTo(s * 0.45, -s * 0.6);
    ctx.stroke();
    if (kind === 'day') {
      ctx.beginPath();
      for (let i = 0; i < 10; i++) {
        const rr = i % 2 === 0 ? s * 0.4 : s * 0.17;
        const a = (Math.PI / 5) * i - Math.PI / 2;
        const px = Math.cos(a) * rr;
        const py = s * 0.24 + Math.sin(a) * rr;
        if (i === 0) ctx.moveTo(px, py);
        else ctx.lineTo(px, py);
      }
      ctx.closePath();
      ctx.fill();
    }
  }
  ctx.restore();
}
