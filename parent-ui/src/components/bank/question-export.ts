/** 题库导出辅助：按全部、单题库或选中题目组装兼容导入格式与文件名。 */

export type QuestionExportScope =
  | { kind: 'all' }
  | { kind: 'bank'; bank: string }
  | { kind: 'selected'; bank?: string; count: number };

const MEDIA_PREFIX = '/api/media/';

/** 清洗题库名为跨平台安全的文件名片段，保留中英文与数字。 */
export function sanitizeExportFilenamePart(raw: string): string {
  return String(raw || '')
    .trim()
    .replace(/[<>:"/\\|?*\u0000-\u001f]+/g, '-')
    .replace(/\s+/g, '-')
    .replace(/-+/g, '-')
    .replace(/^[-.]+|[-.]+$/g, '')
    .slice(0, 48);
}

export function buildQuestionExportFilename(scope: QuestionExportScope): string {
  if (scope.kind === 'all') return 'studyontv-bank.json';
  if (scope.kind === 'bank') {
    const safe = sanitizeExportFilenamePart(scope.bank);
    return safe ? `studyontv-bank-${safe}.json` : 'studyontv-bank.json';
  }
  const safeBank = scope.bank ? sanitizeExportFilenamePart(scope.bank) : '';
  const count = Math.max(1, Math.round(Number(scope.count) || 0));
  return safeBank ? `studyontv-bank-${safeBank}-selected-${count}.json` : `studyontv-selected-${count}.json`;
}

export function buildBankExportPath(bank?: string | null): string {
  const params = new URLSearchParams({
    all: '1',
    limit: '50000',
    inlineMedia: '1',
  });
  const trimmed = typeof bank === 'string' ? bank.trim() : '';
  if (trimmed && trimmed !== 'all') params.set('bank', trimmed);
  return '/api/questions?' + params.toString();
}

/** 检测题目是否引用设备本地媒体路径；有本地媒体时需走 inlineMedia=1 打包成自包含 Data URL。 */
export function hasLocalMediaRef(q: any): boolean {
  if (!q || typeof q !== 'object') return false;
  if (typeof q.image === 'string' && q.image.trim().startsWith(MEDIA_PREFIX)) return true;
  if (Array.isArray(q.images) && q.images.some((u: any) => typeof u === 'string' && u.trim().startsWith(MEDIA_PREFIX))) {
    return true;
  }
  if (
    Array.isArray(q.optionImages) &&
    q.optionImages.some((u: any) => typeof u === 'string' && u.trim().startsWith(MEDIA_PREFIX))
  ) {
    return true;
  }
  return false;
}

export function pickQuestionsByIds(items: any[], ids: string[]): any[] {
  if (!Array.isArray(items) || !Array.isArray(ids) || !ids.length) return [];
  const wanted = new Set(ids);
  const seen = new Set<string>();
  const out: any[] = [];
  for (const item of items) {
    const id = item?.id;
    if (typeof id !== 'string' || !wanted.has(id) || seen.has(id)) continue;
    seen.add(id);
    out.push(item);
  }
  return out;
}

export function formatExportQuestions(rawItems: any[], extractImages: (q: any) => string[]): any[] {
  return (rawItems || []).map((q: any) => {
    const item: any = { ...q };
    const imgs = extractImages(q);
    if (imgs.length) {
      item.images = imgs;
      item.image = imgs[0];
    }
    if (Array.isArray(q.optionImages) && q.optionImages.some(Boolean)) {
      item.optionImages = q.optionImages;
    }
    item.enabled = q.enabled !== false;
    return item;
  });
}
