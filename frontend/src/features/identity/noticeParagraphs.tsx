import { t } from '@/i18n/t'

/** N-24's paragraphs, the same in the GitHub dialog and on PUB-7. Display only: nothing here records consent. */
export function GitHubNoticeParagraphs() {
  return (
    <>
      <p>{t('notice.github.body')}</p>
      <p>{t('notice.github.emails')}</p>
      <p>{t('notice.github.repository')}</p>
      <p>{t('notice.github.revokeYourself')}</p>
    </>
  )
}

/** N-26's paragraphs, the same in the school-email dialog and on PUB-7. */
export function StudentNoticeParagraphs() {
  return (
    <>
      <p>{t('notice.student.body')}</p>
      <p>{t('notice.student.kept')}</p>
      <p>{t('notice.student.locked')}</p>
      <p>{t('notice.student.public')}</p>
    </>
  )
}
