import { t } from '@/i18n';
import { useEffect, useRef } from 'react';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api, getHost } from '@/api';
import type { SaveState } from '@/components/ui/save-status';
import { normalizeRules, ruleSchema, type Rules } from '@/schema';
import { collectErrorMessages } from './RulePrimitives';

/** 只提交改动过的字段：显示设置、出题范围等由别处保存，整份提交会用旧值把它们盖回去。 */
function changedFields(value: Rules, saved: Rules): Partial<Rules> {
  return Object.fromEntries(
    Object.entries(value).filter(([key, item]) => JSON.stringify(item) !== JSON.stringify(saved[key as keyof Rules])),
  ) as Partial<Rules>;
}

export function useRulesForm({
  state,
  sessionId,
  switchingChild = false,
  onRemoteReset,
}: {
  state: any;
  sessionId: number;
  switchingChild?: boolean;
  onRemoteReset?: (normalized: Rules, childChanged: boolean) => void;
}) {
  const initial = normalizeRules(state?.config);
  const form = useForm<Rules>({ resolver: zodResolver(ruleSchema), defaultValues: initial });
  const c = form.watch();
  const savedRules = useRef(initial);
  const client = useQueryClient();

  const change = (key: any, value: any) =>
    form.setValue(key, value, { shouldDirty: true, shouldValidate: true });

  const configSnapshot = state?.config ? JSON.stringify(state.config) : '';
  const activeChildId = state?.activeChild ?? state?.child?.id ?? '';
  const lastChildId = useRef(activeChildId);
  const onRemoteResetRef = useRef(onRemoteReset);
  onRemoteResetRef.current = onRemoteReset;

  useEffect(() => {
    if (state?.config && !form.formState.isDirty) {
      const normalized = normalizeRules(state.config);
      form.reset(normalized);
      savedRules.current = normalized;
      const childChanged = lastChildId.current !== activeChildId;
      if (childChanged) lastChildId.current = activeChildId;
      onRemoteResetRef.current?.(normalized, childChanged);
    }
  }, [activeChildId, configSnapshot]);

  // 失败后记住失败时的值，避免 isPending 变化触发同一个值反复自动重试（网络断开时每 0.8 秒弹一次错误）。
  const failedSignature = useRef('');
  const validationToast = useRef('');
  const save = useMutation({
    mutationFn: (value: Rules) => api('/api/config', 'PUT', changedFields(value, savedRules.current)),
    onSuccess: (r, body) => {
      failedSignature.current = '';
      savedRules.current = normalizeRules(r.config);
      if (JSON.stringify(form.getValues()) === JSON.stringify(body)) {
        form.reset(savedRules.current);
      }
      client.setQueryData(['state', sessionId], (old: any) =>
        old ? { ...old, config: r.config } : old,
      );
      client.invalidateQueries({ queryKey: ['state', sessionId] });
      client.invalidateQueries({ queryKey: ['speech', sessionId] });
      client.invalidateQueries({ queryKey: ['bank-meta', sessionId] });
    },
    onError: (e: any, body) => {
      failedSignature.current = JSON.stringify(body);
      toast.error(e.message);
    },
  });

  const watchedSignature = JSON.stringify(c);
  const mountedHostRef = useRef(getHost());
  const mountedChildRef = useRef(activeChildId);
  const flushStateRef = useRef({
    shouldFlush: false,
    sessionId,
  });
  flushStateRef.current = {
    shouldFlush:
      !!state?.config &&
      form.formState.isDirty &&
      !save.isPending &&
      !switchingChild &&
      failedSignature.current !== watchedSignature,
    sessionId,
  };

  // 切走页面时把尚未触发 800ms 防抖的规则改动立刻提交，避免离开页面静默丢修改；
  // 切换设备或切换孩子时不回写旧表单，防止跨设备/跨孩子误覆盖。
  useEffect(
    () => () => {
      const snap = flushStateRef.current;
      if (!snap.shouldFlush) return;
      if (getHost() !== mountedHostRef.current) return;
      const cachedState = client.getQueryData(['state', snap.sessionId]) as any;
      const currentChild = cachedState?.activeChild ?? cachedState?.child?.id ?? mountedChildRef.current;
      if (currentChild !== mountedChildRef.current) return;
      const values = form.getValues();
      const patch = changedFields(values, savedRules.current);
      if (Object.keys(patch).length === 0 || !ruleSchema.safeParse(values).success) return;
      void api('/api/config', 'PUT', patch)
        .then(r => {
          client.setQueryData(['state', snap.sessionId], (old: any) =>
            old ? { ...old, config: r.config } : old,
          );
          client.invalidateQueries({ queryKey: ['state', snap.sessionId] });
          client.invalidateQueries({ queryKey: ['speech', snap.sessionId] });
          client.invalidateQueries({ queryKey: ['bank-meta', snap.sessionId] });
        })
        .catch(() => {});
    },
    [client, form],
  );
  useEffect(() => {
    if (!state?.config || !form.formState.isDirty || save.isPending || switchingChild) return;
    if (failedSignature.current === watchedSignature) return;
    const timer = window.setTimeout(async () => {
      if (await form.trigger()) {
        validationToast.current = '';
        save.mutate(form.getValues());
      } else {
        const parsed = ruleSchema.safeParse(form.getValues());
        const text =
          (!parsed.success ? parsed.error.issues[0]?.message : undefined) ||
          collectErrorMessages(form.formState.errors)[0]?.text;
        if (text && validationToast.current !== text) {
          validationToast.current = text;
          toast.error(t('rules.t131') + text);
        }
      }
    }, 800);
    return () => window.clearTimeout(timer);
  }, [watchedSignature, form.formState.isDirty, save.isPending, switchingChild, !!state?.config]);

  const saveState: SaveState = save.isPending
    ? 'saving'
    : save.isError && failedSignature.current === watchedSignature
      ? 'error'
      : form.formState.isDirty
        ? 'pending'
        : save.isSuccess
          ? 'saved'
          : 'idle';

  return {
    initial,
    form,
    c,
    change,
    save,
    saveState,
    errors: collectErrorMessages(form.formState.errors),
  };
}
