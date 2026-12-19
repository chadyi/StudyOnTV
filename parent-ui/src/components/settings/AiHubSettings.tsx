import AiSettings from '@/AiSettings';
import BankAutomationPanel from '@/BankAutomationPanel';

export default function AiHubSettings({ sessionId }: { sessionId: number }) {
  return (
    <div className="space-y-5">
      <AiSettings sessionId={sessionId} />
      <BankAutomationPanel sessionId={sessionId} mode="ai" bare />
    </div>
  );
}
