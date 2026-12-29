import { TabNav } from '@/components/ui/tab-nav'
import { t } from '@/i18n/t'

/** ADM-4's kinds of case (UX-DR84, UX-DR107): Disputes, Split Resolutions and, in Tier 3, the escalated Team Issues. */
export function CaseTabs({ current }: { current: 'disputes' | 'splits' | 'teamIssues' }) {
  return (
    <TabNav
      label={t('screen.admin.disputes.title')}
      current={current}
      items={[
        { key: 'disputes', to: '/quan-tri/tranh-chap', label: t('screen.admin.teamIssues.tabDisputes') },
        { key: 'splits', to: '/quan-tri/tranh-chap/phan-chia', label: t('screen.admin.teamIssues.tabSplits') },
        { key: 'teamIssues', to: '/quan-tri/khieu-nai-noi-bo', label: t('screen.admin.teamIssues.tabTeamIssues') },
      ]}
    />
  )
}
