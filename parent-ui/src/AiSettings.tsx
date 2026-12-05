import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ChevronRight } from 'lucide-react';
import { api } from './api';
import { builtinProviders } from './ai-providers';
import AiConfig from './AiConfig';

export default function AiSettings({ sessionId }: { sessionId: number }) {
  const [open, setOpen] = useState(false);
  const settings = useQuery({ queryKey: ['grading', sessionId], queryFn: () => api('/api/grading') });
  const data = settings.data;
  const ready = !!(
    data?.endpoint &&
    data?.model &&
    (data?.hasKey || data?.provider === 'ollama' || data?.provider === 'custom')
  );
  const providerName =
    builtinProviders.find(p => p.id === data?.provider)?.name || data?.provider || '自定义';

  return (
    <>
      <section className="space-y-2">
        <p className="px-1 text-xs font-medium text-muted-foreground">模型 API</p>
        <div className="overflow-hidden rounded-2xl bg-card px-4 py-1 dark:border dark:border-border sm:px-5">
          <div className="divide-y divide-border/60">
            <div className="flex items-center justify-between gap-3 py-3.5">
              <span className="text-sm font-medium text-foreground">当前状态</span>
              <span className="text-sm text-muted-foreground">
                {ready
                  ? data?.hasKey
                    ? '已配置（密钥已保存）'
                    : '已配置（局域网模型）'
                  : '未配置'}
              </span>
            </div>
            <button
              type="button"
              onClick={() => setOpen(true)}
              className="flex w-full items-center justify-between gap-3 py-3.5 text-left transition-opacity active:opacity-70"
            >
              <div className="min-w-0">
                <div className="text-sm font-medium text-foreground">服务商与模型</div>
                {data?.vision && (
                  <div className="mt-0.5 text-xs text-muted-foreground">已开启手写图像识别</div>
                )}
              </div>
              <span className="inline-flex min-w-0 items-center gap-1 text-sm text-muted-foreground">
                <span className="truncate">
                  {data?.model ? `${providerName} · ${data.model}` : '去配置'}
                </span>
                <ChevronRight className="size-4 shrink-0 text-muted-foreground/70" />
              </span>
            </button>
          </div>
        </div>
      </section>
      {open && <AiConfig sessionId={sessionId} onClose={() => setOpen(false)} />}
    </>
  );
}
