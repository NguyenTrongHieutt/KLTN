import { TermHint } from '@/components/TermHint'
import { rich } from '@/i18n/rich'

const COLLECTED = ['identity', 'profile', 'student', 'jobs'] as const

/** "Nền tảng thu thập gì" of the privacy notice: the one list, shown on PUB-7 and on ALL-2 "Dữ liệu của tôi". */
export function PrivacyCollected() {
  return (
    <ul className="flex list-disc flex-col gap-1 ps-6 text-body-sm">
      {COLLECTED.map((item) => (
        <li key={item}>{rich(`notice.privacy.collected.${item}`, { github: <TermHint term="github" /> })}</li>
      ))}
    </ul>
  )
}
