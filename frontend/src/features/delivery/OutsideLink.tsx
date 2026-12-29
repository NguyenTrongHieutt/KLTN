import { ExternalLink } from 'lucide-react'
import { t } from '@/i18n/t'

/**
 * A preview link or a link the Mentor put on a handover (AD-35, UX-DR30, Story 24.3): `https` only, any other
 * scheme stays plain text; it opens
 * in a new tab without the opener, shows its domain beside it, and N-11 under it.
 * @param warning whether N-11's line follows, which it does for every link a team wrote. The handover's own
 * GitHub links (FR-32, Story 23.8b) leave it out: vibefix built them, and GitHub is where the reader signs in
 */
export function OutsideLink({
  url,
  domain,
  label,
  warning = true,
}: {
  url: string
  domain: string
  label: string
  warning?: boolean
}) {
  const safe = /^https:\/\//i.test(url)
  return (
    <span className="flex min-w-0 flex-col gap-0.5">
      <span className="flex flex-wrap items-center gap-1.5">
        {safe ? (
          <a
            href={url}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex max-w-full min-w-0 items-center gap-1 text-primary underline-offset-4 hover:underline"
          >
            <span className="min-w-0 wrap-anywhere">{label}</span>
            <ExternalLink aria-hidden="true" className="size-3.5 shrink-0" />
          </a>
        ) : (
          <span className="break-all">{url}</span>
        )}
        <span className="text-caption text-muted-foreground break-all">{`(${domain})`}</span>
      </span>
      {warning && (
        <span className="text-caption text-muted-foreground">{t('screen.handover.preview.warning', { domain })}</span>
      )}
    </span>
  )
}
