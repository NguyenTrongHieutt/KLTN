import { useMyJobs } from '@/features/job/jobRoleApi'
import { t } from '@/i18n/t'
import type { TodoItem } from './api'
import { todoContextParts } from './texts'

/**
 * The context line above a to-do's action sentence, in the strip and on CUS-1 (UX-DR88): "{job} · Bạn là {role}",
 * "{job}", or "Tài khoản" for the account's own. A long title is cut on its own line; the role is never cut.
 */
export function TodoContext({ todo }: { todo: TodoItem }) {
  const jobs = useMyJobs()
  if (!todo.jobId) {
    return <span className="block text-caption text-muted-foreground">{t('screen.shared.todo.account')}</span>
  }
  const { job, youAre } = todoContextParts(todo, jobs.data)
  if (!job && !youAre) {
    return null
  }
  return (
    <span className="flex min-w-0 flex-wrap gap-x-1 text-caption text-muted-foreground">
      {job && (
        <span className="max-w-full truncate" title={job}>
          {job}
        </span>
      )}
      {youAre && <span>{job ? ` · ${youAre}` : youAre}</span>}
    </span>
  )
}
