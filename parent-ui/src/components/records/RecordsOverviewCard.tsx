import { t } from '@/i18n';
import { CalendarRange, RefreshCw } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Stat, StatGroup } from '@/components/ui/stat';
import { accuracyTone } from './record-metrics';
import { GroupTitle } from '@/components/ui/list';

type Props = {
  pending: boolean;
  refreshing: boolean;
  streakDays: number;
  totalAnsweredAll: number;
  overallAccuracy: number | null;
  accuracyDelta: number | null;
  dueCount: number;
  wrongCount: number;
  onRefresh: () => void;
  onPracticeWrong: () => void;
  onOpenWrongBook: () => void;
  onOpenYearSummary?: () => void;
};

export default function RecordsOverviewCard({
  pending,
  refreshing,
  streakDays,
  totalAnsweredAll,
  overallAccuracy,
  accuracyDelta,
  dueCount,
  wrongCount,
  onRefresh,
  onPracticeWrong,
  onOpenWrongBook,
  onOpenYearSummary,
}: Props) {
  return (
    <section
      className="surface p-5 sm:p-6"
      aria-label={t('records.t069')}
    >
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <GroupTitle>{t('records.t069')}</GroupTitle>
        <div className="flex items-center gap-1.5">
          {streakDays > 0 && (
            <Badge variant="secondary" className="gap-1 font-normal">
              {t('records.t070')} {streakDays} {t('records.t071')}</Badge>
          )}
          {onOpenYearSummary && (
            <Button
              type="button"
              variant="tonal"
              size="sm"
              className="h-7 gap-1 px-2.5 text-xs"
              onClick={onOpenYearSummary}
            >
              <CalendarRange className="size-3.5" />
              {t('yearSummary.entryBtn')}
            </Button>
          )}
          <Button
            type="button"
            variant="ghost"
            size="icon"
            className="size-7 text-muted-foreground"
            onClick={onRefresh}
            disabled={refreshing}
            aria-label={t('records.t072')}
          >
            <RefreshCw className={`size-3.5 ${refreshing ? 'animate-spin' : ''}`} />
          </Button>
        </div>
      </div>

      <StatGroup className="grid-cols-2 sm:grid-cols-4">
        <Stat pending={pending} label={t('records.t073')} value={Math.round(totalAnsweredAll)} unit={t('common.t009')} />
        <Stat
          pending={pending}
          label={t('records.t074')}
          value={overallAccuracy === null ? '—' : `${overallAccuracy}%`}
          tone={overallAccuracy === null ? 'text-muted-foreground' : accuracyTone(overallAccuracy, totalAnsweredAll > 0).text}
        >
          {overallAccuracy !== null && accuracyDelta !== null && accuracyDelta !== 0 && (
            <span
              title={t('records.t075')}
              className={`text-xs font-medium ${accuracyDelta > 0 ? 'text-status-success' : 'text-destructive'}`}
            >
              {accuracyDelta > 0 ? `+${accuracyDelta}%` : `${accuracyDelta}%`}
            </span>
          )}
        </Stat>
        <Stat pending={pending} label={t('records.t076')} value={dueCount} unit={t('common.t009')} />
        <Stat
          pending={pending}
          label={t('records.t077')}
          value={wrongCount}
          unit={t('records.t078')}
          tone={wrongCount > 0 ? 'text-destructive' : 'text-status-success'}
          onClick={onOpenWrongBook}
        >
          {wrongCount > 0 && (
            <Button type="button" variant="secondary" size="sm" className="h-auto min-h-8 max-w-full whitespace-normal py-1.5" onClick={onPracticeWrong}>
              {t('records.t049')}
            </Button>
          )}
        </Stat>
      </StatGroup>
    </section>
  );
}
