import { BookOpen, Check, Clock, Flame, GraduationCap, Repeat2 } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';

type Props = {
  supervisionEnabled: boolean;
  quickStudy: boolean;
  study: any;
  questionCount?: number;
  pending: boolean;
  onPatchConfig: (patch: Record<string, any>) => void;
};

export default function OperationModeCard({
  supervisionEnabled,
  quickStudy,
  study,
  questionCount,
  pending,
  onPatchConfig,
}: Props) {
  // 已完成题库导入且开启先背再测/自动复习后隐藏上手提示，减少常驻占屏
  const needsSetup = !supervisionEnabled && (!questionCount || !quickStudy);

  return (
    <Card className="gap-3 rounded-xl py-4 shadow-none">
      <CardHeader className="pb-0">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <CardTitle className="flex items-center gap-2 text-sm">
            <GraduationCap className="size-4 text-muted-foreground" />
            运行模式
          </CardTitle>
          {Number(study.streakDays) > 0 && (
            <Badge variant="secondary" className="gap-1 font-normal">
              <Flame className="size-3.5 text-amber-500" />
              连续学习 {study.streakDays} 天
            </Badge>
          )}
        </div>
        <CardDescription className="text-xs">
          随时一键切换：纯学习刷题，或先答题再看电视。
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-3">
        <div className="grid gap-2.5 sm:grid-cols-2">
          <button
            type="button"
            disabled={pending}
            onClick={() => {
              if (supervisionEnabled) onPatchConfig({ supervisionEnabled: false });
            }}
            className={`flex flex-col items-start gap-1 rounded-lg border p-3.5 text-left transition-colors ${
              !supervisionEnabled
                ? 'border-primary bg-primary/5 ring-1 ring-primary/25'
                : 'border-border bg-transparent hover:bg-accent/40'
            }`}
          >
            <div className="flex w-full items-center justify-between gap-2">
              <span className="flex items-center gap-1.5 text-sm font-medium">
                <BookOpen className="size-4 text-muted-foreground" />
                只学习，不锁屏
              </span>
              {!supervisionEnabled && (
                <Badge variant="default" className="h-5 px-1.5 text-[11px]">
                  <Check className="me-0.5 size-3" />
                  当前
                </Badge>
              )}
            </div>
            <span className="text-xs leading-5 text-muted-foreground">
              不限制看电视，孩子随时打开刷题、背诵和复习错题
            </span>
          </button>
          <button
            type="button"
            disabled={pending}
            onClick={() => {
              if (!supervisionEnabled) onPatchConfig({ supervisionEnabled: true });
            }}
            className={`flex flex-col items-start gap-1 rounded-lg border p-3.5 text-left transition-colors ${
              supervisionEnabled
                ? 'border-primary bg-primary/5 ring-1 ring-primary/25'
                : 'border-border bg-transparent hover:bg-accent/40'
            }`}
          >
            <div className="flex w-full items-center justify-between gap-2">
              <span className="flex items-center gap-1.5 text-sm font-medium">
                <Clock className="size-4 text-muted-foreground" />
                先答题，再看电视
              </span>
              {supervisionEnabled && (
                <Badge variant="default" className="h-5 px-1.5 text-[11px]">
                  <Check className="me-0.5 size-3" />
                  当前
                </Badge>
              )}
            </div>
            <span className="text-xs leading-5 text-muted-foreground">
              答对题赚取观看时间，到点自动弹题并限制每日时长
            </span>
          </button>
        </div>

        {needsSetup && (
          <div className="flex flex-wrap items-center gap-2 border-t border-border/60 pt-3">
            <span className="text-xs font-medium text-muted-foreground">推荐完成：</span>
            {!questionCount && (
              <button
                type="button"
                onClick={() => {
                  location.hash = '/bank';
                }}
                className="inline-flex items-center gap-1.5 rounded-lg bg-muted/60 px-2.5 py-1.5 text-xs font-medium transition-colors hover:bg-accent"
              >
                <BookOpen className="size-3.5 text-primary" />
                导入题库或 AI 出题
              </button>
            )}
            {!quickStudy && (
              <button
                type="button"
                disabled={pending}
                onClick={() =>
                  onPatchConfig({
                    memorizeFirst: true,
                    spacedRepetitionEnabled: true,
                  })
                }
                className="inline-flex items-center gap-1.5 rounded-lg bg-muted/60 px-2.5 py-1.5 text-xs font-medium transition-colors hover:bg-accent"
              >
                <Repeat2 className="size-3.5 text-primary" />
                开启先背再测与自动复习
              </button>
            )}
          </div>
        )}
      </CardContent>
    </Card>
  );
}
