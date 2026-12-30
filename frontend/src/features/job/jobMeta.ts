import { t, type MessageKey } from '@/i18n/t'

function types(jobTypes: string[]): string {
  return jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(', ')
}

/**
 * "{Product} · {types}": the meta line of a Job screen's header, the same on every tab and for every role that reads the
 * Job Types (DESIGN.md, Job header). The Mentor's name stands in the side card "Thông tin công việc", labelled.
 */
export function jobMeta(job: { productName: string; jobTypes: string[] }): string {
  return `${job.productName} · ${types(job.jobTypes)}`
}
