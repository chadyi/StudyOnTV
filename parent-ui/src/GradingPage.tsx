import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, ClipboardCheck, History, LoaderCircle, RefreshCw } from 'lucide-react';
import { toast } from 'sonner';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import {
  Empty,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from '@/components/ui/empty';
import { Input } from '@/components/ui/input';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { api } from './api';
import GradedReviewItem from './components/grading/GradedReviewItem';
import PendingReviewCard from './components/grading/PendingReviewCard';

export default function GradingPage({ sessionId }: { sessionId: number }) {
  const settings = useQuery({ queryKey: ['grading', sessionId], queryFn: () => api('/api/grading') });
  const pending = useQuery({
    queryKey: ['reviews', sessionId],
    queryFn: () => api('/api/reviews'),
    refetchInterval: 5000,
  });
  // 批改完的作答从待批列表消失了，家长要能回看分数和批改意见；列表用 summary 模式，手写图按需再取
  const graded = useQuery({
    queryKey: ['reviews-graded', sessionId],
    queryFn: () => api('/api/reviews?state=all&view=summary'),
    refetchInterval: 15000,
  });
  const gradedItems: any[] = (graded.data?.items || []).filter(
    (review: any) => review.state === 'graded',
  );
  const client = useQueryClient();
  const [config, setConfig] = useState<any>({
    mode: 'manual',
    provider: 'deepseek',
    endpoint: 'https://api.deepseek.com/v1',
    model: 'deepseek-flash',
    vision: false,
    passScore: 60,
    apiKey: '',
    hasKey: false,
  });
  const [dirty, setDirty] = useState(false);
  const [failedSignature, setFailedSignature] = useState('');
  const [pendingIndex, setPendingIndex] = useState(0);
  const pendingItems: any[] = pending.data?.items || [];
  const safePendingIndex = pendingItems.length ? Math.min(pendingIndex, pendingItems.length - 1) : 0;
  const activePending = pendingItems[safePendingIndex] || null;

  useEffect(() => {
    if (settings.data && !dirty) setConfig({ mode: 'manual', ...settings.data, apiKey: '' });
  }, [settings.data, dirty]);

  function change(key: string, value: any) {
    setDirty(true);
    setConfig((current: any) => ({ ...current, [key]: value }));
  }

  const passScoreNum = Number(config.passScore);
  const payload = { ...config, passScore: passScoreNum };
  const signature = JSON.stringify(payload);
  const latestSignature = useRef(signature);
  latestSignature.current = signature;

  const save = useMutation({
    mutationFn: (value: any) => api('/api/grading', 'PUT', value),
    onSuccess: (response, body) => {
      client.setQueryData(['grading', sessionId], (old: any) =>
        old ? { ...old, ...response } : response,
      );
      if (latestSignature.current === JSON.stringify(body)) {
        setConfig((old: any) => ({ ...old, ...response, apiKey: '' }));
        setDirty(false);
        setFailedSignature('');
        toast.success('已保存');
      }
    },
    onError: (error: any, body) => {
      setFailedSignature(JSON.stringify(body));
      toast.error(error.message || '自动保存失败，请重试');
    },
  });

  const aiConfigured = !!(
    settings.data?.endpoint &&
    settings.data?.model &&
    (settings.data?.hasKey ||
      settings.data?.provider === 'ollama' ||
      settings.data?.provider === 'custom')
  );

  const valid =
    String(config.passScore).trim() !== '' &&
    Number.isInteger(passScoreNum) &&
    passScoreNum >= 1 &&
    passScoreNum <= 100 &&
    (config.mode !== 'ai' ||
      (() => {
        try {
          const url = new URL(config.endpoint);
          if (!/^https?:$/.test(url.protocol)) return false;
        } catch {
          return false;
        }
        return (
          !!config.model.trim() &&
          (!!config.hasKey ||
            !!config.apiKey.trim() ||
            config.provider === 'ollama' ||
            config.provider === 'custom')
        );
      })());

  useEffect(() => {
    if (!dirty || !valid || save.isPending || failedSignature === signature) return;
    const timer = window.setTimeout(() => save.mutate(payload), 800);
    return () => window.clearTimeout(timer);
  }, [signature, dirty, valid, save.isPending, failedSignature]);

  return (
    <div className="space-y-5">
      <section className="space-y-2">
        <p className="px-1 text-xs font-medium text-muted-foreground">批改设置</p>
        <div className="overflow-hidden rounded-2xl bg-card px-4 dark:border dark:border-border sm:px-5">
          <div className="divide-y divide-border/60">
            <div className="flex items-center justify-between gap-3 py-3.5">
              <span className="text-sm font-medium">批改方式</span>
              <Select value={config.mode || 'manual'} onValueChange={value => change('mode', value)}>
                <SelectTrigger aria-label="批改方式" className="w-40 sm:w-44">
                  <SelectValue>
                    {config.mode === 'ai' ? 'AI 自动批改' : '家长手动批改'}
                  </SelectValue>
                </SelectTrigger>
                <SelectContent>
                  <SelectItem value="manual">家长手动批改</SelectItem>
                  <SelectItem value="ai">AI 自动批改</SelectItem>
                </SelectContent>
              </Select>
            </div>
            <div className="flex items-center justify-between gap-3 py-3.5">
              <span className="text-sm font-medium">及格分</span>
              <div className="flex items-center gap-2">
                <Input
                  className="h-8 w-16 text-center tabular-nums"
                  aria-label="及格分"
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={100}
                  value={config.passScore}
                  onChange={event => change('passScore', event.target.value)}
                />
                <span className="text-sm text-muted-foreground">分</span>
              </div>
            </div>
            {config.mode === 'ai' && (
              <div className="flex items-center justify-between gap-3 py-3.5">
                <span className="text-sm font-medium">AI 服务</span>
                <div className="flex items-center gap-2">
                  <Badge variant={aiConfigured ? 'secondary' : 'outline'}>
                    {aiConfigured ? settings.data?.model || '已配置' : '未配置'}
                  </Badge>
                  <Button
                    variant="outline"
                    size="sm"
                    onClick={() => {
                      location.hash = '/settings/ai';
                    }}
                  >
                    去设置
                  </Button>
                </div>
              </div>
            )}
          </div>
        </div>
      </section>

      <section className="space-y-2">
        <div className="flex items-center justify-between px-1">
          <p className="text-xs font-medium text-muted-foreground">
            待批作答 · <span className="tabular-nums">{pendingItems.length}</span> 份
          </p>
          <div className="flex items-center gap-1">
            {pendingItems.length > 1 && (
              <div className="me-1 inline-flex items-center gap-1">
                <Button
                  variant="ghost"
                  size="icon"
                  className="size-7"
                  aria-label="上一题"
                  disabled={safePendingIndex <= 0}
                  onClick={() => setPendingIndex(Math.max(0, safePendingIndex - 1))}
                >
                  <ChevronLeft className="size-4" />
                </Button>
                <span className="text-xs text-muted-foreground tabular-nums">
                  {safePendingIndex + 1} / {pendingItems.length}
                </span>
                <Button
                  variant="ghost"
                  size="icon"
                  className="size-7"
                  aria-label="下一题"
                  disabled={safePendingIndex >= pendingItems.length - 1}
                  onClick={() => setPendingIndex(Math.min(pendingItems.length - 1, safePendingIndex + 1))}
                >
                  <ChevronRight className="size-4" />
                </Button>
              </div>
            )}
            <Button variant="ghost" size="sm" className="h-7 px-2 text-xs text-muted-foreground" onClick={() => pending.refetch()}>
              <RefreshCw className="size-3.5" />
              刷新
            </Button>
          </div>
        </div>
        <div className="overflow-hidden rounded-2xl bg-card px-4 dark:border dark:border-border sm:px-5">
          {pending.isLoading ? (
            <div className="flex items-center justify-center gap-2 py-12 text-sm text-muted-foreground">
              <LoaderCircle className="animate-spin" />
              正在读取作答
            </div>
          ) : !activePending ? (
            <Empty className="rounded-none border-0 py-12">
              <EmptyHeader>
                <EmptyMedia variant="icon">
                  <ClipboardCheck />
                </EmptyMedia>
                <EmptyTitle>暂无待批作答</EmptyTitle>
                <EmptyDescription>仅主观题与手写题需批改，客观题自动判分。</EmptyDescription>
              </EmptyHeader>
            </Empty>
          ) : (
            <PendingReviewCard
              key={activePending.id}
              review={activePending}
              sessionId={sessionId}
              ai={config.mode === 'ai'}
            />
          )}
        </div>
      </section>

      <section className="space-y-2">
        <div className="flex items-center justify-between px-1">
          <p className="text-xs font-medium text-muted-foreground">
            已批改 · <span className="tabular-nums">{gradedItems.length}</span> 份
          </p>
          <Button variant="ghost" size="sm" className="h-7 px-2 text-xs text-muted-foreground" onClick={() => graded.refetch()}>
            <RefreshCw className="size-3.5" />
            刷新
          </Button>
        </div>
        <div className="overflow-hidden rounded-2xl bg-card px-4 dark:border dark:border-border sm:px-5">
          {graded.isLoading ? (
            <div className="flex items-center justify-center gap-2 py-12 text-sm text-muted-foreground">
              <LoaderCircle className="animate-spin" />
              正在读取批改记录
            </div>
          ) : !gradedItems.length ? (
            <Empty className="rounded-none border-0 py-12">
              <EmptyHeader>
                <EmptyMedia variant="icon">
                  <History />
                </EmptyMedia>
                <EmptyTitle>还没有已批改的作答</EmptyTitle>
                <EmptyDescription>批改完成后会保留在这里，可以随时回看。</EmptyDescription>
              </EmptyHeader>
            </Empty>
          ) : (
            gradedItems.map((review: any) => <GradedReviewItem key={review.id} review={review} />)
          )}
        </div>
      </section>
    </div>
  );
}
