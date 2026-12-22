import { ChartColumn } from 'lucide-react';
import { t } from '@/i18n';
import { ListGroup, ListRow } from '@/components/ui/list';
import { toNumber, type HistoryDay } from '@/components/records/record-metrics';

/** 今天练了多少，以及和前几天比是多是少；细看去学情。 */
export default function WeekPractice({ days, answered, accuracy, className }: {
  days: HistoryDay[];
  answered: number;
  accuracy: number | null;
  className?: string;
}) {
  // 接口按日期倒序返回，图上按时间从左到右
  const bars = days
    .slice(0, 7)
    .map((day, index) => ({ label: day.label, count: index === 0 ? answered : toNumber(day.answered) }))
    .reverse();
  const max = Math.max(1, ...bars.map(bar => bar.count));
  return (
    <ListGroup className={className} divided={false}>
      <ListRow
        icon={ChartColumn}
        title={t('remote.t037')}
        value={`${t('v4.studyBankCount', { p1: answered })}${accuracy === null ? '' : ` · ${t('records.t027')} ${accuracy}%`}`}
        onClick={() => { location.hash = '/records'; }}
      />
      {bars.length > 1 && (
        <div className="flex h-28 items-stretch gap-2 pb-4 pt-1 sm:gap-4">
          {bars.map(({ label, count }, index) => {
            const today = index === bars.length - 1;
            return (
              <div key={label || index} className="flex min-w-0 flex-1 flex-col items-center gap-1 tabular-nums">
                <span className={`text-2xs ${today ? 'font-semibold text-foreground' : 'text-muted-foreground'}`}>{count}</span>
                <span className="flex w-full max-w-10 flex-1 items-end">
                  <span
                    className={`block w-full rounded-md ${today ? 'bg-chart-1' : 'bg-chart-1/20'}`}
                    style={{ height: `${Math.max(6, (count / max) * 100)}%` }}
                  />
                </span>
                <span className={`text-2xs ${today ? 'font-medium text-foreground' : 'text-muted-foreground'}`}>{label}</span>
              </div>
            );
          })}
        </div>
      )}
    </ListGroup>
  );
}
