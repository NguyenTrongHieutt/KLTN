import { CircleAlert, ImagePlus, Plus, X } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { TermHint } from '@/components/TermHint'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { MAX_UPLOAD_BYTES, uploadMessage } from '@/features/files/uploadRules'
import { t, type MessageKey } from '@/i18n/t'
import { formatSize } from '@/lib/fileSize'
import { problemMessage } from '@/lib/problemMessage'
import {
  useAddHandoverScreenshot,
  useCheckPreview,
  useRemoveHandoverScreenshot,
  type HandoverScreenshot,
  type PreviewCheck,
} from './deliveryApi'
import {
  MAX_LINKS,
  MAX_LINK_LABEL,
  MAX_LINK_URL,
  MAX_SCREENSHOTS,
  domainOf,
  isHttps,
  newLink,
  type Evidence,
  type EvidenceLink,
  type EvidenceUpdate,
  type LinkKind,
  type Parts,
} from './evidenceRules'
import { FileFields } from './HandoverFiles'
import { Card } from '@/components/ui/card'

/**
 * "Tạo bàn giao"'s evidence (FR-10, FR-32, UX-DR27, UX-DR54, R90 to R93, Stories 24.3 and 26.4): the parts the
 * Milestone's objects name, then what every handover may carry.
 *
 * - "Mã nguồn" (code, and the Job's Type changes the running Product): the preview part: the `https` preview link with
 *   "Kiểm tra đường dẫn", or "Không thể làm bản xem thử" with a reason, whose recording then goes in as a "Bản ghi /
 *   video" link (never an upload). A handover of files or links asks no preview, and an Assessment Job changes no
 *   running Product.
 * - "Tệp": the upload field with its limits ({@link FileFields}).
 * - "Liên kết": the "Sản phẩm bàn giao" link rows, at least one; an Assessment's report goes in as one.
 * - "Kèm theo bàn giao", on every handover: up to ten links in all, each with its kind ("Bản ghi / video" or "Tài
 *   liệu" here), a short label and the domain read from its URL -- vibefix never opens them -- and up to five images
 *   from the Mentor's uploads.
 *
 * Every change is an update of the evidence as it is when it lands, so an upload that answers after the Mentor typed
 * elsewhere keeps what they typed.
 * @param parts the objects the Milestone names, as the form shows them
 * @param fileError the refusal of "Gửi bàn giao" beside the file field, when it names files
 * @param linkError the refusal of "Gửi bàn giao" beside the "Sản phẩm bàn giao" rows, or what they still lack
 * @param disabled while the handover is being sent or copied: nothing here can be added, changed or removed
 */
export function EvidenceFields({
  jobId,
  required,
  parts,
  assessment,
  uploads,
  value,
  onChange,
  fileError,
  linkError,
  disabled = false,
}: {
  jobId: string
  required: boolean
  parts: Parts
  assessment: boolean
  uploads: HandoverScreenshot[]
  value: Evidence
  onChange: (update: EvidenceUpdate) => void
  fileError?: string
  linkError?: string
  disabled?: boolean
}) {
  const ids = useId()
  return (
    <>
      {parts.code && (
        <PreviewFields jobId={jobId} required={required} value={value} onChange={onChange} disabled={disabled} />
      )}
      {parts.file && <FileFields jobId={jobId} value={value} onChange={onChange} error={fileError} disabled={disabled} />}
      {parts.link && (
        <Card as="section" aria-labelledby={`${ids}-deliverables`} className="flex flex-col gap-3">
          <h2 id={`${ids}-deliverables`} className="text-h3">
            {t('screen.handover.deliverable.title')}
          </h2>
          <p className="text-body-sm text-muted-foreground">{t('screen.handover.deliverable.required')}</p>
          <p className="text-caption text-muted-foreground">
            {t(assessment ? 'screen.handover.links.assessmentHelper' : 'screen.handover.deliverable.helper')}
          </p>
          <LinkGroup
            value={value}
            onChange={onChange}
            kinds={['DELIVERABLE']}
            rowKey="screen.handover.deliverable.row"
            removeKey="screen.handover.deliverable.removeRow"
            addKey="screen.handover.deliverable.add"
            noneKey="screen.handover.deliverable.none"
            error={linkError}
            disabled={disabled}
          />
        </Card>
      )}
      <Card as="section" aria-labelledby={`${ids}-evidence`} className="flex flex-col gap-4">
        <h2 id={`${ids}-evidence`} className="text-h3">
          {t('screen.handover.links.title')}
        </h2>
        <div className="flex flex-col gap-2">
          <h3 className="text-label font-semibold">
            <TermHint term="handoverLink" />
          </h3>
          <p className="text-caption text-muted-foreground">{t('screen.handover.links.helper')}</p>
          <LinkGroup
            value={value}
            onChange={onChange}
            kinds={['VIDEO', 'DOCUMENT']}
            rowKey="screen.handover.links.row"
            removeKey="screen.handover.links.removeRow"
            addKey="screen.handover.links.add"
            noneKey="screen.handover.links.none"
            disabled={disabled}
          />
        </div>
        <ScreenshotFields jobId={jobId} uploads={uploads} value={value} onChange={onChange} disabled={disabled} />
      </Card>
    </>
  )
}

/**
 * A list of link rows of the given kinds, with its "add" button: the "Sản phẩm bàn giao" rows or the supporting ones.
 * Both lists count against the same ten links. Focus goes to a new row's first field, and back to the add button
 * after a removal.
 * @param kinds the kinds this list holds; the first is a new row's kind, and one kind alone hides the kind field
 * @param error a refusal, or what the list still lacks, shown beside the rows and tied to their fields
 * @param disabled the rows and the add button are off while the handover is being sent or copied
 */
function LinkGroup({
  value,
  onChange,
  kinds,
  rowKey,
  removeKey,
  addKey,
  noneKey,
  error,
  disabled = false,
}: {
  value: Evidence
  onChange: (update: EvidenceUpdate) => void
  kinds: LinkKind[]
  rowKey: MessageKey
  removeKey: MessageKey
  addKey: MessageKey
  noneKey: MessageKey
  error?: string
  disabled?: boolean
}) {
  const errorId = useId()
  const add = useRef<HTMLButtonElement>(null)
  // Where focus goes once the rows change: the new row's first field, or the add button after a removal.
  const [focusRow, setFocusRow] = useState<string>()
  const focusAdd = useRef(false)
  const rows = value.links.filter((link) => kinds.includes(link.kind))
  useEffect(() => {
    if (focusAdd.current) {
      focusAdd.current = false
      add.current?.focus()
    }
  }, [rows.length])
  const setLink = (id: string, next: Partial<EvidenceLink>) =>
    onChange((prev) => ({ ...prev, links: prev.links.map((link) => (link.id === id ? { ...link, ...next } : link)) }))
  const removeLink = (id: string) => {
    focusAdd.current = true
    onChange((prev) => ({ ...prev, links: prev.links.filter((link) => link.id !== id) }))
  }
  const addLink = () => {
    const link = newLink(kinds[0])
    setFocusRow(link.id)
    onChange((prev) => ({ ...prev, links: [...prev.links, link] }))
  }
  const full = value.links.length >= MAX_LINKS
  return (
    <div className="flex flex-col gap-2">
      {rows.length === 0 && <p className="text-body-sm text-muted-foreground">{t(noneKey)}</p>}
      {rows.length > 0 && (
        <ol className="flex flex-col gap-2">
          {rows.map((link, index) => (
            <LinkRow
              key={link.id}
              n={index + 1}
              link={link}
              kinds={kinds}
              rowKey={rowKey}
              removeKey={removeKey}
              focus={link.id === focusRow}
              disabled={disabled}
              errorId={error ? errorId : undefined}
              onChange={(next) => setLink(link.id, next)}
              onRemove={() => removeLink(link.id)}
            />
          ))}
        </ol>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Button
          ref={add}
          type="button"
          variant="secondary"
          className="w-fit"
          disabled={disabled || full}
          aria-describedby={error ? errorId : undefined}
          onClick={addLink}
        >
          <Plus aria-hidden="true" className="size-4" />
          {t(addKey)}
        </Button>
        {full && <p className="text-caption text-muted-foreground">{t('screen.handover.links.full')}</p>}
      </div>
      {error && (
        <p id={errorId} role="alert" className="flex items-center gap-1 text-caption text-destructive">
          <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
          {error}
        </p>
      )}
    </div>
  )
}

/**
 * One link row: its kind (a choice where the list holds two kinds), its label, its URL with the domain once the URL
 * is one the server takes, or why it is not, and "Xóa".
 * @param focus whether the row was just added, so its first field takes focus
 */
function LinkRow({
  n,
  link,
  kinds,
  rowKey,
  removeKey,
  focus,
  disabled,
  errorId,
  onChange,
  onRemove,
}: {
  n: number
  link: EvidenceLink
  kinds: LinkKind[]
  rowKey: MessageKey
  removeKey: MessageKey
  focus: boolean
  disabled: boolean
  /** The list's error beside the rows, which the row's fields are described by. */
  errorId?: string
  onChange: (next: Partial<EvidenceLink>) => void
  onRemove: () => void
}) {
  const ids = useId()
  const first = useRef<HTMLSelectElement & HTMLInputElement>(null)
  useEffect(() => {
    if (focus) {
      first.current?.focus()
    }
  }, [focus])
  const chooses = kinds.length > 1
  const domain = domainOf(link.url)
  const domainLine = domain ? t('screen.handover.links.domain', { domain }) : undefined
  const urlError = link.url.trim() !== '' && !domain ? t('screen.handover.links.urlInvalid') : undefined
  return (
    <li>
      <fieldset
        disabled={disabled}
        className={`grid gap-2 rounded-md border border-border bg-background p-3 md:items-start ${
          chooses
            ? 'md:grid-cols-[minmax(0,10rem)_minmax(0,1fr)_minmax(0,1.4fr)_auto]'
            : 'md:grid-cols-[minmax(0,1fr)_minmax(0,1.4fr)_auto]'
        }`}
      >
        <legend className="text-label">{t(rowKey, { n })}</legend>
        {chooses && (
          <FormField id={`${ids}-kind`} label={t('screen.handover.links.kind')}>
            <select
              ref={first}
              {...fieldProps(`${ids}-kind`)}
              value={link.kind}
              onChange={(event) => onChange({ kind: event.target.value as LinkKind })}
              className={inputClass}
            >
              {kinds.map((kind) => (
                <option key={kind} value={kind}>
                  {t(`screen.handover.links.kind${kind}` as MessageKey)}
                </option>
              ))}
            </select>
          </FormField>
        )}
        <FormField id={`${ids}-label`} label={t('screen.handover.links.label')}>
          <input
            ref={chooses ? undefined : first}
            {...fieldProps(`${ids}-label`)}
            {...(errorId ? { 'aria-invalid': true, 'aria-describedby': errorId } : {})}
            maxLength={MAX_LINK_LABEL}
            value={link.label}
            onChange={(event) => onChange({ label: event.target.value })}
            className={inputClass}
          />
        </FormField>
        <FormField id={`${ids}-url`} label={t('screen.handover.links.url')} helper={domainLine} error={urlError}>
          <input
            {...fieldProps(`${ids}-url`, urlError, domainLine)}
            {...(errorId
              ? {
                  'aria-invalid': true,
                  'aria-describedby': [domainLine ? `${ids}-url-helper` : '', urlError ? `${ids}-url-error` : '', errorId]
                    .filter(Boolean)
                    .join(' '),
                }
              : {})}
            type="url"
            inputMode="url"
            maxLength={MAX_LINK_URL}
            value={link.url}
            onChange={(event) => onChange({ url: event.target.value })}
            className={`${inputClass} min-w-0`}
          />
        </FormField>
        <Button
          type="button"
          variant="ghost"
          size="compact"
          className="w-fit md:mt-7"
          aria-label={t(removeKey, { n })}
          onClick={onRemove}
        >
          {t('screen.handover.links.remove')}
        </Button>
      </fieldset>
    </li>
  )
}

/** The preview part of a handover with code: the preview link with its check, or "Không thể làm bản xem thử" with its reason (FR-32, UX-DR27). */
function PreviewFields({
  jobId,
  required,
  value,
  onChange,
  disabled = false,
}: {
  jobId: string
  required: boolean
  value: Evidence
  onChange: (update: EvidenceUpdate) => void
  disabled?: boolean
}) {
  const ids = useId()
  const toasts = useToasts()
  const check = useCheckPreview(jobId)
  const [checked, setChecked] = useState<PreviewCheck & { url: string }>()
  const set = (next: Partial<Evidence>) => onChange((prev) => ({ ...prev, ...next }))
  const result = checked && checked.url === value.preview.trim() ? checked : undefined
  const unreachable = result && !result.reachable ? t('reason.delivery.PREVIEW_UNREACHABLE') : undefined

  return (
    <Card as="section" aria-labelledby={`${ids}-preview`} className="flex flex-col gap-3">
      <h2 id={`${ids}-preview`} className="text-h3">
        <TermHint term="previewLink" />
      </h2>
      {required && <p className="text-body-sm text-muted-foreground">{t('screen.handover.preview.required')}</p>}
      {!value.noPreview && (
        <FormField
          id={`${ids}-url`}
          label={t('screen.handover.preview.url')}
          helper={t('screen.handover.preview.urlHelper')}
          error={unreachable}
        >
          <div className="flex flex-wrap gap-2">
            <input
              {...fieldProps(`${ids}-url`, unreachable, t('screen.handover.preview.urlHelper'))}
              type="url"
              inputMode="url"
              maxLength={500}
              disabled={disabled}
              value={value.preview}
              onChange={(event) => set({ preview: event.target.value })}
              className={`${inputClass} min-w-0 flex-1`}
            />
            <Button
              type="button"
              variant="secondary"
              disabled={disabled || !isHttps(value.preview) || check.isPending}
              onClick={() => {
                const url = value.preview.trim()
                check.mutate(url, {
                  onSuccess: (answer) => setChecked({ ...answer, url }),
                  onError: (error) => toasts.error(problemMessage(error, { module: 'delivery' }).text),
                })
              }}
            >
              {t('screen.handover.preview.check')}
            </Button>
          </div>
          {result?.reachable && (
            <p role="status" className="text-caption text-success">
              {t('screen.handover.preview.reachable', { domain: result.domain })}
            </p>
          )}
        </FormField>
      )}
      <label className="flex min-h-tap-min md:min-h-control-compact items-center gap-2 text-body-sm">
        <input
          type="checkbox"
          checked={value.noPreview}
          disabled={disabled}
          onChange={(event) => set({ noPreview: event.target.checked })}
        />
        {t('screen.handover.preview.impossible')}
      </label>
      {value.noPreview && (
        <FormField
          id={`${ids}-reason`}
          label={t('screen.handover.preview.reason')}
          helper={t('screen.handover.preview.noPreviewHelper')}
        >
          <textarea
            {...fieldProps(`${ids}-reason`, undefined, t('screen.handover.preview.noPreviewHelper'))}
            rows={2}
            maxLength={500}
            disabled={disabled}
            value={value.reason}
            onChange={(event) => set({ reason: event.target.value })}
            className={inputClass}
          />
        </FormField>
      )}
    </Card>
  )
}

/** The image being uploaded: what its row shows, and what cancels it. */
interface Uploading {
  name: string
  size: number
  percent: number
  controller: AbortController
}

/** Whether a picked file is an SVG, which the server refuses (AD-21): by its type, or by its name when it has none. */
const isSvg = (file: File) => file.type === 'image/svg+xml' || file.name.toLowerCase().endsWith('.svg')

/**
 * Up to five images from the Mentor's uploads, each removable while the handover is a draft (Story 8.3), with N-4
 * above them. One upload runs at a time, in a row of its own with its name, size, progress and, until the whole
 * image is sent, "Hủy tải" (UX-DR45, Story 24.3c). A file over 10 MB or an SVG is refused before anything is sent; a
 * cancelled upload says nothing and adds nothing.
 */
function ScreenshotFields({
  jobId,
  uploads,
  value,
  onChange,
  disabled = false,
}: {
  jobId: string
  uploads: HandoverScreenshot[]
  value: Evidence
  onChange: (update: EvidenceUpdate) => void
  disabled?: boolean
}) {
  const toasts = useToasts()
  const add = useAddHandoverScreenshot(jobId)
  const remove = useRemoveHandoverScreenshot(jobId)
  const input = useRef<HTMLInputElement>(null)
  const [uploading, setUploading] = useState<Uploading>()

  const start = (file: File) => {
    if (file.size > MAX_UPLOAD_BYTES) {
      toasts.error(t('reason.files.FILE_TOO_LARGE'))
      return
    }
    if (isSvg(file)) {
      toasts.error(t('reason.files.FILE_TYPE_NOT_ALLOWED'))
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
            prev.screenshotIds.length < MAX_SCREENSHOTS ? { ...prev, screenshotIds: [...prev.screenshotIds, added.fileId] } : prev,
          ),
        onError: (error) => {
          if (!(error instanceof DOMException && error.name === 'AbortError')) {
            toasts.error(uploadMessage(error, { module: 'delivery' }))
          }
        },
        onSettled: () => update(() => undefined),
      },
    )
  }

  return (
    <div className="flex flex-col gap-2">
      {/* The same size as "Liên kết kèm bàn giao" beside it: both are parts of the card "Kèm theo bàn giao". */}
      <h3 className="text-label font-semibold">{t('screen.handover.preview.screenshots')}</h3>
      <p className="text-caption text-muted-foreground">{t('screen.handover.preview.screenshotsHelper')}</p>
      <p className="text-caption text-warning">{t('screen.handover.preview.personalData')}</p>
      {(uploads.length > 0 || uploading) && (
        <ul className="flex flex-col gap-1.5">
          {uploads.map((upload) => {
            const included = value.screenshotIds.includes(upload.fileId)
            return (
              <li key={upload.fileId} className="flex items-center gap-2 text-body-sm">
                <input
                  type="checkbox"
                  aria-label={t('screen.handover.preview.includeScreenshot', { name: upload.fileName })}
                  checked={included}
                  disabled={disabled || (!included && value.screenshotIds.length >= MAX_SCREENSHOTS)}
                  onChange={(event) => {
                    const checked = event.target.checked
                    onChange((prev) => ({
                      ...prev,
                      screenshotIds: checked
                        ? [...prev.screenshotIds, upload.fileId]
                        : prev.screenshotIds.filter((id) => id !== upload.fileId),
                    }))
                  }}
                />
                <img src={`/api/v1/files/${upload.fileId}`} alt="" className="size-10 rounded border border-border object-cover" />
                <span title={upload.fileName} className="line-clamp-2 min-w-0 flex-1 break-all">
                  {upload.fileName}
                </span>
                <span className="shrink-0 text-caption text-muted-foreground">{formatSize(upload.size)}</span>
                <Button
                  type="button"
                  variant="ghost"
                  size="compact"
                  aria-label={t('screen.handover.preview.removeScreenshot', { name: upload.fileName })}
                  disabled={disabled || remove.isPending}
                  onClick={() =>
                    remove.mutate(upload.fileId, {
                      onSuccess: () =>
                        onChange((prev) => ({
                          ...prev,
                          screenshotIds: prev.screenshotIds.filter((id) => id !== upload.fileId),
                        })),
                      onError: (error) => toasts.error(problemMessage(error, { module: 'delivery' }).text),
                    })
                  }
                >
                  <X aria-hidden="true" className="size-4" />
                </Button>
              </li>
            )
          })}
          {uploading && (
            <li className="flex items-center gap-2 text-body-sm">
              <span title={uploading.name} className="line-clamp-2 min-w-0 flex-1 break-all">
                {uploading.name}
              </span>
              <span className="shrink-0 text-caption text-muted-foreground">{formatSize(uploading.size)}</span>
              <div
                role="progressbar"
                aria-label={t('screen.handover.preview.uploading', { name: uploading.name })}
                aria-valuemin={0}
                aria-valuemax={100}
                aria-valuenow={uploading.percent}
                className="h-1.5 w-20 shrink-0 overflow-hidden rounded-full bg-muted"
              >
                <div className="h-full rounded-full bg-primary" style={{ width: `${uploading.percent}%` }} />
              </div>
              <span className="w-10 shrink-0 text-right text-caption tabular-nums">{uploading.percent}%</span>
              {/* Once the whole image is sent the server keeps it, so a cancel could no longer keep it out. */}
              {uploading.percent < 100 && (
                <Button
                  type="button"
                  variant="ghost"
                  size="compact"
                  aria-label={t('screen.handover.preview.cancelUpload', { name: uploading.name })}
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
        accept="image/*"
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
      <Button
        type="button"
        variant="secondary"
        className="w-fit"
        disabled={disabled || uploading !== undefined || add.isPending}
        onClick={() => input.current?.click()}
      >
        <ImagePlus aria-hidden="true" className="size-4" />
        {t('screen.handover.preview.addScreenshot')}
      </Button>
    </div>
  )
}
