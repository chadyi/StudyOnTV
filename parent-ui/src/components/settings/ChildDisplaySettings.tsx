import { t } from '@/i18n';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import { Choice, NumberStepper } from '@/components/rules/RulePrimitives';
import { SettingsGroup, SettingsRow } from '@/components/settings/SettingsGroup';
import { SaveStatus, type SaveState } from '@/components/ui/save-status';
import { Switch } from '@/components/ui/switch';
import { normalizeRules, type Rules } from '@/schema';

type ScreenPrefs = Pick<Rules, 'showCountdown' | 'countdownPosition' | 'fontScale'>;

function extractScreenPrefs(config: any): ScreenPrefs {
  const n = normalizeRules(config);
  return { showCountdown: n.showCountdown, countdownPosition: n.countdownPosition, fontScale: n.fontScale };
}

const THEMES = ['dark', 'light', 'system'];

/** 当前孩子的学习页显示：角标、字号、主题。开关与选择改动后立即保存。 */
export default function ChildDisplaySettings({
  sessionId,
  state,
  childName,
  children,
}: {
  sessionId: number;
  state: any;
  childName?: string;
  children?: ReactNode;
}) {
  const client = useQueryClient();
  const [prefs, setPrefs] = useState<ScreenPrefs>(() => extractScreenPrefs(state?.config));
  const [saved, setSaved] = useState(false);
  const inFlight = useRef(0);
  const snapshot = state?.config ? JSON.stringify(extractScreenPrefs(state.config)) : '';
  const theme = THEMES.includes(state?.config?.theme) ? state.config.theme : 'dark';

  const save = useMutation({
    mutationFn: (patch: Partial<ScreenPrefs> | { theme: string }) => api('/api/config', 'PUT', patch),
    onMutate: () => {
      inFlight.current += 1;
      setSaved(false);
    },
    onSuccess: (res: any) => {
      inFlight.current = Math.max(0, inFlight.current - 1);
      if (inFlight.current === 0) {
        if (res?.config) setPrefs(extractScreenPrefs(res.config));
        setSaved(true);
      }
      client.invalidateQueries({ queryKey: ['state', sessionId] });
    },
    onError: (err: any) => {
      inFlight.current = Math.max(0, inFlight.current - 1);
      if (inFlight.current === 0) setPrefs(extractScreenPrefs(state?.config));
      toast.error(err?.message || t('common.t008'));
    },
  });

  useEffect(() => {
    if (state?.config && inFlight.current === 0 && !save.isPending) setPrefs(extractScreenPrefs(state.config));
  }, [snapshot]);

  const update = <K extends keyof ScreenPrefs>(key: K, value: ScreenPrefs[K]) => {
    setPrefs(prev => ({ ...prev, [key]: value }));
    save.mutate({ [key]: value });
  };

  const saveState: SaveState = save.isPending ? 'saving' : save.isError ? 'error' : saved ? 'saved' : 'idle';

  return (
    <SettingsGroup
      id="setting-child-display"
      title={t('v4.childDisplayCard')}
      hint={childName}
      status={<SaveStatus state={saveState} />}
    >
      <SettingsRow id="setting-countdown" title={t('rules.t043')}>
        <Switch aria-label={t('rules.t043')} checked={!!prefs.showCountdown} onCheckedChange={v => update('showCountdown', v)} />
      </SettingsRow>
      {prefs.showCountdown && (
        <SettingsRow title={t('rules.t109')}>
          <Choice
            label={t('rules.t044')}
            value={prefs.countdownPosition}
            onChange={v => update('countdownPosition', v as ScreenPrefs['countdownPosition'])}
            options={[
              ['top-right', t('rules.t110')],
              ['top-left', t('rules.t111')],
              ['bottom-right', t('rules.t112')],
              ['bottom-left', t('rules.t113')],
            ]}
          />
        </SettingsRow>
      )}
      <SettingsRow id="setting-font-scale" title={t('rules.t035')}>
        <NumberStepper
          fieldKey="fontScale"
          value={Number.isFinite(Number(prefs.fontScale)) ? Number(prefs.fontScale) : 100}
          min={75}
          max={200}
          label={t('rules.t035')}
          onChange={v => update('fontScale', v)}
        />
      </SettingsRow>
      <SettingsRow id="setting-theme" title={t('feedback.t009')}>
        <Choice
          label={t('feedback.t009')}
          value={theme}
          onChange={v => save.mutate({ theme: v })}
          options={[
            ['dark', t('feedback.t003')],
            ['light', t('feedback.t005')],
            ['system', t('settings.language.system')],
          ]}
        />
      </SettingsRow>
      {children}
    </SettingsGroup>
  );
}
