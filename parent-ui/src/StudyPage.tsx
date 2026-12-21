import { lazy, Suspense, useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Loader2 } from 'lucide-react';
import { api } from './api';
import { t } from './i18n';
import BankScopeList from './components/study/BankScopeList';
import type { StudyBankMeta } from './components/study/bank-scope';
import type { WrongJumpPreset } from './WrongBookPage';

const QuestionBank = lazy(() => import('./QuestionBank'));
const WrongBookPage = lazy(() => import('./WrongBookPage'));
const GradingPage = lazy(() => import('./GradingPage'));

export type StudyTab = 'banks' | 'wrong' | 'grading';

const EMPTY_META: StudyBankMeta = {
  banks: [],
  subjects: [],
  levels: [],
  paused: 0,
  wrong: 0,
  total: 0,
};

function StudyLoading() {
  return (
    <div className="flex items-center justify-center py-14 text-muted-foreground">
      <Loader2 className="size-4 animate-spin" />
    </div>
  );
}

export default function StudyPage({
  sessionId,
  state,
  activeChild,
  answerRevision,
  pendingReviews,
  initialTab = 'banks',
  onTabChange,
  onOpenAdvanced,
  wrongJump,
  onWrongJumpHandled,
}: {
  sessionId: number;
  state: any;
  activeChild?: string;
  answerRevision?: string;
  pendingReviews: number;
  initialTab?: StudyTab;
  onTabChange?: (tab: StudyTab) => void;
  onOpenAdvanced?: () => void;
  wrongJump?: WrongJumpPreset | null;
  onWrongJumpHandled?: () => void;
}) {
  const [tab, setTab] = useState<StudyTab>(initialTab);
  // undefined = 题库总览；string = 限定单个题库下钻；null = 查看全部题目下钻
  const [drillBank, setDrillBank] = useState<string | null | undefined>(undefined);

  useEffect(() => {
    setTab(initialTab);
  }, [initialTab]);

  useEffect(() => {
    setDrillBank(undefined);
  }, [sessionId]);

  const configVersion = state?.config?.version;
  const metaQuery = useQuery<StudyBankMeta>({
    queryKey: ['bank-meta', sessionId, activeChild, configVersion],
    queryFn: () => api('/api/questions/meta'),
    staleTime: 15000,
  });

  const meta = metaQuery.data || EMPTY_META;
  const wrongCount = Number(metaQuery.data?.wrong ?? state?.study?.wrongCount ?? 0) || 0;
  const multiChild = Array.isArray(state?.children) && state.children.length >= 2;

  function selectTab(next: StudyTab) {
    if (next === 'banks' && tab === 'banks' && drillBank !== undefined) {
      setDrillBank(undefined);
      return;
    }
    setTab(next);
    onTabChange?.(next);
  }

  const tabs: { id: StudyTab; label: string; wrongCount?: number; pendingCount?: number }[] = [
    { id: 'banks', label: t('v4.studyTabBanks') },
    { id: 'wrong', label: t('v4.studyTabWrong'), wrongCount },
    { id: 'grading', label: t('v4.studyTabGrading'), pendingCount: pendingReviews },
  ];

  return (
    <div className="space-y-3">
      <div
        role="tablist"
        aria-label={t('v4.studyTabBanks')}
        className="grid grid-cols-3 gap-1 rounded-xl bg-muted/80 p-1"
      >
        {tabs.map(item => {
          const active = tab === item.id;
          return (
            <button
              key={item.id}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => selectTab(item.id)}
              className={`inline-flex h-8 items-center justify-center gap-1.5 rounded-lg px-2 text-[13px] transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring ${
                active
                  ? 'bg-card font-medium text-foreground shadow-xs'
                  : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              <span className="truncate">{item.label}</span>
              {typeof item.wrongCount === 'number' && item.wrongCount > 0 && (
                <span className="text-xs tabular-nums text-muted-foreground">{item.wrongCount}</span>
              )}
              {typeof item.pendingCount === 'number' && item.pendingCount > 0 && (
                <span className="inline-flex h-4 min-w-4 items-center justify-center rounded-full bg-destructive px-1 text-[10px] font-semibold leading-none tabular-nums text-white">
                  {item.pendingCount > 99 ? '99+' : item.pendingCount}
                </span>
              )}
            </button>
          );
        })}
      </div>

      {tab === 'banks' ? (
        drillBank === undefined ? (
          <BankScopeList
            sessionId={sessionId}
            state={state}
            activeChild={activeChild}
            meta={meta}
            metaLoading={metaQuery.isLoading}
            onSelectBank={bank => setDrillBank(bank)}
            onViewAllQuestions={() => setDrillBank(null)}
            onOpenAdvanced={onOpenAdvanced}
          />
        ) : (
          <Suspense fallback={<StudyLoading />}>
            <QuestionBank
              sessionId={sessionId}
              activeChild={activeChild}
              answerRevision={answerRevision}
              lockedBank={drillBank}
              onBackToBanks={() => setDrillBank(undefined)}
              multiChild={multiChild}
            />
          </Suspense>
        )
      ) : tab === 'wrong' ? (
        <Suspense fallback={<StudyLoading />}>
          <WrongBookPage
            sessionId={sessionId}
            state={state}
            initialPreset={wrongJump}
            onPresetApplied={onWrongJumpHandled}
          />
        </Suspense>
      ) : (
        <Suspense fallback={<StudyLoading />}>
          <GradingPage sessionId={sessionId} />
        </Suspense>
      )}
    </div>
  );
}
