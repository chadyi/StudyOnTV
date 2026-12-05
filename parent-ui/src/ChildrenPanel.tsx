import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Check, Lock, Pencil, Plus, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import { Field, FieldLabel } from '@/components/ui/field';
import { Input } from '@/components/ui/input';
import { api } from './api';

type ChildDraft = {
  mode: 'add' | 'edit';
  id: string;
  name: string;
  pin: string;
  hasPin: boolean;
};

/**
 * 多孩子档案：每个孩子独立维护学习规则、进度与观看时长，题库与模型配置全家共用。
 */
export default function ChildrenPanel({ sessionId }: { sessionId: number }) {
  const client = useQueryClient();
  const query = useQuery({ queryKey: ['children', sessionId], queryFn: () => api('/api/children') });
  const [draft, setDraft] = useState<ChildDraft | null>(null);
  const [busy, setBusy] = useState('');
  const items: any[] = query.data?.items || [];

  const refresh = () => {
    client.invalidateQueries({ queryKey: ['children', sessionId] });
    client.invalidateQueries({ queryKey: ['state', sessionId] });
    client.invalidateQueries({ queryKey: ['history', sessionId] });
    client.invalidateQueries({ queryKey: ['events', sessionId] });
    client.invalidateQueries({ queryKey: ['coverage', sessionId] });
    client.invalidateQueries({ queryKey: ['analytics', sessionId] });
    client.invalidateQueries({ queryKey: ['reviews', sessionId] });
    client.invalidateQueries({ queryKey: ['reviews-graded', sessionId] });
  };

  const run = async (key: string, path: string, method: 'POST' | 'PUT', body: any, message: string) => {
    setBusy(key);
    try {
      await api(path, method, body);
      refresh();
      toast.success(message);
      return true;
    } catch (e: any) {
      toast.error(e.message || '操作失败，请重试');
      return false;
    } finally {
      setBusy('');
    }
  };

  const submitDraft = async () => {
    if (!draft) return;
    const trimmedName = draft.name.trim();
    if (!trimmedName) return;
    if (draft.mode === 'add') {
      const body: any = { name: trimmedName };
      if (draft.pin.trim()) body.pin = draft.pin.trim();
      if (await run('add', '/api/children', 'POST', body, '已添加孩子')) setDraft(null);
    } else {
      const body: any = { id: draft.id, name: trimmedName };
      if (draft.pin.trim()) body.pin = draft.pin.trim();
      if (await run('rename', '/api/children', 'PUT', body, '已保存')) setDraft(null);
    }
  };

  return (
    <div className="space-y-4">
      <section className="space-y-2">
        <div className="flex items-center justify-between gap-2 px-1">
          <div className="flex items-center gap-2">
            <p className="text-xs font-medium text-muted-foreground">孩子列表</p>
            <span className="text-xs text-muted-foreground/80 tabular-nums">{items.length} / 8</span>
          </div>
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="h-7 gap-1 rounded-full px-2.5 text-xs"
            disabled={busy !== '' || items.length >= 8}
            onClick={() => setDraft({ mode: 'add', id: '', name: '', pin: '', hasPin: false })}
          >
            <Plus className="size-3.5" />
            添加孩子
          </Button>
        </div>

        <div className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
          <div className="px-4 py-1 sm:px-5">
            {query.error && (
              <p
                role="alert"
                className="my-3 rounded-xl border border-destructive/30 bg-destructive/10 p-3 text-sm text-destructive"
              >
                无法读取孩子档案：{(query.error as any).message || '请确认设备仍在同一局域网'}
              </p>
            )}
            <div className="divide-y divide-border/60">
              {items.map((child: any) => {
                const initial = String(child.name || '孩').trim().slice(0, 1);
                return (
                  <div key={child.id} className="flex items-center gap-3 py-3.5">
                    <div
                      aria-hidden="true"
                      className={`flex size-9 shrink-0 items-center justify-center rounded-full text-sm font-semibold ${
                        child.active
                          ? 'bg-primary/12 text-primary'
                          : 'bg-secondary text-muted-foreground'
                      }`}
                    >
                      {initial}
                    </div>
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="truncate text-sm font-medium text-foreground">{child.name}</span>
                        {child.active && (
                          <Badge variant="secondary" className="h-5 px-1.5 text-[11px] font-normal">
                            当前使用
                          </Badge>
                        )}
                        {child.hasPin && (
                          <Badge variant="outline" className="h-5 gap-1 px-1.5 text-[11px] font-normal">
                            <Lock className="size-2.5" />
                            切换密码
                          </Badge>
                        )}
                      </div>
                    </div>
                    <div className="flex shrink-0 items-center gap-1">
                      {!child.active && (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          className="h-8 px-2.5 text-xs"
                          disabled={busy === 'switch'}
                          onClick={() =>
                            run('switch', '/api/children/switch', 'POST', { id: child.id }, `已切换到 ${child.name}`)
                          }
                        >
                          切换
                        </Button>
                      )}
                      <Button
                        type="button"
                        size="icon"
                        variant="ghost"
                        className="size-8 text-muted-foreground"
                        aria-label={`编辑 ${child.name}`}
                        onClick={() =>
                          setDraft({
                            mode: 'edit',
                            id: child.id,
                            name: child.name,
                            pin: '',
                            hasPin: !!child.hasPin,
                          })
                        }
                      >
                        <Pencil className="size-4" />
                      </Button>
                      {child.id !== '' && (
                        <Button
                          type="button"
                          size="icon"
                          variant="ghost"
                          className="size-8 text-muted-foreground hover:text-destructive"
                          aria-label={`删除 ${child.name}`}
                          disabled={busy === 'delete'}
                          onClick={() => {
                            if (
                              confirm(
                                `删除「${child.name}」？TA 的学习记录、使用时长和复习进度会一起删除，题目本身保留。`,
                              )
                            ) {
                              void run('delete', '/api/children/delete', 'POST', { id: child.id }, '已删除');
                            }
                          }}
                        >
                          <Trash2 className="size-4" />
                        </Button>
                      )}
                    </div>
                  </div>
                );
              })}
              {!query.isLoading && items.length === 0 && (
                <p className="py-8 text-center text-sm text-muted-foreground">暂无孩子档案</p>
              )}
            </div>
          </div>
        </div>
      </section>

      <Dialog open={!!draft} onOpenChange={open => !open && setDraft(null)}>
        <DialogContent className="sm:max-w-sm">
          <DialogHeader>
            <DialogTitle>{draft?.mode === 'add' ? '添加孩子' : '编辑孩子'}</DialogTitle>
          </DialogHeader>
          {draft && (
            <div className="space-y-4 py-1">
              <Field>
                <FieldLabel htmlFor="child-draft-name">孩子名字</FieldLabel>
                <Input
                  id="child-draft-name"
                  maxLength={12}
                  autoFocus
                  placeholder="例如：小明"
                  value={draft.name}
                  onChange={e => setDraft({ ...draft, name: e.target.value })}
                  onKeyDown={e => {
                    if (e.key === 'Enter') {
                      e.preventDefault();
                      void submitDraft();
                    }
                  }}
                />
              </Field>
              <Field>
                <FieldLabel htmlFor="child-draft-pin">切换密码（可选）</FieldLabel>
                <Input
                  id="child-draft-pin"
                  type="password"
                  inputMode="numeric"
                  autoComplete="new-password"
                  maxLength={12}
                  placeholder={draft.hasPin ? '留空保持原密码' : '防止孩子误切档案'}
                  value={draft.pin}
                  onChange={e => setDraft({ ...draft, pin: e.target.value })}
                  onKeyDown={e => {
                    if (e.key === 'Enter') {
                      e.preventDefault();
                      void submitDraft();
                    }
                  }}
                />
              </Field>
            </div>
          )}
          <DialogFooter className="gap-2">
            {draft?.mode === 'edit' && draft.hasPin && (
              <Button
                type="button"
                variant="outline"
                className="me-auto"
                disabled={busy === 'clear-pin'}
                onClick={async () => {
                  if (!draft) return;
                  if (
                    await run(
                      'clear-pin',
                      '/api/children',
                      'PUT',
                      { id: draft.id, name: draft.name.trim() || '孩子', pin: '' },
                      '已清除切换密码',
                    )
                  ) {
                    setDraft(null);
                  }
                }}
              >
                清除密码
              </Button>
            )}
            <Button type="button" variant="outline" onClick={() => setDraft(null)}>
              取消
            </Button>
            <Button
              type="button"
              disabled={!draft?.name.trim() || busy === 'add' || busy === 'rename'}
              onClick={() => void submitDraft()}
            >
              <Check className="size-4" />
              {draft?.mode === 'add' ? '添加' : '保存'}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}
