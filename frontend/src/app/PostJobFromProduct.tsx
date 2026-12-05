import { Navigate, useLocation, useParams } from 'react-router'
import { FOLLOW_UP_PARAM, NEW_JOB_PATH } from '@/features/job/newJobRoute'

/**
 * The retired `/san-pham/{productId}/cong-viec-moi`: a Customer posts a Job and its Product together now, so the old
 * address opens the new form with that Product's information copied (`?tu-san-pham=`), and keeps its query string
 * (the merge-code marker of a failed Final Merge, for one).
 */
export function PostJobFromProduct() {
  const { productId } = useParams()
  const { search } = useLocation()
  const params = new URLSearchParams({ [FOLLOW_UP_PARAM]: productId ?? '' })
  new URLSearchParams(search).forEach((value, key) => params.append(key, value))
  return <Navigate replace to={{ pathname: NEW_JOB_PATH, search: `?${params.toString()}` }} />
}
