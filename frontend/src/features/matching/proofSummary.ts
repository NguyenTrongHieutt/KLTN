import { t } from '@/i18n/t'
import type { BidProof } from './applicationApi'

/** "{n} bằng chứng · {domain}": the proof count with the first item's domain, or the empty line (UX-DR100). */
export function proofSummary(proof: BidProof[]): string {
  if (proof.length === 0) {
    return t('screen.matching.proof.none')
  }
  const first = proof[0]
  return first.kind === 'LINK' && first.domain
    ? t('screen.matching.bid.proofFirst', { n: proof.length, domain: first.domain })
    : t('screen.matching.bid.proofCount', { n: proof.length })
}
