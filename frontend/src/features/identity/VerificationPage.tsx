import { Dialog } from '@base-ui/react/dialog'
import { headerCard } from '@/components/ui/card-surface'
import { BadgeCheck, CircleCheck, ExternalLink, X } from 'lucide-react'
import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { t, type MessageKey } from '@/i18n/t'
import { formatMonthYear } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { GitHubNoticeDialog } from './GitHubNoticeDialog'
import { useGitHubLink, useUnlinkGitHub, type GitHubLink, type GitHubLinkBlocker } from './githubApi'
import { ProfileTabs } from './ProfileTabs'
import { StudentEmailRow } from './StudentEmailRow'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { Alert } from '@/components/ui/alert'
import { StatusBadge } from '@/components/ui/status-badge'

/** What GitHub's return says in ACC-2's address (`?ket-qua=…` or `?loi=…`), as the backend writes it. */
const RESULTS = ['da-lien-ket']

const ERRORS = ['da-lien-ket-tai-khoan-khac', 'sai-tai-khoan', 'that-bai']

/**
 * ACC-2 (`/ho-so/xac-minh`, FR-80, UX-DR91, UX-DR93): the verification hub. The GitHub row, "Bắt buộc":
 * not linked, it starts linking after N-24; linked, it shows the username and "Xác minh qua GitHub ·
 * {tháng/năm}". The link keeps identity only (R31): no token is kept, so it never needs linking again.
 * "Bỏ liên kết" is disabled while something keeps the link
 * (`GITHUB_CHANGE_BLOCKED`, R14) and confirmed otherwise. GitHub's return shows its result or its error at
 * the top. The student email row follows, for every person (Story 19.4); the LinkedIn row comes with
 * Story 19.6.
 */
export function VerificationPage() {
  usePageTitle(t('screen.verification.title'))
  const link = useGitHubLink()
  const [params, setParams] = useSearchParams()
  // GitHub's return is read once: the banner stays until the page is left, and a reload shows none.
  const [{ result, error }] = useState(() => ({ result: params.get('ket-qua'), error: params.get('loi') }))
  useEffect(() => {
    if (params.has('ket-qua') || params.has('loi')) {
      setParams({}, { replace: true })
    }
  }, [params, setParams])
  return (
    <Page width="reading">
      <div className={headerCard}>
        <PageHeading>{t('screen.verification.heading')}</PageHeading>
        <ProfileTabs />
      </div>
      {/* Under the header card, so the tabs sit at the same height as on "Hồ sơ". */}
      <p className="text-body-sm text-muted-foreground">{t('screen.verification.lead')}</p>
      {result !== null && RESULTS.includes(result) && (
        <Alert tone="info" icon={CircleCheck} role="status">
          <p>{t(`screen.verification.github.result.${result}` as MessageKey)}</p>
        </Alert>
      )}
      {error !== null && (
        <Alert tone="danger" role="alert">
          <p>{t(`screen.verification.github.error.${ERRORS.includes(error) ? error : 'that-bai'}` as MessageKey)}</p>
        </Alert>
      )}
      <RegionState query={link} skeleton={<Skeleton className="h-40 w-full" />}>
        {link.data && <GitHubRow link={link.data} />}
      </RegionState>
      <StudentEmailRow />
    </Page>
  )
}

function GitHubRow({ link }: { link: GitHubLink }) {
  const [notice, setNotice] = useState(false)
  const status = link.linked ? 'linked' : 'notLinked'
  return (
    <Card as="section" aria-labelledby="github-heading" className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="github-heading" className="text-h3">
          {t('screen.verification.github.name')}
        </h2>
        <span className="text-caption text-muted-foreground">{t('screen.verification.github.required')}</span>
        <StatusBadge tone={status === 'linked' ? 'done' : 'neutral'}>
          {t(`screen.verification.github.${status}`)}
        </StatusBadge>
      </div>
      {!link.linked ? (
        <div className="flex flex-col gap-3">
          <p className="text-body-sm">{t('screen.verification.github.why')}</p>
          <Button type="button" className="self-start" onClick={() => setNotice(true)}>
            {t('screen.verification.github.link')}
            <ExternalLink aria-hidden="true" className="size-4" />
          </Button>
        </div>
      ) : (
        <div className="flex flex-col gap-3">
          <p className="flex items-start gap-2 text-body-sm font-semibold">
            <BadgeCheck aria-hidden="true" className="size-4 shrink-0 translate-y-0.5 text-success" />
            <span className="min-w-0 wrap-anywhere">
              {t('screen.verification.github.verifiedLine', {
                login: link.login ?? '',
                month: link.linkedAt ? formatMonthYear(link.linkedAt) : '',
              })}
            </span>
          </p>
          <Unlink blockers={link.blockers} />
        </div>
      )}
      <GitHubNoticeDialog open={notice} onOpenChange={setNotice} />
    </Card>
  )
}

/** "Bỏ liên kết": disabled, naming what keeps the link, while anything does (R14); otherwise confirmed. */
function Unlink({ blockers }: { blockers: GitHubLinkBlocker[] }) {
  const [open, setOpen] = useState(false)
  const unlink = useUnlinkGitHub()
  const toasts = useToasts()
  const blocked = blockers.length > 0
  const confirm = () =>
    unlink.mutate(undefined, {
      onSuccess: () => {
        setOpen(false)
        toasts.success(t('screen.verification.github.unlinked'))
      },
      onError: (failure) => {
        setOpen(false)
        toasts.error(problemMessage(failure, { module: 'identity' }).text)
      },
    })
  return (
    <div className="flex flex-col gap-2 border-t border-border pt-3">
      <Button
        type="button"
        variant="secondary"
        className="w-fit"
        disabled={blocked}
        aria-describedby={blocked ? 'unlink-blocked' : undefined}
        onClick={() => setOpen(true)}
      >
        {t('screen.verification.github.unlink')}
      </Button>
      {blocked && (
        <div id="unlink-blocked" className="flex flex-col gap-1 text-body-sm text-muted-foreground">
          <p>{t('screen.verification.github.changeBlocked')}</p>
          <p>{t('screen.verification.github.blockersHeading')}</p>
          <ul className="list-disc pl-5">
            {blockers.map((blocker) => (
              <li key={`${blocker.reason}-${blocker.subjectId}`} className="wrap-anywhere">
                {blockerText(blocker)}
              </li>
            ))}
          </ul>
        </div>
      )}
      <Dialog.Root open={open} onOpenChange={setOpen}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup tone="danger">
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.verification.github.unlinkTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('notice.github.cancel')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">{t('screen.verification.github.unlinkBody')}</Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('notice.github.cancel')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirm} disabled={unlink.isPending}>
                {unlink.isPending ? t('screen.verification.github.unlinking') : t('screen.verification.github.unlinkConfirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </div>
  )
}

/**
 * "Sản phẩm {name}", "Công việc {name}", "Cột mốc bạn đã tham gia chưa thanh toán xong · {name}", "Đơn chào giá cho
 * {name}", "“Xem mã trên GitHub” ở công việc {name}" (the Customer's read switch, Story 26.6), or the kind alone without
 * a name.
 */
function blockerText(blocker: GitHubLinkBlocker): string {
  const reason = [
    'LIVE_PRODUCT',
    'JOB_ROLE',
    'MILESTONE_PENDING',
    'SPLIT_PENDING',
    'OPEN_BID',
    'OPEN_CREW_APPLICATION',
    'INTERMEDIARY_READ',
  ].includes(blocker.reason)
    ? blocker.reason
    : 'JOB_ROLE'
  return blocker.name
    ? t(`screen.verification.github.blocker.${reason}` as MessageKey, { name: blocker.name })
    : t(`screen.verification.github.blockerUnnamed.${reason}` as MessageKey)
}
