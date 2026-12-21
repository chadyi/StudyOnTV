import type { ReactNode } from 'react';

export function SettingsCard({
  title,
  description,
  children,
  footer,
}: {
  title?: string;
  description?: string;
  children: ReactNode;
  footer?: ReactNode;
}) {
  const headerText = description || title;
  return (
    <section className="space-y-2">
      {headerText && (
        <p className="px-1 text-xs font-medium text-muted-foreground">{headerText}</p>
      )}
      <div className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
        <div className="divide-y divide-border/60 px-4 py-1 sm:px-5">{children}</div>
        {footer && <div className="flex justify-end gap-2 border-t border-border/60 px-4 py-3 sm:px-5">{footer}</div>}
      </div>
    </section>
  );
}

export function SettingItem({
  title,
  description,
  children,
  wideControl = false,
}: {
  title: ReactNode;
  description?: ReactNode;
  children?: ReactNode;
  wideControl?: boolean;
}) {
  const hasControl = children !== null && children !== undefined && children !== false;
  return (
    <div
      className={`flex gap-3 py-3.5 ${
        wideControl ? 'flex-col items-stretch sm:flex-row sm:items-center' : 'items-center justify-between'
      }`}
    >
      <div className="min-w-0 flex-1 space-y-0.5">
        <div className="text-[14.5px] font-normal text-foreground">{title}</div>
        {description && (
          <div className="break-words text-xs leading-5 text-muted-foreground">{description}</div>
        )}
      </div>
      {hasControl && (
        <div
          className={`flex shrink-0 items-center gap-2 ${
            wideControl ? 'w-full justify-end sm:w-auto' : 'ms-auto justify-end'
          }`}
        >
          {children}
        </div>
      )}
    </div>
  );
}
