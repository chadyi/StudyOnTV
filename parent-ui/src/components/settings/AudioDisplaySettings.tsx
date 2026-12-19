import { t } from '@/i18n';
import { useEffect, useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import FeedbackPanel from '@/FeedbackPanel';
import SpeechSettings from '@/SpeechSettings';
import {
  Choice,
  FIELD_GROUP_CLASS,
  NumberStepper,
  Panel,
} from '@/components/rules/RulePrimitives';
import { Field, FieldContent, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { SaveStatus, type SaveState } from '@/components/ui/save-status';
import { Switch } from '@/components/ui/switch';
import { normalizeRules, type Rules } from '@/schema';

type ScreenPrefs = Pick<Rules, 'showCountdown' | 'countdownPosition' | 'fontScale' | 'soundEffects'>;

function extractScreenPrefs(config: any): ScreenPrefs {
  const n = normalizeRules(config);
  return {
    showCountdown: n.showCountdown,
    countdownPosition: n.countdownPosition,
    fontScale: n.fontScale,
    soundEffects: n.soundEffects,
  };
}

export default function AudioDisplaySettings({
  sessionId,
  state,
}: {
  sessionId: number;
  state: any;
}) {
  const client = useQueryClient();
  const [prefs, setPrefs] = useState<ScreenPrefs>(() => extractScreenPrefs(state?.config));
  const [saved, setSaved] = useState(false);
  const inFlight = useRef(0);

  const snapshot = state?.config
    ? JSON.stringify(extractScreenPrefs(state.config))
    : '';

  const save = useMutation({
    mutationFn: (patch: Partial<ScreenPrefs>) => api('/api/config', 'PUT', patch),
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
    if (state?.config && inFlight.current === 0 && !save.isPending) {
      setPrefs(extractScreenPrefs(state.config));
    }
  }, [snapshot]);

  const update = <K extends keyof ScreenPrefs>(key: K, value: ScreenPrefs[K]) => {
    setPrefs(prev => ({ ...prev, [key]: value }));
    save.mutate({ [key]: value });
  };

  const saveState: SaveState = save.isPending
    ? 'saving'
    : save.isError
      ? 'error'
      : saved
        ? 'saved'
        : 'idle';

  return (
    <div className="space-y-5">
      <SpeechSettings sessionId={sessionId} />

      <Panel title={t('v4.displayScreenCard')} status={<SaveStatus state={saveState} />}>
        <FieldSet className="gap-0">
          <FieldGroup className={FIELD_GROUP_CLASS}>
            <Field
              id="setting-countdown"
              orientation="horizontal"
              className="scroll-mt-20 items-center justify-between py-3.5"
            >
              <FieldContent>
                <FieldTitle>{t('rules.t043')}</FieldTitle>
              </FieldContent>
              <Switch
                aria-label={t('rules.t043')}
                className="w-8! shrink-0"
                checked={!!prefs.showCountdown}
                onCheckedChange={v => update('showCountdown', v)}
              />
            </Field>

            {prefs.showCountdown && (
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t109')}</FieldTitle>
                </FieldContent>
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
              </Field>
            )}

            <Field id="setting-font-scale" orientation="horizontal" className="scroll-mt-20 items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('rules.t035')}</FieldTitle>
              </FieldContent>
              <NumberStepper
                fieldKey="fontScale"
                value={Number.isFinite(Number(prefs.fontScale)) ? Number(prefs.fontScale) : 100}
                min={75}
                max={200}
                label={t('rules.t035')}
                onChange={v => update('fontScale', v)}
              />
            </Field>

            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('rules.soundEffects')}</FieldTitle>
              </FieldContent>
              <Switch
                aria-label={t('rules.soundEffects')}
                className="w-8! shrink-0"
                checked={!!prefs.soundEffects}
                onCheckedChange={v => update('soundEffects', v)}
              />
            </Field>
          </FieldGroup>
        </FieldSet>
      </Panel>

      <FeedbackPanel state={state} sessionId={sessionId} />
    </div>
  );
}
