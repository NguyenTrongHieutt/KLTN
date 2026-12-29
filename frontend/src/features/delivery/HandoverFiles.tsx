import { CircleAlert, FilePlus, X } from 'lucide-react'
import { useId, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { MAX_UPLOAD_BYTES, uploadMessage } from '@/features/files/uploadRules'
import { t } from '@/i18n/t'
import { formatSize } from '@/lib/fileSize'
import { ApiError } from '@/lib/apiClient'
import { problemMessage } from '@/lib/problemMessage'
import { useAddHandoverFile, useRemoveHandoverFile } from './deliveryApi'
import { FILE_ACCEPT, MAX_FILES, type Evidence, type EvidenceUpdate } from './evidenceRules'

/** The file being uploaded: what its row shows, and what cancels it. */
interface Uploading {
  name: string
  size: number
  percent: number
  controller: AbortController
}

/**
 * Why a file was refused, in the words of this field: the problem names no module, so a type the handover does not
 * take reads as one sentence that is true of every type refused (what is accepted); any other refusal reads as an
 * upload's does.
 */
function fileUploadMessage(failure: unknown): string {
  if (failure instanceof ApiError && failure.problem.reason === 'FILE_TYPE_NOT_ALLOWED') {
    return t('reason.delivery.FILE_TYPE_NOT_ALLOWED')
  }
  return uploadMessage(failure, { module: 'delivery' })
}

/**
 * "Tệp" of "Tạo bàn giao" (R90 to R92, UX-DR54, Story 26.4), shown where the Milestone names files. The limits come
 * before any file is picked: at most 5 files, each at most 10 MB, and the types taken. The files waiting for this
 * handover are listed with their name and size and each has "Xóa"; one upload runs at a time with its progress and,
 * until the whole file is sent, "Hủy tải". A file over 10 MB, a sixth file, a type the server does not take and an
 * upload quota each read beside the field, never as a toast; so does a refusal of "Xóa" (a file that a handover being copied names). vibefix neither opens nor scans the files.
 * @param error the server's refusal of "Gửi bàn giao" that names files (`HANDOVER_OBJECT_MISSING`, `TOO_MANY_FILES`...)
 */
export function FileFields({
  jobId,
  value,
  onChange,
  error,
  disabled = false,
}: {
  jobId: string
  value: Evidence
  onChange: (update: EvidenceUpdate) => void
  error?: string
  /** While the handover is being sent or copied, the files can be neither added nor removed. */
  disabled?: boolean
}) {
  const ids = useId()
  const add = useAddHandoverFile(jobId)
  const remove = useRemoveHandoverFile(jobId)
  const input = useRef<HTMLInputElement>(null)
  const [uploading, setUploading] = useState<Uploading>()
  const [refused, setRefused] = useState<string>()
  const files = value.files
  const full = files.length >= MAX_FILES
  const shown = refused ?? error

  const start = (file: File) => {
    setRefused(undefined)
    if (files.length >= MAX_FILES) {
      setRefused(t('reason.delivery.TOO_MANY_FILES'))
      return
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      setRefused(t('reason.files.FILE_TOO_LARGE'))
      return
    }
    const controller = new AbortController()
    // Each update names its own upload, so a late event of an ended one changes nothing.
    const update = (next: (current: Uploading) => Uploading | undefined) =>
      setUploading((current) => (current?.controller === controller ? next(current) : current))
    setUploading({ name: file.name, size: file.size, percent: 0, controller })
    add.mutate(
      {
        file,
        signal: controller.signal,
        onProgress: (loaded, total) =>
          update((current) => ({ ...current, percent: Math.min(100, Math.round((loaded * 100) / total)) })),
      },
      {
        onSuccess: (added) =>
          onChange((prev) =>
            prev.files.length < MAX_FILES && !prev.files.some((existing) => existing.fileId === added.fileId)
              ? { ...prev, files: [...prev.files, { fileId: added.fileId, fileName: added.fileName, size: added.size }] }
              : prev,
          ),
        onError: (failure) => {
          if (!(failure instanceof DOMException && failure.name === 'AbortError')) {
            setRefused(fileUploadMessage(failure))
          }
        },
        onSettled: () => update(() => undefined),
      },
    )
  }

  return (
    <Card as="section" aria-labelledby={`${ids}-files`} className="flex flex-col gap-3">
      <h2 id={`${ids}-files`} className="text-h3">
        {t('screen.handover.files.title')}
      </h2>
      <p className="text-body-sm text-muted-foreground">{t('screen.handover.files.required')}</p>
      <p id={`${ids}-limits`} className="text-caption text-muted-foreground">
        {t('screen.handover.files.limits')}
      </p>
      {files.length === 0 && !uploading && (
        <p className="text-body-sm text-muted-foreground">{t('screen.handover.files.none')}</p>
      )}
      {(files.length > 0 || uploading) && (
        <ul className="flex flex-col gap-1.5">
          {files.map((file) => (
            <li key={file.fileId} className="flex items-center gap-2 text-body-sm">
              <span title={file.fileName} className="line-clamp-2 min-w-0 flex-1 break-all">
                {file.fileName}
              </span>
              <span className="shrink-0 text-caption text-muted-foreground">{formatSize(file.size)}</span>
              <Button
                type="button"
                variant="ghost"
                size="compact"
                aria-label={t('screen.handover.files.removeFile', { name: file.fileName })}
                disabled={disabled || remove.isPending}
                onClick={() => {
                  setRefused(undefined)
                  remove.mutate(file.fileId, {
                    onSuccess: () =>
                      onChange((prev) => ({ ...prev, files: prev.files.filter((existing) => existing.fileId !== file.fileId) })),
                    onError: (failure) =>
                      setRefused(
                        failure instanceof ApiError && failure.problem.reason === 'HANDOVER_COPYING'
                          ? t('screen.handover.files.removeCopying')
                          : problemMessage(failure, { module: 'delivery' }).text,
                      ),
                  })
                }}
              >
                <X aria-hidden="true" className="size-4" />
              </Button>
            </li>
          ))}
          {uploading && (
            <li className="flex items-center gap-2 text-body-sm">
              <span title={uploading.name} className="line-clamp-2 min-w-0 flex-1 break-all">
                {uploading.name}
              </span>
              <span className="shrink-0 text-caption text-muted-foreground">{formatSize(uploading.size)}</span>
              <div
                role="progressbar"
                aria-label={t('screen.handover.files.uploading', { name: uploading.name })}
                aria-valuemin={0}
                aria-valuemax={100}
                aria-valuenow={uploading.percent}
                className="h-1.5 w-20 shrink-0 overflow-hidden rounded-full bg-muted"
              >
                <div className="h-full rounded-full bg-primary" style={{ width: `${uploading.percent}%` }} />
              </div>
              <span className="w-10 shrink-0 text-right text-caption tabular-nums">{uploading.percent}%</span>
              {/* Once the whole file is sent the server keeps it, so a cancel could no longer keep it out. */}
              {uploading.percent < 100 && (
                <Button
                  type="button"
                  variant="ghost"
                  size="compact"
                  aria-label={t('screen.handover.files.cancelUpload', { name: uploading.name })}
                  onClick={() => uploading.controller.abort()}
                >
                  <X aria-hidden="true" className="size-4" />
                </Button>
              )}
            </li>
          )}
        </ul>
      )}
      <input
        ref={input}
        type="file"
        accept={FILE_ACCEPT}
        className="sr-only"
        tabIndex={-1}
        aria-hidden="true"
        onChange={(event) => {
          const file = event.target.files?.[0]
          event.target.value = ''
          if (file) {
            start(file)
          }
        }}
      />
      <div className="flex flex-wrap items-center gap-2">
        <Button
          type="button"
          variant="secondary"
          className="w-fit"
          disabled={disabled || uploading !== undefined || add.isPending || full}
          aria-describedby={shown ? `${ids}-error ${ids}-limits` : `${ids}-limits`}
          onClick={() => input.current?.click()}
        >
          <FilePlus aria-hidden="true" className="size-4" />
          {t('screen.handover.files.add')}
        </Button>
        {full && <p className="text-caption text-muted-foreground">{t('screen.handover.files.full')}</p>}
      </div>
      {shown && (
        <p id={`${ids}-error`} role="alert" className="flex items-center gap-1 text-caption text-destructive">
          <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
          {shown}
        </p>
      )}
    </Card>
  )
}
