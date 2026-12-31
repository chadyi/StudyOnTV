import { readCssToken } from './study-poster';
import type { YearSummaryTitleId } from './year-summary';

export interface YearPosterPalette {
  deep: string;
  accent: string;
  wash: string;
  paper: string;
  paperDeep: string;
  ink: string;
  muted: string;
  line: string;
  seal: string;
}

const TITLE_TOKEN: Record<YearSummaryTitleId, string> = {
  streak_master: 'streak',
  precision_star: 'precision',
  wrong_conqueror: 'wrong',
  quiz_marathon: 'marathon',
  rising_scholar: 'rising',
  fresh_start: 'fresh',
};

// 兜底值只在 theme.css 未加载（如单测环境）时生效，保持与 Token 同色
const FALLBACK: Record<string, [string, string, string]> = {
  streak: ['rgb(168,84,15)', 'rgb(232,162,58)', 'rgb(246,226,191)'],
  precision: ['rgb(30,79,143)', 'rgb(94,147,216)', 'rgb(220,231,245)'],
  wrong: ['rgb(102,57,154)', 'rgb(165,127,217)', 'rgb(234,223,245)'],
  marathon: ['rgb(163,52,39)', 'rgb(226,118,92)', 'rgb(246,220,210)'],
  rising: ['rgb(28,107,88)', 'rgb(77,174,140)', 'rgb(213,236,225)'],
  fresh: ['rgb(174,63,102)', 'rgb(235,141,169)', 'rgb(248,221,229)'],
};

export function yearPosterPalette(titleId: YearSummaryTitleId): YearPosterPalette {
  const key = TITLE_TOKEN[titleId] || 'fresh';
  const [deep, accent, wash] = FALLBACK[key];
  return {
    deep: readCssToken(`--yp-${key}-deep`, deep),
    accent: readCssToken(`--yp-${key}-accent`, accent),
    wash: readCssToken(`--yp-${key}-wash`, wash),
    paper: readCssToken('--yp-paper', 'rgb(251,246,236)'),
    paperDeep: readCssToken('--yp-paper-deep', 'rgb(242,232,214)'),
    ink: readCssToken('--yp-ink', 'rgb(43,34,25)'),
    muted: readCssToken('--yp-muted', 'rgb(140,125,106)'),
    line: readCssToken('--yp-line', 'rgba(84,60,32,0.16)'),
    seal: readCssToken('--yp-seal', 'rgb(192,57,43)'),
  };
}

/** 把 Token 色（hex 或 rgb）叠上透明度；Canvas 不认 color-mix，只能在这里换算。 */
export function withAlpha(color: string, alpha: number): string {
  const c = color.trim();
  const hex = c.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
  if (hex) {
    const h = hex[1].length === 3 ? hex[1].split('').map(ch => ch + ch).join('') : hex[1];
    const n = parseInt(h, 16);
    return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${alpha})`;
  }
  const rgb = c.match(/^rgba?\(([^)]+)\)$/i);
  if (rgb) {
    const [r, g, b] = rgb[1].split(',').map(s => s.trim());
    return `rgba(${r},${g},${b},${alpha})`;
  }
  return c;
}
