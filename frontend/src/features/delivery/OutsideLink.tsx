import { ExternalLink, TriangleAlert } from 'lucide-react'
import type { ReactNode } from 'react'
import { t } from '@/i18n/t'

/**
 * A preview link or a link the Mentor put on a handover (AD-35, UX-DR30, Story 24.3): `https` only, any other
 * scheme stays plain text; it opens
 * in a new tab without the opener, shows its domain beside it, and N-11 under it as a warning line.
 * @param note a line about this link, such as when the preview answered, between the link and N-11
 * @param warning whether N-11's line follows, which it does for a link a team or a bidder wrote. The handover's own
 * GitHub links (FR-32, Story 23.8b) and a profile's repositories leave it out: GitHub is where the reader signs in. A
 * profile's typed links leave it out too and share one {@link OutsideWarning} under their list
 */
export function OutsideLink({
  url,
  domain,
  label,
  note,
  warning = true,
}: {
  url: string
  domain: string
  label: string
  note?: ReactNode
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
            className="inline-flex min-h-tap-min max-w-full min-w-0 items-center text-primary underline-offset-4 hover:underline md:min-h-6"
          >
            {/* One run of text inside the taller target, so the label wraps as before. */}
            <span className="min-w-0 wrap-anywhere">
              {label}
              {/* The word joiner keeps the icon on the line of the link's last character. */}
              <span aria-hidden="true">
                {'\u2060'}
                <ExternalLink className="ml-1 inline size-3.5 align-text-bottom" />
              </span>
            </span>
          </a>
        ) : (
          <span className="break-all">{url}</span>
        )}
        <span className="text-caption text-muted-foreground break-all">{`(${domain})`}</span>
      </span>
      {note && <span className="text-caption text-muted-foreground">{note}</span>}
      {warning && <OutsideWarning>{t('screen.handover.preview.warning', { domain })}</OutsideWarning>}
    </span>
  )
}

/** N-11's warning line, under one link or once under a list of them. */
export function OutsideWarning({ children }: { children: ReactNode }) {
  return (
    <span className="flex items-start gap-1.5 rounded-md border-l-4 border-warning bg-warning-soft px-2 py-1 text-body-sm text-foreground">
      <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-warning" />
      <span className="min-w-0 wrap-anywhere">{children}</span>
    </span>
  )
}
