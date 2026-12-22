import { useEffect, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { Check, ChevronDown, Loader2, UserRound, UsersRound } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '../api';
import { t } from '@/i18n';
import { Button } from '@/components/ui/button';
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu';

type ChildProfileSummary = {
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
 * 顶栏的孩子菜单。切换会同时改变设备当前使用者，不只是换个视角看数据，所以菜单标题直接说明。
 * 只有一个孩子时收成图标，避免干扰单孩家庭。
 */
export default function ChildMenu({
  childrenList,
  activeChild,
  sessionId,
  onSwitchingChange,
  onManage,
}: {
  childrenList?: ChildProfileSummary[];
  activeChild?: string;
  sessionId: number;
  onSwitchingChange?: (switching: boolean) => void;
  onManage: () => void;
}) {
  const client = useQueryClient();
  const [switching, setSwitching] = useState(false);
  const [showSpinner, setShowSpinner] = useState(false);

  useEffect(() => {
    if (!switching) {
      setShowSpinner(false);
      return;
    }
    const timer = window.setTimeout(() => setShowSpinner(true), 200);
    return () => window.clearTimeout(timer);
  }, [switching]);

  if (!Array.isArray(childrenList)) return null;

  const isSelected = (child: ChildProfileSummary) =>
    typeof activeChild === 'string' ? child.id === activeChild : Boolean(child.active);
  const current = childrenList.find(isSelected);
  const multiple = childrenList.length > 1;

  const handleSwitch = async (child: ChildProfileSummary) => {
    if (switching || isSelected(child)) return;
    setSwitching(true);
    onSwitchingChange?.(true);
    try {
      await api('/api/children/switch', 'POST', { id: child.id });
      invalidateChildScopedQueries(client, sessionId);
      await client.refetchQueries({ queryKey: ['state', sessionId] });
      toast.success(t('children.switchedSynced', { p1: child.name }));
    } catch (e: any) {
      toast.error(e?.message || t('children.t001'));
    } finally {
      setSwitching(false);
      onSwitchingChange?.(false);
    }
  };

  const Icon = showSpinner ? Loader2 : UserRound;
  return (
    <DropdownMenu modal={false}>
      <DropdownMenuTrigger asChild>
        <Button
          type="button"
          variant="secondary"
          size={multiple ? 'sm' : 'icon'}
          disabled={switching}
          aria-label={`${t('children.switcherAria')}${current ? ` · ${current.name}` : ''}`}
          className={multiple ? 'h-8 min-w-0 gap-1.5 rounded-full px-3 text-[13px]' : 'size-8 shrink-0 rounded-full'}
        >
          <Icon className={`size-4 shrink-0 ${showSpinner ? 'animate-spin' : ''}`} />
          {multiple && (
            <>
              <span className="max-w-28 truncate">{current?.name}</span>
              <ChevronDown className="size-3.5 shrink-0 opacity-60" />
            </>
          )}
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start" className="min-w-56 rounded-xl">
        <DropdownMenuLabel className="text-xs font-normal text-muted-foreground">{t('v4.childMenuTitle')}</DropdownMenuLabel>
        {childrenList.map(child => (
          <DropdownMenuItem
            key={child.id || '__default__'}
            className="min-h-10"
            aria-current={isSelected(child) ? 'true' : undefined}
            onSelect={() => void handleSwitch(child)}
          >
            <span className="min-w-0 flex-1 truncate">{child.name}</span>
            {isSelected(child) && <Check className="text-primary" />}
          </DropdownMenuItem>
        ))}
        <DropdownMenuSeparator />
        <DropdownMenuItem className="min-h-10" onSelect={onManage}>
          <UsersRound />{t('v4.childMenuManage')}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
