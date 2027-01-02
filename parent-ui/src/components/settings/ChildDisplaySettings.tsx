import { t } from '@/i18n';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import { Choice, NumberStepper } from '@/components/rules/RulePrimitives';
import { SaveStatus, type SaveState } from '@/components/ui/save-status';
import { Switch } from '@/components/ui/switch';
import { cn } from '@/lib/utils';
import { LEARNING_COLORS, normalizeRules, type Rules } from '@/schema';
import { ListGroup, ListRow } from '@/components/ui/list';
import LearningStylePicker from '@/components/settings/LearningStylePicker';

type ScreenPrefs = Pick<Rules, 'showCountdown' | 'countdownPosition' | 'fontScale' | 'learningColor' | 'learningStyle'> & {
  countdownShowLastMinutes: number;
  countdownOpacity: number;
};

const COUNTDOWN_TIMING_PRESETS = [0, 3, 5, 10, 15] as const;
const COUNTDOWN_OPACITY_PRESETS = [75, 55, 35] as const;

function readCountdownShowLastMinutes(ext: Record<string, unknown> | undefined): number {
  const raw = Number(ext?.countdownShowLastMinutes);
  if (!Number.isFinite(raw)) return 0;
  return Math.min(60, Math.max(0, Math.round(raw)));
}

function readCountdownOpacity(ext: Record<string, unknown> | undefined): number {
  const raw = Number(ext?.countdownOpacity);
  if (!Number.isFinite(raw)) return 75;
  return Math.min(100, Math.max(25, Math.round(raw)));
}

function extractScreenPrefs(config: any): ScreenPrefs {
  const n = normalizeRules(config);
  return {
    showCountdown: n.showCountdown,
    countdownPosition: n.countdownPosition,
    countdownShowLastMinutes: readCountdownShowLastMinutes(n.ext),
    countdownOpacity: readCountdownOpacity(n.ext),
    fontScale: n.fontScale,
    learningColor: n.learningColor,
    learningStyle: n.learningStyle,
  };
}

const THEMES = ['dark', 'light', 'system'];

/** 黑白随深浅切换，所以色块一半白一半黑。 */
const SWATCHES: Record<Rules['learningColor'], { swatch: string; label: () => string }> = {
  green: { swatch: 'bg-study-green', label: () => t('rules.colorGreen') },
  teal: { swatch: 'bg-study-teal', label: () => t('rules.colorTeal') },
  blue: { swatch: 'bg-study-blue', label: () => t('rules.colorBlue') },
  violet: { swatch: 'bg-study-violet', label: () => t('rules.colorViolet') },
  clay: { swatch: 'bg-study-clay', label: () => t('rules.colorClay') },
  honey: { swatch: 'bg-study-honey', label: () => t('rules.colorHoney') },
  mono: {
    swatch: 'border border-border bg-linear-to-r from-study-white from-50% to-study-black to-50%',
    label: () => t('rules.colorMono'),
  },
};

/** 当前孩子的学习页显示：角标、字号、深浅、样式、颜色。开关与选择改动后立即保存。 */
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
  const latestExtRef = useRef<Record<string, unknown>>(normalizeRules(state?.config).ext);
  const snapshot = state?.config ? JSON.stringify(extractScreenPrefs(state.config)) : '';
  const extSnapshot = state?.config ? JSON.stringify(normalizeRules(state.config).ext) : '';

  const save = useMutation({
    mutationFn: (patch: Partial<Rules> | { theme: string }) => api('/api/config', 'PUT', patch),
    onMutate: () => {
      inFlight.current += 1;
      setSaved(false);
    },
    onSuccess: (res: any) => {
      inFlight.current = Math.max(0, inFlight.current - 1);
      if (inFlight.current === 0) {
        if (res?.config) {
          latestExtRef.current = normalizeRules(res.config).ext;
          setPrefs(extractScreenPrefs(res.config));
          client.setQueryData(['state', sessionId], (old: any) => (old ? { ...old, config: res.config } : old));
        }
        setSaved(true);
      }
      client.invalidateQueries({ queryKey: ['state', sessionId] });
    },
    onError: (err: any) => {
      inFlight.current = Math.max(0, inFlight.current - 1);
      if (inFlight.current === 0) {
        latestExtRef.current = normalizeRules(state?.config).ext;
        setPrefs(extractScreenPrefs(state?.config));
      }
      toast.error(err?.message || t('common.t008'));
    },
  });

  // 保存期间先显示刚选的主题，不等设备刷新回来
  const pendingTheme = save.isPending && save.variables && 'theme' in save.variables ? save.variables.theme : state?.config?.theme;
  const theme = THEMES.includes(pendingTheme) ? pendingTheme : 'dark';

  useEffect(() => {
    if (state?.config && inFlight.current === 0 && !save.isPending) {
      latestExtRef.current = normalizeRules(state.config).ext;
      setPrefs(extractScreenPrefs(state.config));
    }
  }, [snapshot, extSnapshot]);

  const update = <K extends keyof Pick<Rules, 'showCountdown' | 'countdownPosition' | 'fontScale' | 'learningColor' | 'learningStyle'>>(
    key: K,
    value: Rules[K],
  ) => {
    setPrefs(prev => ({ ...prev, [key]: value }));
    save.mutate({ [key]: value });
  };

  const updateExt = (patch: Record<string, unknown>) => {
    const nextExt = { ...(latestExtRef.current || {}), ...patch };
    latestExtRef.current = nextExt;
    setPrefs(prev => ({
      ...prev,
      countdownShowLastMinutes: readCountdownShowLastMinutes(nextExt),
      countdownOpacity: readCountdownOpacity(nextExt),
    }));
    save.mutate({ ext: nextExt });
  };

  const timingOptions: [string, string][] = COUNTDOWN_TIMING_PRESETS.map(mins => [
    String(mins),
    mins === 0 ? t('rules.countdownAlways') : t('rules.countdownLastMinutes', { p1: mins }),
  ]);
  if (!COUNTDOWN_TIMING_PRESETS.includes(prefs.countdownShowLastMinutes as any)) {
    timingOptions.push([
      String(prefs.countdownShowLastMinutes),
      t('rules.countdownLastMinutes', { p1: prefs.countdownShowLastMinutes }),
    ]);
  }

  const opacityOptions: [string, string][] = [
    ['75', t('rules.countdownOpacityClear')],
    ['55', t('rules.countdownOpacityMedium')],
    ['35', t('rules.countdownOpacitySubtle')],
  ];
  if (!COUNTDOWN_OPACITY_PRESETS.includes(prefs.countdownOpacity as any)) {
    opacityOptions.push([String(prefs.countdownOpacity), `${prefs.countdownOpacity}%`]);
  }

  const saveState: SaveState = save.isPending ? 'saving' : save.isError ? 'error' : saved ? 'saved' : 'idle';

  return (
    <ListGroup
      id="setting-child-display"
      title={t('v4.childDisplayCard')}
      hint={childName}
      status={<SaveStatus state={saveState} />}
    >
      <ListRow id="setting-countdown" title={t('rules.t043')}>
        <Switch aria-label={t('rules.t043')} checked={!!prefs.showCountdown} onCheckedChange={v => update('showCountdown', v)} />
      </ListRow>
      {prefs.showCountdown && (
        <>
          <ListRow title={t('rules.t109')}>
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
          </ListRow>
          <ListRow title={t('rules.countdownTiming')}>
            <Choice
              label={t('rules.countdownTiming')}
              value={String(prefs.countdownShowLastMinutes)}
              onChange={v => updateExt({ countdownShowLastMinutes: Number(v) })}
              options={timingOptions}
            />
          </ListRow>
          <ListRow title={t('rules.countdownOpacity')}>
            <Choice
              label={t('rules.countdownOpacity')}
              value={String(prefs.countdownOpacity)}
              onChange={v => updateExt({ countdownOpacity: Number(v) })}
              options={opacityOptions}
            />
          </ListRow>
        </>
      )}
      <ListRow id="setting-font-scale" title={t('rules.t035')}>
        <NumberStepper
          fieldKey="fontScale"
          value={Number.isFinite(Number(prefs.fontScale)) ? Number(prefs.fontScale) : 100}
          min={75}
          max={200}
          label={t('rules.t035')}
          onChange={v => update('fontScale', v)}
        />
      </ListRow>
      <ListRow id="setting-theme" title={t('feedback.t009')}>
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
      </ListRow>
      <ListRow id="setting-learning-style" title={t('rules.learningStyle')} stacked>
        <LearningStylePicker value={prefs.learningStyle} onChange={v => update('learningStyle', v)} />
      </ListRow>
      <ListRow id="setting-learning-color" title={t('rules.learningColor')} hint={SWATCHES[prefs.learningColor].label()} stacked>
        <div role="group" aria-label={t('rules.learningColor')} className="flex w-full max-w-80 justify-between gap-3 py-1 sm:w-auto">
          {LEARNING_COLORS.map(color => (
            <button
              key={color}
              type="button"
              aria-label={SWATCHES[color].label()}
              aria-pressed={prefs.learningColor === color}
              onClick={() => update('learningColor', color)}
              className={cn(
                'tap-target size-8 rounded-full outline-2 outline-offset-3 outline-transparent transition-[outline-color] focus-visible:outline-ring',
                SWATCHES[color].swatch,
                prefs.learningColor === color && 'outline-foreground',
              )}
            />
          ))}
        </div>
      </ListRow>
      {children}
    </ListGroup>
  );
}
