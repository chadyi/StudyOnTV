import { t } from '@/i18n';
import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Download, RefreshCw, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import { Button } from '@/components/ui/button';
import {
  Card,
  CardContent,
} from '@/components/ui/card';
import { Input } from '@/components/ui/input';
import {
  Item,
  ItemActions,
  ItemContent,
  ItemDescription,
  ItemGroup,
  ItemTitle,
} from '@/components/ui/item';
import { SectionHeading } from '@/components/ui/section-heading';
import { Switch } from '@/components/ui/switch';
import { Toolbar, ToolbarGroup } from '@/components/ui/toolbar';
import { api, downloadLogs } from './api';
import { useViewPref } from './lib/view-prefs';

export default function LogsPage({ sessionId }: { sessionId: number }) {
  const client = useQueryClient();
  const [auto, setAuto] = useViewPref<boolean>(
    'logs.auto',
    true,
    (v): v is boolean => typeof v === 'boolean',
  );
  const [query, setQuery] = useViewPref<string>(
    'logs.query',
    '',
    (v): v is string => typeof v === 'string',
  );
  const [busy, setBusy] = useState(false);
  const logs = useQuery({
    queryKey: ['logs', sessionId],
    queryFn: () => api('/api/logs?limit=1200'),
    refetchInterval: auto ? 3000 : false,
  });

  useEffect(() => {
    if (auto) void logs.refetch();
  }, [auto]);

  const lines: string[] = logs.data?.lines || [];
  const shown = query.trim()
    ? lines.filter(line => line.toLowerCase().includes(query.trim().toLowerCase()))
    : lines;

  async function clear() {
    if (!window.confirm(t('logs.t001'))) return;
    try {
      await api('/api/logs', 'DELETE');
      client.invalidateQueries({ queryKey: ['logs', sessionId] });
      toast.success(t('logs.t002'));
    } catch (error: any) {
      toast.error(error.message);
    }
  }

  async function exportLogs() {
    setBusy(true);
    try {
      await downloadLogs();
      toast.success(t('logs.t003'));
    } catch (error: any) {
      toast.error(error.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="space-y-2">
      <SectionHeading
        icon={RefreshCw}
        title={t('common.t025')}
        description={t('logs.t004')}
        action={
          <Button size="sm" variant="outline" onClick={() => logs.refetch()} disabled={logs.isFetching}>
            <RefreshCw className={logs.isFetching ? 'animate-spin' : ''} />{t('grading.t029')}</Button>
        }
      />
      <Card className="gap-0 overflow-hidden py-0 shadow-xs">
      <CardContent className="px-4 sm:px-5">
        <ItemGroup className="divide-y divide-border/60">
          <Item size="sm" className="rounded-none px-0 py-4">
            <ItemContent>
              <ItemTitle>{t('remote.t072')}</ItemTitle>
              <ItemDescription className="text-xs">{t('logs.t005')}</ItemDescription>
            </ItemContent>
            <ItemActions>
              <Switch aria-label={t('logs.t006')} checked={auto} onCheckedChange={setAuto} />
            </ItemActions>
          </Item>
          <div className="py-3">
            <Toolbar aria-label={t('logs.t007')} className="flex-col gap-3 sm:flex-row">
              <ToolbarGroup className="flex-wrap">
                <Button variant="outline" onClick={exportLogs} disabled={busy}>
                  <Download />{t('logs.t008')}</Button>
                <Button variant="ghost" className="text-destructive" onClick={clear}>
                  <Trash2 />{t('common.t019')}</Button>
              </ToolbarGroup>
              <Input
                className="w-full sm:ms-auto sm:w-64"
                aria-label={t('logs.t009')}
                placeholder={t('logs.t010')}
                value={query}
                onChange={event => setQuery(event.target.value)}
              />
            </Toolbar>
          </div>
        </ItemGroup>
        <pre className="my-4 max-h-[55svh] overflow-auto rounded-lg bg-muted/45 p-3 font-mono text-xs leading-5 whitespace-pre-wrap break-all">
          {logs.isLoading ? t('logs.t011') : shown.length ? shown.join('\n') : t('logs.t012')}
        </pre>
        <p className="pb-4 text-xs text-muted-foreground">{t('common.t017')} {lines.length} {t('logs.t013')}{query ? t('logs.t014', { p1: shown.length }) : ''}
        </p>
      </CardContent>
      </Card>
    </section>
  );
}
