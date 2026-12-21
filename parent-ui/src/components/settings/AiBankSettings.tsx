import AiSettings from '@/AiSettings';
import BankAutomationPanel from '@/BankAutomationPanel';
import SpeechSettings from '@/SpeechSettings';
import { t } from '@/i18n';
import { SettingsFold, SettingsGroup } from '@/components/settings/SettingsGroup';

/** AI 与题库：模型接入、自动补题、远程题库订阅、朗读服务。 */
export default function AiBankSettings({ sessionId }: { sessionId: number }) {
  return (
    <div className="space-y-5">
      <AiSettings sessionId={sessionId} />
      <BankAutomationPanel sessionId={sessionId} />
      <SettingsGroup>
        <SettingsFold id="setting-speech" title={t('speech.t063')} padded={false}>
          <SpeechSettings sessionId={sessionId} />
        </SettingsFold>
      </SettingsGroup>
    </div>
  );
}
