import { t } from '@/i18n';
import { useQuery } from '@tanstack/react-query';
import { ExternalLink } from 'lucide-react';
import { api } from '@/api';
import { SettingItem, SettingsCard } from '@/components/device/DeviceSettingsFrame';
import DeviceUpdateSection from '@/components/device/DeviceUpdateSection';

export default function AboutUpdateSettings({
  sessionId,
  device,
  localOnly,
}: {
  sessionId: number;
  device?: any;
  localOnly: boolean;
}) {
  const deviceQuery = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    refetchInterval: 15000,
  });
  const deviceData = deviceQuery.data ?? device;
  const effectiveLocalOnly = localOnly || !!deviceData?.localOnly;
  const editionLabel = deviceData
    ? `${deviceData.flavor === 'tv' ? t('common.t020') : t('common.t021')}${deviceData.desktop?.supported ? t('device.t102') : ''}`
    : '';
  const address = deviceData?.ip ? `${deviceData.ip}:${deviceData.port}` : '';

  return (
    <div className="space-y-5">
      <div id="setting-update" className="scroll-mt-20">
        <DeviceUpdateSection sessionId={sessionId} deviceData={effectiveLocalOnly ? { ...deviceData, localOnly: true } : deviceData} />
      </div>

      <div id="setting-about" className="scroll-mt-20">
        <SettingsCard title={t('v4.settingsAboutCard')}>
          <SettingItem title={t('v4.aboutApp')}>
            <span className="text-sm text-muted-foreground">
              {t('app.t097')}{editionLabel ? ` · ${editionLabel}` : ''}
            </span>
          </SettingItem>
          {address && (
            <SettingItem title={t('v4.aboutAddress')}>
              <span className="text-sm tabular-nums text-muted-foreground">{address}</span>
            </SettingItem>
          )}
          <SettingItem title={t('v4.aboutSource')}>
            {effectiveLocalOnly ? (
              <span className="text-sm text-muted-foreground">github.com/chadyi/StudyOnTV</span>
            ) : (
              <a
                href="https://github.com/chadyi/StudyOnTV"
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1 text-sm text-primary hover:underline"
              >
                <span>GitHub</span>
                <ExternalLink className="size-3.5" />
              </a>
            )}
          </SettingItem>
        </SettingsCard>
      </div>
    </div>
  );
}
