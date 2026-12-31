export const SANS = 'system-ui, -apple-system, "PingFang SC", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif';
// 部分系统装的 Helvetica Neue 只有细体，Segoe UI 排在前面保证数字够粗
export const DISPLAY = '"Segoe UI", "SF Pro Display", "Helvetica Neue", Roboto, Arial, ' + SANS;
// 档案编号用等宽字，模仿打字机标签的克制感
export const MONO = '"SF Mono", Consolas, "Roboto Mono", Menlo, monospace';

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

/** 字号自动收缩到给定宽度内，长名字与小语种文案不溢出。 */
export function fitSize(
  ctx: CanvasRenderingContext2D, text: string, weight: number, size: number, maxW: number, family = SANS, min = 18,
) {
  let s = size;
  font(ctx, weight, s, family);
  while (s > min && ctx.measureText(text).width > maxW) {
    s -= 2;
    font(ctx, weight, s, family);
  }
  return s;
}

/** 「648题」「89%」拆成数字与单位，单位用小字号排在数字基线上。 */
export function splitValue(value: string): [string, string] {
  const m = value.match(/^([0-9][0-9.,]*)\s*(.*)$/);
  return m ? [m[1], m[2]] : [value, ''];
}

/** 数字 + 单位同基线绘制，超宽时数字等比缩小，返回总宽度。 */
export function drawNumberUnit(
  ctx: CanvasRenderingContext2D, value: string, x: number, baseline: number, numSize: number, unitSize: number,
  numColor: string, unitColor: string, maxW = Infinity, align: 'left' | 'right' | 'center' = 'left',
): number {
  const [num, unit] = splitValue(value);
  font(ctx, 600, unitSize);
  const uw = unit ? ctx.measureText(unit).width + unitSize * 0.25 : 0;
  const ns = fitSize(ctx, num, 700, numSize, Math.max(40, maxW - uw), DISPLAY, numSize * 0.5);
  const nw = ctx.measureText(num).width;
  const total = nw + uw;
  const sx = align === 'center' ? x - total / 2 : align === 'right' ? x - total : x;
  ctx.textAlign = 'left';
  ctx.textBaseline = 'alphabetic';
  font(ctx, 700, ns, DISPLAY);
  ctx.fillStyle = numColor;
  ctx.fillText(num, sx, baseline);
  if (unit) {
    font(ctx, 600, unitSize);
    ctx.fillStyle = unitColor;
    ctx.fillText(unit, sx + nw + unitSize * 0.25, baseline);
  }
  return total;
}
