import { useMyJobs } from '@/features/job/jobRoleApi'
import { t } from '@/i18n/t'
import type { TodoItem } from './api'
import { todoContextParts } from './texts'

/**
 * The context line above a to-do's action sentence, in the strip and on CUS-1 (UX-DR88): "{job} · Bạn là {role}",
 * "{job}", or "Tài khoản" for the account's own. On the phone the title takes up to two lines and the role its own,
 * with no "·" at its start; from 768 px they are one line of text. The role is never cut.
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
    <span className="block min-w-0 text-caption wrap-anywhere text-muted-foreground">
      {job && (
        <span className="line-clamp-2 md:inline" title={job}>
          {job}
        </span>
      )}
      {job && youAre && <span className="hidden md:inline"> · </span>}
      {youAre && <span className="block md:inline">{youAre}</span>}
    </span>
  )
}
