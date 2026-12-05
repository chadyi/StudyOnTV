import { Sparkles } from 'lucide-react';
import { Accordion, AccordionContent, AccordionItem, AccordionTrigger } from '@/components/ui/accordion';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { FieldDescription } from '@/components/ui/field';
import type { AiGeneratePreset } from '@/components/bank/AiGenerateDialog';
import { answerOf, MathText } from '@/components/bank/shared';
import { accuracyTone, clampPercent, toNumber } from './record-metrics';

type Props = {
  maturity: { unseen: number; learning: number; young: number; mature: number; total: number };
  bySubject: any[];
  hardQuestions: any[];
  onSelectAiPreset: (preset: AiGeneratePreset) => void;
};

export default function LearningDiagnosisSection({
  maturity,
  bySubject,
  hardQuestions,
  onSelectAiPreset,
}: Props) {
  const { unseen: matUnseen, learning: matLearning, young: matYoung, mature: matMature, total: matTotal } = maturity;

  return (
    <div className="space-y-5">
      <section className="space-y-2">
        <div className="flex items-center justify-between px-1">
          <h3 className="text-xs font-medium text-muted-foreground">掌握进度</h3>
          <span className="text-xs text-muted-foreground tabular-nums">共 {matTotal} 题</span>
        </div>
        <div className="rounded-2xl bg-card p-5 dark:border dark:border-border">
          {matTotal === 0 ? (
            <FieldDescription className="py-4 text-center">暂无题目</FieldDescription>
          ) : (
            <div className="space-y-4">
              <div
                className="flex h-2.5 w-full overflow-hidden rounded-full bg-secondary"
                role="img"
                aria-label="记忆成熟度分布"
              >
                {[
                  { key: 'mature', count: matMature, cls: 'bg-emerald-500', label: '已熟记' },
                  { key: 'young', count: matYoung, cls: 'bg-primary', label: '巩固中' },
                  { key: 'learning', count: matLearning, cls: 'bg-amber-500', label: '初学' },
                  { key: 'unseen', count: matUnseen, cls: 'bg-muted-foreground/30', label: '未接触' },
                ].map(seg =>
                  seg.count > 0 ? (
                    <span
                      key={seg.key}
                      title={`${seg.label}：${seg.count} 题（${Math.round((seg.count * 100) / matTotal)}%）`}
                      className={`h-full transition-[width] duration-500 ${seg.cls}`}
                      style={{ width: `${(seg.count / matTotal) * 100}%` }}
                    />
                  ) : null,
                )}
              </div>
              <div className="grid grid-cols-4 gap-2 text-center">
                {[
                  { label: '已熟记', count: matMature, dot: 'bg-emerald-500' },
                  { label: '巩固中', count: matYoung, dot: 'bg-primary' },
                  { label: '初学', count: matLearning, dot: 'bg-amber-500' },
                  { label: '未接触', count: matUnseen, dot: 'bg-muted-foreground/40' },
                ].map(item => (
                  <div key={item.label} className="min-w-0">
                    <div className="flex items-center justify-center gap-1.5 text-xs text-muted-foreground">
                      <span className={`size-2 shrink-0 rounded-full ${item.dot}`} />
                      <span className="truncate">{item.label}</span>
                    </div>
                    <div className="mt-1 text-base font-semibold tabular-nums">{item.count}</div>
                    <div className="text-[11px] text-muted-foreground tabular-nums">
                      {Math.round((item.count * 100) / matTotal)}%
                    </div>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      </section>

      <section className="space-y-2">
        <h3 className="px-1 text-xs font-medium text-muted-foreground">分科目掌握度</h3>
        <div className="overflow-hidden rounded-2xl bg-card px-4 dark:border dark:border-border">
          <div className="divide-y divide-border/70">
          {bySubject.length === 0 ? (
            <FieldDescription className="py-8 text-center">
              答题后将按学科展示掌握度与薄弱点
            </FieldDescription>
          ) : (
            bySubject.map((item: any, idx: number) => {
              const subj = String(item.subject || item.name || '未分类');
              const total = Math.max(0, toNumber(item.total));
              const answered = Math.max(0, toNumber(item.answered));
              const acc = clampPercent(item.accuracy);
              const mastered = Math.max(0, toNumber(item.mastered ?? item.covered));
              const wrong = Math.max(0, toNumber(item.wrong ?? item.wrongCount));
              const isWeak = wrong > 0 || (answered >= 3 && acc < 80);
              const tone = accuracyTone(acc, answered > 0);
              return (
                <div key={`${subj}-${idx}`} className="space-y-2.5 py-3.5">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <span className="text-sm font-medium">{subj}</span>
                      <span className="text-xs text-muted-foreground tabular-nums">
                        {mastered}/{total} 题
                      </span>
                      {wrong > 0 && (
                        <Badge variant="destructive" className="h-5 px-1.5 text-[11px] font-normal tabular-nums">
                          错 {wrong}
                        </Badge>
                      )}
                      {answered > 0 && (
                        <span className={`text-xs font-medium tabular-nums ${tone.text}`}>
                          {acc}%
                        </span>
                      )}
                    </div>
                    <Button
                      type="button"
                      size="sm"
                      variant={isWeak ? 'default' : 'secondary'}
                      className="h-7 gap-1 px-2.5 text-xs"
                      onClick={() =>
                        onSelectAiPreset({
                          fromWrongBook: wrong > 0,
                          subject: subj === '未分类' ? '' : subj,
                          topic: wrong > 0 ? '' : `${subj}核心易错考点巩固练习`,
                          bank: wrong > 0 ? `${subj}错题变式` : '默认题库',
                        })
                      }
                    >
                      <Sparkles className="size-3" />
                      举一反三
                    </Button>
                  </div>
                  <div className="h-1.5 w-full overflow-hidden rounded-full bg-secondary">
                    <span
                      className={`block h-full rounded-full ${answered > 0 ? tone.dot : 'bg-primary'}`}
                      style={{ width: `${total > 0 ? Math.min(100, (mastered * 100) / total) : 0}%` }}
                    />
                  </div>
                </div>
              );
            })
          )}
          </div>
        </div>
      </section>

      <section className="space-y-2">
        <h3 className="px-1 text-xs font-medium text-muted-foreground">顽固错题</h3>
        <div className="overflow-hidden rounded-2xl bg-card px-4 dark:border dark:border-border">
          <div className="divide-y divide-border/70">
          {hardQuestions.length === 0 ? (
            <FieldDescription className="py-7 text-center">
              目前没有反复出错的顽固错题
            </FieldDescription>
          ) : (
            hardQuestions.slice(0, 10).map((q: any, idx: number) => {
              const wrongTimes = Math.max(
                1,
                toNumber(
                  q.wrongTimes ??
                    q.wrongCount ??
                    q.wrong ??
                    q.incorrect ??
                    toNumber(q.answered) - toNumber(q.correct),
                ),
              );
              const attempts = Math.max(wrongTimes, toNumber(q.answered ?? q.attempts));
              const acc = clampPercent(
                q.accuracy ?? (attempts > 0 ? ((attempts - wrongTimes) * 100) / attempts : 0),
              );
              const ansText = q.answerDisplay || answerOf(q);
              return (
                <div key={q.id || idx} className="py-3.5">
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div className="flex min-w-0 flex-1 items-start gap-2.5">
                      <Badge variant="destructive" className="mt-0.5 shrink-0 tabular-nums">
                        错 {wrongTimes} 次
                      </Badge>
                      <div className="min-w-0 flex-1">
                        <MathText
                          text={q.q || '（题目内容）'}
                          className="whitespace-pre-wrap text-sm font-medium leading-6"
                        />
                        <div className="mt-1 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs text-muted-foreground">
                          {q.subject && <span>{q.subject}</span>}
                          {q.level && <span>· {q.level}</span>}
                          <span>
                            作答 {attempts} 次 · 正确率 {acc}%
                          </span>
                        </div>
                      </div>
                    </div>
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      className="h-7 shrink-0 gap-1 px-2.5 text-xs"
                      onClick={() =>
                        onSelectAiPreset({
                          fromWrongBook: true,
                          subject: q.subject || '',
                          level: q.level || '',
                          bank: q.bank ? `${q.bank}-变式` : '错题巩固题库',
                          topic: `${q.subject || ''}同考点变式巩固`.trim(),
                          extra: `请围绕这道高频错题背后的考点出几道换数字/换问法的举一反三变式题：「${String(q.q || '').slice(0, 120)}」`,
                        })
                      }
                    >
                      <Sparkles className="size-3 text-primary" />
                      生成变式题
                    </Button>
                  </div>
                  <Accordion type="single" collapsible className="mt-1">
                    <AccordionItem value="detail" className="border-0">
                      <AccordionTrigger className="py-1.5 text-xs text-muted-foreground hover:no-underline">
                        查看解析与提示
                      </AccordionTrigger>
                      <AccordionContent className="space-y-1.5 rounded-lg bg-muted/40 p-3 text-xs">
                        {ansText && (
                          <MathText
                            text={'正确答案：' + ansText}
                            className="font-medium text-emerald-700 dark:text-emerald-400"
                          />
                        )}
                        {q.tip ? (
                          <MathText
                            text={'解析：' + q.tip}
                            className="whitespace-pre-wrap leading-5 text-muted-foreground"
                          />
                        ) : (
                          <p className="text-muted-foreground">
                            暂无解析，可在题库页搜索该题补充记忆口诀或点击右上方生成变式题。
                          </p>
                        )}
                      </AccordionContent>
                    </AccordionItem>
                  </Accordion>
                </div>
              );
            })
          )}
          </div>
        </div>
      </section>
    </div>
  );
}
