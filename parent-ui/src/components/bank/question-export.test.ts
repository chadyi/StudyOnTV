import assert from 'node:assert/strict';
import test from 'node:test';
import {
  buildBankExportPath,
  buildQuestionExportFilename,
  formatExportQuestions,
  hasLocalMediaRef,
  pickQuestionsByIds,
  sanitizeExportFilenamePart,
} from './question-export.ts';

test('单题库与选中题目导出文件名清洗与编码', () => {
  assert.equal(buildQuestionExportFilename({ kind: 'all' }), 'studyontv-bank.json');
  assert.equal(
    buildQuestionExportFilename({ kind: 'bank', bank: '三年级数学 / 错题:上册' }),
    'studyontv-bank-三年级数学-错题-上册.json',
  );
  assert.equal(buildQuestionExportFilename({ kind: 'bank', bank: '///...' }), 'studyontv-bank.json');
  assert.equal(
    buildQuestionExportFilename({ kind: 'selected', bank: '语文古诗', count: 12 }),
    'studyontv-bank-语文古诗-selected-12.json',
  );
  assert.equal(
    buildQuestionExportFilename({ kind: 'selected', count: 3 }),
    'studyontv-selected-3.json',
  );
  assert.equal(sanitizeExportFilenamePart('  a  b  ').length, 3);
  assert.equal(
    buildBankExportPath('数学 1+1'),
    '/api/questions?all=1&limit=50000&inlineMedia=1&bank=%E6%95%B0%E5%AD%A6+1%2B1',
  );
  assert.equal(buildBankExportPath('all'), '/api/questions?all=1&limit=50000&inlineMedia=1');
});

test('选中题目导出保留顺序去重并正确识别本地媒体引用', () => {
  const items = [
    { id: 'q1', q: '1+1', image: '/api/media/abc.png' },
    { id: 'q2', q: '2+2', optionImages: ['', '/api/media/opt.webp'] },
    { id: 'q3', q: '3+3', image: 'https://example.com/a.png', enabled: false },
  ];
  assert.equal(hasLocalMediaRef(items[0]), true);
  assert.equal(hasLocalMediaRef(items[1]), true);
  assert.equal(hasLocalMediaRef(items[2]), false);

  const picked = pickQuestionsByIds(items, ['q3', 'q1', 'q3', 'missing']);
  assert.deepEqual(
    picked.map(x => x.id),
    ['q1', 'q3'],
  );

  const formatted = formatExportQuestions(picked, q => (q.image ? [q.image] : []));
  assert.equal(formatted[0].enabled, true);
  assert.deepEqual(formatted[0].images, ['/api/media/abc.png']);
  assert.equal(formatted[1].enabled, false);
});
