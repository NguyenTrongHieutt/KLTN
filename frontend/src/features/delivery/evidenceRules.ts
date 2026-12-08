/** A link's kind (D3, FR-32, R91): "Bản ghi / video", "Tài liệu", or the delivered "Sản phẩm bàn giao". */
export type LinkKind = 'VIDEO' | 'DOCUMENT' | 'DELIVERABLE'

/** What a Milestone hands over (AD-50, R90): "Mã nguồn", "Tệp" or "Liên kết". */
export type HandoverObject = 'CODE' | 'FILE' | 'LINK'

/**
 * The parts the handover form shows and the server requires, from the Milestone's objects: "Mã nguồn" only where the
 * Milestone names code and the Job is not an Assessment, which hands over no code (Story 26.4).
 */
export interface Parts {
  code: boolean
  file: boolean
  link: boolean
}

export function partsOf(objects: readonly HandoverObject[], assessment: boolean): Parts {
  return { code: objects.includes('CODE') && !assessment, file: objects.includes('FILE'), link: objects.includes('LINK') }
}

/** One file waiting for the handover, or attached to it: what the form lists with "Xóa". */
export interface EvidenceFile {
  fileId: string
  fileName: string
  size: number
}

/**
 * One row of the Handover evidence list's links (Story 24.3): a recording or a document the Mentor's own tools
 * host, with a short label. `id` keys the row on the form only and is never sent.
 */
export interface EvidenceLink {
  id: string
  kind: LinkKind
  label: string
  url: string
}

/** What the form sends to let the Customer try the change and read the work (FR-32, AD-35). */
export interface Evidence {
  preview: string
  noPreview: boolean
  reason: string
  links: EvidenceLink[]
  screenshotIds: string[]
  /** The Milestone's "Tệp": the Mentor's waiting uploads, in the order they go. */
  files: EvidenceFile[]
}

/**
 * A change to the evidence, computed from the evidence as it is when the change lands: an upload that answers late
 * then keeps what the Mentor typed meanwhile.
 */
export type EvidenceUpdate = (prev: Evidence) => Evidence

export const NO_EVIDENCE: Evidence = { preview: '', noPreview: false, reason: '', links: [], screenshotIds: [], files: [] }

export const MAX_SCREENSHOTS = 5

/** At most five files a handover, each at most 10 MB (R91, R92). */
export const MAX_FILES = 5

/** The file types a handover takes (R91), as the picker's `accept` and the limits line say. */
export const FILE_ACCEPT =
  '.pdf,.docx,.xlsx,.pptx,.odt,.ods,.odp,.zip,.png,.jpg,.jpeg,.gif,.bmp,.txt,.md,.csv'

export const MAX_LINKS = 10

export const MAX_LINK_LABEL = 80

export const MAX_LINK_URL = 500

export const isHttps = (url: string) => /^https:\/\/\S+$/.test(url.trim())

/** A new, empty link row of `kind`. */
export function newLink(kind: LinkKind): EvidenceLink {
  return { id: crypto.randomUUID(), kind, label: '', url: '' }
}

/**
 * The characters the server's URL parse takes (`java.net.URI`): no backslash, quote, angle bracket, brace, pipe,
 * caret, backquote or square bracket, and no control character; letters beyond ASCII may stand in a path.
 */
const URL_TEXT = /^https:\/\/[A-Za-z0-9\-._~:/?#@!$&'()*+,;=%\u00a0-\uffff]+$/

/**
 * A host as the server reads one: ASCII labels of letters, digits and inner hyphens whose last begins with a letter,
 * or an IPv4 address.
 */
const HOST = /^(([a-z0-9]|[a-z0-9][a-z0-9-]*[a-z0-9])\.)*([a-z]|[a-z][a-z0-9-]*[a-z0-9])\.?$|^\d{1,3}(\.\d{1,3}){3}$/

/**
 * The domain of a link's `https` URL, as the browser that opens it reads it, and as the report shows it beside the
 * link (AD-32, AD-35: nothing is requested to name it). `undefined` for any URL the server refuses: not `https`, with
 * user info, with no host or a host the browser rewrites (an international name, an escape), or with a character the
 * server's parse refuses -- a backslash above all, which the browser reads as a slash while the text reads otherwise.
 */
export function domainOf(url: string): string | undefined {
  const text = url.trim()
  if (!isHttps(text) || !URL_TEXT.test(text) || /%(?![0-9A-Fa-f]{2})/.test(text) || text.split('#').length > 2) {
    return undefined
  }
  let parsed: URL
  try {
    parsed = new URL(text)
  } catch {
    return undefined
  }
  if (parsed.protocol !== 'https:' || parsed.username !== '' || parsed.password !== '') {
    return undefined
  }
  const typed = text.slice('https://'.length).split(/[/?#]/)[0].toLowerCase().replace(/:\d*$/, '')
  return parsed.hostname !== '' && typed === parsed.hostname && HOST.test(typed) ? parsed.hostname : undefined
}

/** Whether a link row is complete: a label of 1 to 80 characters and an `https` URL of at most 500 with a domain. */
export function linkReady(link: EvidenceLink): boolean {
  const label = link.label.trim()
  return (
    label !== '' &&
    label.length <= MAX_LINK_LABEL &&
    link.url.trim().length <= MAX_LINK_URL &&
    domainOf(link.url) !== undefined
  )
}

/**
 * Whether the evidence lets the handover go (FR-10, FR-32, R91), mirroring the server: every link row complete and at
 * most ten of them; "Tệp" needs at least one file (at most five) and no file where the Milestone does not name it;
 * "Liên kết" needs at least one "Sản phẩm bàn giao" link and none where it is not named; for "Mã nguồn" in a Job
 * whose Type changes the running Product, a preview, or a reason with a "Bản ghi / video" link. A handover of files
 * or links asks no preview.
 */
export function evidenceReady(evidence: Evidence, required: boolean, parts: Parts): boolean {
  if (evidence.screenshotIds.length > MAX_SCREENSHOTS || evidence.links.length > MAX_LINKS) {
    return false
  }
  if (!evidence.links.every(linkReady)) {
    return false
  }
  if (parts.file ? evidence.files.length < 1 || evidence.files.length > MAX_FILES : evidence.files.length > 0) {
    return false
  }
  const deliverables = evidence.links.some((link) => link.kind === 'DELIVERABLE')
  if (parts.link ? !deliverables : deliverables) {
    return false
  }
  if (!parts.code) {
    return true
  }
  if (evidence.noPreview) {
    return evidence.reason.trim() !== '' && evidence.links.some((link) => link.kind === 'VIDEO')
  }
  return required ? isHttps(evidence.preview) : evidence.preview.trim() === '' || isHttps(evidence.preview)
}

/**
 * Which of "Tệp" and "Liên kết" is the only thing still missing (R91): the one the Milestone names that holds no file,
 * or no complete "Sản phẩm bàn giao" link, while everything else the evidence needs is there. Neither when anything else
 * is missing too, so the form says what is missing beside its field only once nothing else keeps "Gửi bàn giao" off.
 */
export function missingObjects(evidence: Evidence, required: boolean, parts: Parts): { file: boolean; link: boolean } {
  const file = parts.file && evidence.files.length === 0
  const link = parts.link && !evidence.links.some((row) => row.kind === 'DELIVERABLE' && linkReady(row))
  if (!file && !link) {
    return { file: false, link: false }
  }
  const filled: Evidence = {
    ...evidence,
    files: file ? [{ fileId: 'missing', fileName: 'missing', size: 0 }] : evidence.files,
    links: link
      ? [
          ...evidence.links.filter((row) => row.kind !== 'DELIVERABLE'),
          { id: 'missing', kind: 'DELIVERABLE', label: 'missing', url: 'https://missing.example' },
        ]
      : evidence.links,
  }
  return evidenceReady(filled, required, parts) ? { file, link } : { file: false, link: false }
}

/**
 * The request fields for {@link Evidence}: a handover without code has no preview part, so it sends none; the files
 * go as their IDs in the order listed, and only where the Milestone names "Tệp".
 */
export function evidenceBody(evidence: Evidence, parts: Parts) {
  const links = evidence.links.map((link) => ({ kind: link.kind, label: link.label.trim(), url: link.url.trim() }))
  const common = {
    links,
    screenshotIds: evidence.screenshotIds,
    ...(parts.file ? { fileIds: evidence.files.map((file) => file.fileId) } : {}),
  }
  if (!parts.code) {
    return common
  }
  return evidence.noPreview
    ? { noPreviewReason: evidence.reason.trim(), ...common }
    : { previewUrl: evidence.preview.trim() || undefined, ...common }
}
