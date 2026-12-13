import { t } from '@/i18n';
import { useRef, useState } from 'react';
import { History, LoaderCircle, Send, Terminal, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';

const CONFIRM_KEY = 'sotv_adb_shell_confirmed';
const HISTORY_KEY = 'sotv_adb_shell_history';
const HISTORY_MAX = 20;
const SHELL_TIMEOUT_MS = 45000;

function readHistory(): string[] {
  try {
    const raw = window.localStorage.getItem(HISTORY_KEY);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed)
      ? parsed.filter((s): s is string => typeof s === 'string').slice(0, HISTORY_MAX)
      : [];
  } catch {
    return [];
  }
}

function writeHistory(items: string[]) {
  try {
    window.localStorage.setItem(HISTORY_KEY, JSON.stringify(items.slice(0, HISTORY_MAX)));
  } catch {
    // 忽略无痕模式或受限环境下的存储异常
  }
}

/** 遥控器里的 ADB 命令窗口：家长手动执行任意回环 ADB 命令，输出原样回显。 */
export default function TvRemoteAdbTab({ connected }: { connected: boolean }) {
  const [confirmed, setConfirmed] = useState(() => {
    try {
      return window.localStorage.getItem(CONFIRM_KEY) === '1';
    } catch {
      return false;
    }
  });
  const [command, setCommand] = useState('');
  const [output, setOutput] = useState('');
  const [running, setRunning] = useState(false);
  const [history, setHistory] = useState<string[]>(readHistory);
  const inputRef = useRef<HTMLInputElement>(null);

  const confirm = () => {
    try {
      window.localStorage.setItem(CONFIRM_KEY, '1');
    } catch {
      // 忽略
    }
    setConfirmed(true);
  };

  const run = async (raw?: string) => {
    const cmd = (raw ?? command).trim();
    if (!cmd) {
      toast.error(t('remote.adbEmpty'));
      return;
    }
    setRunning(true);
    setOutput('');
    try {
      const res = await api('/api/tv-remote/shell', 'POST', { command: cmd }, SHELL_TIMEOUT_MS);
      setOutput(typeof res?.output === 'string' ? res.output : String(res?.output ?? ''));
      const next = [cmd, ...history.filter(h => h !== cmd)].slice(0, HISTORY_MAX);
      setHistory(next);
      writeHistory(next);
      if (raw !== undefined) setCommand(cmd);
    } catch (e: any) {
      setOutput(e?.message || t('remote.adbRunFailed'));
    } finally {
      setRunning(false);
    }
  };

  const clearHistory = () => {
    setHistory([]);
    writeHistory([]);
  };

  if (!confirmed) {
    return (
      <div className="space-y-4 py-8 text-center">
        <div className="mx-auto flex size-12 items-center justify-center rounded-full bg-secondary/70 text-muted-foreground">
          <Terminal className="size-6" />
        </div>
        <p className="mx-auto max-w-xs text-sm leading-relaxed text-muted-foreground">
          {t('remote.adbConfirmText')}
        </p>
        <Button type="button" onClick={confirm}>
          {t('remote.adbConfirmYes')}
        </Button>
      </div>
    );
  }

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Input
          ref={inputRef}
          aria-label={t('remote.adbPlaceholder')}
          placeholder={t('remote.adbPlaceholder')}
          className="h-9 flex-1 bg-card font-mono text-xs"
          disabled={!connected || running}
          value={command}
          onChange={e => setCommand(e.target.value)}
          onKeyDown={e => {
            if (e.key === 'Enter') {
              e.preventDefault();
              void run();
            }
          }}
        />
        <Button
          type="button"
          size="sm"
          className="h-9 shrink-0 gap-1 px-3"
          disabled={!connected || running || !command.trim()}
          onClick={() => void run()}
        >
          {running ? <LoaderCircle className="size-3.5 animate-spin" /> : <Send className="size-3.5" />}
          {running ? t('remote.adbRunning') : t('remote.adbRun')}
        </Button>
      </div>

      {!connected && (
        <p className="rounded-lg bg-amber-500/10 px-3 py-2 text-xs text-amber-700 dark:text-amber-400">
          {t('remote.adbNeedConnect')}
        </p>
      )}

      {history.length > 0 && (
        <div className="space-y-1.5">
          <div className="flex items-center justify-between">
            <span className="inline-flex items-center gap-1 text-[11px] text-muted-foreground">
              <History className="size-3" />
              {t('remote.adbHistory')}
            </span>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              className="h-6 gap-1 px-1.5 text-[11px] text-muted-foreground"
              onClick={clearHistory}
            >
              <Trash2 className="size-3" />
              {t('remote.adbClearHistory')}
            </Button>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {history.map(cmd => (
              <button
                key={cmd}
                type="button"
                disabled={running}
                onClick={() => void run(cmd)}
                className="max-w-full truncate rounded-md border border-border/70 bg-secondary/40 px-2 py-1 font-mono text-[11px] text-muted-foreground transition-colors hover:text-foreground disabled:opacity-50"
              >
                {cmd}
              </button>
            ))}
          </div>
        </div>
      )}

      <pre className="min-h-[7rem] whitespace-pre-wrap break-words rounded-lg border border-border/70 bg-muted/40 p-3 font-mono text-xs leading-5 text-foreground">
        {output || t('remote.adbOutputEmpty')}
      </pre>
    </div>
  );
}
