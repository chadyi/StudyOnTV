import { t } from '@/i18n';
import { useRef, useState, type ReactNode } from 'react';
import { toast } from 'sonner';
import { resolveMediaUrl } from '@/api';
import type { Rules } from '@/schema';
import { compressImageFile } from '@/components/bank/question-image';
import { Button } from '@/components/ui/button';
import QuestionTypeMixBar from './QuestionTypeMixBar';
import { Choice } from './RulePrimitives';
import { ListGroup, ListRow } from '@/components/ui/list';

export function QuizExperienceRules({
  c,
  typeCounts,
  change,
  toggle,
  number,
}: {
  c: Rules;
  typeCounts?: Record<string, number>;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
}) {
  return (
    <ListGroup title={t('v4.rulesEverydaySection')}>
      <QuestionTypeMixBar
        enabled={!!c.typeMixEnabled}
        questionsPerRound={Number(c.questionsPerRound) || 5}
        weights={c.typeMixWeights || {}}
        bankCounts={typeCounts}
        onToggle={v => change('typeMixEnabled', v)}
        onWeightsChange={next => change('typeMixWeights', next)}
      />

      <ListRow title={t('rules.t042')}>
        {toggle('shuffleOptions')}
      </ListRow>

      <ListRow id="setting-auto-next" title={t('rules.autoNextSeconds')}>
        {number('autoNextSeconds', 0, 30)}
      </ListRow>

      <ListRow id="setting-sound-effects" title={t('rules.soundEffects')}>
        {toggle('soundEffects')}
      </ListRow>

      <ListRow id="setting-auto-read" title={t('speech.autoReadModeLabel')}>
        <Choice
          label={t('speech.autoReadModeLabel')}
          value={c.autoRead ? 'auto' : 'manual'}
          onChange={v => change('autoRead', v === 'auto')}
          options={[
            ['manual', t('speech.autoReadManual')],
            ['auto', t('speech.autoReadImmediate')],
          ]}
        />
      </ListRow>

      {c.autoRead && (
        <ListRow title={t('speech.t064')}>
          <Choice
            label={t('speech.t064')}
            value={c.readScope || 'question'}
            onChange={v => change('readScope', v)}
            options={[
              ['question', t('speech.t033')],
              ['questionOptions', t('speech.t034')],
              ['questionOptionsAnswer', t('speech.t035')],
            ]}
          />
        </ListRow>
      )}
    </ListGroup>
  );
}

export function RestRules({
  c,
  change,
  toggle,
  number,
}: {
  c: Rules;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
}) {
  const fileRef = useRef<HTMLInputElement | null>(null);
  const [processing, setProcessing] = useState(false);

  async function onPickImage(file: File | undefined) {
    if (!file || processing) return;
    setProcessing(true);
    try {
      const dataUrl = await compressImageFile(file, {
        rasterOnly: true,
        preferJpeg: true,
        maxDataUrlLength: 360000,
      });
      change('restImageMode', 'custom');
      change('restImage', dataUrl);
    } catch (err: any) {
      toast.error(err?.message || t('bank.t148'));
    } finally {
      setProcessing(false);
      if (fileRef.current) fileRef.current.value = '';
    }
  }

  return (
    <ListGroup id="setting-rest">
      <ListRow title={t('rules.t046')}>
        {toggle('restEnabled')}
      </ListRow>
      {c.restEnabled && (
        <>
          <ListRow title={t('rules.t121')}>
            {number('restWatchMinutes', 1, 480)}
          </ListRow>
          <ListRow title={t('rules.t122')}>
            {number('restMinutes', 1, 120)}
          </ListRow>
          <ListRow title={t('rules.restImageTitle')}>
            <Choice
              label={t('rules.restImageTitle')}
              value={c.restImageMode || 'vista'}
              onChange={v => change('restImageMode', v)}
              options={[
                ['vista', t('rules.restImageVista')],
                ['custom', t('rules.restImageCustom')],
                ['none', t('rules.restImageNone')],
              ]}
            />
          </ListRow>
          {c.restImageMode === 'custom' && (
            <>
              <input
                ref={fileRef}
                type="file"
                accept="image/jpeg,image/png,image/webp,image/gif"
                tabIndex={-1}
                className="sr-only"
                onChange={e => onPickImage(e.target.files?.[0])}
              />
              {c.restImage ? (
                <div className="flex flex-col gap-3 px-4 py-3 sm:flex-row sm:items-center sm:justify-between">
                  <img
                    src={resolveMediaUrl(c.restImage)}
                    alt={t('rules.restImageCustom')}
                    className="h-24 w-44 max-w-full rounded-lg border object-cover"
                  />
                  <div className="flex items-center gap-2">
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={processing}
                      onClick={() => fileRef.current?.click()}
                    >
                      {processing ? t('bank.t246') : t('rules.restImageReplace')}
                    </Button>
                    <Button
                      type="button"
                      size="sm"
                      variant="ghost"
                      disabled={processing}
                      onClick={() => change('restImage', '')}
                    >
                      {t('bank.t184')}
                    </Button>
                  </div>
                </div>
              ) : (
                <ListRow title={t('rules.restImageCustom')}>
                  <Button
                    type="button"
                    size="sm"
                    variant="tonal"
                    disabled={processing}
                    onClick={() => fileRef.current?.click()}
                  >
                    {processing ? t('bank.t246') : t('rules.restImageUpload')}
                  </Button>
                </ListRow>
              )}
            </>
          )}
        </>
      )}
    </ListGroup>
  );
}
