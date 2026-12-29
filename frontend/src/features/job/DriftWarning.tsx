import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { t, type MessageKey } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { formatDayMonth } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { useJobRole } from './jobRoleApi'
import { PauseSyncHelp } from './PauseSyncHelp'

type Drift = components['schemas']['DriftView']

const driftKey = (jobId: string) => ['job', 'drift', jobId] as const

/**
 * The Drift Warning on JOB-H and JOB-1 (FR-20, UX-DR27): a non-dismissible warning alert while the Source
 * Repository changed during the Job, saying what changed (new commits; the repository gone, archived, renamed or
 * transferred; or, since Story 23.5b, the Source App uninstalled or the workflow file removed or changed). For new
 * commits only, it says the Final Merge might fail: to the Customer, that the code is then downloaded from GitHub, with
 * "Cách tạm dừng đồng bộ"; to the Mentor and the Crew, that the Customer is the one to pause the sync.
 * The Customer re-confirms a renamed or transferred repository here. Nothing shows without a warning or on a Job
 * without one.
 */
export function DriftWarning({ jobId }: { jobId: string }) {
  const client = useQueryClient()
  // Neither wording shows until the role is read, so nobody reads another role's instructions.
  const role = useJobRole(jobId).data?.role
  const drift = useQuery({
    queryKey: driftKey(jobId),
    queryFn: () => unwrap(apiClient.GET('/api/v1/jobs/{jobId}/drift', { params: { path: { jobId } } })),
    retry: false,
    staleTime: 60_000,
  })
  const reconfirm = useMutation({
    mutationFn: () => unwrap(apiClient.POST('/api/v1/jobs/{jobId}/source/reconfirm', { params: { path: { jobId } } })),
    onSuccess: (view: Drift) => client.setQueryData(driftKey(jobId), view),
  })
  const warnings = drift.data?.warnings ?? []
  if (warnings.length === 0) {
    return null
  }
  const latest = warnings[warnings.length - 1]
  return (
    <Alert tone="warning" role="alert" title={t('screen.job.drift.title')}>
      <p className="wrap-anywhere">
        {t(`screen.job.drift.kind${latest.kind}` as MessageKey, {
          n: latest.commits,
          name: latest.fullName ?? '',
          date: formatDayMonth(latest.detectedAt),
        })}
      </p>
      {latest.kind === 'COMMITS' && (role === 'CUSTOMER' || role === 'CUSTOMER_MENTOR') && (
        <>
          <p>{t('screen.job.drift.meaning')}</p>
          <PauseSyncHelp />
        </>
      )}
      {latest.kind === 'COMMITS' && (role === 'MENTOR' || role === 'CREW') && <p>{t('screen.job.drift.teamMeaning')}</p>}
      {drift.data?.reconfirmNeeded && (
        <div className="mt-1 flex flex-col gap-2">
          <p>{t('screen.job.drift.reconfirmLead')}</p>
          <Button className="w-fit" disabled={reconfirm.isPending} onClick={() => reconfirm.mutate()}>
            {t('screen.job.drift.reconfirm')}
          </Button>
          {reconfirm.isError && (
            <p className="text-destructive">
              {problemMessage(reconfirm.error, { module: 'repo', action: t('screen.job.drift.reconfirmAction') }).text}
            </p>
          )}
        </div>
      )}
    </Alert>
  )
}
