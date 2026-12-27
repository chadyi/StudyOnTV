import { t } from '@/i18n';
import { useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle, Terminal } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Button } from '@/components/ui/button';
import { ListRow } from '@/components/ui/list';

type InstallResult = { status: 'ok' | 'restarting' | 'error'; output: string };

function isLikelySelfRestartDisconnect(error: any, elapsedMs: number): boolean {
  if (elapsedMs < 1200) return false;
  const msg = String(error?.message || '').toLowerCase();
  const status = Number(error?.status || 0);
  if (status === 502 || status === 503 || status === 504) return true;
  return (
    status === 0 &&
    (msg.includes('fetch') ||
      msg.includes('network') ||
      msg.includes('abort') ||
      msg.includes('eof') ||
      msg.includes('reset') ||
      msg.includes('超时') ||
      msg.includes('连接'))
  );
}

/**
 * 更新页「用 ADB 安装」兜底：APK 已下载但系统安装器失败时，
 * 改走本机回环 ADB 执行 `pm install -r`，并把真实输出回显给家长。
 */
export default function DeviceAdbInstallFallback({
  visible,
  disabled,
}: {
  visible: boolean;
  disabled: boolean;
}) {
  const client = useQueryClient();
  const startedAtRef = useRef(0);
  const [result, setResult] = useState<InstallResult | null>(null);

  const scheduleRefresh = () => {
    window.setTimeout(() => {
      void client.invalidateQueries({ queryKey: ['device'] });
      void client.invalidateQueries({ queryKey: ['update'] });
    }, 3500);
  };

  const installAdb = useMutation({
    mutationFn: () => {
      startedAtRef.current = Date.now();
      return api('/api/update/install-adb', 'POST', {}, 210000);
    },
    onSuccess: (res: any) => {
      const ok = Boolean(res?.ok);
      const output = typeof res?.output === 'string' ? res.output : '';
      setResult({ status: ok ? 'ok' : 'error', output });
      if (ok) {
        toast.success(t('device.adbInstallSuccess'));
        scheduleRefresh();
      } else {
        toast.error(t('device.adbInstallFailed'));
      }
    },
    onError: (error: any) => {
      const elapsed = Date.now() - startedAtRef.current;
      // 覆盖安装自身时系统会在提交瞬间重启应用进程，HTTP 连接被断开通常代表安装已触发
      if (isLikelySelfRestartDisconnect(error, elapsed)) {
        const notice = t('device.adbInstallRestarting');
        setResult({ status: 'restarting', output: notice });
        toast.message(notice);
        scheduleRefresh();
        return;
      }
      const msg = error?.message || t('device.adbInstallFailed');
      setResult({ status: 'error', output: msg });
      toast.error(msg);
    },
  });

  if (!visible) return null;

  const statusTone =
    result?.status === 'ok'
      ? 'text-status-success'
      : result?.status === 'restarting'
        ? 'text-foreground'
        : 'text-destructive';
  const statusLabel =
    result?.status === 'ok'
      ? t('device.adbInstallSuccess')
      : result?.status === 'restarting'
        ? t('device.adbInstallRestarting')
        : t('device.adbInstallFailed');

  return (
    <>
      <ListRow title={t('device.adbInstall')}>
        <Button
          size="sm"
          variant="outline"
          disabled={installAdb.isPending || disabled}
          onClick={() => installAdb.mutate()}
        >
          {installAdb.isPending ? <LoaderCircle className="animate-spin" /> : <Terminal className="size-4" />}
          {installAdb.isPending ? t('device.adbInstallRunning') : t('device.adbInstall')}
        </Button>
      </ListRow>
      {result && (
        <div className="space-y-1.5 py-3">
          <span className={`text-xs font-medium ${statusTone}`}>{statusLabel}</span>
          {result.output && result.output !== statusLabel && (
            <pre className="max-h-40 overflow-auto whitespace-pre-wrap break-words rounded-lg border border-border/70 bg-muted/40 p-2.5 font-mono text-xs leading-5">
              {result.output}
            </pre>
          )}
        </div>
      )}
    </>
  );
}
