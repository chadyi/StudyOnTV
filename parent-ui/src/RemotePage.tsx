import { t } from '@/i18n';
import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  BellRing,
  ChevronRight,
  ClipboardCheck,
  LockKeyhole,
  LockKeyholeOpen,
  SlidersHorizontal,
  Smartphone,
  Tv,
} from 'lucide-react';
import { toast } from 'sonner';
import { api } from './api';
import RemoteActionDialog, { type CustomRemoteAction } from './components/remote/RemoteActionDialog';
import ReminderDialog from './components/remote/ReminderDialog';
import HomeActionNotices from './components/remote/HomeActionNotices';
import RemoteSummaryCard from './components/remote/RemoteSummaryCard';
import { defaults } from './schema';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { FieldDescription } from '@/components/ui/field';

const fmt = (seconds: number) => {
  const minutes = Math.ceil(seconds / 60);
  if (minutes >= 60) {
    const h = Math.floor(minutes / 60);
    const m = minutes % 60;
    return m ? `${t('remote.hoursOnly', { p1: h })}${t('remote.t114', { p1: m })}` : t('remote.hoursOnly', { p1: h });
  }
  return t('keepalive.t010', { p1: minutes });
};

const reasonText: Record<string, string> = {
  get quota() { return t('remote.t115'); },
  get rounds() { return t('remote.t116'); },
  get schedule() { return t('remote.t117'); },
  get timeup() { return t('remote.t118'); },
  get rest() { return t('remote.t119'); },
  get feedback() { return t('remote.t120'); },
  get app_restricted() { return t('rules.appAccessLabel'); },
  get ''() { return t('remote.t121'); },
};

export default function RemotePage({
  state,
  sessionId,
  device,
  update,
  localOnly,
}: {
  state: any;
  sessionId: number;
  device?: any;
  update?: any;
  localOnly?: boolean;
}) {
  const client = useQueryClient();
  const reviews = useQuery({
    queryKey: ['reviews', sessionId],
    queryFn: () => api('/api/reviews'),
    refetchInterval: 15000,
  });
  const liveDeviceQuery = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    initialData: device,
    refetchInterval: 5000,
  });
  const liveDevice = liveDeviceQuery.data ?? device;
  const pendingCount = reviews.data?.items?.length || 0;
  const history = useQuery({
    queryKey: ['history', sessionId],
    queryFn: () => api('/api/history?days=7'),
  });
  const days = history.data?.items || [];
  const learning = state?.learning;
  const study = state?.study || {};
  const supervisionEnabled = state?.config?.supervisionEnabled !== false;
  const override = learning?.override;

  const [now, setNow] = useState(Date.now());
  const [base, setBase] = useState({ at: Date.now(), left: 0 });
  useEffect(() => {
    setBase({ at: Date.now(), left: override?.remainingSeconds || 0 });
  }, [override?.remainingSeconds, override?.at]);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  const left = Math.max(0, base.left - Math.max(0, Math.floor((now - base.at) / 1000)));

  const switchMode = useMutation({
    mutationFn: (patch: Record<string, any>) =>
      api('/api/config', 'PUT', { ...defaults, ...(state?.config || {}), ...patch }),
    onSuccess: (result, patch) => {
      client.setQueryData(['state', sessionId], (old: any) =>
        old ? { ...old, config: result.config } : old,
      );
      client.invalidateQueries({ queryKey: ['state', sessionId] });
      if ('supervisionEnabled' in patch) {
        toast.success(
          patch.supervisionEnabled ? t('remote.t122') : t('remote.t123'),
        );
      } else {
        toast.success(t('remote.t124'));
      }
    },
    onError: (error: any) => toast.error(error.message),
  });

  const run = useMutation({
    mutationFn: (body: { action: string; minutes?: number; label: string; untilShutdown?: boolean }) =>
      api('/api/remote', 'POST', {
        action: body.action,
        minutes: body.minutes || 0,
        untilShutdown: body.untilShutdown || false,
      }),
    onSuccess: (result, body) => {
      client.setQueryData(['state', sessionId], (old: any) =>
        old ? { ...old, learning: result.learning } : old,
      );
      client.invalidateQueries({ queryKey: ['state', sessionId] });
      toast.success(body.label);
    },
    onError: (error: any) => toast.error(error.message),
  });
  const go = (action: string, minutes: number, label: string) => run.mutate({ action, minutes, label });
  const mode = override?.mode as 'unlock' | 'lock' | 'indefinite' | undefined;
  const untilShutdown = mode === 'unlock' && override?.untilShutdown === true;

  const [adjustSign, setAdjustSign] = useState(1);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [reminderOpen, setReminderOpen] = useState(false);
  const [custom, setCustom] = useState<CustomRemoteAction | null>(null);

  function submitCustom() {
    const minutes = Number(custom?.minutes);
    if (!custom) return;
    if (custom.mode === 'unlock' && custom.untilShutdown) {
      run.mutate({ action: 'unlock', minutes: 0, untilShutdown: true, label: t('remote.t125') });
      setCustom(null);
      return;
    }
    if (custom.mode === 'credit') {
      if (!Number.isInteger(minutes) || minutes < 1 || minutes > 480) {
        return toast.error(t('remote.t126'));
      }
      go(
        'credit',
        minutes * adjustSign,
        adjustSign > 0 ? t('remote.t127', { p1: minutes }) : t('remote.t128', { p1: minutes }),
      );
      setCustom(null);
      return;
    }
    if (
      custom.mode !== 'indefinite' &&
      (!Number.isInteger(minutes) || minutes < 1 || minutes > (custom.mode === 'unlock' ? 1440 : 10080))
    ) {
      return toast.error(custom.mode === 'unlock' ? t('remote.t129') : t('remote.t130'));
    }
    go(
      custom.mode,
      minutes,
      custom.mode === 'unlock' ? t('remote.t131', { p1: fmt(minutes * 60) }) : t('remote.t132', { p1: fmt(minutes * 60) }),
    );
    setCustom(null);
  }

  if (!learning) return <FieldDescription className="py-16 text-center">{t('remote.t133')}</FieldDescription>;
  const used = Number(learning.usedMinutes || 0);
  const limit =
    learning.todayLimitMinutes === null
      ? null
      : Number(learning.todayLimitMinutes ?? state.config?.dailyMinutes ?? 40);
  const blocked = supervisionEnabled && (mode === 'lock' || (!mode && !learning.free && !!learning.reason));
  const unlimited = !supervisionEnabled || mode === 'indefinite';
  const remaining = mode ? left : (learning.remainingSeconds || 0) + (learning.freeQuotaSeconds || 0);
  const open = (action: 'unlock' | 'lock') => setCustom({ mode: action, minutes: '30' });
  const quickStudy = !!(state.config?.memorizeFirst || state.config?.spacedRepetitionEnabled);
  const statusLabel =
    mode === 'indefinite'
      ? t('remote.t134')
      : mode === 'unlock'
        ? t('remote.t135')
        : mode === 'lock'
          ? t('remote.t136')
          : learning.free
            ? t('remote.t028')
            : reasonText[learning.reason] || t('remote.t121');

  const goalQuestions = Number(state.config?.dailyFreeAfterQuestions || 0);
  const planSummary = !supervisionEnabled
    ? t('v4.todayRuleSummaryStudyOnly', { p1: state.config?.questionsPerRound || 0 })
    : goalQuestions > 0
      ? t('v4.todayRuleSummaryGoal', { p1: goalQuestions })
      : t('remote.planSummary', {
          p1: state.config?.questionsPerRound || 0,
          p2: state.config?.difficultyRewardEnabled
            ? t('remote.t138')
            : t('remote.t139', { p1: state.config?.sessionMinutes || 0 }),
        });

  const monitor = liveDevice?.monitor;
  const DeviceIcon = liveDevice?.flavor === 'tv' ? Tv : Smartphone;
  const deviceServiceOff = monitor?.service === false;
  const deviceStatusText = deviceServiceOff
    ? t('v4.todayDeviceStatusServiceOff')
    : monitor?.screenOn === false
      ? t('v4.todayDeviceStatusScreenOff')
      : monitor?.gateVisible || monitor?.gate || monitor?.ownActivityForeground
        ? t('v4.todayDeviceStatusStudying')
        : monitor?.screenOn === true
          ? t('v4.todayDeviceStatusScreenOn')
          : t('v4.todayDeviceStatusOnline');
  const deviceStatusDot = deviceServiceOff
    ? 'bg-amber-500'
    : monitor?.screenOn === false
      ? 'bg-muted-foreground/50'
      : monitor?.gateVisible || monitor?.gate || monitor?.ownActivityForeground
        ? 'bg-primary'
        : 'bg-emerald-500';

  return (
    <div className="space-y-4 pb-6">
      <HomeActionNotices
        supervisionEnabled={supervisionEnabled}
        questionCount={state?.questions}
        device={liveDevice}
        update={update}
        localOnly={localOnly}
      />

      <RemoteSummaryCard
        sessionId={sessionId}
        supervisionEnabled={supervisionEnabled}
        quickStudy={quickStudy}
        questionCount={state?.questions}
        study={study}
        learning={learning}
        config={state.config}
        mode={mode}
        statusLabel={statusLabel}
        used={used}
        limit={limit}
        blocked={blocked}
        unlimited={unlimited}
        untilShutdown={untilShutdown}
        remaining={remaining}
        pending={run.isPending}
        switching={switchMode.isPending}
        onCancelOverride={() => go('cancel', 0, t('remote.t143'))}
        onOpenUnlock={() => open('unlock')}
        onOpenLock={() => open('lock')}
        onOpenCredit={() => {
          setAdjustSign(1);
          setCustom({ mode: 'credit', minutes: '15' });
        }}
        onEnableQuickStudy={() =>
          switchMode.mutate({ memorizeFirst: true, spacedRepetitionEnabled: true })
        }
      />

      <section className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
        <button
          type="button"
          onClick={() => (location.hash = deviceServiceOff ? '/settings/keepalive' : '/settings/device')}
          className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
        >
          <DeviceIcon className="size-[18px] shrink-0 text-foreground/75" />
          <span className="min-w-0 flex-1 text-[15px]">{t('v4.todayDeviceStatus')}</span>
          <span className="inline-flex min-w-0 items-center gap-1.5 text-sm text-muted-foreground">
            <span className={`size-2 shrink-0 rounded-full ${deviceStatusDot}`} />
            <span className="truncate">{deviceStatusText}</span>
          </span>
          <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
        </button>
        <div className="ms-12 h-px bg-border/80" />
        <button
          type="button"
          onClick={() => (location.hash = '/rules')}
          className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
        >
          <SlidersHorizontal className="size-[18px] shrink-0 text-foreground/75" />
          <span className="min-w-0 flex-1 text-[15px]">{t('v4.todayCurrentRule')}</span>
          <span className="truncate text-sm text-muted-foreground">{planSummary}</span>
          <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
        </button>
        <div className="ms-12 h-px bg-border/80" />
        <button type="button" onClick={() => setReminderOpen(true)} className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent">
          <BellRing className="size-[18px] shrink-0 text-foreground/75" />
          <span className="min-w-0 flex-1 text-[15px]">{t('reminder.entryTitle')}</span>
          <span className="truncate text-sm text-muted-foreground">{t('reminder.entryHint')}</span>
          <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
        </button>

        {pendingCount > 0 && (
          <>
            <div className="ms-12 h-px bg-border/80" />
            <button
              type="button"
              onClick={() => (location.hash = '/grading')}
              className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
            >
              <ClipboardCheck className="size-[18px] shrink-0 text-amber-600 dark:text-amber-400" />
              <span className="min-w-0 flex-1 text-[15px]">{t('remote.t144')}</span>
              <Badge variant="destructive" className="h-5 px-1.5 text-[11px] tabular-nums">
                {pendingCount}
              </Badge>
              <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
            </button>
          </>
        )}

        {supervisionEnabled && (!mode || mode === 'indefinite') && (
          <>
            <div className="ms-12 h-px bg-border/80" />
            {mode === 'indefinite' ? (
              <button
                type="button"
                disabled={run.isPending}
                onClick={() => go('cancel', 0, t('remote.t145'))}
                className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left text-primary transition-colors active:bg-accent"
              >
                <LockKeyhole className="size-[18px] shrink-0" />
                <span className="min-w-0 flex-1 text-[15px] font-medium">{t('remote.t146')}</span>
                <ChevronRight className="size-4 shrink-0 opacity-60" />
              </button>
              ) : confirmOpen ? (
              <div role="alert" className="flex flex-wrap items-center justify-between gap-2 px-4 py-3">
                <div className="min-w-0 flex-1 space-y-0.5">
                  <div className="text-sm font-medium text-destructive">{t('remote.t151')}</div>
                  <div className="text-xs text-muted-foreground">{t('remote.t152')}</div>
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <Button size="sm" variant="ghost" disabled={run.isPending} onClick={() => setConfirmOpen(false)}>
                    {t('common.t001')}
                  </Button>
                  <Button
                    size="sm"
                    variant="destructive"
                    disabled={run.isPending}
                    onClick={() => {
                      go('indefinite', 0, t('remote.t134'));
                      setConfirmOpen(false);
                    }}
                  >
                    {t('remote.t153')}
                  </Button>
                </div>
              </div>
            ) : (
              <button
                type="button"
                disabled={run.isPending}
                onClick={() => setConfirmOpen(true)}
                className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left text-destructive transition-colors active:bg-accent"
              >
                <LockKeyholeOpen className="size-[18px] shrink-0" />
                <span className="min-w-0 flex-1 text-[15px]">{t('remote.t147')}</span>
                <ChevronRight className="size-4 shrink-0 opacity-60" />
              </button>
            )}
          </>
        )}
      </section>

      <section className="space-y-2">
        <p className="px-1 text-xs font-medium text-muted-foreground">{t('remote.t148')}</p>
        <div className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
          <div className="px-4 py-1">
            {days.length ? (
              <div className="divide-y divide-border/60 text-sm">
                {days.map((day: any) => (
                  <div key={day.label} className="flex items-center justify-between py-3 tabular-nums">
                    <span className="font-medium text-foreground">{day.label}</span>
                    <span className="text-xs text-muted-foreground">
                      {day.answered} {t('remote.t149')} {day.accuracy}% · {Number(day.watch).toFixed(0)} {t('common.t024')}</span>
                  </div>
                ))}
              </div>
            ) : (
              <p className="py-6 text-center text-xs text-muted-foreground">{t('remote.t150')}</p>
            )}
          </div>
          <div className="h-px bg-border/80" />
          <button
            type="button"
            onClick={() => (location.hash = '/records')}
            className="flex w-full items-center justify-between gap-2 px-4 py-3 text-left text-sm font-medium text-primary transition-colors active:bg-accent"
          >
            <span className="truncate">{t('v4.todayViewRecords')}</span>
            <ChevronRight className="size-4 shrink-0 opacity-70" />
          </button>
        </div>
      </section>

      <RemoteActionDialog
        custom={custom}
        isTv={device?.flavor === 'tv'}
        adjustSign={adjustSign}
        balanceMinutes={Math.ceil(((learning.remainingSeconds || 0) + (learning.freeQuotaSeconds || 0)) / 60)}
        pending={run.isPending}
        onChangeCustom={setCustom}
        onChangeAdjustSign={setAdjustSign}
        onSubmit={submitCustom}
      />
      <ReminderDialog open={reminderOpen} onOpenChange={setReminderOpen} />
    </div>
  );
}
