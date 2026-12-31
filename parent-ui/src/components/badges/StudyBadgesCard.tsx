import { CalendarRange, ChevronRight, Share2 } from 'lucide-react';
import { t } from '@/i18n';
import type { BadgeId, BadgeProgress } from '@/lib/study-badges';
import { Button } from '@/components/ui/button';
import MedalSvg from './MedalSvg';
import { badgeTitle } from './badge-copy';

/** 首页运动奖牌风学习徽章展示卡：一眼看清已点亮奖牌，点击展开勋章墙、战绩海报或年度总结。 */
export default function StudyBadgesCard({
  badges,
  hasCommunity,
  localOnly,
  onOpenWall,
  onOpenPoster,
  onOpenYearSummary,
  onOpenJoin,
  className = '',
}: {
  badges: BadgeProgress[];
  hasCommunity: boolean;
  localOnly?: boolean;
  onOpenWall: (badgeId?: BadgeId) => void;
  onOpenPoster: () => void;
  onOpenYearSummary?: () => void;
  onOpenJoin: () => void;
  className?: string;
}) {
  const unlockedCount = badges.filter(b => b.unlocked).length;

  return (
    <section className={`surface min-w-0 space-y-3.5 p-5 ${className}`}>
      <button
        type="button"
        onClick={() => onOpenWall()}
        className="tap-target flex w-full items-center justify-between gap-2 rounded-lg text-start outline-none focus-visible:ring-2 focus-visible:ring-ring"
      >
        <div className="min-w-0 flex-1">
          <div className="text-base font-semibold leading-snug">{t('badges.cardTitle')}</div>
          <div className="mt-0.5 text-xs tabular-nums text-muted-foreground">
            {t('badges.unlockedCount', { p1: unlockedCount, p2: badges.length })}
          </div>
        </div>
        <ChevronRight aria-hidden="true" className="size-5 shrink-0 text-muted-foreground/60" />
      </button>

      <div className="grid grid-cols-3 gap-2">
        {badges.map(badge => (
          <button
            key={badge.id}
            type="button"
            onClick={() => {
              if (badge.id === 'community' && !badge.unlocked && !localOnly) {
                onOpenJoin();
                return;
              }
              onOpenWall(badge.id);
            }}
            className="flex flex-col items-center gap-1 rounded-xl px-1.5 py-2 text-center transition-colors hover:bg-accent/70 active:bg-accent"
          >
            <MedalSvg
              id={badge.id}
              tone={badge.tone}
              shape={badge.shape}
              unlocked={badge.unlocked}
              size={48}
            />
            <span
              className={`w-full truncate text-2xs font-medium ${
                badge.unlocked ? 'text-foreground' : 'text-muted-foreground'
              }`}
            >
              {badgeTitle(badge.id)}
            </span>
          </button>
        ))}
      </div>

      <div className="flex flex-wrap items-center gap-2 pt-0.5">
        {!hasCommunity && !localOnly && (
          <Button type="button" size="sm" variant="tonal" className="flex-1" onClick={onOpenJoin}>
            {t('badges.joinAction')}
          </Button>
        )}
        <Button type="button" size="sm" variant="tonal" className="flex-1" onClick={onOpenPoster}>
          <Share2 />
          {t('badges.posterAction')}
        </Button>
        {onOpenYearSummary && (
          <Button type="button" size="sm" variant="tonal" className="flex-1" onClick={onOpenYearSummary}>
            <CalendarRange />
            {t('yearSummary.entryBtn')}
          </Button>
        )}
      </div>
    </section>
  );
}
