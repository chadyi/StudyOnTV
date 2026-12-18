import { t } from '@/i18n';
import { useState } from 'react';
import { CalendarClock, ChartColumn } from 'lucide-react';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { FieldDescription } from '@/components/ui/field';
import { toNumber } from './record-metrics';

export type DailyPracticePoint = {
  label: string;
  answered: number;
  correct: number;
  accuracy: number;
};

type Props = {
  daily14: DailyPracticePoint[];
  forecast: any[];
};

export default function LearningTrendsSection({ daily14, forecast }: Props) {
  const bars = daily14.slice(-14);
  const [selectedIdx, setSelectedIdx] = useState<number | null>(null);
  const dailyMaxAnswered = Math.max(10, ...bars.map(d => d.answered));
  const forecastMax = Math.max(5, ...forecast.map(f => toNumber(f?.dueCount ?? f?.due ?? f?.count)));
  const activePoint = selectedIdx !== null && selectedIdx < bars.length ? bars[selectedIdx] : null;

  return (
    <div className="grid gap-4 lg:grid-cols-3">
      <Card className="gap-0 overflow-hidden rounded-2xl border-0 py-0 shadow-none dark:border lg:col-span-2">
        <CardHeader className="flex flex-wrap items-center justify-between gap-2 border-b border-border/70 px-4 py-3 sm:px-5">
          <CardTitle className="flex items-center gap-2 text-sm">
            <ChartColumn className="size-4 text-muted-foreground" />{t('records.t050')}
          </CardTitle>
          {activePoint && (
            <span className="text-xs font-medium tabular-nums text-foreground">
              {t('records.t052', { p1: activePoint.label, p2: activePoint.answered, p3: activePoint.accuracy })}
            </span>
          )}
        </CardHeader>
        <CardContent className="px-4 pb-5 pt-4 sm:px-5">
          {bars.length === 0 ? (
            <FieldDescription className="py-14 text-center">{t('records.t051')}</FieldDescription>
          ) : (
            <div className="overflow-x-auto pb-1">
              <div className="flex h-52 min-w-[490px] items-end justify-between gap-1.5 pb-6 pt-5">
                {bars.map((d, i) => {
                  const active = selectedIdx === i;
                  const barColor =
                    d.answered === 0
                      ? 'bg-muted-foreground/25'
                      : d.accuracy >= 85
                        ? 'bg-emerald-500'
                        : d.accuracy >= 60
                          ? 'bg-amber-500'
                          : 'bg-rose-500';
                  return (
                    <button
                      key={`${d.label}-${i}`}
                      type="button"
                      aria-pressed={active}
                      aria-label={t('records.t052', { p1: d.label, p2: d.answered, p3: d.accuracy })}
                      onClick={() => setSelectedIdx(cur => (cur === i ? null : i))}
                      className={`group relative flex h-full min-w-[30px] flex-1 flex-col items-center justify-end rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring/50 ${
                        selectedIdx !== null && !active ? 'opacity-60' : ''
                      }`}
                      title={t('records.t052', { p1: d.label, p2: d.answered, p3: d.accuracy })}
                    >
                      <span
                        className={`mb-1 text-[10px] tabular-nums transition-opacity ${
                          active
                            ? 'font-semibold text-foreground opacity-100'
                            : 'text-muted-foreground opacity-0 group-hover:opacity-100'
                        }`}
                      >
                        {d.answered}
                      </span>
                      <div
                        className={`flex w-full max-w-6 flex-1 items-end overflow-hidden rounded-t bg-muted/50 ${
                          active ? 'ring-2 ring-primary/60' : ''
                        }`}
                      >
                        <span
                          className={`block w-full rounded-t transition-[height] duration-300 ${barColor}`}
                          style={{
                            height: `${(d.answered / dailyMaxAnswered) * 100}%`,
                            minHeight: d.answered > 0 ? 5 : 2,
                          }}
                        />
                      </div>
                      <span
                        className={`absolute -bottom-6 whitespace-nowrap text-[10px] tabular-nums ${
                          active ? 'font-medium text-foreground' : 'text-muted-foreground'
                        }`}
                      >
                        {d.label}
                      </span>
                    </button>
                  );
                })}
              </div>
            </div>
          )}
        </CardContent>
      </Card>

      <Card className="gap-0 overflow-hidden rounded-2xl border-0 py-0 shadow-none dark:border">
        <CardHeader className="border-b border-border/70 px-4 py-3 sm:px-5">
          <CardTitle className="flex items-center gap-2 text-sm">
            <CalendarClock className="size-4 text-muted-foreground" />{t('records.t054')}</CardTitle>
        </CardHeader>
        <CardContent className="px-4 pb-5 pt-5 sm:px-5">
          {forecast.length === 0 ? (
            <FieldDescription className="py-14 text-center">{t('records.t055')}</FieldDescription>
          ) : (
            <div className="flex h-52 items-end justify-around gap-2 pb-6 pt-4">
              {forecast.slice(0, 7).map((f: any, i: number) => {
                const count = Math.max(0, toNumber(f?.dueCount ?? f?.due ?? f?.count));
                const label = String(f?.label || f?.date || t('records.t056', { p1: i })).replace(/^\d{4}-/, '');
                return (
                  <div
                    key={`${label}-${i}`}
                    className="group relative flex h-full min-w-0 flex-1 flex-col items-center justify-end"
                    title={t('records.t057', { p1: label, p2: count })}
                  >
                    <span className="mb-1 text-[10px] tabular-nums text-muted-foreground">
                      {count > 0 ? count : ''}
                    </span>
                    <div className="flex w-full max-w-6 flex-1 items-end overflow-hidden rounded-t bg-muted/50">
                      <span
                        className="block w-full rounded-t bg-sky-500 transition-[height] duration-300"
                        style={{
                          height: `${(count / forecastMax) * 100}%`,
                          minHeight: count > 0 ? 5 : 2,
                        }}
                      />
                    </div>
                    <span className="absolute -bottom-6 whitespace-nowrap text-[10px] text-muted-foreground">
                      {i === 0 ? t('records.t058') : label}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
