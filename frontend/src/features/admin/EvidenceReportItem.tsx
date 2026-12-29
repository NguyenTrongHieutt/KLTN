import { Undo2 } from 'lucide-react'
import { StatusBadge } from '@/components/ui/status-badge'
import { HandoverFileList } from '@/features/delivery/HandoverFileList'
import { HandoverLinkList } from '@/features/delivery/HandoverLinkList'
import { OutsideLink } from '@/features/delivery/OutsideLink'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { cn } from '@/lib/utils'
import type { EvidenceReport } from './disputeEvidenceApi'

/** On a phone the table has no header row in sight, so a stacked cell shows its column's name before its value. */
const CELL_LABEL = 'max-md:before:mr-2 max-md:before:text-muted-foreground max-md:before:content-[attr(data-label)]'

function mark(met: boolean | null | undefined) {
  if (met == null) {
    return t('screen.admin.disputes.evidence.unchecked')
  }
  return t(met ? 'screen.admin.disputes.evidence.met' : 'screen.admin.disputes.evidence.notMet')
}

/**
 * One handover as both Evidence Packages show it (FR-53, FR-84, AD-31, AD-40, Story 24.3b): the Dispute's "criteria"
 * tab and the Split Resolution's "Bàn giao" tab read the same view from the server and draw it here alike. Its caption
 * says when it was sent and, once decided, when; a round the System accepted when the check period ran out says so, as
 * its criteria then carry no mark of the Customer's. Its criteria come first, the Mentor's mark and note beside the Customer's; then what the handover carried, as the
 * Customer's Delivery Report shows it: the preview with its domain and N-11, or the Mentor's reason there is none; every
 * link with its kind ("Sản phẩm bàn giao" among them), label and domain, opening in a new tab without the opener
 * (AD-35); the files as downloads, never opened inline, with the line that vibefix scans none (R92, Story 26.4); and the images as thumbnails
 * opening `/api/v1/files/{fileId}`, each read audited by the server. Nothing a link names is ever fetched (AD-32). In a
 * Self-mentored Job's Dispute a handover names the member who handed it over ("Người bàn giao"), and one the Customer
 * returned carries the words "Khách hàng đã trả lại" with the Customer's reason, so the mark is a text, not a colour.
 */
export function EvidenceReportItem({ report }: { report: EvidenceReport }) {
  const reported = t(report.handedOverByName ? 'screen.admin.disputes.evidence.reportedMember' : 'screen.admin.disputes.evidence.reported')
  return (
    <li className="flex flex-col gap-2 rounded-md bg-muted p-3">
      <div className="flex flex-col gap-0.5">
        <p className="font-semibold">
          {t('screen.admin.disputes.evidence.report', {
            n: report.milestoneNumber,
            title: report.milestoneTitle,
            round: report.round,
          })}
        </p>
        <p className="text-caption text-muted-foreground">
          {[
            report.auto
              ? t('screen.admin.disputes.evidence.autoAccepted')
              : t(`screen.admin.disputes.evidence.reportStatus.${report.status}` as MessageKey),
            formatDayMonthTime(report.submittedAt),
            // FR-87: the handover's days late against the due date in force at its moment.
            report.daysLate != null && report.daysLate > 0
              ? t('screen.admin.disputes.evidence.daysLate', { n: report.daysLate })
              : '',
            report.decidedAt
              ? t('screen.admin.disputes.evidence.decidedAt', { time: formatDayMonthTime(report.decidedAt) })
              : '',
          ]
            .filter((part) => part !== '')
            .join(' · ')}
        </p>
        {/* A Self-mentored Job's handover is a member's: who handed it over, and that the Customer returned it. */}
        {report.handedOverByName && (
          <p className="text-caption">{t('screen.admin.disputes.evidence.handedOverBy', { name: report.handedOverByName })}</p>
        )}
        {report.returned && (
          <p className="flex flex-wrap items-baseline gap-x-2 text-caption">
            <StatusBadge tone="waiting">
              <Undo2 aria-hidden="true" className="size-3.5" />
              {t('screen.admin.disputes.evidence.returnedMark')}
            </StatusBadge>
            {report.returnReason && (
              <span className="wrap-anywhere whitespace-pre-line">
                {t('screen.admin.disputes.evidence.returnReason', { reason: report.returnReason })}
              </span>
            )}
          </p>
        )}
      </div>
      {/* Below 768 px each criterion stacks, and each mark says whose it is. */}
      <table className="w-full table-fixed text-left text-caption max-md:block">
        <thead className="max-md:sr-only">
          <tr>
            <th className="py-1 pr-2 font-semibold">{t('screen.admin.disputes.evidence.criterion')}</th>
            <th className="py-1 pr-2 font-semibold">{reported}</th>
            <th className="py-1 font-semibold">{t('screen.admin.disputes.evidence.checked')}</th>
          </tr>
        </thead>
        <tbody className="max-md:block">
          {report.criteria.map((criterion) => (
            <tr key={criterion.criterionId} className="border-t border-border align-top max-md:flex max-md:flex-col max-md:py-1">
              <td className="py-1 pr-2 wrap-anywhere max-md:py-0.5 max-md:font-semibold">
                {criterion.number}. {criterion.statement}
              </td>
              <td data-label={reported} className={cn('py-1 pr-2 wrap-anywhere max-md:py-0.5', CELL_LABEL)}>
                {mark(criterion.reportedMet)}
                {criterion.reportNote ? ` · ${criterion.reportNote}` : ''}
              </td>
              <td data-label={t('screen.admin.disputes.evidence.checked')} className={cn('py-1 wrap-anywhere max-md:py-0.5', CELL_LABEL)}>
                {mark(criterion.customerMet)}
                {criterion.customerComment ? ` · ${criterion.customerComment}` : ''}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <ReportEvidence report={report} />
    </li>
  )
}

/** What the handover carried beside its criteria; nothing when it carried nothing. */
function ReportEvidence({ report }: { report: EvidenceReport }) {
  const { preview, noPreviewReason, links, images, files } = report
  if (!preview && !noPreviewReason && links.length === 0 && images.length === 0 && files.length === 0) {
    return null
  }
  return (
    <div className="flex flex-col gap-2 border-t border-border pt-2 text-body-sm">
      <p className="text-label">{t('screen.admin.disputes.evidence.carried')}</p>
      {preview && (
        <div className="flex flex-col gap-0.5">
          <span className="text-caption font-semibold text-muted-foreground">
            {t('screen.admin.disputes.evidence.preview')}
          </span>
          <OutsideLink url={preview.url} domain={preview.domain} label={t('screen.admin.disputes.evidence.openPreview')} />
        </div>
      )}
      {noPreviewReason && (
        <p className="flex flex-col gap-0.5">
          <span className="text-caption font-semibold text-muted-foreground">
            {t('screen.admin.disputes.evidence.noPreviewReason')}
          </span>
          <span className="wrap-anywhere whitespace-pre-wrap">{noPreviewReason}</span>
        </p>
      )}
      {links.length > 0 && (
        <div className="flex flex-col gap-1">
          <span className="text-caption font-semibold text-muted-foreground">
            {t('screen.admin.disputes.evidence.links')}
          </span>
          <HandoverLinkList links={links} />
        </div>
      )}
      {files.length > 0 && (
        <div className="flex flex-col gap-1">
          <span className="text-caption font-semibold text-muted-foreground">
            {t('screen.admin.disputes.evidence.files')}
          </span>
          <HandoverFileList files={files} />
        </div>
      )}
      {images.length > 0 && (
        <div className="flex flex-col gap-1">
          <span className="text-caption font-semibold text-muted-foreground">
            {t('screen.admin.disputes.evidence.images')}
          </span>
          <ul className="grid grid-cols-2 gap-2 md:grid-cols-3">
            {images.map((image) => (
              <li key={image.fileId}>
                <a href={`/api/v1/files/${image.fileId}`} target="_blank" rel="noopener noreferrer">
                  <img
                    src={`/api/v1/files/${image.fileId}`}
                    alt={image.fileName}
                    className="aspect-video w-full rounded-md border border-border object-cover"
                  />
                </a>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  )
}
