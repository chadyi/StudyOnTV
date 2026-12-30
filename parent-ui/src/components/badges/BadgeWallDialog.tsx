import { useEffect, useRef, useState } from 'react';
import { ArrowLeft, Copy, Download, Share2 } from 'lucide-react';
import { toast } from 'sonner';
import { t } from '@/i18n';
import { copyText } from '@/lib/clipboard';
import { pickHeroBadge, type BadgeId, type BadgeProgress } from '@/lib/study-badges';
import { drawStudyPoster, exportStudyPosterPng } from '@/lib/study-poster';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from '@/components/ui/dialog';
import MedalSvg from './MedalSvg';
import { badgeDesc, badgeTitle } from './badge-copy';

export default function BadgeWallDialog({
  open,
  onOpenChange,
  initialMode = 'wall',
  initialBadgeId,
  badges,
  childName,
  streakDays,
  recentAnswered,
  accuracyPercent,
  localOnly,
  onRequestJoin,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  initialMode?: 'wall' | 'poster';
  initialBadgeId?: BadgeId;
  badges: BadgeProgress[];
  childName: string;
  streakDays: number;
  recentAnswered: number;
  accuracyPercent: number | null;
  localOnly?: boolean;
  onRequestJoin: () => void;
}) {
  const [mode, setMode] = useState<'wall' | 'poster'>(initialMode);
  const [selectedId, setSelectedId] = useState<BadgeId>(initialBadgeId || pickHeroBadge(badges).id);
  const [saving, setSaving] = useState(false);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);

  useEffect(() => {
    if (!open) return;
    setMode(initialMode);
    setSelectedId(initialBadgeId || pickHeroBadge(badges).id);
  }, [open, initialMode, initialBadgeId]);

  const selected = badges.find(b => b.id === selectedId) || pickHeroBadge(badges);
  const unlockedList = badges.filter(b => b.unlocked);
  const unlockedCount = unlockedList.length;
  const accuracyText = accuracyPercent !== null ? `${accuracyPercent}%` : '—';

  useEffect(() => {
    if (!open || mode !== 'poster' || !canvasRef.current) return;
    const hero = selected.unlocked ? selected : pickHeroBadge(badges);
    const now = new Date();
    const today = `${now.getFullYear()}.${String(now.getMonth() + 1).padStart(2, '0')}.${String(now.getDate()).padStart(2, '0')}`;
    drawStudyPoster(canvasRef.current, {
      brandName: t('brand.name'),
      childName: childName || t('children.t023'),
      dateText: today,
      heroBadge: hero,
      heroTitle: badgeTitle(hero.id),
      heroSubtitle: badgeDesc(hero.id),
      stats: [
        { label: t('badges.posterStatStreak'), value: `${streakDays}${t('records.t071')}` },
        { label: t('badges.posterStatAnswered'), value: `${recentAnswered}${t('common.t009')}` },
        { label: t('badges.posterStatAccuracy'), value: accuracyText },
      ],
      unlockedBadges: (unlockedList.length ? unlockedList : [hero]).map(b => ({
        badge: b,
        title: badgeTitle(b.id),
      })),
      footerSlogan: t('badges.posterSlogan'),
      footerSite: 'chadyi.github.io/StudyOnTV',
      unlockedSummary: t('badges.unlockedCount', { p1: unlockedCount, p2: badges.length }),
    });
  }, [open, mode, selected, badges, childName, streakDays, recentAnswered, accuracyText, unlockedCount]);

  const handleSavePoster = async () => {
    if (!canvasRef.current || saving) return;
    setSaving(true);
    try {
      const res = await exportStudyPosterPng(canvasRef.current, childName || 'child');
      if (res === 'shared') toast.success(t('badges.posterShared'));
      else if (res !== 'canceled') toast.success(t('badges.posterSaved'));
    } catch {
      toast.error(t('device.t034'));
    } finally {
      setSaving(false);
    }
  };

  const handleCopyShareText = async () => {
    const text = t('badges.posterShareText', {
      p1: childName || t('children.t023'),
      p2: unlockedCount,
      p3: streakDays,
      p4: recentAnswered,
      p5: accuracyPercent ?? 0,
    });
    const res = await copyText(text);
    if (res === 'ok') toast.success(t('bank.t030'));
    else toast.error(t('common.t013'));
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-md">
        <DialogHeader>
          <DialogTitle>
            {mode === 'poster' ? t('badges.posterTitle') : t('badges.wallTitle')}
          </DialogTitle>
          <DialogDescription>
            {mode === 'poster'
              ? t('badges.unlockedCount', { p1: unlockedCount, p2: badges.length })
              : t('badges.wallDesc')}
          </DialogDescription>
        </DialogHeader>

        {mode === 'wall' ? (
          <div className="space-y-4">
            <div className="grid grid-cols-3 gap-2.5">
              {badges.map(badge => {
                const isSelected = badge.id === selected.id;
                return (
                  <button
                    key={badge.id}
                    type="button"
                    onClick={() => {
                      if (badge.id === 'community' && !badge.unlocked && !localOnly) {
                        onOpenChange(false);
                        onRequestJoin();
                        return;
                      }
                      setSelectedId(badge.id);
                    }}
                    className={`flex flex-col items-center gap-1.5 rounded-xl px-2 py-3 text-center transition-colors ${
                      isSelected ? 'bg-accent ring-1 ring-primary/40' : 'bg-muted/40 hover:bg-accent/70'
                    }`}
                  >
                    <MedalSvg
                      id={badge.id}
                      tone={badge.tone}
                      shape={badge.shape}
                      unlocked={badge.unlocked}
                      size={56}
                    />
                    <span className="w-full truncate text-xs font-medium text-foreground">
                      {badgeTitle(badge.id)}
                    </span>
                    <span className="text-2xs tabular-nums text-muted-foreground">
                      {badge.unlocked
                        ? t('badges.statusUnlocked')
                        : badge.id === 'community'
                          ? t('badges.statusLocked')
                          : `${badge.current}/${badge.target}`}
                    </span>
                  </button>
                );
              })}
            </div>

            <div className="flex items-center gap-3.5 rounded-xl bg-muted/50 px-3.5 py-3">
              <MedalSvg
                id={selected.id}
                tone={selected.tone}
                shape={selected.shape}
                unlocked={selected.unlocked}
                size={48}
              />
              <div className="min-w-0 flex-1 space-y-0.5">
                <div className="flex items-center gap-2">
                  <span className="truncate text-sm font-semibold">{badgeTitle(selected.id)}</span>
                  <Badge variant={selected.unlocked ? 'default' : 'secondary'} className="h-5 px-1.5 text-2xs">
                    {selected.unlocked ? t('badges.statusUnlocked') : t('badges.statusLocked')}
                  </Badge>
                </div>
                <p className="text-xs text-muted-foreground">{badgeDesc(selected.id)}</p>
              </div>
              {selected.id === 'community' && !selected.unlocked && !localOnly && (
                <Button
                  type="button"
                  size="sm"
                  onClick={() => {
                    onOpenChange(false);
                    onRequestJoin();
                  }}
                >
                  {t('badges.joinAction')}
                </Button>
              )}
            </div>

            <DialogFooter>
              <Button type="button" variant="ghost" onClick={() => onOpenChange(false)}>
                {t('bank.t094')}
              </Button>
              <Button type="button" onClick={() => setMode('poster')}>
                <Share2 />
                {t('badges.posterAction')}
              </Button>
            </DialogFooter>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="flex justify-center">
              <canvas
                ref={canvasRef}
                className="w-full max-w-[300px] rounded-xl border border-border shadow-sm"
                style={{ aspectRatio: '3 / 4' }}
              />
            </div>
            <DialogFooter className="flex-col-reverse gap-2 sm:flex-row sm:items-center sm:justify-between">
              <Button type="button" variant="ghost" onClick={() => setMode('wall')}>
                <ArrowLeft />
                {t('badges.posterBack')}
              </Button>
              <div className="grid grid-cols-2 gap-2 sm:flex sm:items-center">
                <Button type="button" variant="outline" onClick={handleCopyShareText}>
                  <Copy />
                  {t('badges.posterCopyText')}
                </Button>
                <Button type="button" disabled={saving} onClick={handleSavePoster}>
                  <Download />
                  {t('badges.posterSave')}
                </Button>
              </div>
            </DialogFooter>
          </div>
        )}
      </DialogContent>
    </Dialog>
  );
}
