import { t } from '@/i18n';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { toast } from 'sonner';
import { api, isRemoteRelayMode } from '@/api';
import { dataUrlToBlob, exportFile } from '@/lib/file-export';
import { Button } from '@/components/ui/button';

type Props = {
  connected: boolean;
  active: boolean;
  foregroundApp?: string;
  onRefreshStatus?: () => void;
  onForceStop?: (pkg: string, name: string) => void;
};

/** ADB 实时画面预览 + 画面直点/滑动操控（突破实体遥控器无法点按非 TV 弹窗的局限）。 */
export default function TvRemoteScreenTab({ connected, active, foregroundApp = '', onRefreshStatus, onForceStop }: Props) {
  const remoteMode = isRemoteRelayMode();
  const [image, setImage] = useState('');
  const [dims, setDims] = useState<{ w: number; h: number } | null>(null);
  const [loading, setLoading] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(false);
  const [ripple, setRipple] = useState<{ x: number; y: number } | null>(null);
  const imgRef = useRef<HTMLImageElement>(null);
  const dragRef = useRef<{ x: number; y: number; at: number } | null>(null);
  const busyRef = useRef(false);

  const appsQuery = useQuery({
    queryKey: ['apps'],
    queryFn: () => api('/api/apps'),
    enabled: active && remoteMode && !!foregroundApp,
    staleTime: 5 * 60 * 1000,
  });
  const fgName = useMemo(() => {
    if (!foregroundApp) return '';
    const list: { package: string; name: string }[] = appsQuery.data?.items || [];
    return list.find(a => a.package === foregroundApp)?.name || foregroundApp;
  }, [foregroundApp, appsQuery.data?.items]);

  const capture = async (silent = false) => {
    if (busyRef.current || !connected) return;
    busyRef.current = true;
    if (!silent) setLoading(true);
    try {
      const res = await api('/api/tv-remote/screenshot', 'GET', undefined, 15000);
      if (res?.image) {
        setImage(res.image);
        if (res.width && res.height) setDims({ w: res.width, h: res.height });
      }
      if (remoteMode) onRefreshStatus?.();
    } catch (e: any) {
      if (!silent) toast.error(e?.message || t('remote.t068'));
    } finally {
      busyRef.current = false;
      setLoading(false);
    }
  };

  useEffect(() => {
    // 远程模式不自动拉大图，优先看当前前台应用并由家长按需手动截屏，避免中继突发带宽占满
    if (!remoteMode && active && connected && !image) void capture(false);
  }, [active, connected, remoteMode]);

  useEffect(() => {
    if (remoteMode || !active || !connected || !autoRefresh) return;
    const id = window.setInterval(() => {
      void capture(true);
    }, 2000);
    return () => window.clearInterval(id);
  }, [active, connected, autoRefresh, remoteMode]);

  const toRatio = (clientX: number, clientY: number) => {
    const el = imgRef.current;
    if (!el) return null;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return null;
    // object-contain 会在宽屏容器里给竖屏截图左右留白，需按实际绘制区域换算真实坐标
    const natW = el.naturalWidth || dims?.w || rect.width;
    const natH = el.naturalHeight || dims?.h || rect.height;
    const scale = Math.min(rect.width / natW, rect.height / natH);
    const contentW = natW * scale;
    const contentH = natH * scale;
    const offsetX = (rect.width - contentW) / 2;
    const offsetY = (rect.height - contentH) / 2;
    const x = Math.min(1, Math.max(0, (clientX - (rect.left + offsetX)) / Math.max(1, contentW)));
    const y = Math.min(1, Math.max(0, (clientY - (rect.top + offsetY)) / Math.max(1, contentH)));
    return {
      x,
      y,
      rippleX: ((offsetX + x * contentW) / rect.width) * 100,
      rippleY: ((offsetY + y * contentH) / rect.height) * 100,
    };
  };

  const beginPointer = (clientX: number, clientY: number) => {
    const pt = toRatio(clientX, clientY);
    if (pt) dragRef.current = { x: pt.x, y: pt.y, at: Date.now() };
  };

  const endPointer = async (clientX: number, clientY: number) => {
    const start = dragRef.current;
    dragRef.current = null;
    if (!start || !connected) return;
    const end = toRatio(clientX, clientY);
    if (!end) return;
    const dist = Math.hypot(end.x - start.x, end.y - start.y);
    try {
      if (dist < 0.03) {
        setRipple({ x: end.rippleX, y: end.rippleY });
        window.setTimeout(() => setRipple(null), 450);
        await api('/api/tv-remote/tap', 'POST', { x: end.x, y: end.y });
      } else {
        const dur = Math.min(800, Math.max(120, Date.now() - start.at));
        await api('/api/tv-remote/swipe', 'POST', {
          x1: start.x,
          y1: start.y,
          x2: end.x,
          y2: end.y,
          durationMs: dur,
        });
      }
      if (remoteMode) {
        window.setTimeout(() => onRefreshStatus?.(), 550);
      } else {
        window.setTimeout(() => void capture(true), 550);
      }
    } catch (e: any) {
      toast.error(e?.message || t('remote.t069'));
    }
  };

  const saveScreenshot = async () => {
    if (!image) return;
    try {
      const blob = dataUrlToBlob(image) ?? await fetch(image).then(r => r.blob());
      await exportFile({
        filename: `tv-screen-${Date.now()}.jpg`,
        mimeType: blob.type || 'image/jpeg',
        blob,
      });
    } catch (e: any) {
      toast.error(e?.message || t('remote.t069'));
    }
  };

  return (
    <div className="space-y-3">
      {remoteMode && (
        <div className="flex items-center justify-between gap-2 rounded-xl bg-secondary/60 px-3 py-2.5 text-xs">
          <div className="min-w-0">
            <div className="text-[11px] text-muted-foreground">{t('remote.t045')}</div>
            <div className="truncate font-medium text-foreground">
              {fgName || '—'}
            </div>
            {foregroundApp && fgName !== foregroundApp && (
              <div className="truncate text-[10px] text-muted-foreground">{foregroundApp}</div>
            )}
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            {foregroundApp && onForceStop && (
              <Button
                type="button"
                size="sm"
                variant="destructive"
                className="h-7 px-2.5 text-xs"
                disabled={!connected}
                onClick={() => onForceStop(foregroundApp, fgName)}
              >
                {t('remote.t047')}
              </Button>
            )}
          </div>
        </div>
      )}

      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <Button type="button" size="sm" variant="outline" className="h-8 text-xs" disabled={!connected || loading} onClick={() => void capture(false)}>
            {loading ? <LoaderCircle className="size-3.5 animate-spin" /> : null}{t('remote.t070')}</Button>
          {!remoteMode && (
            <Button
              type="button"
              size="sm"
              variant={autoRefresh ? 'default' : 'outline'}
              className="h-8 text-xs"
              disabled={!connected}
              onClick={() => setAutoRefresh(v => !v)}
            >
              {autoRefresh ? t('remote.t071') : t('remote.t072')}
            </Button>
          )}
        </div>
        {image && (
          <Button type="button" size="sm" variant="ghost" className="h-8 px-2 text-xs" onClick={saveScreenshot}>
            {t('children.t026')}</Button>
        )}
      </div>

      <div className="relative overflow-hidden rounded-xl border border-border bg-secondary/60">
        {image ? (
          <div className="relative select-none touch-none">
            <img
              ref={imgRef}
              src={image}
              alt={t('remote.t073')}
              draggable={false}
              onPointerDown={e => {
                if (e.button !== 0 && e.pointerType === 'mouse') return;
                e.currentTarget.setPointerCapture?.(e.pointerId);
                beginPointer(e.clientX, e.clientY);
              }}
              onPointerUp={e => void endPointer(e.clientX, e.clientY)}
              onPointerCancel={() => {
                dragRef.current = null;
              }}
              className="block max-h-[52vh] w-full cursor-crosshair object-contain"
            />
            {ripple && (
              <span
                className="pointer-events-none absolute size-7 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-primary bg-primary/25"
                style={{ left: `${ripple.x}%`, top: `${ripple.y}%` }}
              />
            )}
          </div>
        ) : (
          <div className="flex h-52 flex-col items-center justify-center gap-2 text-xs text-muted-foreground">
            {loading ? (
              <>
                <LoaderCircle className="size-5 animate-spin" />
                <span>{t('remote.t074')}</span>
              </>
            ) : (
              <span>{connected ? t('remote.t075') : t('remote.t076')}</span>
            )}
          </div>
        )}
      </div>

      {dims && (
        <p className="text-center text-[11px] text-muted-foreground tabular-nums">{t('remote.t077')}{dims.w} × {dims.h}）
        </p>
      )}
    </div>
  );
}
