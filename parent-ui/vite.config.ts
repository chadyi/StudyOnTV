import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath, URL } from 'node:url';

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

/** 将 Tailwind v4 内置色板的 oklch() 降级为标准 sRGB，兼容华为/老旧 Android WebView（Chromium < 111） */
function compatOklchCss(): Plugin {
  const re = /oklch\(\s*([\d.]+)(%?)\s+([\d.]+)\s+([\d.]+)(?:deg)?(?:\s*\/\s*([\d.]+%?))?\s*\)/g;
  return {
    name: 'compat-oklch-css',
    enforce: 'post',
    generateBundle(_options, bundle) {
      for (const asset of Object.values(bundle)) {
        if (asset.type === 'asset' && asset.fileName.endsWith('.css') && typeof asset.source === 'string') {
          asset.source = asset.source.replace(re, (_m, lRaw, pct, cRaw, hRaw, aRaw) => {
            const L = pct === '%' ? Number(lRaw) / 100 : Number(lRaw);
            const C = Number(cRaw);
            const H = Number(hRaw);
            let alpha: string | undefined;
            if (aRaw) alpha = aRaw.endsWith('%') ? String(Number(aRaw.slice(0, -1)) / 100) : aRaw;
            return oklchToSrgb(L, C, H, alpha);
          });
        }
      }
    },
  };
}

export default defineConfig({
  base: './',
  plugins: [react(), tailwindcss(), compatOklchCss()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  build: {
    outDir: '../admin',
    emptyOutDir: true,
    sourcemap: false,
    target: 'es2020',
    cssTarget: 'chrome95',
  },
  server: { proxy: { '/api': 'http://127.0.0.1:8099' } },
});
