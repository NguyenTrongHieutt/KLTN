import { Link2 } from 'lucide-react'
import { useId, useState, type ReactNode } from 'react'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { t } from '@/i18n/t'
import { GitHubNoticeDialog } from './GitHubNoticeDialog'
import { useGitHubLink } from './githubApi'

/**
 * The GitHub gate (UX-DR95, FR-80): it replaces the form, never the page, while GitHub is not linked. It
 * gives one reason (the screen's own where the general one does not fit), N-24, and one way forward:
 * "Liên kết GitHub ↗ (github.com)". The link keeps identity
 * only (R31), so a linked account always passes. Before the browser leaves, the page keeps its unsent input
 * ({@link onLeave}, a `sessionStorage` draft), and GitHub returns to `returnTo`, where the form shows at once.
 * The API refuses the action too (`GITHUB_NOT_LINKED`), so the gate is never the only guard.
 */
export function GitHubGate({
  action,
  reason,
  returnTo,
  keepsInput = true,
  headingAs: Heading = 'h2',
  onLeave,
  onBack,
  children,
}: {
  /** What the person is about to do, completing "Liên kết GitHub để …", for example "chào giá". */
  action: string
  /** Why this screen needs GitHub, in place of the general reason about repository access. */
  reason?: string
  returnTo: string
  /** Whether the page holds the person's input (a form): false where nothing was typed, such as "Tìm việc". */
  keepsInput?: boolean
  /** The gate's heading level, where it stands below a heading deeper than the page's own, such as the closing choice. */
  headingAs?: 'h2' | 'h3' | 'h4'
  /** Runs once the link has started, before the browser leaves; `false` (or a promise of it) keeps the browser here. */
  onLeave: () => void | boolean | Promise<void | boolean>
  onBack?: () => void
  children: ReactNode
}) {
  const link = useGitHubLink()
  const [notice, setNotice] = useState(false)
  const open = link.data !== undefined && link.data.linked
  // More than one gate may stand on a page (CUS-6's self-mentored gate and the link step's).
  const headingId = useId()
  return (
    <RegionState query={link} skeleton={<Skeleton className="h-48 w-full" />}>
      {open ? (
        children
      ) : (
        <Card
          as="section"
          aria-labelledby={headingId}
          className="flex flex-col gap-4 border-l-4 border-l-primary dark:border-l-primary"
        >
          <div className="flex items-start gap-3">
            <Link2 aria-hidden="true" className="mt-0.5 size-6 shrink-0 text-primary" />
            <div className="flex flex-col gap-2">
              <Heading id={headingId} className="text-h3">
                {t('screen.githubGate.heading', { action })}
              </Heading>
              <p className="text-body-sm">{reason ?? t('screen.githubGate.why')}</p>
              <p className="text-caption text-muted-foreground">
                {t(keepsInput ? 'screen.githubGate.kept' : 'screen.githubGate.returnsHere')}
              </p>
            </div>
          </div>
          <div className="flex flex-wrap items-center justify-between gap-3">
            {onBack ? (
              <Button type="button" variant="secondary" onClick={onBack}>
                {t('screen.product.wizard.back')}
              </Button>
            ) : (
              <span />
            )}
            <Button type="button" onClick={() => setNotice(true)}>
              {t('notice.github.button')}
            </Button>
          </div>
          <GitHubNoticeDialog open={notice} onOpenChange={setNotice} returnTo={returnTo} beforeLeaving={onLeave} />
        </Card>
      )}
    </RegionState>
  )
}
