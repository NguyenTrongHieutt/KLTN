import { describe, expect, it } from 'vitest'
import {
  NO_EVIDENCE,
  domainOf,
  evidenceBody,
  evidenceReady,
  linkReady,
  partsOf,
  type Evidence,
  type EvidenceLink,
  type LinkKind,
} from './evidenceRules'

const row = (url: string, label = 'Báo cáo đánh giá'): EvidenceLink => ({ id: 'r1', kind: 'DOCUMENT', label, url })

/** Story 24.3 (AD-32, AD-35): a link's domain is what the browser opens, and the form takes no link the server refuses. */
describe('a handover link’s domain', () => {
  it('is the host the browser opens, lowercased, read from the text alone', () => {
    expect(domainOf('https://docs.google.com/document/d/bao-cao')).toBe('docs.google.com')
    expect(domainOf('  https://YouTu.be:443/dat-ban?t=3  ')).toBe('youtu.be')
    expect(domainOf('https://vi.wikipedia.org/wiki/Hà_Nội#Lịch_sử')).toBe('vi.wikipedia.org')
    expect(domainOf('https://docs.example.test/bao%20cao')).toBe('docs.example.test')
  })

  it('shows an international name as the xn-- name it is typed as, and refuses one typed in Unicode', () => {
    expect(domainOf('https://xn--bcher-kva.example/video')).toBe('xn--bcher-kva.example')
    expect(domainOf('https://bücher.example/video')).toBeUndefined()
  })

  it('refuses a backslash, which the browser reads as a slash while the text reads otherwise', () => {
    expect(domainOf('https://evil.example\\@docs.google.com/x')).toBeUndefined()
    expect(domainOf('https://docs.google.com\\x')).toBeUndefined()
  })

  it('refuses user info, which hides the host from the reader', () => {
    expect(domainOf('https://mentor' + ':' + 'khoa@docs.example.test/x')).toBeUndefined()
    expect(domainOf('https://evil.example@docs.google.com/x')).toBeUndefined()
    expect(domainOf('https://@docs.google.com/x')).toBeUndefined()
  })

  it('refuses a URL with no host the server reads', () => {
    expect(domainOf('https:///bao-cao')).toBeUndefined()
    expect(domainOf('https://my_host.example/x')).toBeUndefined()
    expect(domainOf('https://-a.example/x')).toBeUndefined()
    expect(domainOf('https://ex%61mple.com/x')).toBeUndefined()
    expect(domainOf('https://')).toBeUndefined()
  })

  it('refuses another scheme and the characters the server refuses', () => {
    expect(domainOf('http://docs.google.com/x')).toBeUndefined()
    expect(domainOf('javascript:alert(1)')).toBeUndefined()
    expect(domainOf('https://docs.example.test/bao\u3000cao')).toBeUndefined()
    expect(domainOf('https://docs.example.test/bao\u0085cao')).toBeUndefined()
    expect(domainOf('https://docs.example.test/a|b')).toBeUndefined()
    expect(domainOf('https://docs.example.test/%zz')).toBeUndefined()
    expect(domainOf('https://docs.example.test/a#b#c')).toBeUndefined()
  })
})

describe('a complete link row', () => {
  it('needs a label of 1 to 80 characters and a URL with a domain', () => {
    expect(linkReady(row('https://docs.google.com/document/d/bao-cao'))).toBe(true)
    expect(linkReady(row('https://docs.google.com/document/d/bao-cao', ' '))).toBe(false)
    expect(linkReady(row('https://docs.google.com/document/d/bao-cao', 'a'.repeat(81)))).toBe(false)
    expect(linkReady(row('https://evil.example\\@docs.google.com/x'))).toBe(false)
    expect(linkReady(row('https://my_host.example/x'))).toBe(false)
    expect(linkReady(row('https://docs.example.test/' + 'a'.repeat(475)))).toBe(false)
  })
})

const link = (kind: LinkKind, url = 'https://docs.google.com/document/d/bao-cao'): EvidenceLink => ({
  id: kind,
  kind,
  label: 'Báo cáo',
  url,
})
const file = (n: number) => ({ fileId: `f${n}`, fileName: `tep-${n}.pdf`, size: 1024 })
const evidence = (overrides: Partial<Evidence> = {}): Evidence => ({ ...NO_EVIDENCE, ...overrides })

/** Story 26.4 (R90 to R93): the form needs exactly what the Milestone's objects name, as the server does. */
describe('the parts a Milestone names', () => {
  it('shows code only for a Milestone that names it in a Job that is not an Assessment', () => {
    expect(partsOf(['CODE', 'FILE', 'LINK'], false)).toEqual({ code: true, file: true, link: true })
    expect(partsOf(['FILE'], false)).toEqual({ code: false, file: true, link: false })
    expect(partsOf(['CODE', 'LINK'], true)).toEqual({ code: false, file: false, link: true })
  })
})

describe('whether the evidence lets a handover go', () => {
  const files = partsOf(['FILE'], false)
  const links = partsOf(['LINK'], false)
  const code = partsOf(['CODE'], false)

  it('needs at least one file, and at most five, where the Milestone names files', () => {
    expect(evidenceReady(evidence(), false, files)).toBe(false)
    expect(evidenceReady(evidence({ files: [file(1)] }), false, files)).toBe(true)
    expect(evidenceReady(evidence({ files: [1, 2, 3, 4, 5].map(file) }), false, files)).toBe(true)
    expect(evidenceReady(evidence({ files: [1, 2, 3, 4, 5, 6].map(file) }), false, files)).toBe(false)
  })

  it('takes no file where the Milestone does not name files', () => {
    expect(evidenceReady(evidence({ files: [file(1)], links: [link('DELIVERABLE')] }), false, links)).toBe(false)
    expect(evidenceReady(evidence({ links: [link('DELIVERABLE')] }), false, links)).toBe(true)
  })

  it('needs a "Sản phẩm bàn giao" link where the Milestone names links, and takes none otherwise', () => {
    expect(evidenceReady(evidence(), false, links)).toBe(false)
    expect(evidenceReady(evidence({ links: [link('DOCUMENT'), link('VIDEO')] }), false, links)).toBe(false)
    expect(evidenceReady(evidence({ links: [link('DOCUMENT'), link('DELIVERABLE')] }), false, links)).toBe(true)
    expect(evidenceReady(evidence({ links: [link('DELIVERABLE')], files: [file(1)] }), false, partsOf(['FILE'], false))).toBe(false)
    expect(evidenceReady(evidence({ links: [link('DELIVERABLE')] }), false, partsOf(['FILE'], false))).toBe(false)
  })

  it('counts at most ten links in all, and every row complete', () => {
    const many = Array.from({ length: 11 }, (_, n) => ({ ...link(n === 0 ? 'DELIVERABLE' : 'DOCUMENT'), id: String(n) }))
    expect(evidenceReady(evidence({ links: many.slice(0, 10) }), false, links)).toBe(true)
    expect(evidenceReady(evidence({ links: many }), false, links)).toBe(false)
    expect(evidenceReady(evidence({ links: [{ ...link('DELIVERABLE'), url: 'https://my_host.example/x' }] }), false, links)).toBe(false)
  })

  it('asks a preview only for code, and never for files or links', () => {
    expect(evidenceReady(evidence({ links: [link('DELIVERABLE')] }), true, links)).toBe(true)
    expect(evidenceReady(evidence(), true, code)).toBe(false)
    expect(evidenceReady(evidence({ preview: 'https://so-dat-ban.vercel.app' }), true, code)).toBe(true)
    expect(evidenceReady(evidence({ noPreview: true, reason: 'Chạy trên máy quán', links: [link('VIDEO')] }), true, code)).toBe(true)
    expect(evidenceReady(evidence({ noPreview: true, reason: 'Chạy trên máy quán', links: [link('DOCUMENT')] }), true, code)).toBe(false)
  })

  it('needs every named object at once', () => {
    const all = partsOf(['CODE', 'FILE', 'LINK'], false)
    expect(evidenceReady(evidence({ preview: 'https://so-dat-ban.vercel.app', files: [file(1)] }), true, all)).toBe(false)
    expect(
      evidenceReady(evidence({ preview: 'https://so-dat-ban.vercel.app', files: [file(1)], links: [link('DELIVERABLE')] }), true, all),
    ).toBe(true)
  })
})

describe('the handover request’s evidence', () => {
  it('sends the file IDs in order only for a Milestone that names files, and no preview without code', () => {
    const value = evidence({ files: [file(2), file(1)], preview: 'https://so-dat-ban.vercel.app', links: [link('DELIVERABLE')] })
    expect(evidenceBody(value, partsOf(['FILE', 'LINK'], false))).toEqual({
      links: [{ kind: 'DELIVERABLE', label: 'Báo cáo', url: 'https://docs.google.com/document/d/bao-cao' }],
      screenshotIds: [],
      fileIds: ['f2', 'f1'],
    })
    expect(evidenceBody(value, partsOf(['CODE'], false))).toMatchObject({ previewUrl: 'https://so-dat-ban.vercel.app' })
    expect(evidenceBody(value, partsOf(['CODE'], false))).not.toHaveProperty('fileIds')
    expect(evidenceBody({ ...value, noPreview: true, reason: ' Không có ' }, partsOf(['CODE'], false))).toMatchObject({
      noPreviewReason: 'Không có',
    })
  })
})
