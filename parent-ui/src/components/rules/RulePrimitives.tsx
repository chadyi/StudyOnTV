import { useEffect, useState, type ReactNode } from 'react';
import { ChevronRight } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Popover, PopoverContent, PopoverTrigger } from '@/components/ui/popover';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';

export const FIELD_GROUP_CLASS =
  'gap-0 [&>[data-slot=field]+[data-slot=field]]:border-t [&>[data-slot=field]+[data-slot=field]]:border-border/60';

export const fieldLabels: Record<string, string> = {
  supervisionEnabled: '启用屏幕时间管控',
  memorizeFirst: '先背再测',
  spacedScope: '哪些题需要自动复习',
  videoMinutes: '每次视频学习分钟',
  dailyFreeMinutes: '每天免费看多久',
  bootFreeMinutes: '每次开机免费看多久',
  bootFreeIntervalMinutes: '开机免费冷却时间',
  dailyMinutes: '每天最多看多久',
  questionsPerRound: '题量',
  roundsPerDay: '每天最多过关次数',
  wrongReviewSeconds: '答错后停顿看解析秒数',
  wrongAnswerNext: '答错后自动换新题',
  fontScale: '学习页字号',
  restWatchMinutes: '累计观看分钟',
  restMinutes: '强制休息分钟',
  sessionMinutes: '过关奖励时长',
  wrongThreshold: '每累计答错题数',
  extraQuestions: '自动多加练题数',
  dailyLimitEnabled: '启用每天观看上限',
  shuffleOptions: '打乱选项顺序',
  showCountdown: '显示剩余时间角标',
  countdownPosition: '倒计时角标位置',
  roundsLimitEnabled: '启用每天过关次数上限',
  restEnabled: '连续看太久强制休息',
  trafficAssistEnabled: '结合网速判断是否在看视频',
  backgroundAnchorEnabled: '后台防休眠保活',
  blockSettingsDuringControl: '防孩子进系统设置卸载或改时间',
  allDay: '全天管控',
  childSelectLevel: '允许孩子自己选年级',
  difficultyRewardEnabled: '按题目难度给不同奖励',
  extraEnabled: '答错自动加练',
  spacedRepetitionEnabled: '到点自动复习旧题',
  newFirst: '先做没见过的新题',
  wrongFirst: '先重做答错的题',
  coverageFirst: '先把没做对的题刷一遍',
  allowQuizUnlock: '锁屏页支持输密码临时解锁',
};

const errorNames: Record<string, string> = {
  timePoints: '网课时段',
  exemptWindows: '大人豁免',
  watchWhitelist: '不计时应用',
};

const localizeMessage = (message: string) =>
  message
    .replace(/^Number must be greater than or equal to (.+)$/, '不能小于 $1')
    .replace(/^Number must be less than or equal to (.+)$/, '不能大于 $1')
    .replace(/^Number must be greater than (.+)$/, '必须大于 $1')
    .replace(/^Expected number, received nan$/, '请输入有效数字');

/** 把 zod 的嵌套错误拍平成「位置：中文提示」，供页面底部列表和自动保存失败提示共用。 */
export function collectErrorMessages(errors: any) {
  const out: { key: string; text: string }[] = [];
  const walk = (path: (string | number)[], error: any) => {
    if (!error) return;
    if (typeof error.message === 'string' && error.message) {
      const label = path
        .map((part, index) => {
          if (path[0] === 'difficultyRewards' && index === 1) return `${Number(part)} 星奖励`;
          return typeof part === 'number' ? `第 ${part + 1} 条` : errorNames[part] || '';
        })
        .filter(Boolean)
        .join(' ');
      const message = localizeMessage(error.message);
      out.push({ key: path.join('.'), text: label ? label + '：' + message : message });
      return;
    }
    if (Array.isArray(error)) {
      error.forEach((item, index) => walk([...path, index], item));
      return;
    }
    if (typeof error === 'object') {
      const entries = Object.entries(error);
      if (!entries.length) {
        out.push({ key: path.join('.'), text: '请检查 ' + (path.join('.') || '设置') });
        return;
      }
      entries.forEach(([key, value]) => walk([...path, key], value));
      return;
    }
    out.push({ key: path.join('.'), text: '请检查 ' + path.join('.') });
  };
  Object.entries(errors || {}).forEach(([key, error]) => walk([key], error));
  return out;
}

const NUMBER_META: Record<string, { unit?: string; presets?: number[]; zeroLabel?: string }> = {
  questionsPerRound: { unit: '题', presets: [3, 5, 8, 10, 15, 20] },
  sessionMinutes: { unit: '分钟', presets: [5, 10, 15, 20, 30, 45] },
  videoMinutes: { unit: '分钟', presets: [3, 5, 10, 15, 20, 30] },
  dailyFreeMinutes: { unit: '分钟', presets: [0, 10, 15, 20, 30, 60] },
  bootFreeMinutes: { unit: '分钟', presets: [0, 5, 10, 15, 20, 30] },
  bootFreeIntervalMinutes: { unit: '分钟', presets: [0, 30, 60, 120, 240, 480] },
  wrongReviewSeconds: { unit: '秒', presets: [0, 3, 5, 10, 15, 30] },
  fontScale: { unit: '%', presets: [80, 90, 100, 115, 130, 150] },
  restWatchMinutes: { unit: '分钟', presets: [15, 20, 30, 45, 60, 90] },
  restMinutes: { unit: '分钟', presets: [5, 10, 15, 20, 30, 45] },
  wrongThreshold: { unit: '题', presets: [1, 2, 3, 5, 8, 10] },
  extraQuestions: { unit: '题', presets: [1, 2, 3, 5, 8, 10] },
};

function formatNumberValue(value: number, unit: string, zeroLabel?: string): string {
  if (value === 0 && zeroLabel) return zeroLabel;
  if (!unit) return String(value);
  return unit === '%' ? `${value}%` : `${value} ${unit}`;
}

/** 无边框右箭头数值触发器：点击弹出快捷档位与自定义数字输入，行高与开关行保持一致。 */
export function NumberValueButton({
  value,
  onChange,
  min,
  max,
  step = 1,
  unit = '',
  label,
  presets,
  zeroLabel,
}: {
  value: number;
  onChange: (value: number) => void;
  min: number;
  max: number;
  step?: number;
  unit?: string;
  label: string;
  presets?: number[];
  zeroLabel?: string;
}) {
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState(String(value));
  useEffect(() => {
    if (open) setDraft(String(value));
  }, [open, value]);

  const clamp = (n: number) => {
    const safe = Number.isNaN(n) ? value : n;
    const bounded = Math.min(max, Math.max(min, safe));
    return step < 1 ? Math.round(bounded * 10) / 10 : Math.round(bounded);
  };

  const applyCustom = () => {
    const next = clamp(draft.trim() === '' ? value : Number(draft));
    setDraft(String(next));
    if (next !== value) onChange(next);
    setOpen(false);
  };

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button
          type="button"
          aria-label={label}
          className="inline-flex shrink-0 items-center gap-1 py-0.5 text-sm text-muted-foreground transition-opacity hover:text-foreground active:opacity-70"
        >
          <span className="tabular-nums">{formatNumberValue(value, unit, zeroLabel)}</span>
          <ChevronRight className="size-4 text-muted-foreground/70" />
        </button>
      </PopoverTrigger>
      <PopoverContent align="end" collisionPadding={12} className="w-64 space-y-3 rounded-xl p-3">
        {presets && presets.length > 0 && (
          <div className="grid grid-cols-3 gap-1.5">
            {presets.map(preset => {
              const active = value === preset;
              return (
                <button
                  key={preset}
                  type="button"
                  onClick={() => {
                    if (preset !== value) onChange(preset);
                    setOpen(false);
                  }}
                  className={`rounded-lg border px-2 py-1.5 text-xs tabular-nums transition-colors ${
                    active
                      ? 'border-primary bg-primary/10 font-medium text-primary'
                      : 'border-border/70 text-foreground hover:bg-muted/50'
                  }`}
                >
                  {formatNumberValue(preset, unit, zeroLabel)}
                </button>
              );
            })}
          </div>
        )}
        <div
          className={`flex items-center gap-2 ${
            presets && presets.length > 0 ? 'border-t border-border/60 pt-2.5' : ''
          }`}
        >
          <span className="shrink-0 text-xs text-muted-foreground">自定义</span>
          <Input
            aria-label={`自定义${label}`}
            type="number"
            inputMode={step < 1 ? 'decimal' : 'numeric'}
            min={min}
            max={max}
            step={step}
            value={draft}
            onChange={e => setDraft(e.target.value)}
            onKeyDown={e => {
              if (e.key === 'Enter') {
                e.preventDefault();
                applyCustom();
              }
            }}
            className="h-8 min-w-0 flex-1 text-center tabular-nums"
          />
          {unit && <span className="shrink-0 text-xs text-muted-foreground">{unit}</span>}
          <Button type="button" size="sm" className="h-8 shrink-0 px-2.5 text-xs" onClick={applyCustom}>
            确定
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}

/** 规则页数字设置项：统一展示为右箭头弹窗行。 */
export function NumberStepper({
  fieldKey,
  value,
  onChange,
  min,
  max,
  label,
}: {
  fieldKey?: string;
  value: number;
  onChange: (value: number) => void;
  min: number;
  max: number;
  label: string;
}) {
  const meta = (fieldKey && NUMBER_META[fieldKey]) || {};
  return (
    <NumberValueButton
      value={value}
      onChange={onChange}
      min={min}
      max={max}
      unit={meta.unit || ''}
      presets={meta.presets}
      zeroLabel={meta.zeroLabel}
      label={label}
    />
  );
}

export function Choice({
  value,
  onChange,
  options,
  label,
}: {
  value: string;
  onChange: (value: string) => void;
  options: [string, string][];
  label?: string;
}) {
  return (
    <Select value={value} onValueChange={onChange}>
      <SelectTrigger variant="inline" aria-label={label}>
        <SelectValue>{options.find(([v]) => v === value)?.[1] || '请选择'}</SelectValue>
      </SelectTrigger>
      <SelectContent>
        {options.map(([v, t]) => (
          <SelectItem key={v} value={v}>
            {t}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}

/** 后台保活等旧面板使用的行布局；保留与上游相同的 title/note/children 接口。 */
export function Row({
  title,
  note,
  children,
}: {
  title: string;
  note?: string;
  children?: ReactNode;
}) {
  return (
    <div className="flex items-start justify-between gap-4 border-b border-border/60 py-3.5 last:border-0">
      <div className="min-w-0">
        <div className="text-sm font-medium">{title}</div>
        {note && <div className="mt-1 text-xs leading-5 text-muted-foreground">{note}</div>}
      </div>
      {children != null && <div className="shrink-0 min-w-0">{children}</div>}
    </div>
  );
}

export function Panel({
  title,
  description,
  hint,
  children,
  footer,
  status,
}: {
  title: string;
  description?: string;
  hint?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
  icon?: any;
  status?: ReactNode;
}) {
  return (
    <section className="space-y-2">
      <div className="flex items-center justify-between gap-2 px-1">
        <div className="min-w-0">
          <p className="text-xs font-medium text-muted-foreground">{title}</p>
          {description && <p className="mt-0.5 text-[11px] text-muted-foreground/80">{description}</p>}
        </div>
        <div className="flex shrink-0 items-center gap-2">
          {hint && <span className="text-xs text-muted-foreground">{hint}</span>}
          {status}
        </div>
      </div>
      <div className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
        <div className="px-4 py-1 sm:px-5">{children}</div>
        {footer && <div className="flex justify-end gap-2 border-t border-border/60 px-4 py-3">{footer}</div>}
      </div>
    </section>
  );
}
