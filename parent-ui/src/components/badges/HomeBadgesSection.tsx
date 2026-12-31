import { lazy, Suspense, useEffect, useState } from 'react';
import {
  BADGES_CHANGED_EVENT,
  evaluateStudyBadges,
  hasCommunityBadge,
  isCommunityPromptSnoozed,
  shouldAutoPromptCommunityJoin,
  type BadgeId,
} from '@/lib/study-badges';
import StudyBadgesCard from './StudyBadgesCard';
import CommunityJoinDialog from './CommunityJoinDialog';
import BadgeWallDialog from './BadgeWallDialog';

const YearSummaryDialog = lazy(() => import('@/components/records/YearSummaryDialog'));

/** 首页学习徽章区块：挂载紧凑奖牌卡、勋章墙/战绩海报/年度总结，并托管首次无徽章自动弹窗逻辑。 */
export default function HomeBadgesSection({
  sessionId,
  activeChild,
  study,
  historyDays,
  todayAccuracy,
  activeChildName,
  deviceReady,
  localOnly,
  className = '',
}: {
  sessionId: number;
  activeChild?: string;
  study: any;
  historyDays: any[];
  todayAccuracy: number | null;
  activeChildName: string;
  deviceReady: boolean;
  localOnly?: boolean;
  className?: string;
}) {
  const [joinBadgeOpen, setJoinBadgeOpen] = useState(false);
  const [yearSummaryOpen, setYearSummaryOpen] = useState(false);
  const [badgeWall, setBadgeWall] = useState<{ open: boolean; mode: 'wall' | 'poster'; badgeId?: BadgeId }>({
    open: false,
    mode: 'wall',
  });
  const [communityClaimed, setCommunityClaimed] = useState(() => hasCommunityBadge());

  useEffect(() => {
    const sync = () => setCommunityClaimed(hasCommunityBadge());
    window.addEventListener(BADGES_CHANGED_EVENT, sync);
    window.addEventListener('storage', sync);
    return () => {
      window.removeEventListener(BADGES_CHANGED_EVENT, sync);
      window.removeEventListener('storage', sync);
    };
  }, []);

  useEffect(() => {
    // 必须等 /api/device 明确返回后再判断是否弹出，避免 EU 仅本地隐私版在慢网竞态下误触发外联二维码
    if (!deviceReady) return;
    const shouldPop = shouldAutoPromptCommunityJoin({
      hasBadge: communityClaimed,
      localOnly: !!localOnly,
      snoozedInSession: isCommunityPromptSnoozed(),
    });
    if (!shouldPop) return;
    const timer = window.setTimeout(() => {
      // 避免与中继引导等顶层弹窗重叠
      if (document.querySelector('[role="dialog"]')) return;
      setJoinBadgeOpen(true);
    }, 450);
    return () => window.clearTimeout(timer);
  }, [deviceReady, communityClaimed, localOnly]);

  const weekAnswered = historyDays.reduce((sum, day) => sum + Math.max(0, Number(day?.answered) || 0), 0);
  const weekAccuracy =
    weekAnswered > 0
      ? Math.round(
          historyDays.reduce(
            (sum, day) =>
              sum + Math.max(0, Number(day?.answered) || 0) * Math.max(0, Math.min(100, Number(day?.accuracy) || 0)),
            0,
          ) / weekAnswered,
        )
      : todayAccuracy;

  const recentAnswered = Math.max(weekAnswered, Number(study?.todayAnswered) || 0);
  const badges = evaluateStudyBadges({
    hasCommunityBadge: communityClaimed,
    streakDays: study?.streakDays,
    todayAnswered: study?.todayAnswered,
    weekAnswered,
    totalAnswered: Math.max(recentAnswered, Number(study?.masteredCount) || 0),
    masteredCount: study?.masteredCount,
    wrongCount: study?.wrongCount,
    accuracyPercent: weekAccuracy,
    accuracySample: recentAnswered,
  });

  return (
    <>
      <StudyBadgesCard
        className={className}
        badges={badges}
        hasCommunity={communityClaimed}
        localOnly={localOnly}
        onOpenWall={badgeId => setBadgeWall({ open: true, mode: 'wall', badgeId })}
        onOpenPoster={() => setBadgeWall({ open: true, mode: 'poster' })}
        onOpenYearSummary={() => setYearSummaryOpen(true)}
        onOpenJoin={() => setJoinBadgeOpen(true)}
      />
      <CommunityJoinDialog
        open={joinBadgeOpen}
        onOpenChange={setJoinBadgeOpen}
        localOnly={localOnly}
        onClaimed={() => setCommunityClaimed(true)}
      />
      <BadgeWallDialog
        open={badgeWall.open}
        onOpenChange={open => setBadgeWall(prev => ({ ...prev, open }))}
        initialMode={badgeWall.mode}
        initialBadgeId={badgeWall.badgeId}
        badges={badges}
        childName={activeChildName}
        streakDays={Number(study?.streakDays) || 0}
        recentAnswered={recentAnswered}
        accuracyPercent={weekAccuracy}
        localOnly={localOnly}
        onRequestJoin={() => setJoinBadgeOpen(true)}
      />
      {yearSummaryOpen && (
        <Suspense fallback={null}>
          <YearSummaryDialog
            open={yearSummaryOpen}
            onOpenChange={setYearSummaryOpen}
            sessionId={sessionId}
            activeChild={activeChild}
            childName={activeChildName}
          />
        </Suspense>
      )}
    </>
  );
}
