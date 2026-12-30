import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { TermScope } from '@/components/TermHint'
import { Alert } from '@/components/ui/alert'
import { GitHubNoticeParagraphs, StudentNoticeParagraphs } from '@/features/identity/noticeParagraphs'
import { PrivacyCollected } from '@/features/shared/PrivacyCollected'
import { t } from '@/i18n/t'

/**
 * PUB-7: the current personal-data notice with its version number (NFR-9, N-10), then each verification's consent
 * notice (N-24, N-26) with its own version, to read only. The text is the draft awaiting the legal wording (OQ5);
 * acknowledgments record `notice.privacy.version`.
 */
export function PrivacyPage() {
  usePageTitle(t('screen.public.privacy.title'))

  return (
    <TermScope>
      <article className="mx-auto flex max-w-reading-max flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
        <div className="flex flex-col gap-2">
          <PageHeading>{t('screen.public.privacy.heading')}</PageHeading>
          <p className="text-body-sm text-muted-foreground">{t('screen.public.privacy.lead')}</p>
        </div>
        <div className="flex flex-col gap-1">
          <p className="text-label font-semibold">
            {t('notice.privacy.versionLine', { version: t('notice.privacy.version') })}
          </p>
          <p className="text-caption text-muted-foreground">{t('notice.privacy.effective')}</p>
        </div>
        <section className="flex flex-col gap-2">
          <h2 className="text-h2">{t('notice.privacy.collectedHeading')}</h2>
          <PrivacyCollected />
        </section>
        <section className="flex flex-col gap-2">
          <h2 className="text-h2">{t('notice.privacy.purposeHeading')}</h2>
          <p className="text-body-sm">{t('notice.privacy.purpose')}</p>
        </section>
        <section className="flex flex-col gap-2">
          <h2 className="text-h2">{t('notice.privacy.retentionHeading')}</h2>
          <p className="text-body-sm">{t('notice.privacy.retention')}</p>
        </section>
        <section className="flex flex-col gap-2">
          <h2 className="text-h2">{t('notice.privacy.rightsHeading')}</h2>
          <p className="text-body-sm">{t('notice.privacy.rights')}</p>
        </section>
        {/* The line about this notice stands with it, before the consent notices, which carry versions of their own. */}
        <Alert tone="info">
          <p>{t('notice.privacy.changes')}</p>
        </Alert>
        <section className="flex flex-col gap-2 text-body-sm">
          <h2 className="text-h2">{t('notice.github.title')}</h2>
          <p className="text-caption text-muted-foreground">
            {t('notice.github.versionLine', { version: t('notice.github.version') })}
          </p>
          <GitHubNoticeParagraphs />
        </section>
        <section className="flex flex-col gap-2 text-body-sm">
          <h2 className="text-h2">{t('notice.student.title')}</h2>
          <p className="text-caption text-muted-foreground">
            {t('notice.student.versionLine', { version: t('notice.student.version') })}
          </p>
          <StudentNoticeParagraphs />
        </section>
      </article>
    </TermScope>
  )
}
