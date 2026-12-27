import { Download } from 'lucide-react'
import { useState } from 'react'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { downloadProblem } from './downloadProblem'
import { useCodeDownload } from './finalMergeApi'

/**
 * "Tải mã về máy" (R97, Story 26.8): one press asks vibefix for GitHub's address of the archive and sends the browser
 * to it. The button says so while it waits and keeps the keyboard's focus, and a refusal is read out below it. The
 * closing choice shows it, and so does the Final Merge's own step once its branch, in a repository linked at the end,
 * is ready.
 */
export function DownloadCode({ jobId, deletionAt }: { jobId: string; deletionAt?: string | null }) {
  const download = useCodeDownload(jobId)
  const [error, setError] = useState<string>()
  return (
    <div className="flex flex-col gap-1">
      <Button
        type="button"
        variant="secondary"
        className="w-fit"
        disabled={download.isPending}
        focusableWhenDisabled
        onClick={() => {
          setError(undefined)
          download.mutate(undefined, { onError: (failure) => setError(downloadProblem(failure).text) })
        }}
      >
        <Download aria-hidden="true" className="size-4 shrink-0" />
        {t(download.isPending ? 'screen.closure.choice.download.pending' : 'screen.closure.choice.download.action')}
      </Button>
      <p className="text-caption text-muted-foreground">
        {deletionAt
          ? t('screen.closure.choice.download.hintUntil', { date: formatDayMonth(deletionAt) })
          : t('screen.closure.choice.download.hint')}
      </p>
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
    </div>
  )
}
