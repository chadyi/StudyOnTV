import assert from 'node:assert/strict';
import {
  canonicalBackupFingerprint,
  computeAutoBackupRetryDelayMs,
  extractBackupCounts,
  nextBackupBackoffAfterFailure,
  planRetentionPrune,
  resolveDeviceBackupKey,
  shouldRunAutoBackup,
  sortSnapshotsForDevice,
  type LocalBackupMeta,
} from './local-backup-policy.ts';

// 1. 周期判定与误清零防覆盖不变量
const t0 = 1_700_000_000_000;
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: t0, lastCheckAt: 0, lastSnapshotAt: 0, questionCount: 543 }),
  true,
  '首次无备份且设备有题时应立即触发基线备份',
);
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: t0, lastCheckAt: 0, lastSnapshotAt: 0, questionCount: 0 }),
  false,
  '设备被清空成 0 题时禁止自动落盘空快照',
);
assert.equal(
  shouldRunAutoBackup({ enabled: false, intervalHours: 24, nowMs: t0, lastCheckAt: 0, lastSnapshotAt: 0, questionCount: 100 }),
  false,
  '关闭开关后绝不触发自动备份',
);
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: t0 + 12 * 3_600_000, lastCheckAt: t0, lastSnapshotAt: t0, questionCount: 100 }),
  false,
  '未满周期不重复拉取备份',
);
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: t0 + 24 * 3_600_000, lastCheckAt: t0, lastSnapshotAt: t0, questionCount: 100 }),
  true,
  '到达周期后再次触发自动备份',
);

// 2. 规范化指纹必须忽略易变的 exportedAt/generatedAt，并捕获真实题库变更
const baseBackup = {
  format: 'studyontv-backup',
  version: 1,
  exportedAt: 1000,
  children: [{ id: 'c1', name: '小明' }],
  questions: [{ id: 'q1', q: '1+1=?' }],
};
const sameContentLater = {
  questions: [{ q: '1+1=?', id: 'q1' }],
  children: [{ name: '小明', id: 'c1' }],
  exportedAt: 9999999,
  generatedAt: 8888888,
  version: 1,
  format: 'studyontv-backup',
};
const modifiedContent = {
  ...baseBackup,
  questions: [...baseBackup.questions, { id: 'q2', q: '2+2=?' }],
};
assert.equal(canonicalBackupFingerprint(baseBackup), canonicalBackupFingerprint(sameContentLater));
assert.notEqual(canonicalBackupFingerprint(baseBackup), canonicalBackupFingerprint(modifiedContent));
assert.deepEqual(extractBackupCounts(modifiedContent), { childrenCount: 1, questionsCount: 2 });

// 3. 单设备滚动保留上限 + 跨设备互不挤占 + 设备排序优先当前设备
const makeMeta = (id: string, deviceKey: string, createdAt: number): LocalBackupMeta => ({
  id,
  deviceKey,
  deviceName: deviceKey,
  createdAt,
  updatedAt: createdAt,
  auto: true,
  childrenCount: 1,
  questionsCount: 50,
  rawBytes: 1024,
  storedBytes: 512,
  fingerprint: id,
});

const mixed = [
  makeMeta('a1', 'tv-a', 100),
  makeMeta('a2', 'tv-a', 200),
  makeMeta('a3', 'tv-a', 300),
  makeMeta('a4', 'tv-a', 400),
  makeMeta('a5', 'tv-a', 500),
  makeMeta('a6', 'tv-a', 600),
  makeMeta('b1', 'tv-b', 150),
];
const pruned = planRetentionPrune(mixed, 5, 15);
assert.deepEqual(pruned.removeIds, ['a1'], '单设备超出 5 份时只淘汰该设备最旧快照，不淘汰其他设备旧备份');
assert.equal(pruned.keep.some(i => i.id === 'b1'), true);

const sorted = sortSnapshotsForDevice(pruned.keep, 'tv-b');
assert.equal(sorted[0].id, 'b1', '当前设备备份排在最前，其他设备历史备份仍保留可见以便清空重装后恢复');

// 4. 远程代理回环地址不污染 deviceKey
assert.equal(resolveDeviceBackupKey({ name: '客厅电视', ip: '192.168.1.20', port: 8099 }, '127.0.0.1:43210'), '192.168.1.20:8099');
assert.equal(resolveDeviceBackupKey({ name: '客厅电视' }, '127.0.0.1:43210'), '客厅电视');

// 5. 自动备份失败必须进入指数退避，冷却期内绝不重复拉取压垮电视
assert.equal(computeAutoBackupRetryDelayMs(1), 10 * 60_000);
assert.equal(computeAutoBackupRetryDelayMs(2), 30 * 60_000);
assert.equal(computeAutoBackupRetryDelayMs(3), 120 * 60_000);
assert.equal(computeAutoBackupRetryDelayMs(4), 360 * 60_000);
assert.equal(computeAutoBackupRetryDelayMs(9), 360 * 60_000);
const fail1 = nextBackupBackoffAfterFailure(undefined, t0);
assert.equal(fail1.failures, 1);
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: t0 + 5 * 60_000, lastCheckAt: 0, lastSnapshotAt: 0, questionCount: 500, nextRetryAt: fail1.nextRetryAt }),
  false,
  '失败冷却期内禁止再次自动触发备份',
);
assert.equal(
  shouldRunAutoBackup({ enabled: true, intervalHours: 24, nowMs: fail1.nextRetryAt, lastCheckAt: 0, lastSnapshotAt: 0, questionCount: 500, nextRetryAt: fail1.nextRetryAt }),
  true,
  '退避窗口到期后才允许再次重试',
);

console.log('PASS local-backup-policy: schedule, backoff, zero-wipe guard, canonical dedup and per-device retention');
