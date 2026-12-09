import { t } from '@/i18n';
import { useState } from 'react';
import { BookOpen, CloudDownload, ShieldAlert, X } from 'lucide-react';
import { Button } from '@/components/ui/button';

const DISMISSED_UPDATE_KEY = 'sotv.home.dismissedUpdate';
const DISMISSED_LOW_BANK_KEY = 'sotv.home.dismissedLowBank';

let pendingOpenBankMarket = false;

/** 从首页快捷入口进入题库页后，自动打开「官方题库市场」弹窗。 */
export function requestOpenBankMarket() {
  pendingOpenBankMarket = true;
}

export function consumeOpenBankMarket(): boolean {
  if (!pendingOpenBankMarket) return false;
  pendingOpenBankMarket = false;
  return true;
}

function readSessionFlag(key: string): string {
  try {
    return window.sessionStorage.getItem(key) || '';
  } catch {
    return '';
  }
}

function writeSessionFlag(key: string, value: string) {
  try {
    window.sessionStorage.setItem(key, value);
  } catch {
    // 隐私模式或受限 WebView 忽略持久化失败，保持内存态关闭即可
  }
}

type Props = {
  supervisionEnabled: boolean;
  questionCount?: number;
  device?: any;
  update?: any;
  localOnly?: boolean;
};

/**
 * 首页顶部紧凑行动提示区：只在存在明确待办（新版已就绪、管控权限异常、题库偏少）时展示。
 */
export default function HomeActionNotices({
  supervisionEnabled,
  questionCount,
  device,
  update,
  localOnly = false,
}: Props) {
  const [dismissedUpdate, setDismissedUpdate] = useState(() => readSessionFlag(DISMISSED_UPDATE_KEY));
  const [dismissedLowBank, setDismissedLowBank] = useState(
    () => readSessionFlag(DISMISSED_LOW_BANK_KEY) === '1',
  );

  const latestVersion = typeof update?.latest === 'string' ? update.latest.trim() : '';
  const showUpdateReady =
    !localOnly &&
    Boolean(update?.hasUpdate) &&
    Boolean(update?.apkReady) &&
    latestVersion.length > 0 &&
    dismissedUpdate !== latestVersion;

  const monitor = device?.monitor;
  const permissionIssues: string[] = [];
  if (supervisionEnabled && monitor) {
    if (monitor.overlay === false) permissionIssues.push(t('home.permOverlay'));
    if (monitor.usage === false) permissionIssues.push(t('home.permUsage'));
    if (monitor.accessibilityLost === true) {
      permissionIssues.push(t('home.permAccessibilityLost'));
    } else if (device?.flavor === 'tv' && monitor.accessibility === false) {
      permissionIssues.push(t('home.permAccessibilityOff'));
    }
  }
  const showPermAlert = permissionIssues.length > 0;

  const showLowBank =
    !localOnly &&
    typeof questionCount === 'number' &&
    questionCount <= 50 &&
    !dismissedLowBank;

  if (!showUpdateReady && !showPermAlert && !showLowBank) return null;

  return (
    <div className="space-y-2.5">
      {showUpdateReady && (
        <section className="flex items-center gap-3 rounded-2xl border border-primary/25 bg-card px-4 py-3">
          <CloudDownload className="size-4 shrink-0 text-primary" aria-hidden="true" />
          <div className="min-w-0 flex-1">
            <p className="truncate text-sm font-medium text-foreground">
              {t('home.updateReadyTitle', { p1: latestVersion })}
            </p>
            <p className="truncate text-xs text-muted-foreground">{t('home.updateReadyDesc')}</p>
          </div>
          <Button
            type="button"
            size="sm"
            className="h-7 shrink-0 rounded-full px-3 text-xs"
            onClick={() => {
              location.hash = '/settings/update';
            }}
          >
            {t('home.updateInstallNow')}
          </Button>
          <Button
            type="button"
            variant="ghost"
            size="icon"
            className="size-7 shrink-0 text-muted-foreground"
            aria-label={t('common.t016')}
            onClick={() => {
              setDismissedUpdate(latestVersion);
              writeSessionFlag(DISMISSED_UPDATE_KEY, latestVersion);
            }}
          >
            <X className="size-3.5" />
          </Button>
        </section>
      )}

      {showPermAlert && (
        <section className="flex items-center gap-3 rounded-2xl border border-amber-500/30 bg-card px-4 py-3">
          <ShieldAlert className="size-4 shrink-0 text-amber-600 dark:text-amber-400" aria-hidden="true" />
          <div className="min-w-0 flex-1">
            <p className="text-sm font-medium text-foreground">
              {t('home.permAlertTitle', { p1: permissionIssues.slice(0, 2).join('、') })}
            </p>
            <p className="text-xs text-muted-foreground">{t('home.permAlertDesc')}</p>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="h-7 shrink-0 rounded-full px-3 text-xs"
            onClick={() => {
              location.hash = '/settings/keepalive';
            }}
          >
            {t('home.permRepairNow')}
          </Button>
        </section>
      )}

      {showLowBank && (
        <section className="flex items-center gap-3 rounded-2xl border border-border bg-card px-4 py-3">
          <BookOpen className="size-4 shrink-0 text-primary" aria-hidden="true" />
          <div className="min-w-0 flex-1">
            <p className="truncate text-sm font-medium text-foreground">
              {t('home.lowBankTitle', { p1: questionCount })}
            </p>
            <p className="truncate text-xs text-muted-foreground">{t('home.lowBankDesc')}</p>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="h-7 shrink-0 rounded-full px-3 text-xs"
            onClick={() => {
              requestOpenBankMarket();
              location.hash = '/bank';
            }}
          >
            {t('home.lowBankAction')}
          </Button>
          <Button
            type="button"
            variant="ghost"
            size="icon"
            className="size-7 shrink-0 text-muted-foreground"
            aria-label={t('common.t016')}
            onClick={() => {
              setDismissedLowBank(true);
              writeSessionFlag(DISMISSED_LOW_BANK_KEY, '1');
            }}
          >
            <X className="size-3.5" />
          </Button>
        </section>
      )}
    </div>
  );
}
