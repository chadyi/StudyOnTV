import { useRef, useState } from 'react';
import { Search, X } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { InputGroup, InputGroupAddon, InputGroupButton, InputGroupInput } from '@/components/ui/input-group';
import { t } from './i18n';
import { searchHits, type SearchEntry } from './panel-search';

/** 面板全局搜索：设置分区、其它页面和常用功能都在里面，选中后跳过去并按需滚动到具体设置项。 */
export default function PanelSearchDialog({
  onJump,
  localOnly,
}: {
  onJump: (entry: SearchEntry) => void;
  localOnly: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const jumpingRef = useRef(false);
  const hits = searchHits(query, localOnly);
  const jump = (entry: SearchEntry) => {
    jumpingRef.current = true;
    setOpen(false);
    setQuery('');
    onJump(entry);
  };
  return (
    <>
      <Button variant="ghost" size="icon" aria-label={t('app.t127')} onClick={() => setOpen(true)}>
        <Search className="size-[18px]" />
      </Button>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent
          className="top-20 bottom-auto my-0 max-h-[70vh] gap-3 sm:max-w-lg"
          onCloseAutoFocus={e => {
            if (jumpingRef.current) {
              e.preventDefault();
              jumpingRef.current = false;
            }
          }}
        >
          <DialogHeader>
            <DialogTitle>{t('app.t128')}</DialogTitle>
          </DialogHeader>
          <InputGroup className="h-10">
            <InputGroupAddon>
              <Search />
            </InputGroupAddon>
            <InputGroupInput
              aria-label={t('app.t129')}
              placeholder={t('app.t130')}
              value={query}
              autoFocus
              onChange={e => setQuery(e.target.value)}
              onKeyDown={e => {
                if (e.key === 'Enter' && hits[0]) {
                  e.preventDefault();
                  jump(hits[0]);
                } else if (e.key === 'Escape') {
                  setOpen(false);
                }
              }}
            />
            {query && (
              <InputGroupAddon align="inline-end">
                <InputGroupButton size="icon-xs" aria-label={t('common.t016')} onClick={() => setQuery('')}>
                  <X />
                </InputGroupButton>
              </InputGroupAddon>
            )}
          </InputGroup>
          {query.trim() && (
            <div role="listbox" aria-label={t('app.t131')} className="max-h-72 overflow-y-auto rounded-xl border border-border/70">
              {hits.length ? (
                hits.map(entry => (
                  <button
                    key={entry.id}
                    type="button"
                    role="option"
                    aria-selected={false}
                    className="flex w-full items-center gap-2 px-3 py-2.5 text-left text-sm hover:bg-accent"
                    onClick={() => jump(entry)}
                  >
                    <span className="min-w-0 truncate">{entry.title}</span>
                    <span className="ms-auto shrink-0 text-xs text-muted-foreground">{entry.where}</span>
                  </button>
                ))
              ) : (
                <p className="px-3 py-6 text-center text-xs text-muted-foreground">{t('app.t132')}</p>
              )}
            </div>
          )}
        </DialogContent>
      </Dialog>
    </>
  );
}
