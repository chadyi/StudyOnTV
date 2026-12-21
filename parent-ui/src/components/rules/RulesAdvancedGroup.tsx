import { t } from '@/i18n';
import { useEffect, useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { UseFormReturn } from 'react-hook-form';
import { api } from '@/api';
import { SettingsGroup, SettingsRow } from '@/components/settings/SettingsGroup';
import type { Rules } from '@/schema';
import { AdvancedAppGuardSection, AdvancedScheduleSection } from './AdvancedGuardSection';
import { AdvancedQuizSection, AdvancedRareSection } from './AdvancedQuizSection';
import MemoryRulesTab from './MemoryRulesTab';
import ScopeRulesTab from './ScopeRulesTab';

type Props = {
  form: UseFormReturn<Rules>;
  c: Rules;
  state: any;
  sessionId: number;
  deviceData?: any;
  summary: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
};

/** 进阶规则：与日常规则共用同一份表单，默认收起，只在家长展开或跳转到锚点时渲染。 */
export default function RulesAdvancedGroup({
  form,
  c,
  state,
  sessionId,
  deviceData,
  summary,
  open,
  onOpenChange,
  change,
  toggle,
  number,
}: Props) {
  const hasGradeSubjects = Object.keys(c.gradeSubjects || {}).length > 0;
  const [gradeSubjectMode, setGradeSubjectMode] = useState(hasGradeSubjects);
  useEffect(() => {
    if (hasGradeSubjects) setGradeSubjectMode(true);
  }, [hasGradeSubjects]);

  const bankMeta = useQuery({
    queryKey: ['bank-meta', sessionId],
    queryFn: () => api('/api/questions/meta'),
    enabled: open,
  });

  return (
    <div className="space-y-5">
      <SettingsGroup>
        <SettingsRow
          title={t('v4.rulesAdvancedLink')}
          hint={summary}
          open={open}
          onClick={() => onOpenChange(!open)}
        />
      </SettingsGroup>
      {open && (
        <>
          <AdvancedQuizSection id="setting-adv-quiz" form={form} c={c} change={change} toggle={toggle} number={number} />
          <MemoryRulesTab id="setting-adv-memory" form={form} c={c} state={state} sessionId={sessionId} toggle={toggle} number={number} />
          <ScopeRulesTab
            id="setting-adv-scope"
            title={t('v4.advancedOrderScope')}
            c={c}
            scopeSubjects={bankMeta.data?.subjects || []}
            scopeLevels={bankMeta.data?.levels || []}
            gradeSubjectMode={gradeSubjectMode}
            setGradeSubjectMode={setGradeSubjectMode}
            change={change}
            toggle={toggle}
          />
          <AdvancedScheduleSection id="setting-adv-time" form={form} c={c} change={change} toggle={toggle} />
          <AdvancedAppGuardSection id="setting-adv-guard" form={form} c={c} deviceData={deviceData} change={change} toggle={toggle} />
          <AdvancedRareSection id="setting-adv-rare" form={form} c={c} change={change} toggle={toggle} number={number} />
        </>
      )}
    </div>
  );
}
