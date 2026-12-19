import { t } from '@/i18n';
import { useEffect, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { Loader2, Users } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '../api';

export type ChildProfileSummary = {
  id: string;
  name: string;
  active?: boolean;
  hasPin?: boolean;
};

const CHILD_SCOPED_QUERY_KEYS = [
  'children',
  'state',
  'speech',
  'history',
  'events',
  'coverage',
  'analytics',
  'subject-detail-questions',
  'reviews',
  'reviews-graded',
  'wrong-questions',
  'bank',
  'bank-meta',
] as const;

/** 切换孩子后统一失效全部按孩子隔离的查询缓存，避免不同页面残留上一个孩子的数据。 */
export function invalidateChildScopedQueries(client: QueryClient, sessionId: number) {
  for (const key of CHILD_SCOPED_QUERY_KEYS) {
    void client.invalidateQueries({ queryKey: [key, sessionId] });
  }
}

/**
 * 多孩快速切换条：仅在存在 2 个及以上孩子档案时显示，避免对单孩家庭造成首屏干扰。
 */
export default function ChildSwitcherBar({
  childrenList,
  activeChild,
  sessionId,
  onSwitchingChange,
}: {
  childrenList?: ChildProfileSummary[];
  activeChild?: string;
  sessionId: number;
  onSwitchingChange?: (switching: boolean) => void;
}) {
  const client = useQueryClient();
  const [switchingId, setSwitchingId] = useState<string | null>(null);
  const [showSpinner, setShowSpinner] = useState(false);

  useEffect(() => {
    if (switchingId === null) {
      setShowSpinner(false);
      return;
    }
    const timer = window.setTimeout(() => setShowSpinner(true), 200);
    return () => window.clearTimeout(timer);
  }, [switchingId]);

  if (!Array.isArray(childrenList) || childrenList.length < 2) return null;

  const isSelected = (child: ChildProfileSummary) =>
    typeof activeChild === 'string' ? child.id === activeChild : Boolean(child.active);

  const handleSwitch = async (child: ChildProfileSummary) => {
    if (switchingId !== null || isSelected(child)) return;
    setSwitchingId(child.id);
    onSwitchingChange?.(true);
    try {
      await api('/api/children/switch', 'POST', { id: child.id });
      invalidateChildScopedQueries(client, sessionId);
      await client.refetchQueries({ queryKey: ['state', sessionId] });
      toast.success(t('children.switchedSynced', { p1: child.name }));
    } catch (e: any) {
      toast.error(e?.message || t('children.t001'));
    } finally {
      setSwitchingId(null);
      onSwitchingChange?.(false);
    }
  };

  return (
    <div className="mb-3 flex items-center gap-2">
      <span className="inline-flex shrink-0 items-center gap-1.5 text-xs text-muted-foreground">
        <Users className="size-3.5" aria-hidden="true" />
        <span className="hidden sm:inline">{t('children.currentLabel')}</span>
      </span>
      <div
        role="tablist"
        aria-label={t('children.switcherAria')}
        className="flex min-w-0 flex-1 items-center gap-1.5 overflow-x-auto py-0.5 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
      >
        {childrenList.map((child) => {
          const active = isSelected(child);
          const pending = switchingId === child.id;
          return (
            <button
              key={child.id || '__default__'}
              type="button"
              role="tab"
              aria-selected={active}
              disabled={switchingId !== null}
              onClick={() => void handleSwitch(child)}
              className={`inline-flex h-8 shrink-0 items-center gap-1.5 rounded-full px-3 text-[13px] transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring disabled:opacity-70 ${
                active
                  ? 'bg-primary font-medium text-primary-foreground shadow-xs'
                  : 'border border-border/80 bg-card text-muted-foreground hover:bg-accent hover:text-foreground'
              }`}
            >
              {pending && showSpinner && <Loader2 className="size-3.5 animate-spin" aria-hidden="true" />}
              <span className="max-w-32 truncate">{child.name}</span>
            </button>
          );
        })}
      </div>
    </div>
  );
}
