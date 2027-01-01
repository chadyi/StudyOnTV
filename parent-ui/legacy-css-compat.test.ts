import assert from 'node:assert/strict';
import { transformLegacyWebViewCss, unwrapCssLayers } from './legacy-css-compat.ts';

// 1. 展开所有 @layer 块、移除空声明，且不误伤字符串与注释内的 @layer / 花括号
{
  const input = [
    '@layer theme, base, components, utilities;',
    '@layer properties{@supports ((-webkit-hyphens:none)){*,:before,:after{--tw-border-style:solid}}}',
    '@layer base{button{border:0;content:"@layer {keep}"}}',
    '@layer components;',
    "@layer utilities{.[\\&_svg\\:not\\(\\[class\\*\\=\\'size-\\'\\]\\)]\\:size-4 svg{width:1rem}.before\\:content-\\[\\\"\\\"\\]:before{--tw-content:\"\"}@media(min-width:48rem){.md\\:flex{display:flex}}.p-4{padding:1rem}}",
  ].join('');
  const out = unwrapCssLayers(input);
  const withoutStrings = out.replace(/"(?:\\.|[^"\\])*"/g, '');
  assert.ok(!withoutStrings.includes('@layer'), '不应残留 @layer 块');
  assert.ok(!out.includes('-webkit-hyphens'), '@layer properties 内的 Safari 专属 @supports 应展开供旧 Chromium 使用');
  assert.ok(out.includes('*,:before,:after{--tw-border-style:solid}'));
  assert.ok(out.includes('content:"@layer {keep}"'), '字符串内的 @layer 与花括号必须原样保留');
  assert.ok(out.includes(".before\\:content-\\[\\\"\\\"\\]:before"), '选择器内的转义引号不能打断 @layer 展开');
  assert.ok(out.indexOf('button{border:0') < out.indexOf('.p-4{padding:1rem}'), '必须保持 base 在 utilities 之前的级联顺序');
}

// 2. inset 含 min()/calc() 空格参数时正确拆分为 top/right/bottom/left 兜底，并保留 overflow-x:hidden 兜底
{
  const input = '@layer base{html{overflow-x:clip}[data-button]:after{content:"";inset:min(0px,50% - 22px) 0}}';
  const out = transformLegacyWebViewCss(input);
  assert.ok(out.includes('overflow-x:hidden;overflow-x:clip'));
  assert.ok(out.includes('top:min(0px,50% - 22px);right:0;bottom:min(0px,50% - 22px);left:0;inset:min(0px,50% - 22px) 0'));
}

// 3. oklch / color-mix / translate / svh 降级在展开 @layer 后依然生效
{
  const input = [
    '@layer theme{:root{--primary:oklch(0.6 0.15 240)}}',
    '@layer utilities{body{min-height:100svh}.t{translate:var(--tw-translate-x) var(--tw-translate-y)}',
    '@supports (color:color-mix(in lab,red,red)){.bg{background:color-mix(in oklab,var(--primary) 50%,transparent)}}}',
  ].join('');
  const out = transformLegacyWebViewCss(input);
  assert.ok(!out.includes('@layer'));
  assert.ok(!out.includes('oklch('));
  assert.ok(out.includes('--primary-rgb:'));
  assert.ok(out.includes('min-height:100vh;min-height:100svh'));
  assert.ok(out.includes('@supports not (color:color-mix(in lab,red,red)){.bg{background:rgba(var(--primary-rgb),calc(var(--primary-a,1)*0.5))}}'));
  assert.ok(out.includes('@supports not (translate:0){.t{transform:translate(var(--tw-translate-x,0),var(--tw-translate-y,0))}}'));
}

console.log('legacy-css-compat.test.ts PASS');
