import { FileText } from 'lucide-react'
import type { components } from '@/api/schema'
import { t } from '@/i18n/t'
import { formatSize } from '@/lib/fileSize'

/**
 * A Job Post's attached screenshots, each a link to its file, under their label: a plain line, or the heading of the
 * level `labelAs` gives, as the page around it needs.
 */
export function PostScreenshots({
  screenshots,
  labelAs: Label = 'p',
}: {
  screenshots: components['schemas']['ScreenshotView'][]
  labelAs?: 'p' | 'h2' | 'h3'
}) {
  return (
    <div className="flex flex-col gap-1.5">
      <Label className="text-label font-semibold">{t('screen.jobPost.detail.screenshots')}</Label>
      <ul className="flex flex-col gap-2">
        {screenshots.map((shot) => (
          <li key={shot.fileId} className="flex items-center gap-3 rounded-md border border-border px-4 py-2.5">
            <FileText aria-hidden="true" className="size-5 shrink-0 text-muted-foreground" />
            <a
              href={shot.url}
              target="_blank"
              rel="noopener noreferrer"
              className="min-w-0 text-body-sm wrap-anywhere text-primary underline-offset-4 hover:underline"
            >
              {shot.fileName} · {formatSize(shot.sizeBytes)}
            </a>
          </li>
        ))}
      </ul>
    </div>
  )
}
