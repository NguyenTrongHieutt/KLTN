import { useEffect } from 'react'
import { useNavigate, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { Page } from '@/components/ui/page'
import { t } from '@/i18n/t'
import { RETURNED_PARAM, pathWithMarker, readLinkStart, rememberLinkStart, returnedMarker } from './linkReturn'

/** The Customer's Jobs, where a return with no remembered start goes. */
const JOBS_PATH = '/cong-viec'

/**
 * `/lien-ket-repo` (AD-49, Story 26.5): where the Source App's Setup URL returns after "Cài app vibefix trên GitHub".
 * It is the same page for every Job, so it takes the Customer back to the page the link step started from (a Job's
 * page or its posting form, kept in `sessionStorage` before the browser left), with `ung-dung=da-cai`, `cho-duyet` or
 * `chua-thay` as GitHub answered. The step there reopens with the address it kept and runs "Kiểm tra" again. With no
 * remembered start (another browser, or storage cleared), it opens the Customer's Jobs.
 */
export function LinkReturnPage() {
  usePageTitle(t('screen.job.link.returnTitle'))
  const [params] = useSearchParams()
  const navigate = useNavigate()
  const marker = returnedMarker(params.get(RETURNED_PARAM))
  useEffect(() => {
    const start = readLinkStart()
    if (!start) {
      void navigate(JOBS_PATH, { replace: true })
      return
    }
    // The step reopens only for a start GitHub returned from, so an old start never reopens it by itself.
    rememberLinkStart({ ...start, returned: true })
    void navigate(pathWithMarker(start.path, marker), { replace: true })
  }, [marker, navigate])
  return (
    <Page width="focused">
      <PageHeading>{t('screen.job.link.returnTitle')}</PageHeading>
      <p role="status" className="text-body-sm text-muted-foreground">
        {t('screen.job.link.returning')}
      </p>
    </Page>
  )
}
