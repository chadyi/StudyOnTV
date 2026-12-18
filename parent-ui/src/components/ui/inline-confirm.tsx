import { useEffect, useState, type ReactNode } from 'react';
import { LoaderCircle } from 'lucide-react';
import { t } from '@/i18n';
import { Button } from '@/components/ui/button';
import { cn } from '@/lib/utils';

export function InlineConfirm({
  trigger,
  confirmLabel,
  cancelLabel,
  confirmVariant = 'destructive',
  size = 'sm',
  pending = false,
  disabled = false,
  resetKey,
  className,
  confirmClassName,
  cancelClassName,
  onConfirm,
}: {
  trigger: (open: () => void) => ReactNode;
  confirmLabel?: string;
  cancelLabel?: string;
  confirmVariant?: 'destructive' | 'default';
  size?: 'sm' | 'default' | 'lg';
  pending?: boolean;
  disabled?: boolean;
  resetKey?: string | number;
  className?: string;
  confirmClassName?: string;
  cancelClassName?: string;
  onConfirm: () => void | Promise<void>;
}) {
  const [confirming, setConfirming] = useState(false);

  useEffect(() => {
    setConfirming(false);
  }, [resetKey]);

  useEffect(() => {
    if (disabled) setConfirming(false);
  }, [disabled]);

  if (!confirming) {
    return <>{trigger(() => { if (!disabled && !pending) setConfirming(true); })}</>;
  }

  return (
    <span className={cn('inline-flex flex-wrap items-center gap-1.5', className)}>
      <Button
        type="button"
        size={size}
        variant={confirmVariant}
        disabled={pending}
        className={confirmClassName}
        onClick={() => {
          setConfirming(false);
          void onConfirm();
        }}
      >
        {pending ? <LoaderCircle className="animate-spin" /> : null}
        {confirmLabel || t('remote.t067')}
      </Button>
      <Button
        type="button"
        size={size}
        variant="ghost"
        disabled={pending}
        className={cancelClassName}
        onClick={() => setConfirming(false)}
      >
        {cancelLabel || t('common.t001')}
      </Button>
    </span>
  );
}

export function InlineConfirmBar({
  message,
  confirmLabel,
  cancelLabel,
  confirmVariant = 'destructive',
  pending = false,
  className,
  onConfirm,
  onCancel,
}: {
  message: ReactNode;
  confirmLabel?: string;
  cancelLabel?: string;
  confirmVariant?: 'destructive' | 'default';
  pending?: boolean;
  className?: string;
  onConfirm: () => void | Promise<void>;
  onCancel: () => void;
}) {
  return (
    <div
      role="alert"
      className={cn(
        'flex flex-wrap items-center justify-between gap-2 rounded-xl border border-destructive/25 bg-destructive/5 px-3 py-2.5 text-xs',
        className,
      )}
    >
      <span className="min-w-0 flex-1 leading-5 text-foreground">{message}</span>
      <div className="flex shrink-0 items-center gap-1.5">
        <Button type="button" size="sm" variant="ghost" disabled={pending} onClick={onCancel}>
          {cancelLabel || t('common.t001')}
        </Button>
        <Button
          type="button"
          size="sm"
          variant={confirmVariant}
          disabled={pending}
          onClick={() => void onConfirm()}
        >
          {pending ? <LoaderCircle className="animate-spin" /> : null}
          {confirmLabel || t('remote.t067')}
        </Button>
      </div>
    </div>
  );
}
