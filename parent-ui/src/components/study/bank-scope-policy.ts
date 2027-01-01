/** 从当前孩子的 quizBanks 中过滤出仍然存在于题库表的项；空数组表示全部题库生效（与后端 effectiveBanks 一致）。 */
export function effectiveSelectedBanks(quizBanks: string[], allBanks: string[]): string[] {
  return quizBanks.filter(bank => allBanks.includes(bank));
}

/**
 * 切换单个题库开关后的下一份 quizBanks（返回 null 表示试图关掉最后一个启用题库，应阻止）：
 * - 禁止关闭最后一个启用题库（防止空数组意外放开全部题库）；
 * - 多孩模式下始终保存显式题库列表，防止新导入题库串入其他孩子。
 */
export function nextQuizBanksAfterToggle({
  bank,
  checked,
  quizBanks,
  allBanks,
  multiChild,
}: {
  bank: string;
  checked: boolean;
  quizBanks: string[];
  allBanks: string[];
  multiChild: boolean;
}): string[] | null {
  const active = effectiveSelectedBanks(quizBanks, allBanks);
  const current = active.length === 0 ? [...allBanks] : [...active];
  const next = checked
    ? Array.from(new Set([...current, bank]))
    : current.filter(item => item !== bank);
  if (next.length === 0) return null;
  if (multiChild) return next;
  const isAll = allBanks.length > 0 && allBanks.every(item => next.includes(item));
  return isAll ? [] : next;
}

/** 年级 / 学科快速筛选 chip 切换逻辑：点击「全部」清空；从「全部」点某一项时单选该项。 */
export function toggleQuickFilterChip(
  selected: string[],
  value: string,
  allValues: string[],
): string[] {
  if (!value) return [];
  if (selected.length === 0) return [value];
  if (selected.includes(value)) {
    return selected.filter(item => item !== value);
  }
  const next = [...selected, value];
  const isAll = allValues.length > 0 && allValues.every(item => next.includes(item));
  return isAll ? [] : next;
}

/**
 * 计算新增题库后当前孩子应保存的 quizBanks：
 * - 若当前孩子已有生效的显式题库列表，只追加缺失的新题库，不串入其他孩子的题库；
 * - 若当前孩子原本为全库（或旧列表全部失效）且处于多孩模式，必须并入设备当前全量题库，
 *   防止调用方未传 prevAllBanks 或元数据未就绪时把旧题库开关静默全部关掉。
 */
export function planAutoIncludeBanks({
  existing,
  addedBanks,
  prevAllBanks,
  currentAllBanks,
  multiChild,
}: {
  existing: string[];
  addedBanks: string[];
  prevAllBanks?: string[];
  currentAllBanks?: string[];
  multiChild: boolean;
}): string[] | null {
  const normalized = Array.from(
    new Set(addedBanks.map(b => String(b || '').trim() || '默认题库')),
  );
  if (!normalized.length) return null;

  const knownCurrent = Array.isArray(currentAllBanks)
    ? currentAllBanks.map(b => String(b || '').trim()).filter(Boolean)
    : [];
  const effectiveExisting =
    knownCurrent.length > 0 ? effectiveSelectedBanks(existing, knownCurrent) : existing;

  if (effectiveExisting.length > 0) {
    const missing = normalized.filter(bank => !effectiveExisting.includes(bank));
    return missing.length > 0 ? Array.from(new Set([...effectiveExisting, ...missing])) : null;
  }

  if (!multiChild) return null;

  const knownPrev = Array.isArray(prevAllBanks)
    ? prevAllBanks.map(b => String(b || '').trim()).filter(Boolean)
    : [];
  if (knownPrev.length === 0 && knownCurrent.length === 0) {
    return null;
  }
  return Array.from(new Set([...knownPrev, ...knownCurrent, ...normalized]));
}
