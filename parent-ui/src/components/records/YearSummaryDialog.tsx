import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowLeft, Copy, Download, Loader2, Share2 } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import { copyText } from '@/lib/clipboard';
import { activeMonthSpan, fetchYearSummary, yearSummaryMedal } from '@/lib/year-summary';
import { drawYearSummaryPoster, exportYearSummaryPosterPng } from '@/lib/year-summary-poster';
import MedalSvg from '@/components/badges/MedalSvg';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import { buildHighlights, buildYearPosterOptions, metricItems, monthRowNote, peakMonthOf, titleCopy } from './year-summary-copy';

export default function YearSummaryDialog({
  open,
  onOpenChange,
  sessionId,
  activeChild,
  childName,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  sessionId: number;
  activeChild?: string;
  childName?: string;
}) {
  const [mode, setMode] = useState<'summary' | 'poster'>('summary');
  const [selectedYear, setSelectedYear] = useState<number | undefined>(undefined);
  const [saving, setSaving] = useState(false);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    if (!open) return;
    setMode('summary');
    setSelectedYear(undefined);
  }, [open]);

  const query = useQuery({
    queryKey: ['year-summary', sessionId, activeChild || '', selectedYear ?? 'auto'],
    queryFn: () => fetchYearSummary(api, selectedYear, childName || ''),
    enabled: open,
    staleTime: 60_000,
  });

  const summary = query.data;
  const displayName = summary?.childName || childName || t('children.t023');
  const displayYear = summary?.year ?? selectedYear ?? new Date().getFullYear();
  const titleInfo = summary ? titleCopy(summary.titleId) : null;
  const medal = summary ? yearSummaryMedal(summary) : null;

  const peakMonth = summary ? peakMonthOf(summary) : null;
  const span = summary ? activeMonthSpan(summary) : null;

  useEffect(() => {
    if (!open || mode !== 'poster' || !summary || !canvasRef.current) return;
    drawYearSummaryPoster(canvasRef.current, buildYearPosterOptions(summary, displayName, activeMonthSpan(summary).journey));
  }, [open, mode, summary, displayName]);

  const handleCopyText = async () => {
    if (!summary || !titleInfo) return;
    const text = t('yearSummary.shareText', {
      p1: displayName,
      p2: summary.year,
      p3: titleInfo.name,
      p4: summary.totalAnswered,
      p5: summary.accuracy,
      p6: summary.longestStreak,
      p7: summary.conqueredWrongCount,
    });
    const res = await copyText(text);
    if (res === 'ok') toast.success(t('bank.t030'));
    else toast.error(t('common.t013'));
  };

  const handleSavePoster = async () => {
    if (!canvasRef.current || !summary || saving) return;
    setSaving(true);
    try {
      const res = await exportYearSummaryPosterPng(canvasRef.current, displayName, summary.year);
      if (res === 'shared') toast.success(t('badges.posterShared'));
      else if (res !== 'canceled') toast.success(t('badges.posterSaved'));
    } catch {
      toast.error(t('device.t034'));
    } finally {
      setSaving(false);
    }
  };

  const maxMonthly = summary ? Math.max(1, ...summary.monthly.map(m => m.answered)) : 1;
  const maxSubject = summary && summary.subjects.length > 0 ? Math.max(1, summary.subjects[0].answered) : 1;
  const highlights = summary ? buildHighlights(summary) : [];

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        className="max-h-[90vh] overflow-y-auto sm:max-w-lg"
        onOpenAutoFocus={e => e.preventDefault()}
      >
        <DialogHeader>
          <DialogTitle>
            {mode === 'poster'
              ? t('yearSummary.posterDialogTitle', { p1: displayYear })
              : t('yearSummary.dialogTitle', { p1: displayYear })}
          </DialogTitle>
          <DialogDescription>
            {summary
              ? `${displayName} · ${t('yearSummary.activeDaysDesc', { p1: summary.activeDays })}`
              : displayName}
          </DialogDescription>
        </DialogHeader>

        {summary && summary.availableYears.length > 1 && (
          <div className="flex flex-wrap items-center gap-1.5">
            {summary.availableYears.map(y => (
              <Button
                key={y}
                type="button"
                size="sm"
                variant={y === summary.year ? 'default' : 'secondary'}
                className="h-7 rounded-full px-3 text-xs tabular-nums"
                onClick={() => setSelectedYear(y)}
              >
                {y}
              </Button>
            ))}
          </div>
        )}

        {query.isPending && !summary ? (
          <div className="flex items-center justify-center gap-2 py-12 text-sm text-muted-foreground">
            <Loader2 className="size-4 animate-spin" />
            <span>{t('yearSummary.loading')}</span>
          </div>
        ) : !summary || !titleInfo || !medal ? (
          <div className="py-10 text-center text-sm text-muted-foreground">{t('yearSummary.emptyHint')}</div>
        ) : mode === 'poster' ? (
          <div className="space-y-4">
            <div className="flex justify-center">
              <canvas
                ref={canvasRef}
                className="w-full max-w-[290px] rounded-xl border border-border shadow-sm"
                style={{ aspectRatio: '9 / 16' }}
              />
            </div>
            <DialogFooter className="flex-col-reverse gap-2 sm:flex-row sm:items-center sm:justify-between">
              <Button type="button" variant="ghost" onClick={() => setMode('summary')}>
                <ArrowLeft />
                {t('yearSummary.backSummary')}
              </Button>
              <div className="grid grid-cols-2 gap-2 sm:flex sm:items-center">
                <Button type="button" variant="outline" onClick={handleCopyText}>
                  <Copy />
                  {t('badges.posterCopyText')}
                </Button>
                <Button type="button" disabled={saving} onClick={handleSavePoster}>
                  <Download />
                  {t('badges.posterSave')}
                </Button>
              </div>
            </DialogFooter>
          </div>
        ) : (
          <div className="space-y-4">
            {summary.fallback && (
              <p className="text-xs text-muted-foreground">{t('yearSummary.fallbackHint')}</p>
            )}

            <div className="flex items-center gap-3.5 rounded-xl bg-muted/50 p-3.5">
              <MedalSvg id={medal.badgeId} tone={medal.tone} shape={medal.shape} unlocked size={58} />
              <div className="min-w-0 flex-1 space-y-1">
                <div className="flex flex-wrap items-center gap-1.5">
                  <span className="text-base font-semibold leading-tight">{titleInfo.name}</span>
                  <Badge variant="secondary" className="h-5 px-1.5 text-2xs tabular-nums">
                    {summary.year}
                  </Badge>
                </div>
                <p className="text-xs leading-relaxed text-muted-foreground">{titleInfo.desc}</p>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2.5">
              {metricItems(summary).map(item => (
                <div key={item.label} className="rounded-xl bg-muted/40 px-3.5 py-3">
                  <div className="text-xl font-bold tabular-nums leading-tight">{item.value}</div>
                  <div className="mt-1 text-xs text-muted-foreground">{item.label}</div>
                </div>
              ))}
            </div>

            {span && span.journey ? (
              span.active.length > 0 && (
                <div className="space-y-2.5 rounded-xl bg-muted/40 p-3.5">
                  <div className="text-xs font-semibold">{t('yearSummary.journeyTitle')}</div>
                  {span.active.map(m => (
                    <div key={m.month} className="space-y-1">
                      <div className="flex items-center justify-between gap-2 text-xs">
                        <span className="font-semibold">{t('yearSummary.monthShort', { p1: m.month })}</span>
                        <span className="shrink-0 font-semibold tabular-nums">
                          {m.answered}
                          {t('common.t009')}
                        </span>
                      </div>
                      <div className="h-1.5 w-full overflow-hidden rounded-full bg-border/80">
                        <div
                          className="h-full rounded-full bg-primary"
                          style={{ width: `${Math.max(8, Math.round((m.answered / maxMonthly) * 100))}%` }}
                        />
                      </div>
                      <div className="text-2xs tabular-nums text-muted-foreground">{monthRowNote(m)}</div>
                    </div>
                  ))}
                </div>
              )
            ) : (
              <div className="rounded-xl bg-muted/40 p-3.5">
                <div className="mb-2.5 flex items-center justify-between gap-2">
                  <span className="text-xs font-semibold">{t('yearSummary.monthlyTitle')}</span>
                  {peakMonth && peakMonth.answered > 0 && (
                    <span className="text-2xs tabular-nums text-muted-foreground">
                      {t('yearSummary.peakMonthNote', { p1: peakMonth.month, p2: peakMonth.answered })}
                    </span>
                  )}
                </div>
                <div
                  className="grid h-20 items-end gap-1"
                  style={{ gridTemplateColumns: `repeat(${span?.range.length || 12}, minmax(0, 1fr))` }}
                >
                  {(span?.range || summary.monthly).map(m => {
                    const isPeak = peakMonth && peakMonth.answered > 0 && m.month === peakMonth.month;
                    const pct = m.answered > 0 ? Math.max(12, Math.round((m.answered / maxMonthly) * 100)) : 5;
                    return (
                      <div
                        key={m.month}
                        className="flex h-full flex-col items-center justify-end gap-1"
                        title={`${t('yearSummary.monthShort', { p1: m.month })} · ${m.answered}${t('common.t009')}`}
                      >
                        <div className="flex w-full flex-1 items-end justify-center">
                          <div
                            className={`w-full max-w-[14px] rounded-t-sm transition-all ${
                              isPeak ? 'bg-primary' : m.answered > 0 ? 'bg-primary/40' : 'bg-border'
                            }`}
                            style={{ height: `${pct}%` }}
                          />
                        </div>
                        <span className={`text-2xs tabular-nums ${isPeak ? 'font-semibold text-foreground' : 'text-muted-foreground'}`}>
                          {m.month}
                        </span>
                      </div>
                    );
                  })}
                </div>
              </div>
            )}

            {summary.subjects.length > 0 && (
              <div className="space-y-2 rounded-xl bg-muted/40 p-3.5">
                <div className="text-xs font-semibold">{t('yearSummary.subjectsTitle')}</div>
                <div className="space-y-2">
                  {summary.subjects.slice(0, 4).map((subj, idx) => (
                    <div key={subj.subject} className="space-y-1">
                      <div className="flex items-center justify-between gap-2 text-xs">
                        <span className="truncate font-medium">{subj.subject}</span>
                        <span className="shrink-0 tabular-nums text-muted-foreground">
                          {subj.answered}
                          {t('common.t009')} · {subj.accuracy}%
                        </span>
                      </div>
                      <div className="h-1.5 w-full overflow-hidden rounded-full bg-border/80">
                        <div
                          className={`h-full rounded-full ${idx === 0 ? 'bg-primary' : 'bg-primary/55'}`}
                          style={{ width: `${Math.max(8, Math.round((subj.answered / maxSubject) * 100))}%` }}
                        />
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
              {highlights.map(item => (
                <div key={item.label} className="rounded-xl bg-muted/40 px-3 py-2.5">
                  <div className="text-2xs text-muted-foreground">{item.label}</div>
                  <div className="mt-0.5 truncate text-sm font-semibold tabular-nums">{item.value}</div>
                  <div className="truncate text-2xs tabular-nums text-muted-foreground">{item.note}</div>
                </div>
              ))}
            </div>

            <DialogFooter className="flex-col-reverse gap-2 sm:flex-row sm:items-center sm:justify-between">
              <Button type="button" variant="outline" onClick={handleCopyText}>
                <Copy />
                {t('badges.posterCopyText')}
              </Button>
              <Button type="button" onClick={() => setMode('poster')}>
                <Share2 />
                {t('yearSummary.openPoster')}
              </Button>
            </DialogFooter>
          </div>
        )}
      </DialogContent>
    </Dialog>
  );
}
