/** The route of a new Draft (CUS-6), where a Customer posts a Job and its one Product together (2026-12-02). */
export const NEW_JOB_PATH = '/cong-viec/moi'

/** `?tu-san-pham={productId}`: the new Draft starts as a copy of that Product's information (a follow-up). */
export const FOLLOW_UP_PARAM = 'tu-san-pham'

/** The route of a new Draft, as a follow-up that copies the Product `fromProductId` when one is given. */
export function newJobPath(fromProductId?: string): string {
  return fromProductId === undefined ? NEW_JOB_PATH : `${NEW_JOB_PATH}?${FOLLOW_UP_PARAM}=${fromProductId}`
}
