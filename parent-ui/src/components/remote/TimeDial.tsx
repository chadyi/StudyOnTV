import type { ReactNode } from 'react';

const RADIUS = 52;
const LENGTH = 2 * Math.PI * RADIUS;

/** 今日时长表盘：灰色是已用，蓝色是还能用，余下的浅色环是还没赚到的额度。 */
export default function TimeDial({
  used,
  left,
  limit,
  full = false,
  label,
  children,
}: {
  used: number;
  left: number;
  limit: number | null;
  /** 不限时一类没有额度可言的状态，整圈点亮 */
  full?: boolean;
  label: string;
  children: ReactNode;
}) {
  const total = Math.max(limit ?? 0, used + left, 1);
  const usedPart = full ? 0 : Math.min(1, Math.max(0, used) / total);
  const leftPart = full ? 1 : Math.min(1 - usedPart, Math.max(0, left) / total);
  const arc = (part: number, offset: number, className: string) =>
    part > 0 && (
      <circle
        cx="60"
        cy="60"
        r={RADIUS}
        className={className}
        strokeDasharray={`${Math.max(0, part * LENGTH - (part < 1 ? 2 : 0))} ${LENGTH}`}
        strokeDashoffset={-offset * LENGTH}
      />
    );
  return (
    <div role="img" aria-label={label} className="relative size-34 shrink-0 sm:size-44">
      <svg viewBox="0 0 120 120" className="size-full -rotate-90" fill="none" strokeWidth="9" aria-hidden="true">
        <circle cx="60" cy="60" r={RADIUS} className="stroke-secondary" />
        {arc(usedPart, 0, 'stroke-muted-foreground/35')}
        {arc(leftPart, usedPart, 'stroke-chart-1')}
      </svg>
      <div className="absolute inset-0 flex flex-col items-center justify-center text-center" aria-hidden="true">{children}</div>
    </div>
  );
}
