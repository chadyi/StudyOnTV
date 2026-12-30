import { useEffect, useState } from 'react';
import { Copy, ExternalLink } from 'lucide-react';
import { toast } from 'sonner';
import { t } from '@/i18n';
import { copyText } from '@/lib/clipboard';
import {
  COMMUNITY_QR_URLS,
  PROJECT_HOME_URL,
  PROJECT_ISSUES_URL,
  grantCommunityBadge,
  snoozeCommunityPrompt,
} from '@/lib/study-badges';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import MedalSvg from './MedalSvg';

export default function CommunityJoinDialog({
  open,
  onOpenChange,
  localOnly,
  onClaimed,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  localOnly?: boolean;
  onClaimed?: () => void;
}) {
  const [qrIndex, setQrIndex] = useState(0);

  useEffect(() => {
    if (open) setQrIndex(0);
  }, [open]);

  const qrUrl = !localOnly && qrIndex < COMMUNITY_QR_URLS.length ? COMMUNITY_QR_URLS[qrIndex] : null;

  const dismiss = () => {
    snoozeCommunityPrompt();
    onOpenChange(false);
  };

  const confirmJoin = () => {
    grantCommunityBadge();
    toast.success(t('badges.joinGrantedToast'));
    onOpenChange(false);
    onClaimed?.();
  };

  const copyHome = async () => {
    const res = await copyText(PROJECT_HOME_URL);
    if (res === 'ok') toast.success(t('bank.t030'));
    else toast.error(t('common.t013'));
  };

  return (
    <Dialog
      open={open}
      onOpenChange={nextOpen => {
        if (!nextOpen) dismiss();
      }}
    >
      <DialogContent
        className="sm:max-w-sm"
        onOpenAutoFocus={e => e.preventDefault()}
      >
        <DialogHeader className="items-center text-center">
          <MedalSvg id="community" tone="emerald" shape="rosette" unlocked size={72} className="mb-1 drop-shadow-sm" />
          <DialogTitle>{t('badges.joinTitle')}</DialogTitle>
          <DialogDescription>{t('badges.joinDesc')}</DialogDescription>
        </DialogHeader>

        <div className="flex flex-col items-center gap-2.5 py-1">
          {qrUrl ? (
            <>
              <div className="overflow-hidden rounded-2xl shadow-sm ring-1 ring-border/60">
                <img
                  src={qrUrl}
                  alt={t('badges.joinQrAlt')}
                  className="block max-h-56 w-auto object-contain"
                  referrerPolicy="no-referrer"
                  onError={() => setQrIndex(prev => prev + 1)}
                />
              </div>
              <p className="text-center text-xs leading-5 text-muted-foreground">
                {t('badges.joinQrHint')}
              </p>
            </>
          ) : (
            <div className="w-full space-y-2.5 rounded-xl bg-muted/60 p-3.5 text-center">
              <p className="text-xs leading-5 text-muted-foreground">
                {t('badges.joinQrFallback')}
              </p>
              <div className="flex flex-wrap items-center justify-center gap-2">
                <Button type="button" size="sm" variant="outline" onClick={copyHome}>
                  <Copy />
                  {t('badges.joinCopySite')}
                </Button>
                {!localOnly && (
                  <Button type="button" size="sm" variant="outline" asChild>
                    <a href={PROJECT_ISSUES_URL} target="_blank" rel="noreferrer">
                      <ExternalLink />
                      Issues
                    </a>
                  </Button>
                )}
              </div>
            </div>
          )}
        </div>

        <DialogFooter>
          <Button type="button" variant="ghost" onClick={dismiss}>
            {t('badges.joinLater')}
          </Button>
          <Button type="button" onClick={confirmJoin}>
            {t('badges.joinConfirm')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
