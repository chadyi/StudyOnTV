import { t } from '@/i18n';
import { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { LoaderCircle, Terminal } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Button } from '@/components/ui/button';
import { SettingItem } from './DeviceSettingsFrame';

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
  const [result, setResult] = useState<{ ok: boolean; output: string } | null>(null);

  const installAdb = useMutation({
    mutationFn: () => api('/api/update/install-adb', 'POST', {}, 210000),
    onSuccess: (res: any) => {
      const ok = Boolean(res?.ok);
      const output = typeof res?.output === 'string' ? res.output : '';
      setResult({ ok, output });
      if (ok) toast.success(t('device.adbInstallSuccess'));
      else toast.error(t('device.adbInstallFailed'));
    },
    onError: (error: any) => {
      setResult({ ok: false, output: error?.message || t('device.adbInstallFailed') });
      toast.error(error?.message || t('device.adbInstallFailed'));
    },
  });

  if (!visible) return null;

  return (
    <>
      <SettingItem title={t('device.adbInstall')}>
        <Button
          variant="outline"
          disabled={installAdb.isPending || disabled}
          onClick={() => installAdb.mutate()}
        >
          {installAdb.isPending ? <LoaderCircle className="animate-spin" /> : <Terminal className="size-4" />}
          {installAdb.isPending ? t('device.adbInstallRunning') : t('device.adbInstall')}
        </Button>
      </SettingItem>
      {result && (
        <div className="space-y-1.5 py-3">
          <span
            className={`text-xs font-medium ${
              result.ok ? 'text-emerald-600 dark:text-emerald-400' : 'text-destructive'
            }`}
          >
            {result.ok ? t('device.adbInstallSuccess') : t('device.adbInstallFailed')}
          </span>
          <pre className="max-h-40 overflow-auto whitespace-pre-wrap break-words rounded-lg border border-border/70 bg-muted/40 p-2 font-mono text-[11px] leading-5">
            {result.output}
          </pre>
        </div>
      )}
    </>
  );
}
