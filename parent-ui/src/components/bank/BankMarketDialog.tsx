import { t } from '@/i18n';
import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { RefreshCw, X } from 'lucide-react';
import { toast } from 'sonner';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { ChoiceChip } from '@/components/ui/choice-chip';
import { Dialog, DialogClose, DialogContent, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { FieldGroup } from '@/components/ui/field';
import { Input } from '@/components/ui/input';
import { api } from '@/api';
import { normalizeBank } from '@/question-import';
import { handleBanksAddedWithToast } from '@/components/study/bank-scope';
import {
  filterMarketBanks,
  listMarketStages,
  listMarketSubjects,
  sortMarketBanks,
  type MarketStage,
  type MarketStageFilter,
} from './bank-market-category';
import { Count } from './shared';

const STAGE_LABELS: Record<MarketStage, () => string> = {
  preschool: () => t('bank.marketStagePreschool'),
  primary: () => t('bank.marketStagePrimary'),
  middle: () => t('bank.marketStageMiddle'),
  high: () => t('bank.marketStageHigh'),
  other: () => t('bank.marketStageOther'),
};

/** 在线题库市场：按学段与学科分类浏览，点一下即可下载并导入本机题库。 */
export default function BankMarketDialog({
  open,
  onOpenChange,
  sessionId,
  onBankAdded,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  sessionId: number;
  onBankAdded?: (message: string, addedBanks: string[]) => void;
}) {
  const client = useQueryClient();
  const [sourceUrl, setSourceUrl] = useState('');
  const [addingBank, setAddingBank] = useState('');
  const [addedBanks, setAddedBanks] = useState<string[]>([]);
  const [stage, setStage] = useState<MarketStageFilter>('all');
  const [subject, setSubject] = useState('all');

  // 只在打开对话框时拉一次索引，别耽误题库页加载
  const market = useQuery({
    queryKey: ['market', sessionId],
    queryFn: () => api('/api/banks/market', 'GET', undefined, 30000),
    enabled: open,
    staleTime: 5 * 60 * 1000,
    retry: false,
  });
  const sourceAdd = useMutation({
    mutationFn: (payload: any) => api('/api/banks/sources', 'POST', payload),
    onSuccess: () => {
      setSourceUrl('');
      client.invalidateQueries({ queryKey: ['market', sessionId] });
      toast.success(t('bank.t108'));
    },
    onError: (e: any) => toast.error(e.message),
  });
  const sourceRemove = useMutation({
    mutationFn: (url: string) => api('/api/banks/sources', 'DELETE', { url }),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['market', sessionId] });
      toast.success(t('bank.t109'));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const allBanks = useMemo(
    () => sortMarketBanks(Array.isArray(market.data?.banks) ? market.data.banks : []),
    [market.data?.banks],
  );
  const stages = useMemo(() => listMarketStages(allBanks), [allBanks]);
  const activeStage: MarketStageFilter =
    stage === 'all' || stages.some(item => item.stage === stage) ? stage : 'all';
  const subjects = useMemo(() => listMarketSubjects(allBanks, activeStage), [allBanks, activeStage]);
  const activeSubject = subject === 'all' || subjects.includes(subject) ? subject : 'all';
  const visibleBanks = useMemo(
    () => filterMarketBanks(allBanks, activeStage, activeSubject),
    [allBanks, activeStage, activeSubject],
  );
  const showCategoryBar = stages.length > 1 || subjects.length > 1;

  function handleStageChange(next: MarketStageFilter) {
    setStage(next);
    if (subject !== 'all' && !listMarketSubjects(allBanks, next).includes(subject)) {
      setSubject('all');
    }
  }

  async function addBank(bank: any) {
    if (addingBank) return;
    setAddingBank(bank.url);
    try {
      const fetched = await api('/api/banks/fetch', 'POST', { url: bank.url }, 30000);
      const result = normalizeBank(fetched.data);
      if (!result.items.length) {
        const first = result.issues[0];
        throw new Error(first ? t('bank.t110', { p1: first.index, p2: first.reason }) : t('bank.t111'));
      }
      const name = String(bank.name || '').trim() || '默认题库';
      const itemsToSave = result.items.map((q: any) => ({ ...q, bank: q.bank || name }));
      const importedBanks = Array.from(
        new Set(itemsToSave.map((q: any) => String(q?.bank || '').trim() || '默认题库')),
      );
      const saved = await api('/api/questions', 'POST', { items: itemsToSave, skipDuplicates: true }, 60000);
      setAddedBanks(list => [...list, bank.url]);
      client.invalidateQueries({ queryKey: ['bank'] });
      client.invalidateQueries({ queryKey: ['bank-meta'] });
      const message = saved.skipped
        ? t('bank.t112', { p1: saved.added, p2: saved.skipped })
        : t('bank.t113', { p1: saved.added });
      if (onBankAdded) onBankAdded(message, importedBanks);
      else {
        const cachedMeta = client.getQueryData<any>(['bank-meta', sessionId]);
        const prevBanks = Array.isArray(cachedMeta?.banks) ? cachedMeta.banks : undefined;
        void handleBanksAddedWithToast(client, sessionId, message, importedBanks, prevBanks);
      }
    } catch (error: any) {
      toast.error(error.message || t('bank.t114'));
    } finally {
      setAddingBank('');
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent
        showCloseButton={false}
        className="grid max-h-[90dvh] w-[calc(100%-1.5rem)] grid-rows-[auto_auto_minmax(0,1fr)] gap-0 overflow-hidden p-0 sm:max-w-2xl"
      >
        <DialogHeader className="relative border-b px-5 py-4 pe-24">
          <DialogTitle className="flex items-center gap-2">{t('bank.t115')}</DialogTitle>
          <div className="absolute end-2 top-2 flex items-center gap-1">
            <Button
              type="button"
              variant="ghost"
              size="icon"
              aria-label={t('bank.t116')}
              disabled={market.isFetching}
              onClick={() => market.refetch()}
            >
              <RefreshCw className={market.isFetching ? 'animate-spin' : ''} />
            </Button>
            <DialogClose asChild>
              <Button type="button" variant="ghost" size="icon" aria-label={t('bank.t094')}>
                <X />
              </Button>
            </DialogClose>
          </div>
        </DialogHeader>

        {showCategoryBar ? (
          <div className="space-y-2 border-b px-5 py-3">
            {stages.length > 1 && (
              <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5" role="group">
                <ChoiceChip
                  active={activeStage === 'all'}
                  className="h-8 px-3 text-xs"
                  onClick={() => handleStageChange('all')}
                >
                  {t('bank.t291')}
                </ChoiceChip>
                {stages.map(({ stage: itemStage }) => (
                  <ChoiceChip
                    key={itemStage}
                    active={activeStage === itemStage}
                    className="h-8 px-3 text-xs"
                    onClick={() => handleStageChange(itemStage)}
                  >
                    {STAGE_LABELS[itemStage]()}
                  </ChoiceChip>
                ))}
              </div>
            )}
            {subjects.length > 1 && (
              <div className="flex items-center gap-1.5 overflow-x-auto pb-0.5" role="group">
                <ChoiceChip
                  active={activeSubject === 'all'}
                  className="h-7 px-2.5 text-xs"
                  onClick={() => setSubject('all')}
                >
                  {t('v4.studyAllSubjects')}
                </ChoiceChip>
                {subjects.map(itemSubject => (
                  <ChoiceChip
                    key={itemSubject}
                    active={activeSubject === itemSubject}
                    className="h-7 px-2.5 text-xs"
                    onClick={() => setSubject(itemSubject)}
                  >
                    {itemSubject}
                  </ChoiceChip>
                ))}
              </div>
            )}
          </div>
        ) : (
          <div />
        )}

        <div className="min-h-0 overflow-y-auto px-5 py-4">
          <FieldGroup className="gap-3">
            {market.isPending && <p className="text-sm text-muted-foreground">{t('bank.t117')}</p>}
            {market.isError && (
              <Alert variant="destructive">
                <AlertDescription>
                  {t('bank.t118')}
                  {(market.error as any)?.message || t('bank.t119')}
                </AlertDescription>
              </Alert>
            )}
            {visibleBanks.map((bank: any) => {
              const added = addedBanks.includes(bank.url);
              const busy = addingBank === bank.url;
              return (
                <div key={bank.url} className="flex items-start justify-between gap-3 rounded-md border p-3">
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="truncate text-sm font-medium">{bank.name}</span>
                      {bank.count ? <Count value={bank.count} suffix={t('common.t009')} /> : null}
                      {bank.level ? <Badge variant="outline">{bank.level}</Badge> : null}
                      {bank.subject && bank.subject !== bank.level ? (
                        <Badge variant="outline">{bank.subject}</Badge>
                      ) : null}
                    </div>
                    <p className="mt-1 line-clamp-2 text-xs text-muted-foreground">
                      {bank.description || bank.subject || t('bank.t120')}
                    </p>
                    <p className="mt-1 truncate text-xs text-muted-foreground/70">
                      {[
                        bank.author && t('bank.t121', { p1: bank.author }),
                        bank.source && t('bank.t122', { p1: bank.source }),
                        bank.license,
                      ]
                        .filter(Boolean)
                        .join(' · ')}
                    </p>
                  </div>
                  <Button
                    size="sm"
                    variant={added ? 'outline' : 'secondary'}
                    disabled={added || !!addingBank}
                    onClick={() => addBank(bank)}
                  >
                    {busy ? t('bank.t123') : added ? t('bank.t124') : t('common.t012')}
                  </Button>
                </div>
              );
            })}
            {market.data && !allBanks.length && !market.isFetching && (
              <p className="text-sm text-muted-foreground">{t('bank.t125')}</p>
            )}
            {market.data && allBanks.length > 0 && !visibleBanks.length && (
              <p className="text-sm text-muted-foreground">{t('bank.marketFilterEmpty')}</p>
            )}
            {(market.data?.failed || []).map((item: any) => (
              <Alert key={item.source}>
                <AlertDescription>
                  {item.source} {t('bank.t118')}
                  {item.message}
                </AlertDescription>
              </Alert>
            ))}
          </FieldGroup>
          {(market.data?.sources || []).filter((source: any) => !source.official).length > 0 && (
            <div className="mt-4 flex flex-wrap gap-2">
              {(market.data?.sources || [])
                .filter((source: any) => !source.official)
                .map((source: any) => (
                  <Badge key={source.url} variant="secondary" className="gap-1 py-1">
                    {source.name}
                    <button
                      type="button"
                      aria-label={t('bank.t126', { p1: source.name })}
                      className="text-muted-foreground hover:text-foreground"
                      disabled={sourceRemove.isPending}
                      onClick={() => sourceRemove.mutate(source.url)}
                    >
                      <X className="size-3" />
                    </button>
                  </Badge>
                ))}
            </div>
          )}
          <div className="mt-4 flex items-center gap-2 border-t pt-3">
            <Input
              className="min-w-0 flex-1"
              aria-label={t('bank.t127')}
              value={sourceUrl}
              onChange={e => setSourceUrl(e.target.value)}
              placeholder="https://…/index.json"
            />
            <Button
              size="sm"
              variant="outline"
              disabled={sourceAdd.isPending || !sourceUrl.trim()}
              onClick={() => sourceAdd.mutate({ name: '', url: sourceUrl.trim() })}
            >
              {sourceAdd.isPending ? t('bank.t123') : t('bank.t128')}
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
