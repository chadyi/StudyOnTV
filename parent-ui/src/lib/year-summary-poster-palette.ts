import { readCssToken } from './study-poster';

export interface YearPosterPalette {
  bg: string;
  sheet: string;
  wash: string;
  ink: string;
  muted: string;
  line: string;
  track: string;
  highlight: string;
  amber: string;
  amberInk: string;
  moss: string;
  terra: string;
  slate: string;
}

// 兜底值只在 theme.css 未加载（如单测环境）时生效，保持与 Token 同色
export function yearPosterPalette(): YearPosterPalette {
  return {
    bg: readCssToken('--yp-bg', 'rgb(236,232,224)'),
    sheet: readCssToken('--yp-sheet', 'rgb(250,248,243)'),
    wash: readCssToken('--yp-wash', 'rgb(245,240,228)'),
    ink: readCssToken('--yp-ink', 'rgb(34,32,28)'),
    muted: readCssToken('--yp-muted', 'rgb(138,132,120)'),
    line: readCssToken('--yp-line', 'rgba(60,50,30,0.12)'),
    track: readCssToken('--yp-track', 'rgb(238,234,225)'),
    highlight: readCssToken('--yp-highlight', 'rgba(245,200,70,0.42)'),
    amber: readCssToken('--yp-amber', 'rgb(232,179,60)'),
    amberInk: readCssToken('--yp-amber-ink', 'rgb(150,104,20)'),
    moss: readCssToken('--yp-moss', 'rgb(143,175,151)'),
    terra: readCssToken('--yp-terra', 'rgb(217,120,90)'),
    slate: readCssToken('--yp-slate', 'rgb(125,138,156)'),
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
