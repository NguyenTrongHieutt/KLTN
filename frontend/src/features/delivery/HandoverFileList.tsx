import { Download } from 'lucide-react'
import { t } from '@/i18n/t'
import { formatSize } from '@/lib/fileSize'

/** A file of a handover, as the report or the Evidence Package lists it. */
interface ListedFile {
  fileId: string
  fileName: string
  size: number
  /** `false` once the file is retired or gone; absent where the view does not say, which reads as available. */
  available?: boolean
}

/**
 * A handover's files as downloads (R92, Story 26.4): each links to `/api/v1/files/{fileId}` with the `download`
 * attribute, with its name and size; a file is never an image on the page, never previewed and never opened inline,
 * even an image file. A file that is no longer available is named and not linked. The line below says vibefix scans
 * none of them.
 */
export function HandoverFileList({ files }: { files: ListedFile[] }) {
  if (files.length === 0) {
    return null
  }
  return (
    <div className="flex flex-col gap-1.5">
      <ul className="flex flex-col gap-1.5">
        {files.map((file) => (
          <li key={file.fileId} className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
            {file.available === false ? (
              <>
                <span className="min-w-0 break-all">{file.fileName}</span>
                <span className="text-caption text-muted-foreground">{t('screen.handover.files.unavailable')}</span>
              </>
            ) : (
              <>
                <a
                  href={`/api/v1/files/${file.fileId}`}
                  download={file.fileName}
                  className="inline-flex min-w-0 items-center gap-1 break-all text-primary underline-offset-4 hover:underline"
                >
                  <Download aria-hidden="true" className="size-3.5 shrink-0" />
                  {file.fileName}
                </a>
                <span className="shrink-0 text-caption text-muted-foreground">{formatSize(file.size)}</span>
              </>
            )}
          </li>
        ))}
      </ul>
      <p className="text-caption text-muted-foreground">{t('screen.handover.files.noScan')}</p>
    </div>
  )
}
