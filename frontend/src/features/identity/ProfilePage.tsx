import { CircleAlert, Plus, Trash2 } from 'lucide-react'
import { headerCard } from '@/components/ui/card-surface'
import { useState, type FormEvent, type ReactNode } from 'react'
import { Link } from 'react-router'
import { z } from 'zod'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { usePollHealth } from '@/app/usePollHealth'
import { ErrorSummary } from '@/components/ErrorSummary'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { SkillPicker } from '@/components/SkillPicker'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatCalendarDate, formatDayMonthTime, formatMonthYear } from '@/lib/dates'
import { fieldMessage, serverFieldErrors, zodFieldErrors } from '@/lib/formErrors'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { ProfileTabs } from './ProfileTabs'
import { useProfile, useSaveProfile, type Profile, type ProfileRequest } from './profileApi'
import { VerifiedLine } from './VerifiedFacts'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

/** At most 20 Skills, 5 links, and 5 repositories (FR-4, AD-38). */
export const MAX_SKILLS = 20

export const MAX_LINKS = 5

export const MAX_REPOSITORIES = 5

const LINK = /^https:\/\/\S+$/

const REPOSITORY = /^(?:https:\/\/github\.com\/)?[A-Za-z0-9][A-Za-z0-9-]{0,38}\/[A-Za-z0-9._-]{1,100}?(?:\.git)?\/?$/

/** A link on its own line: a 44 px touch target on phones, at least 24 px from 768 px. */
const STANDALONE_LINK = 'inline-flex min-h-tap-min items-center underline-offset-4 md:min-h-6'

const schema = z.object({
  kind: z.enum(['INDIVIDUAL', 'BUSINESS']),
  displayName: z.string().trim().min(1, 'required').max(100, 'tooLong'),
  contactEmail: z
    .string()
    .trim()
    .max(254, 'tooLong')
    .refine((value) => value === '' || z.email().safeParse(value).success, 'email'),
  phone: z
    .string()
    .trim()
    .regex(/^(?:\+?(?:[0-9] ?){7,14}[0-9])?$/, 'format'),
  experience: z.string().trim().max(2000, 'tooLong'),
  yearsOfExperience: z
    .string()
    .trim()
    .regex(/^(?:\d{1,2})?$/, 'format')
    .refine((value) => value === '' || Number(value) <= 60, 'range'),
  skillIds: z.array(z.string()).max(MAX_SKILLS, 'tooLong'),
  links: z.array(z.string().trim().max(500, 'tooLong').regex(LINK, 'format')).max(MAX_LINKS, 'tooLong'),
  repositories: z.array(z.string().trim().regex(REPOSITORY, 'format')).max(MAX_REPOSITORIES, 'tooLong'),
  hideStudentDetails: z.boolean(),
})

type Values = z.input<typeof schema>

type Field =
  | 'displayName'
  | 'contactEmail'
  | 'phone'
  | 'experience'
  | 'yearsOfExperience'
  | 'skillIds'
  | 'links'
  | 'repositories'

const LABELS: Record<Field, string> = {
  displayName: t('screen.profile.typed.displayName'),
  contactEmail: t('screen.profile.typed.contactEmail'),
  phone: t('screen.profile.typed.phone'),
  experience: t('screen.profile.typed.experience'),
  yearsOfExperience: t('screen.profile.typed.years'),
  skillIds: t('screen.profile.typed.skills'),
  links: t('screen.profile.typed.links'),
  repositories: t('screen.profile.typed.repositories'),
}

/** A `catalog` refusal of the chosen Skills, in its own words. */
function skillRefusal(error: unknown): string | undefined {
  if (!(error instanceof ApiError)) {
    return undefined
  }
  const { reason, limit } = error.problem as { reason?: string; limit?: number }
  return reason === 'SKILL_INACTIVE' || reason === 'SKILL_LIMIT'
    ? t(`reason.catalog.${reason}` as MessageKey, { n: limit ?? MAX_SKILLS })
    : undefined
}

/**
 * ACC-1 (`/ho-so`, Story 19.3, FR-3, FR-4, FR-51, UX-DR90): the one profile of every account, whatever
 * role it holds in a Job. "Bạn tự nhập" is the form, saved with no approval: the display name,
 * individual or business, the contact email and phone, the experience, the years, Skills from the
 * Skill picker (UX-DR75), links marked "Tự khai", and showcased repositories, shown as links only.
 * "Đã xác minh" below is read-only: GitHub, LinkedIn, and the student status with the details declared at
 * verification. Until then GitHub reads "Chưa liên kết GitHub" with "Liên kết GitHub", and the other two read
 * "Chưa xác minh", each leading to ACC-2.
 */
export function ProfilePage() {
  usePageTitle(t('screen.profile.title'))
  const profile = useProfile()
  return (
    <Page width="reading">
      <div className={headerCard}>
        <PageHeading>{t('screen.profile.heading')}</PageHeading>
        <ProfileTabs />
      </div>
      <RegionState
        query={profile}
        skeleton={
          <div className="flex flex-col gap-4">
            {[0, 1, 2, 3].map((row) => (
              <Skeleton key={row} className="h-16 w-full" />
            ))}
          </div>
        }
      >
        {profile.data && (
          <>
            <Card as="section"
              aria-labelledby="typed-heading"
              className="flex flex-col gap-4"
            >
              <div className="flex flex-col gap-1">
                <h2 id="typed-heading" className="text-h3">
                  {t('screen.profile.typed.heading')}
                </h2>
                <p className="text-body-sm text-muted-foreground">{t('screen.profile.typed.lead')}</p>
              </div>
              <TypedForm profile={profile.data} />
            </Card>
            <VerifiedZone profile={profile.data} />
          </>
        )}
      </RegionState>
    </Page>
  )
}

function TypedForm({ profile }: { profile: Profile }) {
  const [values, setValues] = useState<Values>({
    kind: profile.kind,
    displayName: profile.displayName ?? '',
    contactEmail: profile.contactEmail ?? '',
    phone: profile.phone ?? '',
    experience: profile.experience ?? '',
    yearsOfExperience: profile.yearsOfExperience === undefined ? '' : String(profile.yearsOfExperience),
    skillIds: profile.skills.map((skill) => skill.id),
    links: profile.links,
    repositories: profile.repositories,
    hideStudentDetails: profile.hideStudentDetails,
  })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [summary, setSummary] = useState(false)
  const [savedAt, setSavedAt] = useState<string | null>(null)
  const save = useSaveProfile()
  const toasts = useToasts()
  const { offline } = usePollHealth()

  function set(field: keyof Values, value: Values[keyof Values]) {
    setValues((current) => ({ ...current, [field]: value }))
  }

  function validate(field: 'displayName' | 'contactEmail' | 'phone' | 'experience' | 'yearsOfExperience') {
    const result = schema.shape[field].safeParse(values[field])
    setErrors((current) => {
      const next = { ...current }
      if (result.success) {
        delete next[field]
      } else {
        next[field] = fieldMessage(result.error.issues[0]?.message ?? 'format')
      }
      return next
    })
  }

  function setItem(list: 'links' | 'repositories', index: number, value: string) {
    setValues((current) => ({ ...current, [list]: current[list].map((item, at) => (at === index ? value : item)) }))
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    // An empty row added and left blank is not a link or a repository.
    const result = schema.safeParse({
      ...values,
      links: values.links.filter((link) => link.trim() !== ''),
      repositories: values.repositories.filter((repository) => repository.trim() !== ''),
    })
    if (!result.success) {
      setErrors(zodFieldErrors(result.error))
      setSummary(true)
      return
    }
    const data = result.data
    const body: ProfileRequest = {
      displayName: data.displayName,
      kind: data.kind,
      contactEmail: data.contactEmail || undefined,
      phone: data.phone || undefined,
      experience: data.experience || undefined,
      yearsOfExperience: data.yearsOfExperience === '' ? undefined : Number(data.yearsOfExperience),
      skillIds: data.skillIds,
      links: data.links,
      repositories: data.repositories,
      hideStudentDetails: data.hideStudentDetails,
    }
    save.mutate(body, {
      onSuccess: () => {
        setErrors({})
        setSummary(false)
        setSavedAt(new Date().toISOString())
        toasts.success(t('screen.profile.typed.saved'))
      },
      onError: (error) => {
        const skills = skillRefusal(error)
        const fields = skills ? { skillIds: skills } : serverFieldErrors(error)
        setErrors(fields)
        setSummary(Object.keys(fields).length > 0)
        toasts.error(skills ?? problemMessage(error, { module: 'identity' }).text)
      },
    })
  }

  const listed = (Object.keys(LABELS) as Field[])
    .filter((field) => errors[field])
    .map((field) => ({ id: field, label: LABELS[field], message: errors[field] }))

  /** Marks the entry of a list that fails its pattern, and ties the list's message to it. */
  function entryError(list: 'links' | 'repositories', value: string) {
    const pattern = list === 'links' ? LINK : REPOSITORY
    const entry = value.trim()
    if (!errors[list] || entry === '' || pattern.test(entry)) {
      return {}
    }
    return { 'aria-invalid': true, 'aria-describedby': `${list}-error` }
  }

  return (
    <form noValidate onSubmit={submit} className="flex flex-col gap-5">
      {summary && listed.length > 0 && <ErrorSummary errors={listed} />}
      <fieldset className="flex min-w-0 flex-col gap-2">
        <legend className="mb-1 text-label">{t('screen.profile.typed.kind')}</legend>
        <div className="flex flex-wrap gap-3">
          {(['INDIVIDUAL', 'BUSINESS'] as const).map((kind) => (
            <label
              key={kind}
              className={cn(
                'flex min-h-tap-min md:min-h-control-compact cursor-pointer items-center gap-2 rounded-md border px-3',
                values.kind === kind ? 'border-primary bg-primary-soft' : 'border-border',
              )}
            >
              <input
                type="radio"
                name="kind"
                value={kind}
                checked={values.kind === kind}
                onChange={() => set('kind', kind)}
                className="size-5 accent-primary"
              />
              {t(kind === 'INDIVIDUAL' ? 'screen.profile.typed.individual' : 'screen.profile.typed.business')}
            </label>
          ))}
        </div>
      </fieldset>
      <FormField id="displayName" label={LABELS.displayName} error={errors.displayName}>
        <input
          {...fieldProps('displayName', errors.displayName)}
          aria-required="true"
          className={inputClass}
          value={values.displayName}
          maxLength={100}
          autoComplete="name"
          onChange={(event) => set('displayName', event.target.value)}
          onBlur={() => validate('displayName')}
        />
      </FormField>
      <FormField
        id="contactEmail"
        label={LABELS.contactEmail}
        helper={t('screen.profile.typed.contactHelper')}
        error={errors.contactEmail}
      >
        <input
          {...fieldProps('contactEmail', errors.contactEmail, t('screen.profile.typed.contactHelper'))}
          type="email"
          autoComplete="email"
          className={inputClass}
          value={values.contactEmail}
          onChange={(event) => set('contactEmail', event.target.value)}
          onBlur={() => validate('contactEmail')}
        />
      </FormField>
      <FormField id="phone" label={LABELS.phone} helper={t('screen.profile.typed.phoneHelper')} error={errors.phone}>
        <input
          {...fieldProps('phone', errors.phone, t('screen.profile.typed.phoneHelper'))}
          type="tel"
          autoComplete="tel"
          className={inputClass}
          value={values.phone}
          onChange={(event) => set('phone', event.target.value)}
          onBlur={() => validate('phone')}
        />
      </FormField>
      <FormField
        id="experience"
        label={LABELS.experience}
        helper={t('screen.profile.typed.experienceHelper')}
        error={errors.experience}
      >
        <textarea
          {...fieldProps('experience', errors.experience, t('screen.profile.typed.experienceHelper'))}
          className={cn(inputClass, 'min-h-32')}
          maxLength={2000}
          value={values.experience}
          onChange={(event) => set('experience', event.target.value)}
          onBlur={() => validate('experience')}
        />
      </FormField>
      <FormField id="yearsOfExperience" label={LABELS.yearsOfExperience} error={errors.yearsOfExperience}>
        <input
          {...fieldProps('yearsOfExperience', errors.yearsOfExperience)}
          className={cn(inputClass, 'md:max-w-40')}
          inputMode="numeric"
          maxLength={2}
          value={values.yearsOfExperience}
          onChange={(event) => set('yearsOfExperience', event.target.value.replace(/[^0-9]/g, ''))}
          onBlur={() => validate('yearsOfExperience')}
        />
      </FormField>
      <FormField id="skillIds" label={LABELS.skillIds} helper={t('screen.profile.typed.skillsHelper')} error={errors.skillIds}>
        <SkillPicker
          id="skillIds"
          value={values.skillIds}
          onChange={(skillIds) => set('skillIds', skillIds)}
          known={profile.skills}
          max={MAX_SKILLS}
          invalid={!!errors.skillIds}
          describedBy={['skillIds-helper', errors.skillIds ? 'skillIds-error' : null].filter(Boolean).join(' ')}
        />
      </FormField>
      <fieldset
        id="links"
        tabIndex={-1}
        aria-describedby={errors.links ? 'links-error' : undefined}
        className="flex min-w-0 flex-col gap-2 focus:outline-none"
      >
        <legend className="mb-1 text-label">{LABELS.links}</legend>
        <p className="text-caption text-muted-foreground">{t('screen.profile.typed.linksHelper')}</p>
        {values.links.map((link, index) => (
          <div key={index} className="flex items-start gap-2 md:items-center">
            {/* On phones "Tự khai" goes under the field, so the saved address keeps the width to be read. */}
            <div className="flex min-w-0 grow flex-col gap-1 md:flex-row md:items-center md:gap-2">
              <input
                aria-label={t('screen.profile.typed.linkN', { n: index + 1 })}
                type="url"
                className={inputClass}
                value={link}
                maxLength={500}
                placeholder="https://"
                onChange={(event) => setItem('links', index, event.target.value)}
                {...entryError('links', link)}
              />
              <SelfDeclared />
            </div>
            <Button
              type="button"
              variant="ghost"
              size="compact"
              aria-label={t('screen.profile.typed.removeLink', { n: index + 1 })}
              onClick={() => set('links', values.links.filter((_, at) => at !== index))}
            >
              <Trash2 aria-hidden="true" />
            </Button>
          </div>
        ))}
        {errors.links && <ListError id="links-error" message={errors.links} />}
        {values.links.length < MAX_LINKS && (
          <Button
            type="button"
            variant="secondary"
            size="compact"
            className="self-start"
            onClick={() => set('links', [...values.links, ''])}
          >
            <Plus aria-hidden="true" />
            {t('screen.profile.typed.addLink')}
          </Button>
        )}
      </fieldset>
      <fieldset
        id="repositories"
        tabIndex={-1}
        aria-describedby={errors.repositories ? 'repositories-error' : undefined}
        className="flex min-w-0 flex-col gap-2 focus:outline-none"
      >
        <legend className="mb-1 text-label">{LABELS.repositories}</legend>
        <p className="text-caption text-muted-foreground">{t('screen.profile.typed.repositoriesHelper')}</p>
        {values.repositories.map((repository, index) => (
          <div key={index} className="flex items-center gap-2">
            <input
              aria-label={t('screen.profile.typed.repositoryN', { n: index + 1 })}
              className={inputClass}
              value={repository}
              placeholder="chu-so-huu/ten-kho"
              onChange={(event) => setItem('repositories', index, event.target.value)}
              {...entryError('repositories', repository)}
            />
            <Button
              type="button"
              variant="ghost"
              size="compact"
              aria-label={t('screen.profile.typed.removeRepository', { n: index + 1 })}
              onClick={() => set('repositories', values.repositories.filter((_, at) => at !== index))}
            >
              <Trash2 aria-hidden="true" />
            </Button>
          </div>
        ))}
        {errors.repositories && <ListError id="repositories-error" message={errors.repositories} />}
        {values.repositories.length < MAX_REPOSITORIES && (
          <Button
            type="button"
            variant="secondary"
            size="compact"
            className="self-start"
            onClick={() => set('repositories', [...values.repositories, ''])}
          >
            <Plus aria-hidden="true" />
            {t('screen.profile.typed.addRepository')}
          </Button>
        )}
        {profile.repositories.length > 0 && (
          <ul className="flex flex-col gap-1 text-body-sm">
            {profile.repositories.map((repository) => (
              <li key={repository} className="break-all">
                <a
                  href={`https://github.com/${repository.split('/').map(encodeURIComponent).join('/')}`}
                  target="_blank"
                  rel="noopener noreferrer"
                  className={cn(STANDALONE_LINK, 'text-primary hover:underline')}
                >
                  github.com/{repository}
                </a>
              </li>
            ))}
          </ul>
        )}
      </fieldset>
      {profile.studentDetails && (
        <label className="flex cursor-pointer items-start gap-3">
          <input
            type="checkbox"
            role="switch"
            checked={values.hideStudentDetails}
            aria-describedby="hideStudentDetails-helper"
            onChange={(event) => set('hideStudentDetails', event.target.checked)}
            className="mt-0.5 size-5 shrink-0 accent-primary"
          />
          <span className="flex flex-col gap-0.5">
            <span className="text-body-sm">{t('screen.profile.typed.hideStudentDetails')}</span>
            <span id="hideStudentDetails-helper" className="text-caption text-muted-foreground">
              {t('screen.profile.typed.hideHelper')}
            </span>
          </span>
        </label>
      )}
      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" disabled={save.isPending || offline}>
          {save.isPending ? t('screen.profile.typed.saving') : t('screen.profile.typed.save')}
        </Button>
        {savedAt && (
          <p role="status" className="text-body-sm text-muted-foreground">
            {t('screen.profile.typed.savedAt', { time: formatDayMonthTime(savedAt) })}
          </p>
        )}
      </div>
    </form>
  )
}

/** A list's one error line, with the icon of a field's error (FormField). */
function ListError({ id, message }: { id: string; message: string }) {
  return (
    <p id={id} className="flex items-center gap-1 text-caption text-destructive">
      <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
      {message}
    </p>
  )
}

/** "Tự khai": what the person typed, which nothing checked. Muted text after the value, not a badge (DESIGN.md). */
function SelfDeclared() {
  return <span className="shrink-0 text-caption text-muted-foreground">{t('screen.profile.typed.selfDeclared')}</span>
}

/**
 * "Đã xác minh": one line per fact with its source. A GitHub account not linked reads "Chưa liên kết GitHub" with
 * "Liên kết GitHub"; a student status or LinkedIn not verified, or lapsed, reads "Chưa xác minh"; each leads to ACC-2.
 * Text only: no fact here is a control (AD-42).
 */
function VerifiedZone({ profile }: { profile: Profile }) {
  const { github, student } = profile.verified
  return (
    <Card as="section"
      aria-labelledby="verified-heading"
      className="flex flex-col gap-4"
    >
      <div className="flex flex-col gap-1">
        <h2 id="verified-heading" className="text-h3">
          {t('screen.profile.verified.heading')}
        </h2>
        <p className="text-body-sm text-muted-foreground">{t('screen.profile.verified.lead')}</p>
      </div>
      <dl className="flex flex-col divide-y divide-border">
        <FactRow label={t('screen.profile.verified.github')}>
          {github ? (
            <VerifiedLine
              fact={t('screen.person.fact.githubLogin', { login: github.login })}
              source={t('screen.person.fact.viaGITHUB', { month: formatMonthYear(github.since) })}
            />
          ) : (
            <div className="flex flex-wrap items-center gap-x-3">
              <span className="text-body-sm text-muted-foreground">{t('screen.profile.verified.githubNotLinked')}</span>
              <Link to="/ho-so/xac-minh" className={cn(STANDALONE_LINK, 'text-body-sm text-primary hover:underline')}>
                {t('screen.profile.verified.linkGithub')}
              </Link>
            </div>
          )}
        </FactRow>
        <FactRow label={t('screen.profile.verified.linkedin')}>
          <Unverified />
        </FactRow>
        <FactRow label={t('screen.profile.verified.student')}>
          <div className="flex flex-col gap-1.5">
            {student ? (
              <>
                <VerifiedLine
                  fact={t('screen.profile.verified.studentLine', { date: formatCalendarDate(student.validUntil) })}
                />
                <p className="text-caption wrap-anywhere text-muted-foreground">
                  {t('screen.profile.verified.methodSchoolEmail', {
                    school: student.school,
                    month: formatMonthYear(student.verifiedAt),
                  })}
                </p>
                {(student.name || student.major) && (
                  <ul className="flex flex-col gap-1 text-body-sm">
                    {student.name && <Declared label={t('screen.profile.verified.studentName')} value={student.name} />}
                    {student.major && (
                      <Declared label={t('screen.profile.verified.studentMajor')} value={student.major} />
                    )}
                  </ul>
                )}
              </>
            ) : (
              <Unverified />
            )}
          </div>
        </FactRow>
      </dl>
      <Link
        to="/ho-so/xac-minh"
        className={cn(STANDALONE_LINK, 'self-start text-body-sm text-primary hover:underline')}
      >
        {t('screen.profile.verified.manage')}
      </Link>
    </Card>
  )
}

function FactRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1 py-3 first:pt-0 last:pb-0 md:flex-row md:gap-4">
      <dt className="text-label md:w-40 md:shrink-0">{label}</dt>
      <dd className="min-w-0">{children}</dd>
    </div>
  )
}

/** "Chưa xác minh", in the neutral tone, leading to ACC-2. */
function Unverified() {
  return (
    <Link to="/ho-so/xac-minh" className={cn(STANDALONE_LINK, 'text-body-sm text-muted-foreground underline')}>
      {t('screen.profile.verified.unverified')}
    </Link>
  )
}

/** A detail declared at verification: "Khai khi xác minh". */
function Declared({ label, value }: { label: string; value: string }) {
  return (
    <li className="flex flex-wrap items-center gap-x-2 gap-y-1">
      <span className="text-muted-foreground">{label}:</span>
      <span className="wrap-anywhere">{value}</span>
      <span className="shrink-0 text-caption text-muted-foreground">{t('screen.profile.verified.declared')}</span>
    </li>
  )
}
