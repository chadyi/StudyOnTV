import { t } from '@/i18n';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/api';
import KeepAlivePanel from '@/KeepAlivePanel';
import DeviceBackupSection from '@/components/device/DeviceBackupSection';
import DeviceOverviewSection from '@/components/device/DeviceOverviewSection';
import DeviceSecuritySection from '@/components/device/DeviceSecuritySection';

export default function DeviceCoreSettings({
  sessionId,
  device,
  onPasswordChanged,
}: {
  sessionId: number;
  device?: any;
  onPasswordChanged: () => void;
}) {
  const deviceQuery = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    refetchInterval: 15000,
  });
  const deviceData = deviceQuery.data ?? device;

  const scrollToKeepAlive = () => {
    document.getElementById('setting-keepalive')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  return (
    <div className="space-y-5">
      <div id="setting-device" className="scroll-mt-20">
        <DeviceOverviewSection
          sessionId={sessionId}
          deviceData={deviceData}
          onOpenKeepAlive={scrollToKeepAlive}
        />
      </div>

      <div id="setting-keepalive" className="scroll-mt-20">
        <KeepAlivePanel sessionId={sessionId} />
      </div>

      <div id="setting-security" className="scroll-mt-20 space-y-2">
        <p className="px-1 text-xs font-medium text-muted-foreground">{t('app.t032')}</p>
        <DeviceSecuritySection onPasswordChanged={onPasswordChanged} />
      </div>

      <div id="setting-backup" className="scroll-mt-20">
        <DeviceBackupSection />
      </div>
    </div>
  );
}
