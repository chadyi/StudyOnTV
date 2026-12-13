import { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { LoaderCircle, Send } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import { adbHintToDeviceCommands } from '@/lib/adb-command';
import { Button } from '@/components/ui/button';

type Props = {
  /** 原始电脑端 adb 提示文本；经 adbHintToDeviceCommands 翻译后发到设备 shell */
  command: string;
  /** 安装场景：走 /api/update/install-adb 兜底（command 仅作展示，不参与发送） */
  install?: boolean;
};

export default function AdbSendButton({ command, install = false }: Props) {
  const [output, setOutput] = useState<string | null>(null);

  const send = useMutation({
    mutationFn: () => {
      if (install) return api('/api/update/install-adb', 'POST', {}, 210000);
      const device = adbHintToDeviceCommands(command);
      if (device.length === 0) throw new Error(t('device.adbSendEmpty'));
      return api('/api/tv-remote/shell', 'POST', { command: device.join('\n') }, 60000);
    },
    onSuccess: (result: any) => {
      const ok = !!result?.ok;
      const text = String(result?.output || '');
      setOutput(text || (ok ? t('device.adbSendOk') : t('device.adbSendFail')));
      if (install) {
        if (ok) toast.success(t('device.adbSendOk'));
        else toast.error(t('device.adbSendFail'));
      }
    },
    onError: (error: any) => {
      setOutput(error?.message || t('device.adbSendFail'));
      toast.error(error?.message || t('device.adbSendFail'));
    },
  });

  return (
    <div className="space-y-2">
      <div className="flex justify-end">
        <Button variant="outline" disabled={send.isPending} onClick={() => send.mutate()}>
          {send.isPending ? <LoaderCircle className="animate-spin" /> : <Send />}
          {send.isPending ? t('device.adbSendRunning') : t('device.adbSend')}
        </Button>
      </div>
      {output !== null && (
        <pre className="max-h-40 overflow-y-auto overflow-x-auto rounded-lg border border-border/70 bg-muted/40 p-3 font-mono text-xs leading-5 whitespace-pre-wrap break-all">
          {output}
        </pre>
      )}
    </div>
  );
}
