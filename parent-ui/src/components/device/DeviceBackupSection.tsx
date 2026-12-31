import { t } from '@/i18n';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { toast } from 'sonner';
import { api, getHost } from '@/api';
import { readFileText } from '@/document-import';
import { browserFileDropAvailable, singleFileDrop } from '@/file-drop';
import { download } from '@/components/bank/shared';
import { Button } from '@/components/ui/button';
import { ListGroup, ListRow } from '@/components/ui/list';
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select';
import { Switch } from '@/components/ui/switch';
import {
  formatBackupBytes,
  normalizeIntervalHours,
  resolveDeviceBackupKey,
  resolveDeviceBackupName,
  sortSnapshotsForDevice,
  type LocalBackupIntervalHours,
  type LocalBackupMeta,
} from '@/lib/local-backup-policy';
import {
  LOCAL_BACKUP_CHANGED_EVENT,
  deleteLocalBackupSnapshot,
  exportLocalBackupSnapshot,
  loadLocalBackupState,
  readLocalBackupSnapshot,
  saveLocalBackupSnapshot,
  updateLocalBackupConfig,
  type LocalBackupState,
} from '@/lib/local-backup-store';

function formatBackupTime(ts: number): string {
  const d = new Date(ts);
  const mo = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  return `${mo}-${day} ${hh}:${mm}`;
}

export default function DeviceBackupSection({ device, questionCount }: { device?: any; questionCount?: number }) {
  const client = useQueryClient();
  const [exportingBackup, setExportingBackup] = useState(false);
  const [readingBackup, setReadingBackup] = useState(false);
  const [savingLocal, setSavingLocal] = useState(false);
  const [busySnapshotId, setBusySnapshotId] = useState<string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [localState, setLocalState] = useState<LocalBackupState | null>(null);
  const backupFileRef = useRef<HTMLInputElement>(null);
  const [pendingBackup, setPendingBackup] = useState<{ fileName: string; data: any } | null>(null);

  const currentDeviceKey = resolveDeviceBackupKey(device, getHost());
  const currentDeviceName = resolveDeviceBackupName(device, getHost());

  const refreshLocal = useCallback(async () => {
    const next = await loadLocalBackupState();
    setLocalState(next);
  }, []);

  useEffect(() => {
    void refreshLocal();
    const onChanged = () => { void refreshLocal(); };
    window.addEventListener(LOCAL_BACKUP_CHANGED_EVENT, onChanged);
    return () => window.removeEventListener(LOCAL_BACKUP_CHANGED_EVENT, onChanged);
  }, [refreshLocal]);

  async function handleExportBackup() {
    if (exportingBackup) return;
    setExportingBackup(true);
    try {
      const data = await api('/api/backup?includeQuestions=1', 'GET', undefined, 60000);
      const now = new Date();
      const ymd = `${now.getFullYear()}${String(now.getMonth() + 1).padStart(2, '0')}${String(now.getDate()).padStart(2, '0')}`;
      const outcome = await download(data, `studyontv-backup-${ymd}.json`);
      if (outcome !== 'canceled') toast.success(t('device.t001'));
    } catch (error: any) {
      toast.error(error?.message || t('device.t002'));
    } finally {
      setExportingBackup(false);
    }
  }

  async function handleLocalBackupNow() {
    if (savingLocal || !localState?.available) return;
    setSavingLocal(true);
    try {
      const data = await api('/api/backup?includeQuestions=1', 'GET', undefined, 60000);
      const saved = await saveLocalBackupSnapshot({
        deviceKey: currentDeviceKey,
        deviceName: currentDeviceName,
        data,
        auto: false,
      });
      toast.success(saved.deduplicated ? t('device.localBackupUnchanged') : t('device.localBackupSaved'));
    } catch (error: any) {
      toast.error(error?.message || t('device.t002'));
    } finally {
      setSavingLocal(false);
    }
  }

  async function handleToggleAutoBackup(enabled: boolean) {
    try {
      const cfg = await updateLocalBackupConfig({ enabled });
      setLocalState(prev => (prev ? { ...prev, config: cfg } : prev));
    } catch (error: any) {
      toast.error(error?.message || t('device.t034'));
    }
  }

  async function handleIntervalChange(raw: string) {
    const intervalHours: LocalBackupIntervalHours = normalizeIntervalHours(raw);
    try {
      const cfg = await updateLocalBackupConfig({ intervalHours });
      setLocalState(prev => (prev ? { ...prev, config: cfg } : prev));
    } catch (error: any) {
      toast.error(error?.message || t('device.t034'));
    }
  }

  async function handleRestoreSnapshot(item: LocalBackupMeta) {
    if (backupBusy || busySnapshotId) return;
    setBusySnapshotId(item.id);
    setConfirmDeleteId(null);
    try {
      const data = await readLocalBackupSnapshot(item.id);
      setPendingBackup({ fileName: `${item.deviceName} · ${formatBackupTime(item.createdAt)}`, data });
    } catch (error: any) {
      toast.error(error?.message ? t('device.t004', { p1: error.message }) : t('device.t005'));
    } finally {
      setBusySnapshotId(null);
    }
  }

  async function handleExportSnapshot(item: LocalBackupMeta) {
    if (busySnapshotId) return;
    setBusySnapshotId(item.id);
    try {
      const outcome = await exportLocalBackupSnapshot(item);
      if (outcome !== 'canceled') toast.success(t('device.t001'));
    } catch (error: any) {
      toast.error(error?.message || t('device.t002'));
    } finally {
      setBusySnapshotId(null);
    }
  }

  async function handleDeleteSnapshot(id: string) {
    if (busySnapshotId) return;
    setBusySnapshotId(id);
    try {
      await deleteLocalBackupSnapshot(id);
      setConfirmDeleteId(null);
      toast.success(t('device.localBackupDeleted'));
    } catch (error: any) {
      toast.error(error?.message || t('device.t034'));
    } finally {
      setBusySnapshotId(null);
    }
  }

  async function readBackupFile(file: File) {
    if (backupBusy) return;
    if (file.size > 50 * 1024 * 1024) {
      toast.error(t('device.t004', { p1: t('device.t003') }));
      return;
    }
    setReadingBackup(true);
    try {
      const text = (await readFileText(file)).replace(/^\uFEFF/, '').trim();
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error(t('device.t003'));
      }
      setPendingBackup({ fileName: file.name, data: parsed });
    } catch (error: any) {
      toast.error(error?.message ? t('device.t004', { p1: error.message }) : t('device.t005'));
    } finally {
      setReadingBackup(false);
    }
  }

  const restoreBackup = useMutation({
    mutationFn: ({ data, mode }: { data: any; mode: 'replace' | 'merge' }) =>
      api(`/api/backup/restore?mode=${mode}`, 'POST', { backup: data, mode }, 60000),
    onSuccess: (res: any) => {
      const summary = res?.summary || res || {};
      const backupObj = pendingBackup?.data?.backup || pendingBackup?.data || {};
      const kidsCount =
        summary.children ??
        summary.childrenRestored ??
        summary.childCount ??
        (Array.isArray(backupObj.children) ? backupObj.children.length : 1);
      const qCount =
        summary.questions ??
        summary.questionsRestored ??
        summary.added ??
        summary.questionCount ??
        (Array.isArray(backupObj.questions)
          ? backupObj.questions.length
          : Array.isArray(backupObj.items)
            ? backupObj.items.length
            : 0);
      setPendingBackup(null);
      client.invalidateQueries();
      toast.success(
        res?.message || t('device.t006', { p1: kidsCount, p2: qCount }),
      );
    },
    onError: (error: any) => toast.error(error?.message || t('device.t007')),
  });

  const backupBusy = readingBackup || !!pendingBackup || restoreBackup.isPending;
  const canDrop = browserFileDropAvailable();
  const activeMode = restoreBackup.isPending ? restoreBackup.variables?.mode : undefined;
  const snapshots = localState ? sortSnapshotsForDevice(localState.items, currentDeviceKey) : [];
  const storageHint = !localState
    ? ''
    : !localState.available
      ? t('device.localBackupUnavailable')
      : localState.storage === 'app'
        ? t('device.localBackupHintApp')
        : t('device.localBackupHintBrowser');
  const freqLabel = (hours: LocalBackupIntervalHours) =>
    hours === 72 ? t('device.localBackupEvery3Days') : hours === 168 ? t('device.localBackupEveryWeek') : t('device.localBackupEveryDay');

  return (
    <ListGroup id="setting-backup" title={t('device.t008')}>
      <ListRow title={t('device.localBackupTitle')} hint={storageHint}>
        <Switch
          aria-label={t('device.localBackupTitle')}
          checked={Boolean(localState?.available && localState.config.enabled)}
          disabled={!localState?.available}
          onCheckedChange={handleToggleAutoBackup}
        />
      </ListRow>
      {localState?.available && localState.config.enabled && (
        <ListRow title={t('device.localBackupFreq')}>
          <Select value={String(localState.config.intervalHours)} onValueChange={handleIntervalChange}>
            <SelectTrigger variant="inline" aria-label={t('device.localBackupFreq')}>
              <SelectValue>{freqLabel(localState.config.intervalHours)}</SelectValue>
            </SelectTrigger>
            <SelectContent>
              <SelectItem value="24">{t('device.localBackupEveryDay')}</SelectItem>
              <SelectItem value="72">{t('device.localBackupEvery3Days')}</SelectItem>
              <SelectItem value="168">{t('device.localBackupEveryWeek')}</SelectItem>
            </SelectContent>
          </Select>
        </ListRow>
      )}
      {localState?.available && (
        <ListRow title={t('device.localBackupRecords')} stacked>
          <div className="w-full space-y-2.5">
            <div className="flex items-center justify-between gap-2">
              <span className="text-xs text-muted-foreground">
                {snapshots.length > 0 ? `${snapshots.length}` : t('device.localBackupEmpty')}
              </span>
              <Button
                type="button"
                size="sm"
                variant="outline"
                disabled={savingLocal || questionCount === 0}
                onClick={handleLocalBackupNow}
              >
                {savingLocal ? <LoaderCircle className="animate-spin" /> : null}
                {savingLocal ? t('device.localBackupSaving') : t('device.localBackupNow')}
              </Button>
            </div>
            {snapshots.length > 0 && (
              <div className="divide-y divide-border/70 rounded-xl border border-border/70">
                {snapshots.map(item => {
                  const busy = busySnapshotId === item.id;
                  const deleting = confirmDeleteId === item.id;
                  return (
                    <div key={item.id} className="space-y-2 px-3 py-2.5">
                      <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
                        <div className="min-w-0 flex-1">
                          <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-sm font-medium text-foreground">
                            <span className="truncate">{item.deviceName}</span>
                            <span className="text-xs font-normal text-muted-foreground">{formatBackupTime(item.createdAt)}</span>
                            {item.auto && (
                              <span className="rounded-md bg-muted px-1.5 py-0.5 text-[11px] font-normal text-muted-foreground">
                                {t('device.localBackupAutoTag')}
                              </span>
                            )}
                          </div>
                          <div className="mt-0.5 text-xs text-muted-foreground">
                            {t('device.localBackupMeta', {
                              p1: item.childrenCount,
                              p2: item.questionsCount,
                              p3: formatBackupBytes(item.storedBytes || item.rawBytes),
                            })}
                          </div>
                        </div>
                        {!deleting && (
                          <div className="flex shrink-0 items-center justify-end gap-1">
                            <Button type="button" size="sm" variant="outline" disabled={backupBusy || !!busySnapshotId} onClick={() => handleRestoreSnapshot(item)}>
                              {busy ? <LoaderCircle className="animate-spin" /> : null}
                              {t('device.localBackupRestore')}
                            </Button>
                            <Button type="button" size="sm" variant="ghost" disabled={!!busySnapshotId} onClick={() => handleExportSnapshot(item)}>
                              {t('device.localBackupExport')}
                            </Button>
                            <Button type="button" size="sm" variant="ghost" className="text-destructive" disabled={!!busySnapshotId} onClick={() => setConfirmDeleteId(item.id)}>
                              {t('bank.t179')}
                            </Button>
                          </div>
                        )}
                      </div>
                      {deleting && (
                        <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-muted/50 px-2.5 py-2 text-xs">
                          <span className="text-foreground">{t('device.localBackupDeleteConfirm')}</span>
                          <div className="flex items-center gap-1.5">
                            <Button type="button" size="sm" variant="ghost" disabled={busy} onClick={() => setConfirmDeleteId(null)}>
                              {t('common.t001')}
                            </Button>
                            <Button type="button" size="sm" variant="destructive" disabled={busy} onClick={() => handleDeleteSnapshot(item.id)}>
                              {busy ? <LoaderCircle className="animate-spin" /> : null}
                              {t('bank.t179')}
                            </Button>
                          </div>
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </ListRow>
      )}
      <ListRow title={t('device.t009')}>
        <Button size="sm" variant="outline" disabled={exportingBackup} onClick={handleExportBackup}>
          {exportingBackup ? <LoaderCircle className="animate-spin" /> : null}
          {exportingBackup ? t('device.t010') : t('device.t009')}
        </Button>
      </ListRow>
      <ListRow title={t('device.t011')}>
        <div
          className="flex items-center justify-end gap-2 rounded-md data-[file-drag]:bg-accent"
          {...(canDrop ? singleFileDrop(readBackupFile, backupBusy) : {})}
        >
          {/* 不写 accept 过滤，避免微信/国产 ROM 把 .json 标成 application/octet-stream 导致备份文件发灰选不动 */}
          <input
            ref={backupFileRef}
            type="file"
            tabIndex={-1}
            className="sr-only"
            onChange={event => {
              const file = event.currentTarget.files?.[0];
              event.currentTarget.value = '';
              if (file) void readBackupFile(file);
            }}
          />
          {canDrop && <span className="hidden text-xs text-muted-foreground can-hover:inline">{t('device.t012')}</span>}
          <Button
            size="sm"
            variant="outline"
            disabled={backupBusy}
            onClick={() => {
              if (backupFileRef.current) {
                backupFileRef.current.value = '';
                backupFileRef.current.click();
              }
            }}
          >
            {readingBackup ? <LoaderCircle className="animate-spin" /> : null}
            {readingBackup ? t('device.t013') : t('device.t014')}
          </Button>
        </div>
      </ListRow>
      {pendingBackup && (
        <div role="alert" className="space-y-2.5 py-3.5">
          <div className="flex items-center gap-2 text-xs text-muted-foreground">
            <span className="min-w-0 truncate font-mono text-foreground">{pendingBackup.fileName}</span>
          </div>
          <div className="flex flex-wrap items-center justify-end gap-2">
            <Button type="button" size="sm" variant="ghost" disabled={restoreBackup.isPending} onClick={() => setPendingBackup(null)}>
              {t('common.t001')}
            </Button>
            <Button type="button" size="sm" variant="outline" disabled={restoreBackup.isPending} onClick={() => restoreBackup.mutate({ data: pendingBackup.data, mode: 'merge' })}>
              {activeMode === 'merge' ? <LoaderCircle className="animate-spin" /> : null}
              {activeMode === 'merge' ? t('device.t022') : t('device.t020')}
            </Button>
            <Button type="button" size="sm" variant="destructive" disabled={restoreBackup.isPending} onClick={() => restoreBackup.mutate({ data: pendingBackup.data, mode: 'replace' })}>
              {activeMode === 'replace' ? <LoaderCircle className="animate-spin" /> : null}
              {activeMode === 'replace' ? t('device.t022') : t('device.t018')}
            </Button>
          </div>
        </div>
      )}
    </ListGroup>
  );
}
