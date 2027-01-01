function oklchToSrgb(L: number, C: number, H: number, alpha?: string): string {
  const rad = (H * Math.PI) / 180;
  const a = C * Math.cos(rad);
  const b = C * Math.sin(rad);
  const l = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3;
  const m = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3;
  const s = (L - 0.0894841775 * a - 1.291485548 * b) ** 3;
  const toByte = (lin: number) => {
    const c = Math.min(1, Math.max(0, lin));
    const v = c <= 0.0031308 ? 12.92 * c : 1.055 * c ** (1 / 2.4) - 0.055;
    return Math.round(v * 255);
  };
  const r = toByte(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s);
  const g = toByte(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s);
  const bl = toByte(-0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s);
  if (alpha !== undefined) return `rgba(${r},${g},${bl},${alpha})`;
  return '#' + [r, g, bl].map((n) => n.toString(16).padStart(2, '0')).join('');
}

function parseCssColor(raw: string): { r: number; g: number; b: number; a: number } | null {
  const s = raw.trim();
  if (s.startsWith('#')) {
    const h = s.slice(1);
    if (h.length === 3) {
      return { r: parseInt(h[0] + h[0], 16), g: parseInt(h[1] + h[1], 16), b: parseInt(h[2] + h[2], 16), a: 1 };
    }
    if (h.length === 6) {
      return { r: parseInt(h.slice(0, 2), 16), g: parseInt(h.slice(2, 4), 16), b: parseInt(h.slice(4, 6), 16), a: 1 };
    }
    if (h.length === 8) {
      return {
        r: parseInt(h.slice(0, 2), 16),
        g: parseInt(h.slice(2, 4), 16),
        b: parseInt(h.slice(4, 6), 16),
        a: Number((parseInt(h.slice(6, 8), 16) / 255).toFixed(4)),
      };
    }
    return null;
  }
  const rgba = s.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)$/i);
  if (rgba) {
    return {
      r: Math.round(Number(rgba[1])),
      g: Math.round(Number(rgba[2])),
      b: Math.round(Number(rgba[3])),
      a: rgba[4] !== undefined ? Number(rgba[4]) : 1,
    };
  }
  return null;
}

function advanceNonCode(css: string, i: number): number {
  const ch = css[i];
  if (ch === '\\') return Math.min(css.length, i + 2);
  if (ch === '"' || ch === "'") {
    let p = i + 1;
    while (p < css.length) {
      if (css[p] === '\\') { p += 2; continue; }
      if (css[p] === ch) return p + 1;
      p++;
    }
    return css.length;
  }
  if (ch === '/' && css[i + 1] === '*') {
    const end = css.indexOf('*/', i + 2);
    return end === -1 ? css.length : end + 2;
  }
  return i;
}

function findMatchingBrace(css: string, openIdx: number): number {
  let depth = 1;
  let i = openIdx + 1;
  while (i < css.length && depth > 0) {
    const jumped = advanceNonCode(css, i);
    if (jumped > i) { i = jumped; continue; }
    if (css[i] === '{') depth++;
    else if (css[i] === '}') depth--;
    i++;
  }
  return depth === 0 ? i - 1 : -1;
}

function unwrapSingleSupportsWrapper(body: string): string {
  const trimmed = body.trim();
  if (!trimmed.startsWith('@supports')) return body;
  let i = 9;
  while (i < trimmed.length && trimmed[i] !== '{') {
    const jumped = advanceNonCode(trimmed, i);
    if (jumped > i) { i = jumped; continue; }
    i++;
  }
  if (i >= trimmed.length) return body;
  const close = findMatchingBrace(trimmed, i);
  if (close !== trimmed.length - 1) return body;
  return trimmed.slice(i + 1, close);
}

/**
 * 展开所有 CSS `@layer` 包裹：Chromium < 99（华为/荣耀及旧 Android 系统 WebView）
 * 不支持 Cascade Layers，会静默丢弃整个 `@layer` 块导致 Tailwind 全部样式失效。
 * Tailwind v4 按 properties -> theme -> base -> components -> utilities 顺序输出，
 * 展开后仍严格保持源顺序，且同步解开 `@layer properties` 内仅针对 Safari/Firefox 的 `@supports` 兜底，
 * 让不支持 `@property` 的 Chromium 64–84 也能正确初始化 `--tw-*` 变量。
 */
export function unwrapCssLayers(css: string): string {
  let out = '';
  let i = 0;
  while (i < css.length) {
    const jumped = advanceNonCode(css, i);
    if (jumped > i) {
      out += css.slice(i, jumped);
      i = jumped;
      continue;
    }
    if (
      css.startsWith('@layer', i) &&
      (i === 0 || !/[A-Za-z0-9_-]/.test(css[i - 1])) &&
      i + 6 < css.length &&
      /[\s{;]/.test(css[i + 6])
    ) {
      let j = i + 6;
      while (j < css.length && css[j] !== '{' && css[j] !== ';') {
        const nextJ = advanceNonCode(css, j);
        if (nextJ > j) { j = nextJ; continue; }
        j++;
      }
      if (j < css.length && css[j] === ';') {
        i = j + 1;
        continue;
      }
      if (j < css.length && css[j] === '{') {
        const close = findMatchingBrace(css, j);
        if (close !== -1) {
          const layerName = css.slice(i + 6, j).trim();
          let inner = css.slice(j + 1, close);
          if (layerName === 'properties') {
            inner = unwrapSingleSupportsWrapper(inner);
          }
          out += unwrapCssLayers(inner);
          i = close + 1;
          continue;
        }
      }
    }
    out += css[i];
    i++;
  }
  return out;
}

function splitCssValues(val: string): string[] {
  const parts: string[] = [];
  let cur = '';
  let parenDepth = 0;
  for (let i = 0; i < val.length; i++) {
    const ch = val[i];
    if (ch === '(') parenDepth++;
    else if (ch === ')' && parenDepth > 0) parenDepth--;
    if (/\s/.test(ch) && parenDepth === 0) {
      if (cur) { parts.push(cur); cur = ''; }
    } else {
      cur += ch;
    }
  }
  if (cur) parts.push(cur);
  return parts;
}

function expandInsetFallback(css: string): string {
  return css.replace(/([;{])inset\s*:\s*([^;{}]+)(?=[;}])/g, (full, prefix: string, rawVal: string) => {
    const val = rawVal.trim();
    const parts = splitCssValues(val);
    if (parts.length < 1 || parts.length > 4) return full;
    const [top, right, bottom, left] =
      parts.length === 1 ? [parts[0], parts[0], parts[0], parts[0]] :
      parts.length === 2 ? [parts[0], parts[1], parts[0], parts[1]] :
      parts.length === 3 ? [parts[0], parts[1], parts[2], parts[1]] :
      [parts[0], parts[1], parts[2], parts[3]];
    return `${prefix}top:${top};right:${right};bottom:${bottom};left:${left};inset:${val}`;
  });
}

function replaceColorMixToRgba(css: string): string {
  const mixRe =
    /color-mix\(\s*in\s+(?:oklab|oklch|srgb)\s*,\s*(var\(--([a-zA-Z0-9_-]+)\)|#[0-9a-fA-F]{3,8}|currentcolor)\s*([\d.]+)%\s*,\s*transparent\s*\)/gi;
  return css.replace(mixRe, (full, colorExpr: string, varName: string | undefined, pctRaw: string) => {
    const ratio = Number((Number(pctRaw) / 100).toFixed(4));
    if (varName) return `rgba(var(--${varName}-rgb),calc(var(--${varName}-a,1)*${ratio}))`;
    if (colorExpr.toLowerCase() === 'currentcolor') {
      return `rgba(var(--muted-foreground-rgb),${ratio})`;
    }
    const parsed = parseCssColor(colorExpr);
    if (!parsed) return full;
    return `rgba(${parsed.r},${parsed.g},${parsed.b},${Number((parsed.a * ratio).toFixed(4))})`;
  });
}

function appendColorMixFallbacks(css: string): string {
  const marker = '@supports (color:color-mix(in lab,red,red)){';
  let out = '';
  let cursor = 0;
  while (cursor < css.length) {
    const idx = css.indexOf(marker, cursor);
    if (idx === -1) {
      out += css.slice(cursor);
      break;
    }
    out += css.slice(cursor, idx);
    const bodyStart = idx + marker.length;
    const close = findMatchingBrace(css, bodyStart - 1);
    const pos = close === -1 ? css.length : close + 1;
    const block = css.slice(idx, pos);
    const inner = css.slice(bodyStart, pos - 1);
    const fallbackInner = replaceColorMixToRgba(inner);
    out += block;
    if (fallbackInner !== inner) {
      out += `@supports not (color:color-mix(in lab,red,red)){${fallbackInner}}`;
    }
    cursor = pos;
  }
  return out;
}

/**
 * 兼容华为/荣耀及老旧 Android 系统 WebView（Chromium 64–110）：
 * 展开 `@layer` 与 `@layer properties` 兜底，降级 `oklch()`、`color-mix()`、`translate:`、`inset:`、`overflow-x:clip` 与 `svh/dvh`。
 */
export function transformLegacyWebViewCss(source: string): string {
  const oklchRe = /oklch\(\s*([\d.]+)(%?)\s+([\d.]+)\s+([\d.]+)(?:deg)?(?:\s*\/\s*([\d.]+%?))?\s*\)/g;
  const colorVarRe = /(--[a-zA-Z0-9_-]+)\s*:\s*(#[0-9a-fA-F]{3,8}|rgba?\([^)]+\))(?=[;}])/g;
  const translateRuleRe = /([^{}@]+)\{([^{}]*translate\s*:\s*var\(--tw-translate-x\)\s*var\(--tw-translate-y\)[^{}]*)\}/g;
  const viewportUnitRe = /((?:min-|max-)?height\s*:\s*)([^;}]*(?:svh|dvh)[^;}]*)/g;

  let css = unwrapCssLayers(source);
  css = css.replace(oklchRe, (_m, lRaw, pct, cRaw, hRaw, aRaw) => {
    const L = pct === '%' ? Number(lRaw) / 100 : Number(lRaw);
    const C = Number(cRaw);
    const H = Number(hRaw);
    let alpha: string | undefined;
    if (aRaw) alpha = aRaw.endsWith('%') ? String(Number(aRaw.slice(0, -1)) / 100) : aRaw;
    return oklchToSrgb(L, C, H, alpha);
  });
  css = css.replace(colorVarRe, (full, name: string, val: string) => {
    const parsed = parseCssColor(val);
    if (!parsed) return full;
    return `${full};${name}-rgb:${parsed.r},${parsed.g},${parsed.b};${name}-a:${parsed.a}`;
  });
  css = appendColorMixFallbacks(css);
  css = expandInsetFallback(css);
  css = css.replace(/([;{])overflow-x\s*:\s*clip(?=[;}])/g, '$1overflow-x:hidden;overflow-x:clip');
  css = css.replace(viewportUnitRe, (_m, prop: string, val: string) => {
    const fallback = val.replace(/(?:svh|dvh)/g, 'vh');
    return `${prop}${fallback};${prop}${val}`;
  });
  const translateFallbacks: string[] = [];
  css.replace(translateRuleRe, (_m, selector: string) => {
    translateFallbacks.push(`${selector.trim()}{transform:translate(var(--tw-translate-x,0),var(--tw-translate-y,0))}`);
    return _m;
  });
  if (translateFallbacks.length) {
    css += `@supports not (translate:0){${translateFallbacks.join('')}}`;
  }
  return css;
}
