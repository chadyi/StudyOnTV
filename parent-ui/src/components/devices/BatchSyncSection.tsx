import { useState } from 'react';
import { CheckCircle2, Eye, EyeOff, KeyRound, LoaderCircle, Send, XCircle } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Checkbox } from '@/components/ui/checkbox';
import { Field, FieldLabel } from '@/components/ui/field';
import { InputGroup, InputGroupAddon, InputGroupButton, InputGroupInput } from '@/components/ui/input-group';
import { Separator } from '@/components/ui/separator';
import type { SyncMode, SyncScope, SyncTargetResult } from '@/peers';

const SYNC_SCOPES: { id: SyncScope; label: string }[] = [
  { id: 'config', label: '学习规则' },
  { id: 'questions', label: '题库题目' },
  { id: 'speech', label: '朗读设置' },
  { id: 'grading', label: 'AI 配置' },
];

type Props = {
  scopes: SyncScope[];
  mode: SyncMode;
  defaultPassword: string;
  selectedCount: number;
  pending: boolean;
  results: SyncTargetResult[] | null;
  onToggleScope: (scope: SyncScope) => void;
  onModeChange: (mode: SyncMode) => void;
  onDefaultPasswordChange: (value: string) => void;
  onSync: () => void;
  onFillHostPassword: (host: string) => void;
};

export default function BatchSyncSection({
  scopes,
  mode,
  defaultPassword,
  selectedCount,
  pending,
  results,
  onToggleScope,
  onModeChange,
  onDefaultPasswordChange,
  onSync,
  onFillHostPassword,
}: Props) {
  const [showDefaultPassword, setShowDefaultPassword] = useState(false);

  return (
    <section className="space-y-2">
      <p className="px-1 text-xs font-medium text-muted-foreground">批量同步</p>
      <div className="space-y-4 rounded-2xl bg-card p-4 dark:border dark:border-border">
        <div className="space-y-2">
          <div className="text-xs font-medium text-muted-foreground">同步内容</div>
          <div className="grid grid-cols-2 gap-2">
            {SYNC_SCOPES.map(item => {
              const checked = scopes.includes(item.id);
              return (
                <label
                  key={item.id}
                  htmlFor={`scope-${item.id}`}
                  className={`flex cursor-pointer items-center gap-2 rounded-xl border px-3 py-2.5 transition-colors ${
                    checked ? 'border-primary/45 bg-primary/5' : 'border-border/70 hover:bg-accent/50'
                  }`}
                >
                  <Checkbox
                    id={`scope-${item.id}`}
                    checked={checked}
                    onCheckedChange={() => onToggleScope(item.id)}
                  />
                  <span className="text-sm font-medium">{item.label}</span>
                </label>
              );
            })}
          </div>
        </div>

        {scopes.includes('questions') && (
          <div className="space-y-2">
            <div className="text-xs font-medium text-muted-foreground">题库方式</div>
            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => onModeChange('merge')}
                className={`rounded-xl border px-3 py-2.5 text-left transition-colors ${
                  mode === 'merge'
                    ? 'border-primary bg-primary/5 ring-1 ring-primary/30'
                    : 'border-border/70 hover:bg-accent/50'
                }`}
              >
                <span className="text-sm font-medium">合并（推荐）</span>
              </button>
              <button
                type="button"
                onClick={() => onModeChange('replace')}
                className={`rounded-xl border px-3 py-2.5 text-left transition-colors ${
                  mode === 'replace'
                    ? 'border-primary bg-primary/5 ring-1 ring-primary/30'
                    : 'border-border/70 hover:bg-accent/50'
                }`}
              >
                <span className="text-sm font-medium">覆盖</span>
              </button>
            </div>
          </div>
        )}

        <Field>
          <FieldLabel htmlFor="sync-default-password" className="text-xs font-medium text-muted-foreground">
            目标设备管理密码
          </FieldLabel>
          <InputGroup className="max-w-md">
            <InputGroupAddon>
              <KeyRound className="size-4" />
            </InputGroupAddon>
            <InputGroupInput
              id="sync-default-password"
              type={showDefaultPassword ? 'text' : 'password'}
              autoComplete="off"
              placeholder="仅本次验证，不保存"
              value={defaultPassword}
              onChange={e => onDefaultPasswordChange(e.target.value)}
            />
            <InputGroupAddon align="inline-end">
              <InputGroupButton
                size="icon-sm"
                aria-label={showDefaultPassword ? '隐藏密码' : '显示密码'}
                onClick={() => setShowDefaultPassword(v => !v)}
              >
                {showDefaultPassword ? <EyeOff className="size-4" /> : <Eye className="size-4" />}
              </InputGroupButton>
            </InputGroupAddon>
          </InputGroup>
        </Field>

        <Separator />

        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="text-xs text-muted-foreground">
            {selectedCount > 0 ? (
              <>
                已选 <span className="font-semibold text-foreground">{selectedCount}</span> 台设备
              </>
            ) : (
              '请先勾选目标设备'
            )}
          </div>
          <Button onClick={onSync} disabled={pending || selectedCount === 0 || scopes.length === 0}>
            {pending ? (
              <>
                <LoaderCircle className="size-4 animate-spin" />
                正在同步…
              </>
            ) : (
              <>
                <Send className="size-4" />
                同步到所选设备（{selectedCount}）
              </>
            )}
          </Button>
        </div>

        {results && results.length > 0 && (
          <div className="space-y-2 rounded-xl border bg-muted/20 p-3">
            <div className="text-xs font-semibold">同步结果</div>
            <div className="space-y-2">
              {results.map(res => (
                <div
                  key={res.host}
                  className="flex flex-wrap items-start justify-between gap-2 rounded-lg border bg-background px-3 py-2 text-xs"
                >
                  <div className="flex min-w-0 items-start gap-2">
                    {res.ok ? (
                      <CheckCircle2 className="mt-0.5 size-4 shrink-0 text-emerald-600" />
                    ) : (
                      <XCircle className="mt-0.5 size-4 shrink-0 text-destructive" />
                    )}
                    <div className="min-w-0 space-y-0.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-medium">{res.name || res.host}</span>
                        <span className="font-mono text-muted-foreground">{res.host}</span>
                      </div>
                      <p className={res.ok ? 'text-muted-foreground' : 'text-destructive'}>
                        {res.message || (res.ok ? '同步成功' : '同步失败')}
                      </p>
                    </div>
                  </div>
                  {!res.ok && (
                    <Button
                      size="sm"
                      variant="ghost"
                      className="h-7 text-xs"
                      onClick={() => onFillHostPassword(res.host)}
                    >
                      <KeyRound className="size-3" />
                      单独密码
                    </Button>
                  )}
                </div>
              ))}
            </div>
          </div>
        )}
      </div>
    </section>
  );
}
