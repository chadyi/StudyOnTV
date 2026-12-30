import { useId } from 'react';
import type { BadgeId, MedalShape, MedalTone } from '@/lib/study-badges';

const ROSETTE_OUTER =
  'M50.0 9.2 Q62.4 3.8 70.4 14.7 Q83.8 16.2 85.3 29.6 Q96.2 37.6 90.8 50.0 Q96.2 62.4 85.3 70.4 Q83.8 83.8 70.4 85.3 Q62.4 96.2 50.0 90.8 Q37.6 96.2 29.6 85.3 Q16.2 83.8 14.7 70.4 Q3.8 62.4 9.2 50.0 Q3.8 37.6 14.7 29.6 Q16.2 16.2 29.6 14.7 Q37.6 3.8 50.0 9.2 Z';

const SHAPE_OUTER: Record<Exclude<MedalShape, 'circle' | 'rosette'>, string> = {
  shield: 'M50 5 L89 18 L85 56 C83 74 69 87 50 95 C31 87 17 74 15 56 L11 18 Z',
  octagon: 'M31 7 L69 7 L93 31 L93 69 L69 93 L31 93 L7 69 L7 31 Z',
  hexagon: 'M50 5 L90 27.5 L90 72.5 L50 95 L10 72.5 L10 27.5 Z',
};

const SHAPE_INNER: Record<Exclude<MedalShape, 'circle' | 'rosette'>, string> = {
  shield: 'M50 12 L82 23 L78.5 55 C76.8 70 65 81 50 88 C35 81 23.2 70 21.5 55 L18 23 Z',
  octagon: 'M34 13 L66 13 L87 34 L87 66 L66 87 L34 87 L13 66 L13 34 Z',
  hexagon: 'M50 12 L83.5 31 L83.5 69 L50 88 L16.5 69 L16.5 31 Z',
};

function emblemFor(id: BadgeId, strokeUrl: string, fillUrl: string, wellFill: string) {
  switch (id) {
    case 'community':
      return (
        <g fill="none" strokeLinecap="round">
          {/* 双环相扣几何徽章：上交点左环压右环、下交点右环压左环，体现「同行陪伴」 */}
          <circle cx="57.5" cy="50" r="12.5" stroke={strokeUrl} strokeWidth="5.2" />
          <circle cx="42.5" cy="50" r="12.5" stroke={strokeUrl} strokeWidth="5.2" />
          <path d="M44.7 37.7 A12.5 12.5 0 0 1 53.8 44.7" stroke={wellFill} strokeWidth="8.6" />
          <path d="M44.7 37.7 A12.5 12.5 0 0 1 53.8 44.7" stroke={strokeUrl} strokeWidth="5.2" />
          <path d="M55.3 62.3 A12.5 12.5 0 0 1 46.2 55.3" stroke={wellFill} strokeWidth="8.6" />
          <path d="M55.3 62.3 A12.5 12.5 0 0 1 46.2 55.3" stroke={strokeUrl} strokeWidth="5.2" />
        </g>
      );
    case 'starter':
      return (
        <path
          d="M50 24 L56.5 40.5 L74 42 L60.5 53.5 L64.8 71 L50 61.5 L35.2 71 L39.5 53.5 L26 42 L43.5 40.5 Z"
          fill={fillUrl}
          stroke={strokeUrl}
          strokeWidth="1.8"
          strokeLinejoin="round"
        />
      );
    case 'streak7':
      return (
        <path
          d="M55 21 L33 52 L48 52 L44 79 L68 46 L52 46 Z"
          fill={fillUrl}
          stroke={strokeUrl}
          strokeWidth="1.8"
          strokeLinejoin="round"
        />
      );
    case 'accuracy90':
      return (
        <g fill="none" stroke={strokeUrl}>
          <circle cx="50" cy="50" r="21" strokeWidth="3.6" />
          <circle cx="50" cy="50" r="12" strokeWidth="3.2" opacity="0.88" />
          <circle cx="50" cy="50" r="4.5" fill={fillUrl} stroke="none" />
          <path d="M50 22 L50 30 M50 70 L50 78 M22 50 L30 50 M70 50 L78 50" strokeWidth="2.8" strokeLinecap="round" />
        </g>
      );
    case 'century':
      return (
        <g>
          <path
            d="M27 62 L31 37 L42 48 L50 31 L58 48 L69 37 L73 62 Z"
            fill={fillUrl}
            stroke={strokeUrl}
            strokeWidth="2"
            strokeLinejoin="round"
          />
          <rect x="29" y="66" width="42" height="5.5" rx="2.75" fill={fillUrl} />
        </g>
      );
    case 'wrongClear':
      return (
        <path
          d="M32 51 L44 63 L69 36"
          fill="none"
          stroke={strokeUrl}
          strokeWidth="6.5"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      );
  }
}

/** Apple Fitness / Keep / Strava 风格金属几何运动奖牌 SVG；全部色彩来自 theme.css Token。 */
export default function MedalSvg({
  id,
  tone,
  shape,
  unlocked,
  size = 56,
  className = '',
}: {
  id: BadgeId;
  tone: MedalTone;
  shape: MedalShape;
  unlocked: boolean;
  size?: number;
  className?: string;
}) {
  const uid = useId().replace(/:/g, '');
  const rimId = `m-rim-${uid}`;
  const bevelId = `m-bev-${uid}`;
  const sheenId = `m-shn-${uid}`;

  const hi = unlocked ? `var(--medal-${tone}-hi)` : 'var(--medal-locked-hi)';
  const mid = unlocked ? `var(--medal-${tone})` : 'var(--medal-locked)';
  const lo = unlocked ? `var(--medal-${tone}-lo)` : 'var(--medal-locked-lo)';
  const wellFill = unlocked ? 'var(--medal-well)' : 'var(--muted)';
  const rimRef = `url(#${rimId})`;
  const bevelRef = `url(#${bevelId})`;
  const sheenRef = `url(#${sheenId})`;

  return (
    <svg
      viewBox="0 0 100 100"
      width={size}
      height={size}
      aria-hidden="true"
      className={`shrink-0 ${unlocked ? '' : 'opacity-65'} ${className}`}
    >
      <defs>
        <linearGradient id={rimId} x1="0%" y1="0%" x2="100%" y2="100%">
          <stop offset="0%" stopColor={hi} />
          <stop offset="50%" stopColor={mid} />
          <stop offset="100%" stopColor={lo} />
        </linearGradient>
        <linearGradient id={bevelId} x1="0%" y1="100%" x2="100%" y2="0%">
          <stop offset="0%" stopColor={lo} />
          <stop offset="55%" stopColor={mid} />
          <stop offset="100%" stopColor={hi} />
        </linearGradient>
        <linearGradient id={sheenId} x1="0%" y1="0%" x2="100%" y2="100%">
          <stop offset="0%" stopColor="var(--study-white)" stopOpacity="0.34" />
          <stop offset="48%" stopColor="var(--study-white)" stopOpacity="0.04" />
          <stop offset="100%" stopColor="var(--study-black)" stopOpacity="0.16" />
        </linearGradient>
      </defs>

      {shape === 'circle' ? (
        <>
          <circle cx="50" cy="50" r="44" fill={rimRef} stroke={bevelRef} strokeWidth="2.2" />
          <circle cx="50" cy="50" r="37" fill={wellFill} stroke={rimRef} strokeWidth="1.4" />
        </>
      ) : shape === 'rosette' ? (
        <>
          <path d={ROSETTE_OUTER} fill={rimRef} stroke={bevelRef} strokeWidth="2" strokeLinejoin="round" />
          <circle cx="50" cy="50" r="35.5" fill={wellFill} stroke={rimRef} strokeWidth="1.4" />
        </>
      ) : (
        <>
          <path d={SHAPE_OUTER[shape]} fill={rimRef} stroke={bevelRef} strokeWidth="2.2" strokeLinejoin="round" />
          <path d={SHAPE_INNER[shape]} fill={wellFill} stroke={rimRef} strokeWidth="1.3" strokeLinejoin="round" />
        </>
      )}

      {/* Apple Fitness 风格同心运动环刻度 */}
      <circle
        cx="50"
        cy="50"
        r={shape === 'rosette' ? '29.5' : '30.5'}
        fill="none"
        stroke={rimRef}
        strokeWidth="1.1"
        strokeDasharray={unlocked ? '3 2.5' : '2.5 4'}
        opacity={unlocked ? 0.55 : 0.45}
      />

      <g opacity={unlocked ? 1 : 0.55}>{emblemFor(id, rimRef, rimRef, wellFill)}</g>

      {unlocked &&
        (shape === 'circle' ? (
          <circle cx="50" cy="50" r="44" fill={sheenRef} />
        ) : shape === 'rosette' ? (
          <path d={ROSETTE_OUTER} fill={sheenRef} strokeLinejoin="round" />
        ) : (
          <path d={SHAPE_OUTER[shape]} fill={sheenRef} strokeLinejoin="round" />
        ))}
    </svg>
  );
}
