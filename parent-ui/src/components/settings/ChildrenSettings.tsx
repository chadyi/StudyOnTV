import ChildrenPanel from '@/ChildrenPanel';
import ChildDisplaySettings from '@/components/settings/ChildDisplaySettings';
import PraisePhrasesSettings from '@/components/settings/PraisePhrasesSettings';

/** 孩子：档案列表，以及当前孩子的学习页显示与鼓励语。 */
export default function ChildrenSettings({ sessionId, state }: { sessionId: number; state: any }) {
  const activeChild = (state?.children || []).find((c: any) => c.id === state?.activeChild || c.active);
  return (
    <div className="space-y-5">
      <ChildrenPanel sessionId={sessionId} />
      <ChildDisplaySettings key={`${sessionId}-${state?.activeChild ?? ''}`} sessionId={sessionId} state={state} childName={activeChild?.name}>
        <PraisePhrasesSettings sessionId={sessionId} state={state} />
      </ChildDisplaySettings>
    </div>
  );
}
