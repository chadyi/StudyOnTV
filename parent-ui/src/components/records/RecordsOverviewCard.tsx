import { Flame, RefreshCw, Sparkles, TrendingDown, TrendingUp } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Skeleton } from '@/components/ui/skeleton';
import { accuracyTone } from './record-metrics';

type Props = {
  pending: boolean;
  refreshing: boolean;
  streakDays: number;
  totalAnsweredAll: number;
  overallAccuracy: number | null;
  accuracyDelta: number | null;
  dueCount: number;
  wrongCount: number;
  onRefresh: () => void;
  onPracticeWrong: () => void;
};

export default function RecordsOverviewCard({
  pending,
  refreshing,
  streakDays,
  totalAnsweredAll,
  overallAccuracy,
  accuracyDelta,
  dueCount,
  wrongCount,
  onRefresh,
  onPracticeWrong,
}: Props) {
  return (
    <section
      className="rounded-2xl bg-card px-5 py-4 dark:border dark:border-border"
      aria-label="学习总览"
    >
      <div className="mb-3 flex items-center justify-between gap-2">
        <span className="text-xs font-medium text-muted-foreground">学习总览</span>
        <div className="flex items-center gap-1.5">
          {streakDays > 0 && (
            <Badge variant="secondary" className="gap-1 font-normal">
              <Flame className="size-3.5 text-amber-500" />
              连学 {streakDays} 天
            </Badge>
          )}
          <Button
            type="button"
            variant="ghost"
            size="icon"
            className="size-7 text-muted-foreground"
            onClick={onRefresh}
            disabled={refreshing}
            aria-label="刷新学情"
          >
            <RefreshCw className={`size-3.5 ${refreshing ? 'animate-spin' : ''}`} />
          </Button>
        </div>
      </div>

      <dl className="grid grid-cols-2 gap-x-6 gap-y-4 sm:grid-cols-4">
        <div className="min-w-0">
          <dt className="text-xs text-muted-foreground">累计答题</dt>
          <dd className="mt-1.5 flex items-baseline gap-1 tabular-nums">
            {pending ? (
              <Skeleton className="h-7 w-14" />
            ) : (
              <>
                <span className="text-2xl font-semibold leading-none tracking-tight">
                  {Math.round(totalAnsweredAll)}
                </span>
                <span className="text-xs text-muted-foreground">题</span>
              </>
            )}
          </dd>
        </div>

        <div className="min-w-0">
          <dt className="text-xs text-muted-foreground">总正确率</dt>
          <dd className="mt-1.5 flex flex-wrap items-baseline gap-1.5 tabular-nums">
            {pending ? (
              <Skeleton className="h-7 w-16" />
            ) : overallAccuracy === null ? (
              <span className="text-2xl font-semibold leading-none text-muted-foreground">—</span>
            ) : (
              <>
                <span
                  className={`text-2xl font-semibold leading-none tracking-tight ${accuracyTone(overallAccuracy, totalAnsweredAll > 0).text}`}
                >
                  {overallAccuracy}%
                </span>
                {accuracyDelta !== null && accuracyDelta !== 0 && (
                  <span
                    title="近 7 天对比前 7 天"
                    className={`inline-flex items-center gap-0.5 text-[11px] font-medium ${
                      accuracyDelta > 0
                        ? 'text-emerald-600 dark:text-emerald-400'
                        : 'text-rose-600 dark:text-rose-400'
                    }`}
                  >
                    {accuracyDelta > 0 ? <TrendingUp className="size-3" /> : <TrendingDown className="size-3" />}
                    {accuracyDelta > 0 ? `+${accuracyDelta}%` : `${accuracyDelta}%`}
                  </span>
                )}
              </>
            )}
          </dd>
        </div>

        <div className="min-w-0">
          <dt className="text-xs text-muted-foreground">今日待复习</dt>
          <dd className="mt-1.5 flex items-baseline gap-1 tabular-nums">
            {pending ? (
              <Skeleton className="h-7 w-12" />
            ) : (
              <>
                <span className="text-2xl font-semibold leading-none tracking-tight">{dueCount}</span>
                <span className="text-xs text-muted-foreground">题</span>
              </>
            )}
          </dd>
        </div>

        <div className="min-w-0">
          <dt className="text-xs text-muted-foreground">待攻克错题</dt>
          <dd className="mt-1.5 flex items-center justify-between gap-2 tabular-nums">
            {pending ? (
              <Skeleton className="h-7 w-12" />
            ) : (
              <div className="flex items-baseline gap-1">
                <span
                  className={`text-2xl font-semibold leading-none tracking-tight ${
                    wrongCount > 0 ? 'text-rose-600 dark:text-rose-400' : 'text-emerald-600 dark:text-emerald-400'
                  }`}
                >
                  {wrongCount}
                </span>
                <span className="text-xs text-muted-foreground">道</span>
              </div>
            )}
            {wrongCount > 0 && (
              <Button
                type="button"
                variant="secondary"
                size="sm"
                className="h-7 gap-1 px-2 text-xs"
                onClick={onPracticeWrong}
              >
                <Sparkles className="size-3" />
                举一反三
              </Button>
            )}
          </dd>
        </div>
      </dl>
    </section>
  );
}
