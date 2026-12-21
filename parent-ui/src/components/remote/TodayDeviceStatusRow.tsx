import { t } from '@/i18n';
import { useQuery } from '@tanstack/react-query';
import { ChevronRight, Smartphone, Tv } from 'lucide-react';
import { api } from '@/api';

const KNOWN_APP_NAMES: Record<string, string> = {
  'com.ktcp.video': '腾讯视频',
  'com.tencent.qqlivetv': '腾讯视频',
  'com.tencent.qqlive': '腾讯视频',
  'com.gitvdemo.video': '爱奇艺',
  'com.qiyi.video': '爱奇艺',
  'com.cibn.tv': '优酷',
  'com.youku.phone': '优酷',
  'com.hunantv.license': '芒果TV',
  'com.hunantv.imgo.activity': '芒果TV',
  'com.xiaodianshi.tv.yst': '哔哩哔哩',
  'tv.danmaku.bili': '哔哩哔哩',
  'com.ss.android.ugc.aweme': '抖音',
  'com.smile.gifmaker': '快手',
  'com.xingin.xhs': '小红书',
  'com.google.android.youtube.tv': 'YouTube',
  'com.google.android.youtube': 'YouTube',
  'com.netflix.ninja': 'Netflix',
  'com.netflix.mediaclient': 'Netflix',
};

function resolveForegroundAppName(
  pkgRaw: unknown,
  apps: Array<{ package?: string; name?: string }> | undefined,
  homePackage?: string,
  homeLabel?: string,
): string {
  const pkg = String(pkgRaw || '').trim();
  if (!pkg || pkg.startsWith('com.studyontv.')) return '';
  if (homePackage && pkg === homePackage) return homeLabel?.trim() || t('v4.todayDeviceAppHome');
  const matched = apps?.find(a => a.package === pkg)?.name?.trim();
  if (matched) return matched;
  if (KNOWN_APP_NAMES[pkg]) return KNOWN_APP_NAMES[pkg];
  const lower = pkg.toLowerCase();
  if (lower === 'com.android.settings' || lower.endsWith('.tv.settings') || lower.endsWith('.settings')) {
    return t('v4.todayDeviceAppSettings');
  }
  if (
    lower.includes('launcher') ||
    lower.includes('tvhome') ||
    lower.endsWith('.home') ||
    lower.endsWith('.desktop')
  ) {
    return t('v4.todayDeviceAppHome');
  }
  return pkg;
}

export default function TodayDeviceStatusRow({
  sessionId,
  device,
}: {
  sessionId: number;
  device?: any;
}) {
  const monitor = device?.monitor;
  const fgPkgRaw = String(monitor?.foregroundPackage || '').trim();
  const appsQuery = useQuery<{ items?: Array<{ package?: string; name?: string }> }>({
    queryKey: ['apps', sessionId],
    queryFn: () => api('/api/apps'),
    enabled: Boolean(fgPkgRaw) && !fgPkgRaw.startsWith('com.studyontv.'),
    staleTime: 5 * 60_000,
  });

  const DeviceIcon = device?.flavor === 'tv' ? Tv : Smartphone;
  const deviceServiceOff = monitor?.service === false;
  const fgAppName = resolveForegroundAppName(
    monitor?.foregroundPackage,
    appsQuery.data?.items,
    device?.desktop?.homePackage,
    device?.desktop?.homeLabel,
  );
  const statusText = deviceServiceOff
    ? t('v4.todayDeviceStatusServiceOff')
    : monitor?.screenOn === false
      ? t('v4.todayDeviceStatusScreenOff')
      : monitor?.gateVisible || monitor?.gate || monitor?.ownActivityForeground
        ? t('v4.todayDeviceStatusStudying')
        : monitor?.screenOn === true
          ? fgAppName
            ? t('v4.todayDeviceStatusUsingApp', { p1: fgAppName })
            : t('v4.todayDeviceStatusScreenOn')
          : fgAppName
            ? t('v4.todayDeviceStatusUsingApp', { p1: fgAppName })
            : t('v4.todayDeviceStatusOnline');
  const statusDot = deviceServiceOff
    ? 'bg-amber-500'
    : monitor?.screenOn === false
      ? 'bg-muted-foreground/50'
      : monitor?.gateVisible || monitor?.gate || monitor?.ownActivityForeground
        ? 'bg-primary'
        : 'bg-emerald-500';

  return (
    <button
      type="button"
      onClick={() => (location.hash = deviceServiceOff ? '/settings/keepalive' : '/settings/device')}
      className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
    >
      <DeviceIcon className="size-[18px] shrink-0 text-foreground/75" />
      <span className="min-w-0 flex-1 text-[15px]">{t('v4.todayDeviceStatus')}</span>
      <span className="inline-flex min-w-0 max-w-[58%] items-center gap-1.5 text-sm text-muted-foreground">
        <span className={`size-2 shrink-0 rounded-full ${statusDot}`} />
        <span className="truncate">{statusText}</span>
      </span>
      <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
    </button>
  );
}
