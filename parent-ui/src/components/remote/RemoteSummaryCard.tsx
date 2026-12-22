import { t } from '@/i18n';
import { BookOpen, Clock3, Flame, LockKeyholeOpen, Pause, Play, Repeat2, RotateCcw } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Stat, StatGroup } from '@/components/ui/stat';
import TimeDial from './TimeDial';

type Props = {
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
  className?: string;
};

// 手机上图标在上、文字在下，长语言也能完整显示；宽屏回到一行
const ACTION = 'h-auto min-h-14 min-w-0 flex-col gap-1 whitespace-normal px-2 py-2 text-center text-xs leading-tight sm:h-11 sm:min-h-0 sm:flex-row sm:gap-2 sm:text-[13px]';

function SummaryLine({ label, value, total }: { label: string; value: number; total: string }) {
  return (
    <div className="flex flex-wrap items-baseline justify-between gap-x-2 py-2">
      <dt className="min-w-0 text-muted-foreground">{label}</dt>
      <dd className="ms-auto shrink-0 font-semibold tabular-nums">
        {value}
        <span className="text-xs font-normal text-muted-foreground">{total}</span>
      </dd>
    </div>
  );
}

export default function RemoteSummaryCard({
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
  className = '',
}: Props) {
  const minutesLeft = Math.ceil(remaining / 60);
  // 锁屏时中间是解锁倒计时，和今日额度无关，表盘留空不混着画；
  // 不限时、自由时段、解锁到关机都没有倒计时可言，表盘整圈点亮
  const open = unlimited || untilShutdown || (!mode && learning.free);
  const dialLabel = open
    ? statusLabel
    : mode === 'unlock'
      ? t('remote.t026', { p1: minutesLeft })
      : mode === 'lock'
        ? t('remote.t027', { p1: minutesLeft })
        : t('remote.t029', { p1: minutesLeft });
  const streak = Number(study.streakDays) > 0 && (
    <Badge variant="secondary" className="shrink-0 gap-1 font-normal">
      <Flame className="size-3.5 text-status-warning" />{t('records.t070')} {study.streakDays} {t('records.t071')}</Badge>
  );
  return (
    <section className={`surface p-5 sm:p-6 ${className}`}>
      {supervisionEnabled ? (
        <div className="space-y-5">
          <div className="flex items-center gap-5 sm:gap-8">
            <TimeDial used={mode === 'lock' ? 0 : used} left={open || mode === 'lock' ? 0 : minutesLeft} limit={limit} full={open} label={dialLabel}>
              {open ? (
                <LockKeyholeOpen className="size-9 stroke-[1.5] text-chart-1" />
              ) : (
                <>
                  <span className={`font-semibold leading-none tracking-tight tabular-nums ${minutesLeft > 999 ? 'text-3xl' : 'text-[44px] sm:text-[56px]'}`}>{minutesLeft}</span>
                  <span className="mt-1 text-xs text-muted-foreground">{t('common.t024')}</span>
                </>
              )}
            </TimeDial>
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-center gap-x-3 gap-y-1.5">
                <h2 className={`text-lg font-semibold leading-snug sm:text-xl ${blocked ? 'text-status-warning' : ''}`}>
                  {untilShutdown ? t('remote.t025') : statusLabel}
                </h2>
                {streak}
              </div>
              <dl className="mt-3 divide-y divide-border/60 text-sm">
                <SummaryLine label={t('remote.t030')} value={Math.round(used)} total={limit !== null ? t('remote.t031', { p1: limit }) : t('grading.t002')} />
                <SummaryLine label={t('remote.t032')} value={learning.roundsDoneToday || 0} total={`/${config?.roundsPerDay || 0}${t('records.t094')}`} />
                <SummaryLine label={t('remote.t033')} value={learning.extraPool || 0} total={t('common.t009')} />
              </dl>
            </div>
          </div>

          <div className="grid grid-cols-3 gap-2">
            {mode ? (
              <Button className={`col-span-2 ${ACTION}`} disabled={pending} onClick={onCancelOverride}>
                <RotateCcw className="size-4 shrink-0" /><span className="line-clamp-2">{t('remote.t034')}</span></Button>
            ) : (
              <>
                <Button variant={blocked ? 'default' : 'secondary'} className={ACTION} disabled={pending} onClick={onOpenUnlock}>
                  <Play className="size-4 shrink-0" /><span className="line-clamp-2">{t('remote.t003')}</span></Button>
                <Button variant="secondary" className={ACTION} disabled={pending} onClick={onOpenLock}>
                  <Pause className="size-4 shrink-0" /><span className="line-clamp-2">{t('remote.t002')}</span></Button>
              </>
            )}
            <Button variant="secondary" className={ACTION} disabled={pending} onClick={onOpenCredit}>
              <Clock3 className="size-4 shrink-0" /><span className="line-clamp-2">{t('remote.t035')}</span></Button>
          </div>
        </div>
      ) : (
        <div className="space-y-4">
          <div className="flex items-center justify-between gap-2">
            <h2 className="text-lg font-semibold">{t('remote.t036')}</h2>
            {streak}
          </div>
          <StatGroup className="grid-cols-3">
            <Stat label={t('remote.t037')} value={study.todayAnswered || 0} />
            <Stat label={t('remote.t038')} value={study.dueCount || 0} />
            <Stat
              label={t('remote.t039')}
              value={study.wrongCount || 0}
              tone={Number(study.wrongCount) > 0 ? 'text-destructive' : undefined}
              onClick={() => { location.hash = '/wrong'; }}
            />
          </StatGroup>
          {(!questionCount || !quickStudy) && (
            <div className="flex flex-wrap items-center gap-2 border-t border-border/70 pt-3">
              {!questionCount && (
                <Button size="sm" variant="secondary" onClick={() => (location.hash = '/bank')}>
                  <BookOpen className="size-3.5" />{t('remote.t040')}</Button>
              )}
              {!quickStudy && (
                <Button size="sm" variant="secondary" disabled={switching} onClick={onEnableQuickStudy}>
                  <Repeat2 className="size-3.5" />{t('remote.t041')}</Button>
              )}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
