import { BookOpen, Clock3, Flame, Pause, Play, Repeat2, RotateCcw } from 'lucide-react';
import { ClearExtraPoolButton } from '@/components/ClearExtraPoolButton';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';

type Props = {
  sessionId: number;
  supervisionEnabled: boolean;
  quickStudy: boolean;
  questionCount?: number;
  study: any;
  learning: any;
  config: any;
  mode?: 'unlock' | 'lock' | 'indefinite';
  statusLabel: string;
  used: number;
  limit: number | null;
  blocked: boolean;
  unlimited: boolean;
  untilShutdown: boolean;
  remaining: number;
  pending: boolean;
  switching: boolean;
  onCancelOverride: () => void;
  onOpenUnlock: () => void;
  onOpenLock: () => void;
  onOpenCredit: () => void;
  onEnableQuickStudy: () => void;
};

export default function RemoteSummaryCard({
  sessionId,
  supervisionEnabled,
  quickStudy,
  questionCount,
  study,
  learning,
  config,
  mode,
  statusLabel,
  used,
  limit,
  blocked,
  unlimited,
  untilShutdown,
  remaining,
  pending,
  switching,
  onCancelOverride,
  onOpenUnlock,
  onOpenLock,
  onOpenCredit,
  onEnableQuickStudy,
}: Props) {
  return (
    <section className="rounded-2xl bg-card p-5 dark:border dark:border-border">
      {supervisionEnabled ? (
        <div className="space-y-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-xs text-muted-foreground">
              <span className={`size-2 rounded-full ${blocked ? 'bg-rose-500' : 'bg-emerald-500'}`} />
              <span>{statusLabel}</span>
            </div>
            {Number(study.streakDays) > 0 && (
              <Badge variant="secondary" className="gap-1 font-normal">
                <Flame className="size-3.5 text-amber-500" />
                连学 {study.streakDays} 天
              </Badge>
            )}
          </div>

          <div className="flex items-baseline gap-2">
            <strong className="text-3xl font-semibold tracking-tight tabular-nums">
              {unlimited
                ? '不限时'
                : untilShutdown
                  ? '到本次关机'
                  : learning.free && !mode
                    ? '自由时段'
                    : blocked && !mode
                      ? '暂停中'
                      : Math.ceil(remaining / 60)}
            </strong>
            {!unlimited && !untilShutdown && !(!mode && (learning.free || blocked)) && (
              <span className="text-sm text-muted-foreground">分钟可用</span>
            )}
          </div>

          <div className="grid grid-cols-3 divide-x divide-border/80 border-t border-border/70 pt-3.5 text-center">
            <div className="px-2">
              <div className="text-xs text-muted-foreground">今日已用</div>
              <div className="mt-1 text-sm font-semibold tabular-nums">
                {Number(used.toFixed(0))}
                <span className="font-normal text-muted-foreground">{limit !== null ? `/${limit}分` : '分'}</span>
              </div>
            </div>
            <div className="px-2">
              <div className="text-xs text-muted-foreground">今日任务</div>
              <div className="mt-1 text-sm font-semibold tabular-nums">
                {learning.roundsDoneToday || 0}
                <span className="font-normal text-muted-foreground">/{config?.roundsPerDay || 0}组</span>
              </div>
            </div>
            <div className="px-2">
              <div className="text-xs text-muted-foreground">待加练</div>
              <div className="mt-1 flex items-center justify-center gap-1 text-sm font-semibold tabular-nums">
                <span>{learning.extraPool || 0} 题</span>
                {Number(learning.extraPool) > 0 && (
                  <ClearExtraPoolButton
                    sessionId={sessionId}
                    count={Number(learning.extraPool)}
                    size="sm"
                    className="h-5 px-1.5 text-[11px]"
                  />
                )}
              </div>
            </div>
          </div>

          <div className="grid grid-cols-3 gap-2 pt-1">
            {mode ? (
              <Button size="sm" className="col-span-2" disabled={pending} onClick={onCancelOverride}>
                <RotateCcw className="size-3.5" />
                恢复规则
              </Button>
            ) : (
              <>
                <Button size="sm" variant="secondary" disabled={pending} onClick={onOpenUnlock}>
                  <Play className="size-3.5" />
                  临时解锁
                </Button>
                <Button size="sm" variant="secondary" disabled={pending} onClick={onOpenLock}>
                  <Pause className="size-3.5" />
                  暂停使用
                </Button>
              </>
            )}
            <Button size="sm" variant="secondary" disabled={pending} onClick={onOpenCredit}>
              <Clock3 className="size-3.5" />
              调时间
            </Button>
          </div>
        </div>
      ) : (
        <div className="space-y-4">
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs text-muted-foreground">今日学习</span>
            {Number(study.streakDays) > 0 && (
              <Badge variant="secondary" className="gap-1 font-normal">
                <Flame className="size-3.5 text-amber-500" />
                连学 {study.streakDays} 天
              </Badge>
            )}
          </div>
          <div className="grid grid-cols-3 divide-x divide-border/80 text-center">
            <div className="px-2">
              <div className="text-2xl font-semibold tabular-nums">{study.todayAnswered || 0}</div>
              <div className="mt-1 text-xs text-muted-foreground">今日已练</div>
            </div>
            <div className="px-2">
              <div className="text-2xl font-semibold tabular-nums">{study.dueCount || 0}</div>
              <div className="mt-1 text-xs text-muted-foreground">待复习</div>
            </div>
            <button
              type="button"
              onClick={() => (location.hash = '/wrong')}
              className="px-2 transition-opacity active:opacity-70"
            >
              <div
                className={`text-2xl font-semibold tabular-nums ${
                  Number(study.wrongCount) > 0 ? 'text-rose-600 dark:text-rose-400' : ''
                }`}
              >
                {study.wrongCount || 0}
              </div>
              <div className="mt-1 text-xs text-muted-foreground">待清错题</div>
            </button>
          </div>
          {(!questionCount || !quickStudy) && (
            <div className="flex flex-wrap items-center gap-2 border-t border-border/70 pt-3">
              {!questionCount && (
                <Button size="sm" variant="secondary" onClick={() => (location.hash = '/bank')}>
                  <BookOpen className="size-3.5" />
                  去添加题目
                </Button>
              )}
              {!quickStudy && (
                <Button size="sm" variant="secondary" disabled={switching} onClick={onEnableQuickStudy}>
                  <Repeat2 className="size-3.5" />
                  开启先背再测
                </Button>
              )}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
