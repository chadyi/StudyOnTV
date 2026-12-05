import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ChartColumn,
  ChevronDown,
  ChevronRight,
  ClipboardCheck,
  LockKeyhole,
  LockKeyholeOpen,
  SlidersHorizontal,
} from 'lucide-react';
import { toast } from 'sonner';
import { api } from './api';
import RemoteActionDialog, { type CustomRemoteAction } from './components/remote/RemoteActionDialog';
import RemoteSummaryCard from './components/remote/RemoteSummaryCard';
import { SevenDayWatchChart } from './components/remote/RemoteWatchCharts';
import { defaults } from './schema';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import { FieldDescription } from '@/components/ui/field';

const fmt = (seconds: number) => {
  const minutes = Math.ceil(seconds / 60);
  if (minutes >= 60) {
    return `${Math.floor(minutes / 60)} 小时${minutes % 60 ? ` ${minutes % 60} 分` : ''}`;
  }
  return `${minutes} 分钟`;
};

const reasonText: Record<string, string> = {
  quota: '今日时长已用完',
  rounds: '今日任务已完成',
  schedule: '不在可用时段',
  timeup: '需先完成学习任务',
  rest: '强制休息中',
  feedback: '请先查看答题解析',
  '': '可使用',
};

export default function RemotePage({ state, sessionId }: { state: any; sessionId: number }) {
  const client = useQueryClient();
  const reviews = useQuery({
    queryKey: ['reviews', sessionId],
    queryFn: () => api('/api/reviews'),
    refetchInterval: 15000,
  });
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
          patch.supervisionEnabled ? '已切换为「先答题，再看电视」' : '已切换为「只学习，不锁屏」',
        );
      } else {
        toast.success('学习配置已更新');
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
  const [showHistory, setShowHistory] = useState(false);
  const [custom, setCustom] = useState<CustomRemoteAction | null>(null);

  function submitCustom() {
    const minutes = Number(custom?.minutes);
    if (!custom) return;
    if (custom.mode === 'unlock' && custom.untilShutdown) {
      run.mutate({ action: 'unlock', minutes: 0, untilShutdown: true, label: '已临时解锁到本次关机' });
      setCustom(null);
      return;
    }
    if (custom.mode === 'credit') {
      if (!Number.isInteger(minutes) || minutes < 1 || minutes > 480) {
        return toast.error('请输入 1–480 分钟');
      }
      go(
        'credit',
        minutes * adjustSign,
        adjustSign > 0 ? `已加时 ${minutes} 分钟` : `已收走 ${minutes} 分钟`,
      );
      setCustom(null);
      return;
    }
    if (
      custom.mode !== 'indefinite' &&
      (!Number.isInteger(minutes) || minutes < 1 || minutes > (custom.mode === 'unlock' ? 1440 : 10080))
    ) {
      return toast.error(custom.mode === 'unlock' ? '请输入 1–1440 分钟' : '请输入 1–10080 分钟');
    }
    go(
      custom.mode,
      minutes,
      custom.mode === 'unlock' ? `已解锁 ${fmt(minutes * 60)}` : `已锁定 ${fmt(minutes * 60)}`,
    );
    setCustom(null);
  }

  if (!learning) return <FieldDescription className="py-16 text-center">正在连接设备…</FieldDescription>;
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
      ? '管控已暂停'
      : mode === 'unlock'
        ? '已临时解锁'
        : mode === 'lock'
          ? '已暂停使用'
          : learning.free
            ? '自由时段'
            : reasonText[learning.reason] || '可使用';

  const planSummary = !supervisionEnabled
    ? state.config?.memorizeFirst
      ? '先背再测'
      : `每组 ${state.config?.questionsPerRound || 0} 题`
    : `每组 ${state.config?.questionsPerRound || 0} 题 · 奖 ${
        state.config?.difficultyRewardEnabled ? '按星级' : `${state.config?.sessionMinutes || 0} 分`
      }`;

  return (
    <div className="space-y-4 pb-6">
      <div className="grid grid-cols-2 rounded-xl bg-secondary p-1" role="tablist" aria-label="运行模式">
        <button
          type="button"
          role="tab"
          aria-selected={!supervisionEnabled}
          disabled={switchMode.isPending}
          onClick={() => {
            if (supervisionEnabled) switchMode.mutate({ supervisionEnabled: false });
          }}
          className={`rounded-lg px-3 py-2 text-[13px] transition-colors ${
            !supervisionEnabled
              ? 'bg-card font-semibold text-foreground shadow-xs'
              : 'font-normal text-muted-foreground hover:text-foreground'
          }`}
        >
          只学习，不锁屏
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={supervisionEnabled}
          disabled={switchMode.isPending}
          onClick={() => {
            if (!supervisionEnabled) switchMode.mutate({ supervisionEnabled: true });
          }}
          className={`rounded-lg px-3 py-2 text-[13px] transition-colors ${
            supervisionEnabled
              ? 'bg-card font-semibold text-foreground shadow-xs'
              : 'font-normal text-muted-foreground hover:text-foreground'
          }`}
        >
          先答题，再看电视
        </button>
      </div>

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
        onCancelOverride={() => go('cancel', 0, '已恢复学习规则')}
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
          onClick={() => (location.hash = '/rules')}
          className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
        >
          <SlidersHorizontal className="size-[18px] shrink-0 text-foreground/75" />
          <span className="min-w-0 flex-1 text-[15px]">学习计划</span>
          <span className="truncate text-sm text-muted-foreground">{planSummary}</span>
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
              <span className="min-w-0 flex-1 text-[15px]">待批改作业</span>
              <Badge variant="destructive" className="h-5 px-1.5 text-[11px] tabular-nums">
                {pendingCount}
              </Badge>
              <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
            </button>
          </>
        )}

        <div className="ms-12 h-px bg-border/80" />
        <button
          type="button"
          aria-expanded={showHistory}
          onClick={() => setShowHistory((v) => !v)}
          className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
        >
          <ChartColumn className="size-[18px] shrink-0 text-foreground/75" />
          <span className="min-w-0 flex-1 text-[15px]">近 7 天记录</span>
          <span className="text-sm text-muted-foreground">{showHistory ? '收起' : '展开'}</span>
          <ChevronDown
            className={`size-4 shrink-0 text-muted-foreground/60 transition-transform ${showHistory ? 'rotate-180' : ''}`}
          />
        </button>

        {showHistory && (
          <div className="border-t border-border/70 px-4 py-4">
            {days.length ? (
              <div className="space-y-3">
                <SevenDayWatchChart days={days} />
                <div className="divide-y divide-border/60 text-xs">
                  {days.slice(0, 5).map((day: any) => (
                    <div key={day.label} className="flex items-center justify-between py-2 tabular-nums">
                      <span className="font-medium text-foreground">{day.label}</span>
                      <span className="text-muted-foreground">
                        {day.answered} 题 · 正确率 {day.accuracy}% · {Number(day.watch).toFixed(0)} 分钟
                      </span>
                    </div>
                  ))}
                </div>
              </div>
            ) : (
              <p className="py-6 text-center text-xs text-muted-foreground">暂无使用记录</p>
            )}
          </div>
        )}

        {supervisionEnabled && (!mode || mode === 'indefinite') && (
          <>
            <div className="ms-12 h-px bg-border/80" />
            {mode === 'indefinite' ? (
              <button
                type="button"
                disabled={run.isPending}
                onClick={() => go('cancel', 0, '管控已恢复')}
                className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left text-primary transition-colors active:bg-accent"
              >
                <LockKeyhole className="size-[18px] shrink-0" />
                <span className="min-w-0 flex-1 text-[15px] font-medium">恢复管控</span>
                <ChevronRight className="size-4 shrink-0 opacity-60" />
              </button>
            ) : (
              <button
                type="button"
                disabled={run.isPending}
                onClick={() => setConfirmOpen(true)}
                className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left text-destructive transition-colors active:bg-accent"
              >
                <LockKeyholeOpen className="size-[18px] shrink-0" />
                <span className="min-w-0 flex-1 text-[15px]">暂停管控</span>
                <ChevronRight className="size-4 shrink-0 opacity-60" />
              </button>
            )}
          </>
        )}
      </section>

      <Dialog open={confirmOpen} onOpenChange={setConfirmOpen}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>确认暂停管控？</DialogTitle>
            <DialogDescription>暂停后孩子可以无限使用，随时可点「恢复管控」。</DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirmOpen(false)}>
              取消
            </Button>
            <Button
              variant="destructive"
              disabled={run.isPending}
              onClick={() => {
                go('indefinite', 0, '管控已暂停');
                setConfirmOpen(false);
              }}
            >
              确认暂停
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <RemoteActionDialog
        custom={custom}
        isTv={state?.device?.flavor === 'tv'}
        adjustSign={adjustSign}
        balanceMinutes={Math.ceil(((learning.remainingSeconds || 0) + (learning.freeQuotaSeconds || 0)) / 60)}
        pending={run.isPending}
        onChangeCustom={setCustom}
        onChangeAdjustSign={setAdjustSign}
        onSubmit={submitCustom}
      />
    </div>
  );
}
