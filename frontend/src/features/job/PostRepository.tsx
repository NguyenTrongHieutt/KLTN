import { GitBranch } from 'lucide-react'
import type { JobPost } from './jobPostApi'
import { t } from '@/i18n/t'

/**
 * "Có kho GitHub" with the repository's languages, on a Job Post and on its card in "Tìm việc" (R85, FR-12; frames
 * `MEN-3-co-kho-github`, `MEN-3-khong-kho-github`). A Job Post never names the repository: only that there is one and the
 * languages GitHub gave at the link. Without a repository it says nothing about one.
 * @param compact the one-line form of a list card; the Job Post lists the languages as chips
 */
export function PostRepository({ repository, compact = false }: { repository?: JobPost['repository']; compact?: boolean }) {
  if (!repository) {
    return null
  }
  const languages = repository.languages
  if (compact) {
    return (
      <span className="flex flex-wrap items-center gap-1.5 text-caption wrap-anywhere">
        <GitBranch aria-hidden="true" className="size-4 shrink-0 text-primary" />
        <span className="font-semibold">{t('screen.jobPost.repository')}</span>
        {languages.length > 0 && <span className="text-muted-foreground">· {languages.join(', ')}</span>}
      </span>
    )
  }
  return (
    <div className="flex flex-col gap-1.5 text-body-sm">
      <p className="flex items-center gap-1.5 font-semibold">
        <GitBranch aria-hidden="true" className="size-4 shrink-0 text-primary" />
        {t('screen.jobPost.repository')}
      </p>
      {languages.length > 0 && (
        <ul aria-label={t('screen.jobPost.repositoryLanguages')} className="flex flex-wrap gap-1.5">
          {languages.map((language) => (
            <li key={language} className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
              {language}
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}
