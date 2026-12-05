import { useEffect, useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Check, LoaderCircle, MonitorSmartphone } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Input } from '@/components/ui/input';
import { Switch } from '@/components/ui/switch';
import { SettingItem, SettingsCard } from './DeviceSettingsFrame';
import DeviceStatusItems from './DeviceStatusItems';

type Props = {
  sessionId: number;
  deviceData: any;
  onOpenKeepAlive?: () => void;
};

export default function DeviceOverviewSection({ sessionId, deviceData, onOpenKeepAlive }: Props) {
  const client = useQueryClient();
  const localOnly = !!deviceData?.localOnly;
  const [name, setName] = useState('');
  const nameSession = useRef<number | null>(null);
  const submittedName = useRef('');

  useEffect(() => {
    if (deviceData && nameSession.current !== sessionId) {
      setName(deviceData.name || '');
      nameSession.current = sessionId;
      submittedName.current = '';
    }
  }, [deviceData?.name, sessionId]);

  const crash = useMutation({
    mutationFn: (patch: { consent?: boolean }) => api('/api/device/crash', 'PUT', patch),
    onSuccess: (result: any) => {
      client.setQueryData(['device', sessionId], (old: any) =>
        old ? { ...old, crashUpload: result.crashUpload } : old,
      );
      client.invalidateQueries({ queryKey: ['device', sessionId] });
    },
    onError: (error: any) => toast.error(error.message),
  });

  const rename = useMutation({
    mutationFn: (nextName: string) => api('/api/device', 'PUT', { name: nextName.trim() }),
    onSuccess: (_result, nextName) => {
      const savedName = nextName.trim();
      setName(current => (current === nextName ? savedName : current));
      client.setQueryData(['device', sessionId], (old: any) =>
        old ? { ...old, name: savedName } : old,
      );
      client.invalidateQueries({ queryKey: ['device', sessionId] });
    },
    onError: (error: any) => {
      submittedName.current = '';
      toast.error(error.message);
    },
  });

  const saveName = () => {
    const nextName = name.trim();
    if (!nextName || !deviceData || nextName === (deviceData.name || '').trim() || rename.isPending) {
      return;
    }
    submittedName.current = name;
    rename.mutate(nextName);
  };

  useEffect(() => {
    const nextName = name.trim();
    if (
      !nextName ||
      !deviceData ||
      nextName === (deviceData.name || '').trim() ||
      rename.isPending ||
      submittedName.current === name
    ) {
      return;
    }
    const timer = window.setTimeout(() => {
      if (submittedName.current === name) return;
      submittedName.current = name;
      rename.mutate(nextName);
    }, 700);
    return () => window.clearTimeout(timer);
  }, [name, deviceData?.name, rename.isPending, sessionId]);

  return (
    <SettingsCard
      title="设备"
      icon={MonitorSmartphone}
      description={
        deviceData
          ? `${deviceData.flavor === 'tv' ? '电视版' : '手机 / 平板版'}${deviceData.desktop?.supported ? ' · 内测版' : ''} v${deviceData.version} · ${deviceData.ip || '未连接 WiFi'}:${deviceData.port}`
          : undefined
      }
    >
      <DeviceStatusItems sessionId={sessionId} deviceData={deviceData} onOpenKeepAlive={onOpenKeepAlive} />

      {!localOnly && (
        <SettingItem title="参与软件体验提升计划">
          <Switch
            aria-label="参与软件体验提升计划"
            checked={!!deviceData?.crashUpload?.consent}
            disabled={crash.isPending || !deviceData}
            onCheckedChange={value => crash.mutate({ consent: value })}
          />
        </SettingItem>
      )}

      <SettingItem title="设备名称" wideControl>
        <div className="flex w-full items-center gap-2 sm:w-auto">
          <Input
            aria-label="设备名称"
            aria-invalid={!name.trim()}
            className="h-9 w-full sm:w-56"
            maxLength={32}
            autoComplete="off"
            value={name}
            onChange={event => setName(event.target.value)}
            onBlur={saveName}
            onKeyDown={event => {
              if (event.key === 'Enter') event.currentTarget.blur();
            }}
          />
          <span
            className="flex min-w-16 items-center justify-end gap-1 text-xs text-muted-foreground"
            aria-live="polite"
          >
            {rename.isPending ? (
              <>
                <LoaderCircle className="animate-spin" />
                保存中
              </>
            ) : !name.trim() ? (
              '不能为空'
            ) : name.trim() === (deviceData?.name || '').trim() ? (
              <>
                <Check />
                已保存
              </>
            ) : (
              '自动保存'
            )}
          </span>
        </div>
      </SettingItem>
    </SettingsCard>
  );
}
