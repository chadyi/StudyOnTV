import type { QueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import {
  effectiveSelectedBanks,
  nextQuizBanksAfterToggle,
  planAutoIncludeBanks,
  toggleQuickFilterChip,
} from './bank-scope-policy';

export {
  effectiveSelectedBanks,
  nextQuizBanksAfterToggle,
  planAutoIncludeBanks,
  toggleQuickFilterChip,
};

export type BankStat = {
  total: number;
  enabled: number;
  wrong: number;
};

export type StudyBankMeta = {
  banks: string[];
  subjects: string[];
  levels: string[];
  paused: number;
  wrong: number;
  total: number;
  enabled?: number;
  bankStats?: Record<string, BankStat>;
  activeScopeCount?: number;
};

export function resolveActiveChildName(stateData: any, activeChild?: string): string {
  const children = Array.isArray(stateData?.children) ? stateData.children : [];
  const targetId = typeof activeChild === 'string' ? activeChild : stateData?.activeChild;
  const matched = children.find((c: any) =>
    typeof targetId === 'string' ? c.id === targetId : Boolean(c.active),
  );
  return typeof matched?.name === 'string' ? matched.name : '';
}

/**
 * 导入 / AI 出题 / 官方题库拉取完成后，自动把新题库加入当前孩子的 quizBanks：
 * - 多孩模式或已有显式配置时先同步拉取最新题库列表，防止旧题库被空列表静默关掉。
 */
export async function autoIncludeBanksForChild(
  client: QueryClient,
  sessionId: number,
  addedBanks: string[] | undefined,
  prevAllBanks?: string[],
): Promise<{ added: boolean; childName: string }> {
  const normalized = Array.from(
    new Set((addedBanks || []).map(b => String(b || '').trim() || '默认题库')),
  );
  if (!normalized.length) return { added: false, childName: '' };

  const stateData = client.getQueryData<any>(['state', sessionId]) ?? (await api('/api/state'));
  const children = Array.isArray(stateData?.children) ? stateData.children : [];
  const multiChild = children.length >= 2;
  const childName = resolveActiveChildName(stateData);
  const existing: string[] = Array.isArray(stateData?.config?.quizBanks)
    ? stateData.config.quizBanks
    : [];

  if (!multiChild && existing.length === 0) {
    return { added: false, childName };
  }

  let currentAllBanks: string[] | undefined;
  try {
    const meta = await api('/api/questions/meta');
    if (Array.isArray(meta?.banks)) currentAllBanks = meta.banks;
  } catch {
    currentAllBanks = undefined;
  }

  const nextBanks = planAutoIncludeBanks({
    existing,
    addedBanks: normalized,
    prevAllBanks,
    currentAllBanks,
    multiChild,
  });

  if (!nextBanks) return { added: false, childName };

  const res = await api('/api/config', 'PUT', { quizBanks: nextBanks });
  client.setQueryData(['state', sessionId], (old: any) =>
    old ? { ...old, config: res.config } : old,
  );
  void client.invalidateQueries({ queryKey: ['state', sessionId] });
  void client.invalidateQueries({ queryKey: ['bank-meta'] });
  void client.invalidateQueries({ queryKey: ['analytics'] });
  void client.invalidateQueries({ queryKey: ['coverage'] });
  return { added: true, childName };
}

export async function handleBanksAddedWithToast(
  client: QueryClient,
  sessionId: number,
  message: string,
  addedBanks: string[] | undefined,
  prevAllBanks?: string[],
): Promise<void> {
  try {
    const result = await autoIncludeBanksForChild(client, sessionId, addedBanks, prevAllBanks);
    if (result.added) {
      const scopeHint = result.childName
        ? t('v4.studyAddedForChild', { p1: result.childName })
        : t('bank.addedToQuizScope');
      toast.success(message ? `${message} · ${scopeHint}` : scopeHint);
      return;
    }
  } catch (e: any) {
    if (message) toast.success(message);
    toast.error(e?.message || t('common.t008'));
    return;
  }
  if (message) toast.success(message);
}
