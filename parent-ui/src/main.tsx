import { Component, useCallback, useEffect, useRef, useState, lazy, Suspense, type ErrorInfo, type ReactNode } from 'react';
import { root } from './react-root';
import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query';
import { AlertCircle, ArrowLeft, ArrowRight, Eye, EyeOff, Gamepad2, LoaderCircle, LockKeyhole, Monitor, MoreHorizontal, RefreshCw, Search, X } from 'lucide-react';
import { Toaster, toast } from 'sonner';
import { Button } from '@/components/ui/button';
import { Dialog, DialogContent, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { Card, CardHeader, CardTitle, CardContent, CardFooter } from '@/components/ui/card';
import { Checkbox } from '@/components/ui/checkbox';
import { Field, FieldContent, FieldError, FieldGroup, FieldLabel } from '@/components/ui/field';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { InputGroup, InputGroupAddon, InputGroupButton, InputGroupInput } from '@/components/ui/input-group';
import { SidebarInset, SidebarProvider } from '@/components/ui/sidebar';
import { api, getHost, setHost, setToken, enablePreview } from './api';
import { forgetHostSession, getRememberPreference, getSavedTokenForHost, restoreInitialSession, saveHostSession, setRememberPreference } from './session-storage';
import RemotePage from './RemotePage';
import { AppSidebar, BottomNav, DeviceMenu, Header, pages, useUnifiedParentTopBar, type PageId } from './AppNav';
import { SettingsPage, sections, type SectionId } from './SettingsPage';
import { useIsMobile } from './hooks/use-mobile';
import { I18nProvider, useI18n, t } from './i18n';
import { LanguageSelect } from './components/LanguageSelect';
import ChildSwitcherBar from './components/ChildSwitcherBar';
import TvRemoteSheet from './components/remote/TvRemoteSheet';
import { searchHits, type SearchEntry } from './panel-search';
import type { RulesJumpTarget } from './RulesPage';
import type { StudyTab } from './StudyPage';
import './styles.css';

const StudyPage = lazy(() => import('./StudyPage'));
const RulesPage = lazy(() => import('./RulesPage'));
const RecordsPage = lazy(() => import('./RecordsPage'));

const client = new QueryClient({
  defaultOptions: { queries: { retry: false, staleTime: 3000, refetchOnWindowFocus: false }, mutations: { retry: false } },
});

const CHUNK_RELOAD_KEY = 'sotv_chunk_reload_at';
function isChunkLoadError(err: unknown): boolean {
  const msg = String((err as { message?: string })?.message || err || '');
  return /Failed to fetch dynamically imported module|Importing a module script failed|Loading chunk|ChunkLoadError|Unable to preload CSS|error loading dynamically imported module/i.test(msg);
}
function reloadOnceForUpdate(): boolean {
  try {
    const now = Date.now();
    const prev = Number(sessionStorage.getItem(CHUNK_RELOAD_KEY) || 0);
    if (prev && now - prev < 10_000) return false;
    sessionStorage.setItem(CHUNK_RELOAD_KEY, String(now));
  } catch {}
  location.reload();
  return true;
}
window.addEventListener('vite:preloadError', (event) => {
  event.preventDefault();
  reloadOnceForUpdate();
});

class ErrorBoundary extends Component<{ resetKey?: string; children: ReactNode }, { error: Error | null; reloading: boolean }> {
  state: { error: Error | null; reloading: boolean } = { error: null, reloading: false };
  static getDerivedStateFromError(error: Error) { return { error, reloading: isChunkLoadError(error) }; }
  componentDidUpdate(prevProps: { resetKey?: string }) {
    if (this.state.error && prevProps.resetKey !== this.props.resetKey) this.setState({ error: null, reloading: false });
  }
  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('[ErrorBoundary]', error, info);
    if (isChunkLoadError(error)) {
      if (!reloadOnceForUpdate()) this.setState({ reloading: false });
    }
  }
  render() {
    if (!this.state.error) return this.props.children;
    if (this.state.reloading) {
      return <div className="flex items-center justify-center gap-2 py-16 text-sm text-muted-foreground"><LoaderCircle className="size-4 animate-spin" />{t('app.t144')}</div>;
    }
    const chunkErr = isChunkLoadError(this.state.error);
    return <Card className="my-8 border-destructive/30 shadow-xs">
      <CardContent className="flex flex-col items-center gap-3 py-10 text-center">
        <AlertCircle className="size-8 text-destructive" />
        <div className="space-y-1">
          <p className="text-sm font-semibold">{t('app.t001')}</p>
          <p className="max-w-md text-xs text-muted-foreground">{t('app.t002')}</p>
        </div>
        <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
          <Button size="sm" variant="outline" onClick={() => (chunkErr ? location.reload() : this.setState({ error: null, reloading: false }))}><RefreshCw />{t('app.t003')}</Button>
          <Button size="sm" onClick={() => location.reload()}>{t('app.t004')}</Button>
        </div>
      </CardContent>
    </Card>;
  }
}

function restoreSession(): boolean {
  const restored = restoreInitialSession();
  if (!restored) return false;
  try {
    setHost(restored.host);
    setToken(restored.token, false);
    return true;
  } catch { return false; }
}

/* ---------- 主题：跟随系统（或历史本地偏好） ---------- */
type Theme = 'light' | 'dark' | 'system';
function readTheme(): Theme {
  try { const v = localStorage.getItem('sotv-panel-theme'); return v === 'light' || v === 'dark' ? v : 'system'; } catch { return 'system'; }
}
function useTheme() {
  const [theme] = useState<Theme>(readTheme);
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const apply = () => {
      const dark = theme === 'dark' || (theme === 'system' && media.matches);
      document.documentElement.classList.toggle('dark', dark);
      document.querySelector('meta[name=theme-color]')?.setAttribute('content', dark ? '#0f1218' : '#f7f8fa');
    };
    apply();
    media.addEventListener('change', apply);
    return () => media.removeEventListener('change', apply);
  }, [theme]);
  return { theme };
}

/* ---------- 路由：V4 4 页主导航 + 全部历史 Hash 兼容（手机返回键可用） ---------- */
type RouteState = { page: PageId; section: SectionId | null; studyTab: StudyTab; anchor?: string; seq: number };
const LEGACY_SETTINGS: Record<string, { section: SectionId; anchor?: string }> = {
  speech: { section: 'audio-display' },
  display: { section: 'audio-display' },
  keepalive: { section: 'device', anchor: 'setting-keepalive' },
  security: { section: 'device', anchor: 'setting-security' },
  update: { section: 'about', anchor: 'setting-update' },
  about: { section: 'about', anchor: 'setting-about' },
  integration: { section: 'advanced', anchor: 'setting-adv-integration' },
  logs: { section: 'advanced', anchor: 'setting-adv-logs' },
};

function parseHash(): Omit<RouteState, 'seq'> {
  const raw = location.hash.replace(/^#\/?/, '');
  const [pathPart, explicitAnchor] = raw.split('#');
  const [p = '', s = ''] = pathPart.split('/');
  const anchor = explicitAnchor || undefined;
  if (p === 'wrong') return { page: 'bank', section: null, studyTab: 'wrong', anchor };
  if (p === 'grading') return { page: 'bank', section: null, studyTab: 'grading', anchor };
  if (p === 'bank') return { page: 'bank', section: null, studyTab: s === 'wrong' || s === 'grading' ? s : 'banks', anchor };
  if (p === 'devices') return { page: 'settings', section: 'advanced', studyTab: 'banks', anchor: anchor ?? 'setting-adv-devices' };
  if (p === 'settings') {
    if (sections.some((x) => x.id === s)) return { page: 'settings', section: s as SectionId, studyTab: 'banks', anchor };
    const legacy = LEGACY_SETTINGS[s];
    if (legacy) return { page: 'settings', section: legacy.section, studyTab: 'banks', anchor: anchor ?? legacy.anchor };
    return { page: 'settings', section: null, studyTab: 'banks', anchor };
  }
  if (p === 'rules' || p === 'records' || p === 'remote') return { page: p, section: null, studyTab: 'banks', anchor };
  return { page: 'remote', section: null, studyTab: 'banks', anchor };
}

function useRoute() {
  const [route, set] = useState<RouteState>(() => ({ ...parseHash(), seq: 1 }));
  useEffect(() => {
    const on = () => {
      const parsed = parseHash();
      set((prev) => ({ ...parsed, seq: prev.seq + 1 }));
      if (!parsed.anchor) window.scrollTo({ top: 0 });
    };
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  const navigateHash = useCallback((target: string) => {
    const normalized = target.startsWith('#') ? target : `#${target}`;
    if (location.hash === normalized) set((prev) => ({ ...parseHash(), seq: prev.seq + 1 }));
    else location.hash = normalized.slice(1);
  }, []);
  const go = useCallback((page: PageId, section?: SectionId, anchor?: string) => {
    navigateHash(`/${page}${section ? `/${section}` : ''}${anchor ? `#${anchor}` : ''}`);
  }, [navigateHash]);
  const goStudyTab = useCallback((tab: StudyTab) => {
    navigateHash(tab === 'wrong' ? '/wrong' : tab === 'grading' ? '/grading' : '/bank');
  }, [navigateHash]);
  const clearAnchor = useCallback(() => {
    set((prev) => (prev.anchor ? { ...prev, anchor: undefined } : prev));
  }, []);
  return { ...route, go, goStudyTab, clearAnchor };
}

function App() {
  const [session, setSession] = useState(() => (restoreSession() ? 1 : 0));
  const [next, setNext] = useState(2);
  const theme = useTheme();
  function logout(remote = true) {
    if (remote) api('/api/logout', 'POST', {}).catch(() => {});
    forgetHostSession(getHost()); setToken('', false); setSession(0); client.clear();
  }
  function switchHost(targetHost: string, name?: string) {
    try {
      setHost(targetHost);
      const saved = getSavedTokenForHost(getHost());
      client.clear();
      if (saved) {
        setToken(saved, false); setSession(next); setNext((n) => n + 1);
        toast.success(t('children.t010', { p1: name || targetHost }));
      } else {
        setToken('', false); setSession(0);
        toast.message(t('app.t090', { p1: name || targetHost }));
      }
    } catch (e: any) { toast.error(e?.message || t('app.t091')); }
  }
  useEffect(() => {
    const handler = () => { logout(false); toast.error(t('app.t092')); };
    window.addEventListener('session-expired', handler);
    return () => window.removeEventListener('session-expired', handler);
  }, []);
  return <>
    <Toaster position="bottom-center" theme={theme.theme} offset={{ bottom: 72 }} mobileOffset={{ bottom: 72 }} toastOptions={{ classNames: { toast: '!w-auto !max-w-[calc(100vw-2rem)] !rounded-full !border !border-border !bg-card !px-4 !py-2.5 !text-[13px] !font-medium !text-foreground !shadow-md', title: '!text-foreground', description: '!text-muted-foreground', icon: '!text-primary' } }} />
    {session ? <Dashboard sessionId={session} logout={logout} onSwitchHost={switchHost} /> : <Login onLogin={() => { setSession(next); setNext((n) => n + 1); }} />}
  </>;
}

function Login({ onLogin }: { onLogin: () => void }) {
  const parentShell = useUnifiedParentTopBar();
  const [host, updateHost] = useState(getHost()), [secret, setSecret] = useState(''), [remember, setRemember] = useState(() => getRememberPreference());
  const [busy, setBusy] = useState(false), [error, setError] = useState(''), [visible, setVisible] = useState(false);
  const [crashReports, setCrashReports] = useState(true), [crashTouched, setCrashTouched] = useState(false);
  async function submit(e: any) {
    e.preventDefault();
    if (busy) return;
    setError('');
    if (!secret) return setError(t('app.t094'));
    if (secret.length < 6) return setError(t('app.t095'));
    setBusy(true);
    try {
      setHost(host); setRememberPreference(remember);
      const result = await api('/api/auth', 'POST', { passphrase: secret, remember });
      setToken(result.token, false); saveHostSession(getHost(), result.token, remember);
      if (crashTouched && !result?.localOnly) {
        const deviceInfo = await api('/api/device').catch(() => null);
        if (!deviceInfo?.localOnly) await api('/api/device/crash', 'PUT', { consent: crashReports }).catch(() => {});
      }
      setSecret(''); onLogin();
    } catch (e: any) { setError(e.message === 'Failed to fetch' ? t('app.t096') : e.message); }
    finally { setBusy(false); }
  }
  return <main className="min-h-svh bg-background">
    <header className="mx-auto flex h-16 w-full max-w-md items-center justify-between px-4">
      <div className="flex items-center gap-2 text-sm font-semibold">
        {parentShell?.closeConsole && <Button type="button" variant="ghost" size="icon" className="size-8" aria-label={t('login.backDevices')} onClick={() => parentShell.closeConsole?.()}><ArrowLeft className="size-[18px]" /></Button>}
        <span>{t('brand.name')}</span>
      </div>
      <LanguageSelect compact />
    </header>
    <div className="mx-auto flex min-h-[calc(100svh-4rem)] w-full max-w-md items-center px-4 pb-12">
      <Card className="w-full border-border bg-card shadow-sm" aria-labelledby="login-title">
        <CardHeader className="px-5 pb-4 pt-5"><CardTitle id="login-title" className="text-2xl tracking-tight">{t('app.t102')}</CardTitle></CardHeader>
        <CardContent className="px-5 pb-5">
          <form onSubmit={submit} className="flex flex-col gap-4">
            <FieldGroup className="gap-4">
              <Field>
                <FieldLabel htmlFor="device-host">{t('devices.t003')}</FieldLabel>
                <InputGroup>
                  <InputGroupAddon><Monitor /></InputGroupAddon>
                  <InputGroupInput id="device-host" autoComplete="off" autoCapitalize="none" spellCheck={false} inputMode="url" required value={host} onChange={(e) => updateHost(e.target.value)} placeholder="192.168.1.20:8099" />
                </InputGroup>
              </Field>
              <Field>
                <FieldLabel htmlFor="management-secret">{t('app.t032')}</FieldLabel>
                <InputGroup>
                  <InputGroupAddon><LockKeyhole /></InputGroupAddon>
                  <InputGroupInput id="management-secret" type={visible ? 'text' : 'password'} autoComplete="current-password" required value={secret} onChange={(e) => setSecret(e.target.value)} placeholder={t('app.t104')} />
                  <InputGroupAddon align="inline-end"><InputGroupButton size="icon-sm" onClick={() => setVisible((v) => !v)} aria-label={visible ? t('devices.t019') : t('devices.t020')}>{visible ? <EyeOff /> : <Eye />}</InputGroupButton></InputGroupAddon>
                </InputGroup>
              </Field>
              <FieldGroup className="gap-3 pt-1">
                <Field orientation="horizontal" className="items-start gap-3">
                  <Checkbox id="login-remember" className="mt-0.5" checked={remember} onCheckedChange={(value) => setRemember(value === true)} />
                  <FieldContent><FieldLabel htmlFor="login-remember" className="font-normal">{t('app.t105')}</FieldLabel></FieldContent>
                </Field>
                <Field orientation="horizontal" className="items-start gap-3">
                  <Checkbox id="crash-reports" className="mt-0.5" checked={crashReports} onCheckedChange={(value) => { setCrashReports(value === true); setCrashTouched(true); }} />
                  <FieldContent><FieldLabel htmlFor="crash-reports" className="font-normal text-muted-foreground">{t('device.t104')}</FieldLabel></FieldContent>
                </Field>
              </FieldGroup>
            </FieldGroup>
            <FieldError>{error}</FieldError>
            <Button className="w-full" type="submit" disabled={busy}>{busy ? t('app.t110') : t('app.t111')}<ArrowRight className="size-4" /></Button>
          </form>
        </CardContent>
        {import.meta.env.DEV && <CardFooter className="border-t px-5 py-3"><Button type="button" variant="ghost" className="w-full text-xs text-muted-foreground" onClick={() => { enablePreview(); client.clear(); onLogin(); }}>{t('app.t112')}</Button></CardFooter>}
      </Card>
    </div>
  </main>;
}

/** 面板全局搜索：设置分区、其它页面和常用功能都在里面，选中后跳过去并按需滚动到具体设置项 */
function GlobalSearch({ onJump, localOnly }: { onJump: (entry: SearchEntry) => void; localOnly: boolean }) {
  const [open, setOpen] = useState(false), [query, setQuery] = useState('');
  const jumpingRef = useRef(false);
  const hits = searchHits(query, localOnly);
  const jump = (entry: SearchEntry) => { jumpingRef.current = true; setOpen(false); setQuery(''); onJump(entry); };
  return <>
    <Button variant="ghost" size="icon" aria-label={t('app.t127')} onClick={() => setOpen(true)}><Search className="size-[18px]" /></Button>
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogContent className="top-20 bottom-auto my-0 max-h-[70vh] gap-3 sm:max-w-lg" onCloseAutoFocus={(e) => { if (jumpingRef.current) { e.preventDefault(); jumpingRef.current = false; } }}>
        <DialogHeader><DialogTitle>{t('app.t128')}</DialogTitle></DialogHeader>
        <InputGroup className="h-10">
          <InputGroupAddon><Search /></InputGroupAddon>
          <InputGroupInput aria-label={t('app.t129')} placeholder={t('app.t130')} value={query} autoFocus onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && hits[0]) { e.preventDefault(); jump(hits[0]); } else if (e.key === 'Escape') setOpen(false); }} />
          {query && <InputGroupAddon align="inline-end"><InputGroupButton size="icon-xs" aria-label={t('common.t016')} onClick={() => setQuery('')}><X /></InputGroupButton></InputGroupAddon>}
        </InputGroup>
        {query.trim() && <div role="listbox" aria-label={t('app.t131')} className="max-h-72 overflow-y-auto rounded-xl border border-border/70">
          {hits.length ? hits.map((entry) => <button key={entry.id} type="button" role="option" aria-selected={false} className="flex w-full items-center gap-2 px-3 py-2.5 text-left text-sm hover:bg-accent" onClick={() => jump(entry)}>
            <span className="min-w-0 truncate">{entry.title}</span><span className="ms-auto shrink-0 text-xs text-muted-foreground">{entry.where}</span>
          </button>) : <p className="px-3 py-6 text-center text-xs text-muted-foreground">{t('app.t132')}</p>}
        </div>}
      </DialogContent>
    </Dialog>
  </>;
}

function Dashboard({ sessionId, logout, onSwitchHost }: { sessionId: number; logout: () => void; onSwitchHost: (host: string, name?: string) => void }) {
  const { syncFromDevice } = useI18n();
  useUnifiedParentTopBar();
  const isMobile = useIsMobile();
  const { page, section, studyTab, anchor, seq, go, goStudyTab, clearAnchor } = useRoute();
  const [remoteOpen, setRemoteOpen] = useState(false), [switchingChild, setSwitchingChild] = useState(false);
  const [rulesJump, setRulesJump] = useState<RulesJumpTarget | null>(null);
  const jumpSeq = useRef(0);
  useEffect(() => { if (page !== 'rules') setRulesJump(null); }, [page]);
  const handleSearchJump = (entry: SearchEntry) => {
    if (entry.page === 'bank' && entry.studyTab) return goStudyTab(entry.studyTab);
    if (entry.page === 'rules') {
      go('rules');
      if (entry.anchor) setRulesJump({ tab: 'task', anchor: entry.anchor, seq: ++jumpSeq.current });
      return;
    }
    go(entry.page, entry.section, entry.anchor);
  };
  const state = useQuery({ queryKey: ['state', sessionId], queryFn: () => api('/api/state'), refetchInterval: 5000 });
  useEffect(() => { if (state.data?.config?.language) syncFromDevice(state.data.config.language); }, [state.data?.config?.language, syncFromDevice]);
  const today = state.data?.today;
  const answerRevision = typeof today?.answered === 'number' ? `${today.dayStart ?? ''}:${today.answered}` : undefined;
  // 安装更新时设备端进程会重启约十秒，/api/state 会短暂失败；读取安装状态，把「安装中短暂离线」和真的连不上设备区分开。
  const updateSnapshot = useQuery({ queryKey: ['update', sessionId], queryFn: () => api('/api/update'), enabled: false });
  const device = useQuery({ queryKey: ['device', sessionId], queryFn: () => api('/api/device') });
  const reviews = useQuery({ queryKey: ['reviews', sessionId], queryFn: () => api('/api/reviews'), refetchInterval: 15000 });
  const pending = reviews.data?.items?.length || 0;
  const installingNow = !!updateSnapshot.data && (updateSnapshot.data.installState === 'downloading' || updateSnapshot.data.installState === 'installing') && Date.now() - updateSnapshot.dataUpdatedAt < 120000;
  const offline = !!state.error;
  const [offlineSince, setOfflineSince] = useState(0);
  // 设备重启/安装更新时接口会短暂失败，先给约 15 秒宽限并显示「重连中」，避免误报「不在同一局域网」
  useEffect(() => { if (state.isSuccess) { setOfflineSince(0); return; } if (state.isError) setOfflineSince((prev) => prev || Date.now()); }, [state.isSuccess, state.isError]);
  const reconnecting = offline && (installingNow || offlineSince === 0 || Date.now() - offlineSince < 15000);
  const connected = !offline;
  const localOnly = !!device.data?.localOnly;
  const updateChecked = useRef(false);
  // 打开家长后台时自动检查一次版本；开启后台自动下载时等安装包下载就绪后再弹提示
  useEffect(() => {
    if (!device.data || device.data.localOnly || updateChecked.current) return;
    updateChecked.current = true;
    let stop = false, tries = 0, idleMisses = 0;
    api('/api/update/check', 'POST', {}).catch(() => {});
    const timer = setInterval(async () => {
      tries++;
      try {
        const u = await api('/api/update');
        if (stop) return;
        client.setQueryData(['update', sessionId], u);
        if (!u.checking) {
          if (!u.hasUpdate || !u.latest) { clearInterval(timer); return; }
          if (u.apkReady) { clearInterval(timer); toast.message(t('app.t133', { p1: u.latest }), { action: { label: t('common.t022'), onClick: () => go('settings', 'device', 'setting-update') } }); return; }
          if (!u.autoDownload) { clearInterval(timer); toast.message(t('app.t134', { p1: u.latest }), { action: { label: t('app.t135'), onClick: () => go('settings', 'device', 'setting-update') } }); return; }
          if (u.installState !== 'downloading' && ++idleMisses >= 2) { clearInterval(timer); return; }
        }
      } catch {}
      if (tries >= 90) clearInterval(timer);
    }, 2500);
    return () => { stop = true; clearInterval(timer); };
  }, [device.data?.localOnly, !!device.data, go, sessionId]);
  const current = pages.find((p) => p.id === page) ?? pages[0];
  const activeSectionTitle = page === 'settings' && section ? sections.find((s) => s.id === section)?.title : undefined;
  const headerTitle = activeSectionTitle || (page === 'remote' ? (device.data?.name || t('app.t136')) : current.title);
  const headerBack = activeSectionTitle ? () => go('settings') : page === 'records' ? () => go('remote') : undefined;
  const showChildSwitcher = page === 'remote' || page === 'bank' || page === 'rules' || page === 'records' || (page === 'settings' && (section === 'audio-display' || section === 'advanced'));
  return <SidebarProvider>
    {!isMobile && <AppSidebar page={page} go={go} pending={pending} device={device.data} logout={logout} />}
    <SidebarInset className="min-w-0">
      <Header title={headerTitle} onBack={headerBack} showBackOnDesktop={page === 'records'}>
        <span className="me-1 hidden items-center gap-1.5 rounded-full px-2 py-0.5 text-xs text-muted-foreground sm:inline-flex">
          <span className={`size-2 rounded-full ${connected ? 'bg-emerald-500' : 'bg-amber-500'}`} />
          {connected ? t('devices.t035') : reconnecting ? t('app.t137') : t('app.t138')}
        </span>
        <GlobalSearch onJump={handleSearchJump} localOnly={localOnly} />
        <Button type="button" variant="ghost" size="sm" className="h-8 gap-1.5 rounded-full px-2.5 text-xs font-medium" onClick={() => setRemoteOpen(true)}>
          <Gamepad2 className="size-4" /><span>{t('app.t139')}</span>
        </Button>
        <div className="md:hidden"><DeviceMenu device={device.data} logout={logout}><Button variant="ghost" size="icon" aria-label={t('app.t140')}><MoreHorizontal className="size-[18px]" /></Button></DeviceMenu></div>
      </Header>
      <main className="page-content mx-auto w-full max-w-5xl px-4 pt-3 md:px-6 md:pt-5">
        {offline && (reconnecting
          ? <Alert className="mb-4"><LoaderCircle className="animate-spin" /><AlertDescription>{installingNow ? t('app.t141') : t('app.t142')}</AlertDescription></Alert>
          : <Alert variant="destructive" className="mb-4"><AlertCircle /><AlertDescription>{t('app.t143')}</AlertDescription></Alert>)}
        {showChildSwitcher && <ChildSwitcherBar childrenList={state.data?.children} activeChild={state.data?.activeChild} sessionId={sessionId} onSwitchingChange={setSwitchingChild} />}
        <ErrorBoundary resetKey={`${page}-${section ?? ''}`}>
          {page === 'remote' && <RemotePage state={state.data} sessionId={sessionId} device={device.data} update={updateSnapshot.data} localOnly={localOnly} />}
          <Suspense fallback={<div className="flex items-center justify-center gap-2 py-16 text-sm text-muted-foreground"><LoaderCircle className="size-4 animate-spin" />{t('app.t144')}</div>}>
            {page === 'bank' && <StudyPage sessionId={sessionId} state={state.data} activeChild={state.data?.activeChild} answerRevision={answerRevision} pendingReviews={pending} initialTab={studyTab} onTabChange={goStudyTab} onOpenAdvanced={() => go('settings', 'advanced', 'setting-adv-scope')} />}
            {page === 'rules' && <RulesPage key={`${sessionId}-${state.data?.activeChild ?? ''}`} state={state.data} sessionId={sessionId} device={device.data} switchingChild={switchingChild} jumpTarget={rulesJump} onJumpHandled={() => setRulesJump(null)} onOpenAdvanced={(targetAnchor) => go('settings', 'advanced', targetAnchor)} />}
            {page === 'records' && <RecordsPage sessionId={sessionId} activeChild={state.data?.activeChild} />}
          </Suspense>
          {page === 'settings' && <SettingsPage section={section} go={go} sessionId={sessionId} state={state.data} device={device.data} switchingChild={switchingChild} logout={logout} localOnly={localOnly} onSwitchHost={onSwitchHost} focusAnchor={anchor} focusSeq={seq} onAnchorFocused={clearAnchor} />}
        </ErrorBoundary>
      </main>
    </SidebarInset>
    <BottomNav page={page} go={(p) => go(p)} pending={pending} />
    <TvRemoteSheet open={remoteOpen} onOpenChange={setRemoteOpen} deviceName={device.data?.name} />
  </SidebarProvider>;
}

root.render(<I18nProvider><QueryClientProvider client={client}><App /></QueryClientProvider></I18nProvider>);

if (import.meta.env.PROD && 'serviceWorker' in navigator) {
  window.addEventListener('load', () => { navigator.serviceWorker.register('./sw.js').catch(() => {}); });
}
