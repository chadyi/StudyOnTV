import { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { LoaderCircle, Send } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import { adbHintToDeviceCommands, joinDeviceCommands } from '@/lib/adb-command';
import { Button } from '@/components/ui/button';

/** 把电脑端 adb 提示翻成设备 shell 命令并发送；输出交给调用方放在按钮行下方展示。 */
export function useAdbSend(command: string, onSuccess?: () => void) {
  const [output, setOutput] = useState<string | null>(null);

  const send = useMutation({
    mutationFn: () => {
      const device = adbHintToDeviceCommands(command);
      if (device.length === 0) throw new Error(t('device.adbSendEmpty'));
      return api('/api/tv-remote/shell', 'POST', { command: joinDeviceCommands(device) }, 60000);
    },
    onSuccess: (result: any) => {
      const ok = !!result?.ok;
      const text = String(result?.output || '').trim();
      setOutput(text || (ok ? t('device.adbSendOk') : t('device.adbSendFail')));
      if (ok) onSuccess?.();
    },
    onError: (error: any) => {
      setOutput(error?.message || t('device.adbSendFail'));
      toast.error(error?.message || t('device.adbSendFail'));
    },
  });

  return { output, pending: send.isPending, send: () => send.mutate() };
}

export function AdbSendButton({ pending, onSend, size = 'sm' }: { pending: boolean; onSend: () => void; size?: 'sm' | 'default' }) {
  return (
    <Button size={size} variant="outline" disabled={pending} onClick={onSend}>
      {pending ? <LoaderCircle className="animate-spin" /> : <Send />}
      {pending ? t('device.adbSendRunning') : t('device.adbSend')}
    </Button>
  );
}

export function AdbSendOutput({ output }: { output: string | null }) {
  if (output === null) return null;
  return (
    <pre className="max-h-40 overflow-y-auto overflow-x-auto rounded-lg border border-border/70 bg-muted/40 p-3 font-mono text-xs leading-5 whitespace-pre-wrap break-all">
      {output}
    </pre>
  );
}
