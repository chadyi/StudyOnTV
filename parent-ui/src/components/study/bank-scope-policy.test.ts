import assert from 'node:assert/strict';
import {
  effectiveSelectedBanks,
  nextQuizBanksAfterToggle,
  planAutoIncludeBanks,
  toggleQuickFilterChip,
} from './bank-scope-policy.ts';

// 多孩模式 + 当前孩子原本为全库（quizBanks=[]），即使 prevAllBanks 未传或为空，只要拿到设备当前题库就不能只留新增题库
assert.deepEqual(
  planAutoIncludeBanks({
    existing: [],
    addedBanks: ['看图写话'],
    prevAllBanks: undefined,
    currentAllBanks: ['一年级语文', '一年级数学', '看图写话'],
    multiChild: true,
  }),
  ['一年级语文', '一年级数学', '看图写话'],
);

assert.deepEqual(
  planAutoIncludeBanks({
    existing: [],
    addedBanks: ['看图写话'],
    prevAllBanks: [],
    currentAllBanks: ['一年级语文', '看图写话'],
    multiChild: true,
  }),
  ['一年级语文', '看图写话'],
);

// 既无 prevAllBanks 又拉不到 currentAllBanks 时，绝不覆盖 quizBanks，避免静默关掉其他旧库
assert.equal(
  planAutoIncludeBanks({
    existing: [],
    addedBanks: ['看图写话'],
    prevAllBanks: undefined,
    currentAllBanks: undefined,
    multiChild: true,
  }),
  null,
);

// 多孩模式 + 当前孩子已有显式题库列表：只追加新库，绝不把另一个孩子的题库混进来
assert.deepEqual(
  planAutoIncludeBanks({
    existing: ['一年级语文'],
    addedBanks: ['看图写话'],
    prevAllBanks: ['一年级语文', '五年级英语'],
    currentAllBanks: ['一年级语文', '五年级英语', '看图写话'],
    multiChild: true,
  }),
  ['一年级语文', '看图写话'],
);

// 多孩模式 + quizBanks 里只剩已删旧库（后端等效于全库）：并入全部现存库，避免突然锁死在单一新库
assert.deepEqual(
  planAutoIncludeBanks({
    existing: ['已删题库'],
    addedBanks: ['看图写话'],
    prevAllBanks: ['一年级数学'],
    currentAllBanks: ['一年级数学', '看图写话'],
    multiChild: true,
  }),
  ['一年级数学', '看图写话'],
);

// 单孩模式 + 默认全库：继续保持全库（无需写入显式列表）
assert.equal(
  planAutoIncludeBanks({
    existing: [],
    addedBanks: ['看图写话'],
    prevAllBanks: ['一年级数学'],
    currentAllBanks: ['一年级数学', '看图写话'],
    multiChild: false,
  }),
  null,
);

// 切换题库开关：禁止关掉最后一个启用题库；多孩模式全开时仍保留显式列表
assert.equal(
  nextQuizBanksAfterToggle({
    bank: '看图写话',
    checked: false,
    quizBanks: ['看图写话'],
    allBanks: ['看图写话', '一年级数学'],
    multiChild: true,
  }),
  null,
);
assert.deepEqual(
  nextQuizBanksAfterToggle({
    bank: '一年级数学',
    checked: true,
    quizBanks: ['看图写话'],
    allBanks: ['看图写话', '一年级数学'],
    multiChild: true,
  }),
  ['看图写话', '一年级数学'],
);
assert.deepEqual(effectiveSelectedBanks(['A', '已删'], ['A', 'B']), ['A']);
assert.deepEqual(toggleQuickFilterChip([], '语文', ['语文', '数学']), ['语文']);
assert.deepEqual(toggleQuickFilterChip(['语文'], '数学', ['语文', '数学']), []);

console.log('PASS bank-scope-policy');
