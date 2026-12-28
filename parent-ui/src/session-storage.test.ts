import assert from 'node:assert/strict';
import {
  SESSION_STORAGE_KEY,
  forgetHostSession,
  restoreInitialSession,
  saveHostSession,
} from './session-storage.ts';

const store = new Map<string, string>();
(globalThis as any).localStorage = {
  getItem: (key: string) => (store.has(key) ? store.get(key)! : null),
  setItem: (key: string, value: string) => {
    store.set(key, String(value));
  },
  removeItem: (key: string) => {
    store.delete(key);
  },
};

const host = '192.168.1.9:8099';
const loc = { host, protocol: 'http:', port: '8099', pathname: '/admin/' };
let nativeToken = '';
let failSave = false;
(globalThis as any).window = {
  StudyOnTVParent: {
    getSavedToken: () => nativeToken,
    saveToken: (token: string) => {
      if (failSave) throw new Error('keystore unavailable');
      nativeToken = token;
    },
  },
};

// 原生存储生效时必须清掉旧版本遗留的 localStorage 明文副本。
store.set(SESSION_STORAGE_KEY, JSON.stringify({ host, token: 'legacy' }));
store.set('sotv-panel-sessions', JSON.stringify({ [host]: 'legacy' }));
saveHostSession(host, 'native-token');
assert.equal(nativeToken, 'native-token');
assert.equal(store.get(SESSION_STORAGE_KEY), undefined);
assert.equal(store.get('sotv-panel-sessions'), '{}');

// 原生加密写入失败时不能向 localStorage 退回明文。
failSave = true;
store.set('sotv-panel-sessions', JSON.stringify({ [host]: 'old-plain' }));
saveHostSession(host, 'should-not-leak');
assert.equal(store.get(SESSION_STORAGE_KEY), undefined);
assert.equal(JSON.parse(store.get('sotv-panel-sessions') || '{}')[host], undefined);
failSave = false;

// 恢复时以原生存储为唯一来源，并清掉旧明文；旧明文只在原生为空时迁移一次。
nativeToken = 'fresh';
store.set('sotv-panel-sessions', JSON.stringify({ [host]: 'stale-plain' }));
let restored = restoreInitialSession(loc);
assert.deepEqual(restored, { host, token: 'fresh' });
assert.equal(JSON.parse(store.get('sotv-panel-sessions') || '{}')[host], undefined);

nativeToken = '';
store.set('sotv-panel-sessions', JSON.stringify({ [host]: 'legacy-to-migrate' }));
restored = restoreInitialSession(loc);
assert.deepEqual(restored, { host, token: 'legacy-to-migrate' });
assert.equal(nativeToken, 'legacy-to-migrate');
assert.equal(JSON.parse(store.get('sotv-panel-sessions') || '{}')[host], undefined);

forgetHostSession(host);
assert.equal(nativeToken, '');
console.log('session storage tests passed');
