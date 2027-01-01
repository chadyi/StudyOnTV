import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath, URL } from 'node:url';
import { transformLegacyWebViewCss } from './legacy-css-compat.ts';

function compatLegacyWebViewCss(): Plugin {
  return {
    name: 'compat-legacy-webview-css',
    enforce: 'post',
    generateBundle(_options, bundle) {
      for (const asset of Object.values(bundle)) {
        if (asset.type !== 'asset' || !asset.fileName.endsWith('.css') || typeof asset.source !== 'string') {
          continue;
        }
        const transformed = transformLegacyWebViewCss(asset.source);
        const withoutStrings = transformed.replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'/g, '');
        if (/(^|[^A-Za-z0-9_-])@layer[\s{;]/.test(withoutStrings)) {
          this.error(`CSS bundle ${asset.fileName} still contains @layer after legacy WebView transform`);
        }
        asset.source = transformed;
      }
    },
  };
}

export default defineConfig({
  base: './',
  plugins: [react(), tailwindcss(), compatLegacyWebViewCss()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  build: {
    outDir: '../admin',
    emptyOutDir: true,
    sourcemap: false,
    // 兼容 Android 8/9/10 老旧系统 WebView（Chromium 69–79 不支持可选链 ?. 和空值合并 ??）
    target: 'chrome64',
    cssTarget: 'chrome95',
  },
  server: { proxy: { '/api': 'http://127.0.0.1:8099' } },
});
