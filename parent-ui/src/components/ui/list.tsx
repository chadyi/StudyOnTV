import { createContext, useContext, useEffect, useState, type ComponentProps, type ReactNode } from 'react';
import { ChevronRight, type LucideIcon } from 'lucide-react';
import { cn } from '@/lib/utils';

/** 当前要定位的锚点；折叠行据此自动展开，避免锚点落在收起的内容里。 */
export const ListFocusContext = createContext('');

export type RowTone = 'default' | 'primary' | 'destructive';
export type IconTone = RowTone | 'warning';

const ICON_TONE: Record<IconTone, string> = {
  default: 'text-muted-foreground',
  primary: 'text-primary',
  warning: 'text-status-warning',
  destructive: 'text-destructive',
};

// 卡片左右留白由分组统一给，行的悬停底色用伪元素铺满整张卡片，分隔线仍与文字对齐
const ROW_HOVER =
  'relative isolate w-full text-left outline-none before:absolute before:inset-y-0 before:-inset-x-5 before:-z-10 before:transition-colors hover:before:bg-accent/50 active:before:bg-accent before:rounded-lg focus-visible:before:ring-2 focus-visible:before:ring-inset focus-visible:before:ring-ring disabled:pointer-events-none disabled:opacity-60';

function RowText({ title, hint, tone = 'default' }: { title: ReactNode; hint?: ReactNode; tone?: RowTone }) {
  return (
    <span className="min-w-0 flex-1">
      <span className={cn('block text-[15px] leading-6 md:text-sm md:leading-6', tone === 'default' ? 'text-foreground' : ICON_TONE[tone])}>
        {title}
      </span>
      {hint && <span className="block break-words text-xs leading-5 text-muted-foreground">{hint}</span>}
    </span>
  );
}

const RowChevron = ({ open }: { open?: boolean }) => (
  <ChevronRight aria-hidden="true" className={cn('-ms-2 size-4 shrink-0 text-muted-foreground/60 transition-transform', open && 'rotate-90')} />
);

/** 分组标题的唯一样式；内容不是列表、不能直接用 ListGroup 的卡片单独引用它。 */
export function GroupTitle({ className, ...props }: ComponentProps<'h3'>) {
  return <h3 className={cn('min-w-0 truncate text-[13px] font-semibold text-foreground', className)} {...props} />;
}

/** 分组：标题在卡片外，右侧 hint 放数量、状态或轻量操作；全站的列表与设置都用它承载。 */
export function ListGroup({
  id,
  title,
  hint,
  status,
  footer,
  divided = true,
  className,
  children,
}: {
  id?: string;
  title?: ReactNode;
  hint?: ReactNode;
  status?: ReactNode;
  footer?: ReactNode;
  divided?: boolean;
  className?: string;
  children: ReactNode;
}) {
  return (
    <section id={id} className={cn('min-w-0 space-y-2.5', id && 'scroll-mt-20', className)}>
      {(title || hint || status) && (
        <div className="flex min-h-5 items-center justify-between gap-2 px-1">
          <GroupTitle>{title}</GroupTitle>
          <div className="flex shrink-0 items-center gap-2 text-xs text-muted-foreground">
            {hint}
            {status}
          </div>
        </div>
      )}
      <div className="surface overflow-hidden">
        <div className={cn('px-4 sm:px-5', divided && 'divide-y divide-border/60')}>{children}</div>
        {footer && (
          <div className="flex flex-wrap justify-end gap-2 border-t border-border/60 px-4 py-3 sm:px-5">{footer}</div>
        )}
      </div>
    </section>
  );
}

type ListRowProps = Omit<ComponentProps<'button'>, 'title' | 'value'> & {
  title: ReactNode;
  hint?: ReactNode;
  icon?: LucideIcon;
  /** 整行语气：主操作或危险操作，图标与标题一起变色 */
  tone?: RowTone;
  /** 只给图标上状态色，标题保持正文色 */
  iconTone?: IconTone;
  /** 右侧的只读值；需要放控件时用 children */
  value?: ReactNode;
  chevron?: boolean;
  stacked?: boolean;
  open?: boolean;
};

/** 一行：图标、标题加说明、右侧的值或控件；传 onClick 则整行可点并带右箭头。 */
export function ListRow({
  id,
  title,
  hint,
  icon: Icon,
  tone = 'default',
  iconTone = tone,
  value,
  children,
  onClick,
  chevron,
  stacked = false,
  open,
  className,
  ref,
  ...props
}: ListRowProps) {
  const hasControl = children !== null && children !== undefined && children !== false;
  const layout = cn(
    'flex min-h-13 gap-3 py-3',
    id && 'scroll-mt-20',
    stacked ? 'flex-col items-stretch sm:flex-row sm:items-center' : 'items-center',
    className,
  );
  const body = (
    <>
      {Icon && <Icon aria-hidden="true" className={cn('size-[18px] shrink-0 stroke-[1.75]', ICON_TONE[iconTone])} />}
      <RowText title={title} hint={hint} tone={tone} />
      {value !== undefined && value !== null && value !== '' && (
        <span className="max-w-[55%] shrink-0 truncate text-sm tabular-nums text-muted-foreground">{value}</span>
      )}
      {hasControl && (
        <div className={cn('flex shrink-0 items-center gap-2', stacked ? 'w-full sm:w-auto' : 'justify-end')}>
          {children}
        </div>
      )}
      {(chevron ?? !!onClick) && <RowChevron open={open} />}
    </>
  );
  if (onClick) {
    return (
      <button ref={ref} type="button" id={id} onClick={onClick} aria-expanded={open} className={cn(layout, ROW_HOVER)} {...props}>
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
export function ListFold({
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
  const focus = useContext(ListFocusContext);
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
        className={cn('flex min-h-13 items-center gap-3 py-3', ROW_HOVER)}
      >
        <RowText title={title} hint={hint} />
        {value && <span className="shrink-0 text-sm">{value}</span>}
        <RowChevron open={open} />
      </button>
      {open && (
        <div className={cn('divide-y divide-border/60 border-t border-border/60', padded && 'py-4')}>{children}</div>
      )}
    </div>
  );
}
