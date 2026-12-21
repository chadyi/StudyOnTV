import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { ChevronRight } from 'lucide-react';
import { cn } from '@/lib/utils';

/** 设置页当前要定位的锚点；折叠行据此自动展开，避免锚点落在收起的内容里。 */
export const SettingsFocusContext = createContext('');

/** 设置页与规则页共用的分组卡片：卡片外 12px 灰标题，右侧只放轻量状态。 */
export function SettingsGroup({
  id,
  title,
  hint,
  status,
  footer,
  divided = true,
  children,
}: {
  id?: string;
  title?: ReactNode;
  hint?: ReactNode;
  status?: ReactNode;
  footer?: ReactNode;
  divided?: boolean;
  children: ReactNode;
}) {
  return (
    <section id={id} className={id ? 'scroll-mt-20 space-y-2' : 'space-y-2'}>
      {(title || hint) && (
        <div className="flex min-h-4 items-center justify-between gap-2 px-1">
          <p className="min-w-0 truncate text-xs font-medium text-muted-foreground">{title}</p>
          <div className="flex shrink-0 items-center gap-2 text-xs text-muted-foreground">
            {hint}
            {status}
          </div>
        </div>
      )}
      <div className="overflow-hidden rounded-xl bg-card dark:border dark:border-border">
        <div className={cn('px-4 sm:px-5', divided ? 'divide-y divide-border/60' : 'py-1')}>{children}</div>
        {footer && (
          <div className="flex flex-wrap justify-end gap-2 border-t border-border/60 px-4 py-3 sm:px-5">{footer}</div>
        )}
      </div>
    </section>
  );
}

/** 一行设置：左标题加说明，右控件；传 onClick 则整行可点并带右箭头。 */
export function SettingsRow({
  id,
  title,
  hint,
  children,
  onClick,
  chevron,
  stacked = false,
  open,
}: {
  id?: string;
  title: ReactNode;
  hint?: ReactNode;
  children?: ReactNode;
  onClick?: () => void;
  chevron?: boolean;
  stacked?: boolean;
  open?: boolean;
}) {
  const hasControl = children !== null && children !== undefined && children !== false;
  const layout = cn(
    'flex gap-3 py-3.5',
    id && 'scroll-mt-20',
    stacked ? 'flex-col items-stretch sm:flex-row sm:items-center' : 'items-center',
  );
  const body = (
    <>
      <div className="min-w-0 flex-1">
        <div className="text-sm text-foreground">{title}</div>
        {hint && <div className="mt-0.5 break-words text-xs leading-5 text-muted-foreground">{hint}</div>}
      </div>
      {hasControl && (
        <div className={cn('flex shrink-0 items-center gap-2', stacked ? 'w-full sm:w-auto' : 'justify-end')}>
          {children}
        </div>
      )}
      {(chevron ?? !!onClick) && (
        <ChevronRight className={cn('size-4 shrink-0 text-muted-foreground/60 transition-transform', open && 'rotate-90')} />
      )}
    </>
  );
  if (onClick) {
    return (
      <button
        type="button"
        id={id}
        onClick={onClick}
        aria-expanded={open}
        className={cn(layout, 'w-full text-left transition-colors active:opacity-70')}
      >
        {body}
      </button>
    );
  }
  return (
    <div id={id} className={layout}>
      {body}
    </div>
  );
}

/** 行内折叠：点击标题在原位展开内容，替代弹窗、手风琴与原生 details。 */
export function SettingsFold({
  id,
  title,
  hint,
  value,
  defaultOpen = false,
  forceOpen = false,
  padded = true,
  children,
}: {
  id?: string;
  title: ReactNode;
  hint?: ReactNode;
  value?: ReactNode;
  defaultOpen?: boolean;
  forceOpen?: boolean;
  padded?: boolean;
  children: ReactNode;
}) {
  const focus = useContext(SettingsFocusContext);
  const [open, setOpen] = useState(defaultOpen);
  useEffect(() => {
    if (id && focus === id) setOpen(true);
  }, [id, focus]);
  useEffect(() => {
    if (forceOpen) setOpen(true);
  }, [forceOpen]);
  return (
    <div id={id} className="scroll-mt-20">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(value => !value)}
        className="flex w-full items-center gap-3 py-3.5 text-left transition-colors active:opacity-70"
      >
        <span className="min-w-0 flex-1">
          <span className="block text-sm text-foreground">{title}</span>
          {hint && <span className="mt-0.5 block text-xs leading-5 text-muted-foreground">{hint}</span>}
        </span>
        {value && <span className="shrink-0 text-sm">{value}</span>}
        <ChevronRight
          className={cn('size-4 shrink-0 text-muted-foreground/60 transition-transform', open && 'rotate-90')}
        />
      </button>
      {open && (
        <div className={cn('divide-y divide-border/60 border-t border-border/60', padded && 'py-4')}>{children}</div>
      )}
    </div>
  );
}
