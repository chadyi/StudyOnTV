export const SANS = 'system-ui, -apple-system, "PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif';
// 大数字用几何感更强的西文字体，没有时回落到系统无衬线
export const DISPLAY = '"Helvetica Neue", "Segoe UI", Roboto, Arial, ' + SANS;

type TrackingCtx = CanvasRenderingContext2D & { letterSpacing?: string };

/** 字距只在支持 letterSpacing 的内核生效，老 WebView 静默忽略。 */
export function setTracking(ctx: CanvasRenderingContext2D, px: number) {
  const c = ctx as TrackingCtx;
  if ('letterSpacing' in c) c.letterSpacing = `${px}px`;
}

export function font(ctx: CanvasRenderingContext2D, weight: number, size: number, family = SANS) {
  ctx.font = `${weight} ${Math.round(size)}px ${family}`;
}

export function clipLine(ctx: CanvasRenderingContext2D, text: string, maxW: number): string {
  if (ctx.measureText(text).width <= maxW) return text;
  const chars = Array.from(text);
  while (chars.length > 1 && ctx.measureText(`${chars.join('')}…`).width > maxW) chars.pop();
  return `${chars.join('')}…`;
}

/** 按字符折行（中英混排都适用），超出行数时末行省略号截断，返回实际行数。 */
export function drawWrapped(
  ctx: CanvasRenderingContext2D, text: string, x: number, y: number, maxW: number, lineH: number, maxLines: number,
): number {
  const lines: string[] = [];
  let cur = '';
  let rest = '';
  const chars = Array.from(text);
  for (let i = 0; i < chars.length; i++) {
    if (cur && ctx.measureText(cur + chars[i]).width > maxW) {
      lines.push(cur);
      cur = '';
      if (lines.length >= maxLines) {
        rest = chars.slice(i).join('');
        break;
      }
    }
    cur += chars[i];
  }
  if (cur && lines.length < maxLines) lines.push(cur);
  lines.forEach((line, idx) => {
    const last = idx === lines.length - 1 && rest;
    ctx.fillText(last ? clipLine(ctx, line + rest, maxW) : line, x, y + idx * lineH);
  });
  return lines.length;
}

/** 字号自动收缩到给定宽度内，长数字与小语种文案不溢出。 */
export function fitSize(ctx: CanvasRenderingContext2D, text: string, weight: number, size: number, maxW: number, family = SANS, min = 18) {
  let s = size;
  font(ctx, weight, s, family);
  while (s > min && ctx.measureText(text).width > maxW) {
    s -= 2;
    font(ctx, weight, s, family);
  }
  return s;
}

/** 「1712题」「89%」拆成数字与单位，单位用小字号排在数字基线上。 */
export function splitValue(value: string): [string, string] {
  const m = value.match(/^([0-9][0-9.,]*)\s*(.*)$/);
  return m ? [m[1], m[2]] : [value, ''];
}

/** 数字 + 单位同基线绘制，返回总宽度。align 支持 left/right/center。 */
export function drawNumberUnit(
  ctx: CanvasRenderingContext2D, value: string, x: number, baseline: number,
  numSize: number, unitSize: number, numColor: string, unitColor: string, align: CanvasTextAlign = 'left',
): number {
  const [num, unit] = splitValue(value);
  ctx.textBaseline = 'alphabetic';
  ctx.textAlign = 'left';
  font(ctx, 800, numSize, DISPLAY);
  setTracking(ctx, -numSize * 0.02);
  const nw = ctx.measureText(num).width;
  setTracking(ctx, 0);
  font(ctx, 700, unitSize);
  const gap = unit ? unitSize * 0.2 : 0;
  const uw = unit ? ctx.measureText(unit).width : 0;
  const total = nw + gap + uw;
  const sx = align === 'center' ? x - total / 2 : align === 'right' ? x - total : x;
  font(ctx, 800, numSize, DISPLAY);
  setTracking(ctx, -numSize * 0.02);
  ctx.fillStyle = numColor;
  ctx.fillText(num, sx, baseline);
  setTracking(ctx, 0);
  if (unit) {
    font(ctx, 700, unitSize);
    ctx.fillStyle = unitColor;
    ctx.fillText(unit, sx + nw + gap, baseline);
  }
  return total;
}
