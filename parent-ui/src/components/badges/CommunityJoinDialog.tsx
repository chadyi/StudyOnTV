import { useEffect, useRef, useState } from 'react';
import { Copy, ExternalLink, Loader2 } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import { copyText } from '@/lib/clipboard';
import {
  COMMUNITY_QR_URLS,
  PROJECT_HOME_URL,
  PROJECT_ISSUES_URL,
  grantCommunityBadge,
  saveDeviceCommunityState,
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
  const [qrLoaded, setQrLoaded] = useState(false);
  const imgRef = useRef<HTMLImageElement | null>(null);

  useEffect(() => {
    if (open) {
      setQrIndex(0);
      setQrLoaded(false);
    }
  }, [open]);

  const qrUrl = !localOnly && qrIndex < COMMUNITY_QR_URLS.length ? COMMUNITY_QR_URLS[qrIndex] : null;

  useEffect(() => {
    if (!open || !qrUrl) return;
    const img = imgRef.current;
    if (img && img.complete && img.naturalWidth > 0) {
      setQrLoaded(true);
    }
  }, [open, qrUrl]);

  const dismiss = () => {
    snoozeCommunityPrompt();
    void saveDeviceCommunityState(api, { dismissed: true });
    onOpenChange(false);
  };

  const confirmJoin = () => {
    grantCommunityBadge();
    void saveDeviceCommunityState(api, { joined: true });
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
              <div className="relative flex h-56 w-40 items-center justify-center overflow-hidden rounded-2xl bg-muted/50 shadow-sm ring-1 ring-border/60">
                {!qrLoaded && (
                  <div
                    role="status"
                    aria-live="polite"
                    className="absolute inset-0 flex flex-col items-center justify-center gap-2.5 bg-muted/60 px-3 text-center"
                  >
                    <div className="size-24 animate-pulse rounded-xl bg-muted-foreground/15" />
                    <span className="inline-flex items-center gap-1.5 text-xs text-muted-foreground">
                      <Loader2 className="size-3.5 animate-spin" />
                      {t('badges.joinQrLoading')}
                    </span>
                  </div>
                )}
                <img
                  ref={imgRef}
                  key={qrUrl}
                  src={qrUrl}
                  alt={t('badges.joinQrAlt')}
                  className={`block h-full w-full object-contain transition-opacity duration-200 ${qrLoaded ? 'opacity-100' : 'opacity-0'}`}
                  referrerPolicy="no-referrer"
                  onLoad={() => setQrLoaded(true)}
                  onError={() => {
                    setQrLoaded(false);
                    setQrIndex(prev => prev + 1);
                  }}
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
