import assert from 'node:assert/strict';
import test from 'node:test';
import {
  filterMarketBanks,
  inferMarketStage,
  listMarketStages,
  listMarketSubjects,
  sortMarketBanks,
} from './bank-market-category.ts';

const sampleBanks = [
  { name: '八年级数学', level: '八年级', subject: '数学', url: 'u1' },
  { name: '初中物理', level: '初中', subject: '物理', url: 'u2' },
  { name: '学前启蒙 · 拼音', level: '学前', subject: '语文', url: 'u3' },
  { name: '小学数学 · 4-6年级', level: '小学高年级', subject: '数学', url: 'u4' },
  { name: '小学数学 · 1-3年级', level: '小学低年级', subject: '数学', url: 'u5b' },
  { name: '小学语文 · 低年级', level: '小学低年级', subject: '语文', url: 'u5' },
  { name: '七年级数学', level: '七年级', subject: '数学', url: 'u6' },
  { name: '编程思维入门', level: '', subject: '编程', url: 'u7' },
];

test('在线题库学段归纳与升序排列', () => {
  assert.equal(inferMarketStage({ level: '学前' }), 'preschool');
  assert.equal(inferMarketStage({ level: '小学低年级' }), 'primary');
  assert.equal(inferMarketStage({ level: '九年级' }), 'middle');
  assert.equal(inferMarketStage({ level: '高二' }), 'high');
  assert.equal(inferMarketStage({ level: '', name: '通用趣味常识' }), 'other');

  const sorted = sortMarketBanks(sampleBanks);
  assert.deepEqual(
    sorted.map(b => b.url),
    ['u3', 'u5', 'u5b', 'u4', 'u6', 'u1', 'u2', 'u7'],
  );
});

test('在线题库按学段联动学科并筛选', () => {
  assert.deepEqual(listMarketStages(sampleBanks), [
    { stage: 'preschool', count: 1 },
    { stage: 'primary', count: 3 },
    { stage: 'middle', count: 3 },
    { stage: 'other', count: 1 },
  ]);

  assert.deepEqual(listMarketSubjects(sampleBanks, 'primary'), ['语文', '数学']);
  assert.deepEqual(listMarketSubjects(sampleBanks, 'middle'), ['数学', '物理']);

  const filtered = filterMarketBanks(sortMarketBanks(sampleBanks), 'middle', '数学');
  assert.deepEqual(
    filtered.map(b => b.url),
    ['u6', 'u1'],
  );
});
