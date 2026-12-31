import assert from 'node:assert/strict';
import {
  COMMUNITY_BADGE_STORAGE_KEY,
  COMMUNITY_COOKIE_NAME,
  evaluateStudyBadges,
  fetchDeviceCommunityState,
  grantCommunityBadge,
  hasCommunityBadge,
  isCommunityPromptSnoozed,
  pickHeroBadge,
  saveDeviceCommunityState,
  shouldAutoPromptCommunityJoin,
  snoozeCommunityPrompt,
} from './study-badges.ts';

function memoryStorage() {
  const map = new Map<string, string>();
  return {
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    setItem: (k: string, v: string) => { map.set(k, v); },
    removeItem: (k: string) => { map.delete(k); },
  };
}

// 1. 弹窗核心不变量：(a) 无徽章时弹出；(b) 有徽章后永久不再弹出；EU 本地版恒不弹出
assert.equal(shouldAutoPromptCommunityJoin({ hasBadge: false, localOnly: false, snoozedInSession: false }), true);
assert.equal(shouldAutoPromptCommunityJoin({ hasBadge: true, localOnly: false, snoozedInSession: false }), false);
assert.equal(shouldAutoPromptCommunityJoin({ hasBadge: false, localOnly: true, snoozedInSession: false }), false);
assert.equal(shouldAutoPromptCommunityJoin({ hasBadge: false, localOnly: false, snoozedInSession: true }), false);

// 2. 持久化读写与会话暂缓互不干扰
const local = memoryStorage();
const sess = memoryStorage();
assert.equal(hasCommunityBadge(local), false);
assert.equal(isCommunityPromptSnoozed(sess), false);
snoozeCommunityPrompt(sess);
assert.equal(isCommunityPromptSnoozed(sess), true);
assert.equal(hasCommunityBadge(local), false);

grantCommunityBadge(local, 1700000000000);
assert.equal(hasCommunityBadge(local), true);
assert.equal(shouldAutoPromptCommunityJoin({ hasBadge: hasCommunityBadge(local), localOnly: false, snoozedInSession: false }), false);

// 异常/损坏数据不会误判为已拥有或抛错
local.setItem(COMMUNITY_BADGE_STORAGE_KEY, '{broken');
assert.equal(hasCommunityBadge(local), false);

// 2b. 稍后再说持久写入 localStorage，且跨随机远程端口通过 host Cookie 兜底恢复
const local2 = memoryStorage();
const sess2 = memoryStorage();
snoozeCommunityPrompt(sess2, local2);
const freshSession = memoryStorage();
assert.equal(isCommunityPromptSnoozed(freshSession, local2), true);
assert.equal(hasCommunityBadge(memoryStorage(), `${COMMUNITY_COOKIE_NAME}=joined`), true);
assert.equal(isCommunityPromptSnoozed(memoryStorage(), memoryStorage(), `${COMMUNITY_COOKIE_NAME}=dismissed`), true);
assert.equal(isCommunityPromptSnoozed(memoryStorage(), memoryStorage(), `${COMMUNITY_COOKIE_NAME}=joined`), true);

// 2c. 设备端 KV 接口正常同步、404 降级兼容旧内核、临时网络错误标记防误弹
const okState = await fetchDeviceCommunityState(async () => ({ ok: true, joined: true, dismissed: true }));
assert.deepEqual(okState, { supported: true, joined: true, dismissed: true });

const legacyState = await fetchDeviceCommunityState(async () => {
  const err: any = new Error('not found');
  err.status = 404;
  throw err;
});
assert.deepEqual(legacyState, { supported: false, joined: false, dismissed: false });

const netErrState = await fetchDeviceCommunityState(async () => {
  throw new Error('timeout');
});
assert.equal(netErrState.transientError, true);

let putBody: unknown = null;
await saveDeviceCommunityState(async (_p, _m, body) => { putBody = body; return { ok: true }; }, { joined: true });
assert.deepEqual(putBody, { joined: true });

// 3. 学习里程碑边界评定
const fresh = evaluateStudyBadges({ hasCommunityBadge: false, totalAnswered: 0, streakDays: 0, wrongCount: 0, accuracyPercent: 100 });
assert.equal(fresh.every(b => !b.unlocked), true);

const mid = evaluateStudyBadges({
  hasCommunityBadge: true,
  streakDays: 7,
  weekAnswered: 18,
  totalAnswered: 18,
  wrongCount: 2,
  accuracyPercent: 92,
  accuracySample: 18,
});
assert.equal(mid.find(b => b.id === 'community')?.unlocked, true);
assert.equal(mid.find(b => b.id === 'starter')?.unlocked, true);
assert.equal(mid.find(b => b.id === 'streak7')?.unlocked, true);
assert.equal(mid.find(b => b.id === 'accuracy90')?.unlocked, true);
assert.equal(mid.find(b => b.id === 'century')?.unlocked, false);
assert.equal(mid.find(b => b.id === 'wrongClear')?.unlocked, false);
assert.equal(pickHeroBadge(mid).id, 'streak7');

// 样本不足 10 题时，即使正确率 100% 也不解锁精准达人
const lowSample = evaluateStudyBadges({ hasCommunityBadge: false, totalAnswered: 5, accuracyPercent: 100, wrongCount: 0 });
assert.equal(lowSample.find(b => b.id === 'accuracy90')?.unlocked, false);
assert.equal(lowSample.find(b => b.id === 'wrongClear')?.unlocked, true);

console.log('PASS study-badges: join prompt invariants, localOnly guard, storage resilience and milestone bounds');
