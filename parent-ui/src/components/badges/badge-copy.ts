import { t } from '@/i18n';
import type { BadgeId } from '@/lib/study-badges';

export function badgeTitle(id: BadgeId): string {
  switch (id) {
    case 'community': return t('badges.itemCommunityTitle');
    case 'starter': return t('badges.itemStarterTitle');
    case 'streak7': return t('badges.itemStreak7Title');
    case 'accuracy90': return t('badges.itemAccuracy90Title');
    case 'century': return t('badges.itemCenturyTitle');
    case 'wrongClear': return t('badges.itemWrongClearTitle');
  }
}

export function badgeDesc(id: BadgeId): string {
  switch (id) {
    case 'community': return t('badges.itemCommunityDesc');
    case 'starter': return t('badges.itemStarterDesc');
    case 'streak7': return t('badges.itemStreak7Desc');
    case 'accuracy90': return t('badges.itemAccuracy90Desc');
    case 'century': return t('badges.itemCenturyDesc');
    case 'wrongClear': return t('badges.itemWrongClearDesc');
  }
}
