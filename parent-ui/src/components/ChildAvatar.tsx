import { cn } from '@/lib/utils';

const COLORS = ['bg-avatar-blue', 'bg-avatar-amber', 'bg-avatar-green', 'bg-avatar-rose', 'bg-avatar-violet', 'bg-avatar-teal'];

/** 「孩子1、孩子2」这类默认名首字相同，用末尾数字区分；其余取首字。 */
function initialOf(name: string) {
  const chars = Array.from(name.trim());
  const last = chars[chars.length - 1] ?? '';
  return /\d/.test(last) ? last : (chars[0] ?? '').toUpperCase();
}

/** 孩子头像：颜色按档案顺序固定，换了孩子左上角立刻变色，不用读名字也知道现在说的是谁。 */
export default function ChildAvatar({ name, index, className }: { name: string; index: number; className?: string }) {
  return (
    <span
      aria-hidden="true"
      className={cn(
        'inline-flex size-8 shrink-0 items-center justify-center rounded-full text-sm font-semibold text-avatar-foreground',
        COLORS[Math.max(0, index) % COLORS.length],
        className,
      )}
    >
      {initialOf(name)}
    </span>
  );
}
