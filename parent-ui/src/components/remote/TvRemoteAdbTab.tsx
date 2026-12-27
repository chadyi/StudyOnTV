import { t } from '@/i18n';
import { useRef, useState } from 'react';
import { History, LoaderCircle, Send, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { isDangerousAdbCommand } from '@/lib/adb-command';
import { Button } from '@/components/ui/button';
import { InlineConfirmBar } from '@/components/ui/inline-confirm';
import { Input } from '@/components/ui/input';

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

/** 遥控器里的 ADB 命令窗口：家长手动执行回环 ADB 命令，高风险命令触发行内确认。 */
export default function TvRemoteAdbTab({ connected }: { connected: boolean }) {
  const [command, setCommand] = useState('');
  const [pendingDanger, setPendingDanger] = useState<string | null>(null);
  const [output, setOutput] = useState('');
  const [running, setRunning] = useState(false);
  const [history, setHistory] = useState<string[]>(readHistory);
  const inputRef = useRef<HTMLInputElement>(null);

  const execute = async (cmd: string) => {
    setPendingDanger(null);
    setRunning(true);
    setOutput('');
    try {
      const res = await api('/api/tv-remote/shell', 'POST', { command: cmd }, SHELL_TIMEOUT_MS);
      setOutput(typeof res?.output === 'string' ? res.output : String(res?.output ?? ''));
      const next = [cmd, ...history.filter(h => h !== cmd)].slice(0, HISTORY_MAX);
      setHistory(next);
      writeHistory(next);
    } catch (e: any) {
      setOutput(e?.message || t('remote.adbRunFailed'));
    } finally {
      setRunning(false);
    }
  };

  const submit = () => {
    const cmd = command.trim();
    if (!cmd) {
      toast.error(t('remote.adbEmpty'));
      return;
    }
    if (isDangerousAdbCommand(cmd)) {
      setPendingDanger(cmd);
      return;
    }
    void execute(cmd);
  };

  const pickHistory = (cmd: string) => {
    setCommand(cmd);
    setPendingDanger(null);
    inputRef.current?.focus();
  };

  const clearHistory = () => {
    setHistory([]);
    writeHistory([]);
  };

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
          onChange={e => {
            setCommand(e.target.value);
            if (pendingDanger) setPendingDanger(null);
          }}
          onKeyDown={e => {
            if (e.key === 'Enter') {
              e.preventDefault();
              submit();
            }
          }}
        />
        <Button
          type="button"
          size="sm"
          className="h-9 shrink-0 gap-1 px-3"
          disabled={!connected || running || !command.trim()}
          onClick={submit}
        >
          {running ? <LoaderCircle className="size-3.5 animate-spin" /> : <Send className="size-3.5" />}
          {running ? t('remote.adbRunning') : t('remote.adbRun')}
        </Button>
      </div>

      {pendingDanger && (
        <InlineConfirmBar
          message={t('remote.adbDangerConfirm')}
          confirmLabel={t('remote.adbDangerConfirmBtn')}
          pending={running}
          onConfirm={() => execute(pendingDanger)}
          onCancel={() => setPendingDanger(null)}
        />
      )}

      {history.length > 0 && (
        <div className="space-y-1.5">
          <div className="flex items-center justify-between">
            <span className="inline-flex items-center gap-1 text-xs text-muted-foreground">
              <History className="size-3" />
              {t('remote.adbHistory')}
            </span>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              className="h-6 gap-1 px-1.5 text-xs text-muted-foreground"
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
                onClick={() => pickHistory(cmd)}
                className="max-w-full truncate rounded-md border border-border/70 bg-secondary/40 px-2 py-1 font-mono text-xs text-muted-foreground transition-colors hover:text-foreground disabled:opacity-50"
              >
                {cmd}
              </button>
            ))}
          </div>
        </div>
      )}

      <pre className="min-h-[7rem] max-h-60 overflow-auto whitespace-pre-wrap break-words rounded-lg border border-border/70 bg-muted/40 p-3 font-mono text-xs leading-5 text-foreground">
        {output || t('remote.adbOutputEmpty')}
      </pre>
    </div>
  );
}
