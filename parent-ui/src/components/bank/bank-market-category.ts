/** 在线题库市场的学段与学科分类归纳、排序和筛选。 */

export type MarketStage = 'preschool' | 'primary' | 'middle' | 'high' | 'other';
export type MarketStageFilter = 'all' | MarketStage;

export interface MarketBankItem {
  name?: string;
  level?: string;
  subject?: string;
  category?: string;
  count?: number;
  url?: string;
  [key: string]: any;
}

export const MARKET_STAGE_ORDER: readonly MarketStage[] = [
  'preschool',
  'primary',
  'middle',
  'high',
  'other',
];

const SUBJECT_ORDER = [
  '语文',
  '数学',
  '英语',
  '物理',
  '化学',
  '生物',
  '地理',
  '历史',
  '科学',
  '道德与法治',
  '政治',
  '常识',
  '综合',
];

function matchStageText(raw: string): MarketStage | null {
  const text = raw.trim();
  if (!text) return null;
  if (/学前|幼儿|启蒙|大班|中班|小班|preschool|kindergarten/i.test(text)) return 'preschool';
  if (/小学|[一二三四五六1-6]年级|primary|elementary|grade\s*[1-6]\b/i.test(text)) return 'primary';
  if (/初中|初[一二三]|[七八九7-9]年级|中考|middle|junior/i.test(text)) return 'middle';
  if (/高中|高[一二三]|高考|high\s*school|grade\s*1[0-2]\b/i.test(text)) return 'high';
  return null;
}

export function inferMarketStage(bank: MarketBankItem): MarketStage {
  return (
    matchStageText(String(bank?.level || '')) ||
    matchStageText(String(bank?.category || '')) ||
    matchStageText(String(bank?.name || '')) ||
    'other'
  );
}

function inferGradeRank(bank: MarketBankItem): number {
  const text = `${bank?.level || ''} ${bank?.name || ''}`;
  if (/小学低年级|1-3年级/.test(text)) return 35;
  if (/小学高年级|4-6年级/.test(text)) return 65;
  if (/一年级|(^|[^0-9-])1年级/.test(text)) return 10;
  if (/二年级|(^|[^0-9-])2年级/.test(text)) return 20;
  if (/三年级|(^|[^0-9-])3年级/.test(text)) return 30;
  if (/四年级|(^|[^0-9-])4年级/.test(text)) return 40;
  if (/五年级|(^|[^0-9-])5年级/.test(text)) return 50;
  if (/六年级|(^|[^0-9-])6年级/.test(text)) return 60;
  if (/小学/.test(text)) return 69;
  if (/七年级|初一|7年级/.test(text)) return 70;
  if (/八年级|初二|8年级/.test(text)) return 80;
  if (/九年级|初三|9年级/.test(text)) return 90;
  if (/初中/.test(text)) return 99;
  if (/高一/.test(text)) return 110;
  if (/高二/.test(text)) return 120;
  if (/高三/.test(text)) return 130;
  if (/高中/.test(text)) return 139;
  return 200;
}

function subjectRank(subject: string): number {
  const idx = SUBJECT_ORDER.indexOf(subject);
  return idx >= 0 ? idx : SUBJECT_ORDER.length + 100;
}

export function sortMarketBanks<T extends MarketBankItem>(banks: T[]): T[] {
  return banks
    .map((bank, index) => ({
      bank,
      index,
      stageRank: MARKET_STAGE_ORDER.indexOf(inferMarketStage(bank)),
      gradeRank: inferGradeRank(bank),
      subj: String(bank?.subject || '').trim(),
    }))
    .sort((a, b) => {
      if (a.stageRank !== b.stageRank) return a.stageRank - b.stageRank;
      if (a.gradeRank !== b.gradeRank) return a.gradeRank - b.gradeRank;
      const sa = subjectRank(a.subj);
      const sb = subjectRank(b.subj);
      if (sa !== sb) return sa - sb;
      if (a.subj !== b.subj) return a.subj.localeCompare(b.subj, 'zh-CN');
      return a.index - b.index;
    })
    .map(entry => entry.bank);
}

export function listMarketStages(banks: MarketBankItem[]): { stage: MarketStage; count: number }[] {
  const counts = new Map<MarketStage, number>();
  for (const bank of banks) {
    const stage = inferMarketStage(bank);
    counts.set(stage, (counts.get(stage) || 0) + 1);
  }
  return MARKET_STAGE_ORDER.filter(stage => (counts.get(stage) || 0) > 0).map(stage => ({
    stage,
    count: counts.get(stage) || 0,
  }));
}

export function listMarketSubjects(banks: MarketBankItem[], stage: MarketStageFilter): string[] {
  const seen = new Set<string>();
  for (const bank of banks) {
    if (stage !== 'all' && inferMarketStage(bank) !== stage) continue;
    const subj = String(bank?.subject || '').trim();
    if (subj) seen.add(subj);
  }
  return Array.from(seen).sort((a, b) => {
    const ra = subjectRank(a);
    const rb = subjectRank(b);
    if (ra !== rb) return ra - rb;
    return a.localeCompare(b, 'zh-CN');
  });
}

export function filterMarketBanks<T extends MarketBankItem>(
  banks: T[],
  stage: MarketStageFilter,
  subject: string,
): T[] {
  return banks.filter(bank => {
    if (stage !== 'all' && inferMarketStage(bank) !== stage) return false;
    if (subject !== 'all' && String(bank?.subject || '').trim() !== subject) return false;
    return true;
  });
}
