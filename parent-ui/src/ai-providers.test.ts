import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

// 直接解析源码：ai-providers.ts 依赖 @/i18n 别名，node 无法直接 import；同时校验它与 Android runtime 预设一致。
const ts = readFileSync(new URL('./ai-providers.ts', import.meta.url), 'utf8');
const kt = readFileSync(new URL('../../app/native/runtime/src/main/java/com/studyontv/runtime/RuntimeAiProtocol.kt', import.meta.url), 'utf8');
const preview = readFileSync(new URL('./dev-preview.ts', import.meta.url), 'utf8');

type Row = { id: string; baseUrl: string; model: string; visionModel: string; keyUrl: string };

function fromTs(src: string): Row[] {
  return src.split('\n').filter((l) => /^\s*\{id:'/.test(l)).map((l) => {
    const f = (k: string) => (l.match(new RegExp(`${k}:'([^']*)'`)) ?? [])[1] ?? '';
    return { id: f('id'), baseUrl: f('baseUrl'), model: f('model'), visionModel: f('visionModel'), keyUrl: f('keyUrl') };
  });
}

function fromKt(src: string): Row[] {
  return src.split('\n').filter((l) => /^\s*p\("/.test(l)).map((l) => {
    const args = [...l.matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1]);
    return { id: args[0], baseUrl: args[2] ?? '', model: args[3] ?? '', visionModel: args[4] ?? '', keyUrl: args[6] ?? '' };
  });
}

const tsRows = fromTs(ts);
const ktRows = fromKt(kt);
assert.ok(tsRows.length >= 10, 'parent-ui 预设解析失败');
assert.deepEqual(tsRows, ktRows, 'parent-ui 与 Android runtime 的服务商预设必须一致');

// AI/ML API 预设：OpenAI 兼容接口，紧跟 OpenRouter，custom 仍在最后。
const ids = tsRows.map((r) => r.id);
const aiml = tsRows.find((r) => r.id === 'aimlapi');
assert.ok(aiml, '缺少 aimlapi 预设');
assert.equal(ids.indexOf('aimlapi'), ids.indexOf('openrouter') + 1);
assert.equal(ids[ids.length - 1], 'custom');
const base = new URL(aiml.baseUrl);
assert.equal(base.protocol, 'https:');
assert.equal(base.hostname, 'api.aimlapi.com', 'API Key 只应发往 api.aimlapi.com');
assert.equal(base.pathname, '/v1');
assert.equal(new URL(aiml.keyUrl).hostname, 'aimlapi.com');
assert.ok(aiml.model && aiml.visionModel);
assert.match(ts, /\{id:'aimlapi',name:'AI\/ML API',/);
assert.match(kt, /p\("aimlapi", "AI\/ML API", /);

// 默认值不变：新增预设不影响已配置用户与默认 DeepSeek。
assert.equal(ids[0], 'deepseek');
assert.match(preview, /mode:'manual',passScore:60,provider:'deepseek',endpoint:'https:\/\/api\.deepseek\.com\/v1'/);

console.log('ai-providers tests passed');
