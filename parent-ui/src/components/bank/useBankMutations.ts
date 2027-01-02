import { t } from '@/i18n';
import { useState, type Dispatch, type SetStateAction } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import type { Filter, FilterAction } from './filters';
import {
  buildBankExportPath,
  buildQuestionExportFilename,
  formatExportQuestions,
  hasLocalMediaRef,
  pickQuestionsByIds,
  type QuestionExportScope,
} from './question-export';
import { download, questionImages } from './shared';

/** 题库页批量删除、暂停/恢复、一键全恢复、删库、清空与按范围导出操作。 */
export function useBankMutations({
  filter,
  search,
  pageQuery,
  pageItems,
  mutationScope,
  lockedBank,
  dispatch,
  goPage,
  reset,
  onBackToBanks,
  setSelected,
  setDrawer,
  setConfirmAction,
}: {
  filter: Filter;
  search: string;
  pageQuery: string;
  pageItems: any[];
  mutationScope: string;
  lockedBank?: string | null;
  dispatch: Dispatch<FilterAction>;
  goPage: (next: number) => void;
  reset: () => void;
  onBackToBanks?: () => void;
  setSelected: Dispatch<SetStateAction<string[]>>;
  setDrawer: Dispatch<SetStateAction<string | null>>;
  setConfirmAction: Dispatch<SetStateAction<'clear' | 'bulkDelete' | null>>;
}) {
  const client = useQueryClient();
  const [exporting, setExporting] = useState(false);

  function invalidate() {
    client.invalidateQueries({ queryKey: ['bank'] });
    client.invalidateQueries({ queryKey: ['bank-meta'] });
  }

  const bulkDelete = useMutation({
    mutationFn: (ids: string[]) => api('/api/questions/delete' + mutationScope, 'POST', { ids }),
    onSuccess: (r: any) => {
      setConfirmAction(null);
      setSelected([]);
      invalidate();
      toast.success(t('bank.t372', { p1: r.deleted }));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const bulkPause = useMutation({
    mutationFn: ({ ids, enabled }: { ids: string[]; enabled: boolean }) =>
      api('/api/questions/pause' + mutationScope, 'POST', { ids, enabled }),
    onSuccess: (r: any, { enabled }) => {
      setSelected([]);
      invalidate();
      toast.success(enabled ? t('bank.t373', { p1: r.updated }) : t('bank.t374', { p1: r.updated }));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const restoreAllPaused = useMutation({
    mutationFn: () =>
      api('/api/questions/pause' + mutationScope, 'POST', {
        allPaused: true,
        enabled: true,
        bank: filter.bank === 'all' ? '' : filter.bank,
        subject: filter.subject === 'all' ? '' : filter.subject,
        level: filter.level === 'all' ? '' : filter.level,
        type: filter.type === 'all' ? '' : filter.type,
        difficulty: filter.star === 'all' ? '' : filter.star,
        answerStatus: filter.answerStatus === 'all' ? '' : filter.answerStatus,
        search: search.trim(),
      }),
    onSuccess: (r: any) => {
      setSelected([]);
      dispatch({ type: 'set', key: 'status', value: 'enabled' });
      goPage(0);
      invalidate();
      toast.success(t('bank.t373', { p1: r.updated }));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const deleting = useMutation({
    mutationFn: (id: string) => api('/api/questions/' + encodeURIComponent(id) + mutationScope, 'DELETE'),
    onSuccess: (_r, id) => {
      setSelected(list => list.filter(x => x !== id));
      setDrawer(null);
      invalidate();
      toast.success(t('children.t015'));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const deleteBank = useMutation({
    mutationFn: (bank: string) => api('/api/questions/bank', 'DELETE', { bank, confirm: true }),
    onSuccess: (r: any, deletedBank: string) => {
      setConfirmAction(null);
      setSelected([]);
      setDrawer(null);
      dispatch({ type: 'set', key: 'bank', value: 'all' });
      goPage(0);
      invalidate();
      toast.success(t('bank.t375', { p1: r.deleted }));
      if (onBackToBanks && lockedBank && deletedBank === lockedBank) onBackToBanks();
    },
    onError: (e: any) => toast.error(e.message),
  });

  const clearBank = useMutation({
    mutationFn: () => api('/api/questions/clear', 'POST', { confirm: true }),
    onSuccess: (r: any) => {
      reset();
      setDrawer(null);
      invalidate();
      toast.success(t('bank.t376', { p1: r.deleted }));
    },
    onError: (e: any) => toast.error(e.message),
  });

  async function finishExport(rawItems: any[], scope: QuestionExportScope) {
    if (!rawItems.length) {
      toast.message(t('bank.exportEmpty'));
      return;
    }
    const exported = formatExportQuestions(rawItems, questionImages);
    await download({ version: 2, items: exported }, buildQuestionExportFilename(scope));
  }

  async function exportBank() {
    if (exporting) return;
    setExporting(true);
    try {
      const result = await api(buildBankExportPath(), 'GET', undefined, 60000);
      await finishExport(result.items || [], { kind: 'all' });
    } catch (e: any) {
      toast.error(e.message || t('bank.t377'));
    } finally {
      setExporting(false);
    }
  }

  async function exportCurrentBank(bank: string) {
    if (exporting || !bank || bank === 'all') return;
    setExporting(true);
    try {
      const result = await api(buildBankExportPath(bank), 'GET', undefined, 60000);
      await finishExport(result.items || [], { kind: 'bank', bank });
    } catch (e: any) {
      toast.error(e.message || t('bank.t377'));
    } finally {
      setExporting(false);
    }
  }

  async function exportSelected(ids: string[]) {
    if (exporting || !ids.length) return;
    setExporting(true);
    try {
      const uniqueCount = new Set(ids).size;
      const fromPage = pickQuestionsByIds(pageItems, ids);
      let matched = fromPage;
      if (fromPage.length < uniqueCount || fromPage.some(hasLocalMediaRef)) {
        const inlinePage = await api(`/api/questions?${pageQuery}&inlineMedia=1`, 'GET', undefined, 60000);
        matched = pickQuestionsByIds(inlinePage.items || [], ids);
        if (matched.length < uniqueCount) {
          const fallbackPath = buildBankExportPath(filter.bank === 'all' ? null : filter.bank);
          const allInline = await api(fallbackPath, 'GET', undefined, 60000);
          matched = pickQuestionsByIds(allInline.items || [], ids);
        }
      }
      await finishExport(matched, {
        kind: 'selected',
        bank: filter.bank === 'all' ? undefined : filter.bank,
        count: matched.length,
      });
    } catch (e: any) {
      toast.error(e.message || t('bank.t377'));
    } finally {
      setExporting(false);
    }
  }

  return {
    exporting,
    exportBank,
    exportCurrentBank,
    exportSelected,
    bulkDelete,
    bulkPause,
    restoreAllPaused,
    deleting,
    deleteBank,
    clearBank,
  };
}
