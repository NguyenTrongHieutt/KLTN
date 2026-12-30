import { Dialog } from '@base-ui/react/dialog'
import { CircleAlert, FileText, X } from 'lucide-react'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState, type ChangeEvent, type FormEvent, type ReactNode } from 'react'
import { Link, Navigate, useLocation, useNavigate, useParams, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { SkillPicker } from '@/components/SkillPicker'
import { TermHint } from '@/components/TermHint'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { useGitHubLink } from '@/features/identity/githubApi'
import { useSession } from '@/features/identity/useSession'
import { useProduct, type Product, type Tool } from '@/features/product/productApi'
import { TOOLS } from '@/features/product/productText'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { serverFieldErrors } from '@/lib/formErrors'
import { formatCalendarDate } from '@/lib/dates'
import { formatSize } from '@/lib/fileSize'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { MERGE_BRANCH_PARAM, MERGE_CODE_PARAM, mergeBranch } from './closure/finalMergeApi'
import { CONTINUE_PARAM, FOLLOW_UP_PARAM } from './newJobRoute'
import {
  BUDGETS,
  JOB_TYPES,
  WANTED_OBJECTS,
  useAddScreenshot,
  useJob,
  usePublishJob,
  useRemoveScreenshot,
  useSaveJob,
  useSkillSuggestions,
  type Budget,
  type Job,
  type JobDraft,
  type JobType,
  type WantedObject,
} from './jobApi'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card, CardHeader } from '@/components/ui/card'
import { fetchSkillSuggestions, linkAdvised } from './link/linkApi'
import { RepositoryLinkPanel } from './link/RepositoryLinkPanel'

/** The version of notice N-34 this form shows; the server checks it and the Job keeps it (FR-85). */
const SELF_MENTORED_NOTICE_VERSION = t('screen.job.form.selfMentored.noticeVersion')

/** The answers publishing needs besides the title, in the order CUS-6 asks them (FR-9). */
const REQUIRED = ['problem', 'expected', 'appUsers', 'jobTypes', 'budget', 'deadline'] as const

type Required = (typeof REQUIRED)[number]

/** What each unanswered question says at its own field, beside the one list of them above the buttons. */
const MISSING_AT_FIELD: Record<Required, MessageKey> = {
  problem: 'form.required',
  expected: 'form.required',
  appUsers: 'form.required',
  jobTypes: 'screen.job.form.jobTypesRequired',
  budget: 'screen.job.form.budgetRequired',
  deadline: 'screen.job.form.deadlineRequired',
}

function missingAnswers(values: FormValues): Required[] {
  return REQUIRED.filter((field) => {
    const value = values[field]
    return Array.isArray(value) ? value.length === 0 : value.trim() === ''
  })
}

function missingText(fields: string[]): string {
  const labels = fields
    .filter((field): field is Required => (REQUIRED as readonly string[]).includes(field))
    .map((field) => t(`screen.job.form.missing${field.charAt(0).toUpperCase()}${field.slice(1)}` as MessageKey))
  return t('screen.job.form.publishMissing', { fields: labels.join(', ') })
}

/** The Product step's values, before they are sent (`JobProductRequest`). */
interface ProductValues {
  name: string
  description: string
  tools: Tool[]
  demoUrl: string
}

type ProductField = keyof ProductValues

type ProductErrors = Partial<Record<ProductField, string>>

/** The Product step's fields in the order they sit in the form, which is the order an error takes focus. */
const PRODUCT_FIELDS: ProductField[] = ['name', 'description', 'tools', 'demoUrl']

/** The demo address the server accepts (`JobProductRequest.demoUrl`): `https://` and no space. */
const DEMO_PATTERN = /^https:\/\/\S+$/

/** What is wrong in the Product step, field by field: a name, a description, one AI tool at least, a valid demo address. */
function productErrors(product: ProductValues): ProductErrors {
  const errors: ProductErrors = {}
  if (product.name.trim() === '') {
    errors.name = t('form.required')
  }
  if (product.description.trim() === '') {
    errors.description = t('form.required')
  }
  if (product.tools.length === 0) {
    errors.tools = t('screen.job.form.product.toolsRequired')
  }
  const demo = product.demoUrl.trim()
  if (demo !== '' && !DEMO_PATTERN.test(demo)) {
    errors.demoUrl = t('screen.job.form.product.demoFormat')
  }
  return errors
}

/** What a failed save says: the Draft limit by its own sentence (`429 RATE_LIMITED` / `PRODUCT_LIMIT`), else the usual one. */
function saveProblem(error: unknown): string {
  if (error instanceof ApiError && error.problem.reason === 'PRODUCT_LIMIT') {
    return t('reason.job.PRODUCT_LIMIT')
  }
  return problemMessage(error, { module: 'job' }).text
}

/** The values CUS-6 edits, before they are sent. */
interface FormValues {
  product: ProductValues
  title: string
  problem: string
  expected: string
  appUsers: string
  doneCheck: string
  jobTypes: JobType[]
  skillIds: string[]
  budget: Budget | ''
  deadline: string
  /** "Bạn muốn nhận gì?": a hint for the Agreement; an Assessment sends its own fixed answer instead. */
  wantedObjects: WantedObject[]
  /** "Tôi tự hướng dẫn" (FR-85): a Self-mentored Job, which a Draft may choose and drop freely. */
  selfMentored: boolean
}

/**
 * CUS-6 (`/cong-viec/moi`, `/cong-viec/{jobId}/sua`, FR-9, UX-DR66; changed 2026-12-02): the Draft and its one Product are
 * saved together, with no GitHub repository and no GitHub account. The form asks "Sản phẩm của bạn" first (name,
 * description, AI tools, optional demo address), then the guided questions with their examples, the Job Types or
 * "Chưa rõ — đánh giá trước", the Skills, the budget range, the deadline, screenshots, and "Bạn muốn nhận gì?" (a hint
 * for the Agreement). Every Job Type can be chosen (no scan gates it, 2026-11-12). "Lưu nháp" keeps a Draft; "Đăng
 * tin" saves it, shows N-3, and publishes it as a Job Post (J1), landing on JOB-1; publishing a normal Job asks for no
 * GitHub account. While the platform offers Self-mentored Jobs, the form asks "Ai hướng dẫn công việc này?"
 * (UX-DR120): choosing "Tôi tự hướng dẫn" shows N-34 with its checkbox, and "Đăng tin" then puts the Job in
 * Agreement (J11) with the Customer as its Mentor (FR-85). "Liên kết kho GitHub (không bắt buộc)" sits before the choice of who guides, as a part of the Job (Story 26.5): it opens once the Draft is saved.
 */
export function JobFormPage() {
  const { jobId } = useParams()
  const { search } = useLocation()
  const job = useJob(jobId)
  usePageTitle(t(jobId ? 'screen.job.form.editTitle' : 'screen.job.form.newTitle'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  return (
    <Page width="reading">
      {jobId ? (
        <RegionState query={job} skeleton={<Skeleton className="h-96 w-full" />}>
          {job.data && <DraftOnly key={job.data.id} job={job.data} />}
        </RegionState>
      ) : (
        <NewForm key={search} />
      )}
    </Page>
  )
}

/**
 * CUS-6 edits a Draft only, and the server refuses a save of any other Job (`JOB_NOT_DRAFT`): an old address or the
 * Back button lands on the Job's page instead. Decided once, when the form opens, because "Đăng tin" moves the Job out
 * of Draft while the form is still shown and makes its own way there.
 */
function DraftOnly({ job }: { job: Job }) {
  const [published] = useState(() => job.state !== 'DRAFT')
  return published ? <Navigate to={`/cong-viec/${job.id}`} replace /> : <EditForm job={job} />
}

/**
 * A saved Draft: the Product step is filled from its Product, read again when the form opens (a cached copy may be
 * older than the last save). Right after a new Draft's first save, a Draft with no Skill yet starts with the suggested
 * ones (`state.suggestSkills`); they are saved only when the Customer saves, and not suggested again later.
 */
function EditForm({ job }: { job: Job }) {
  const product = useProduct(job.productId)
  const fresh = (useLocation().state as { suggestSkills?: boolean } | null)?.suggestSkills === true
  const noSkills = fresh && job.skills.length === 0
  const suggestions = useSkillSuggestions(noSkills ? job.productId : undefined)
  if (product.isError && isNotFound(product.error)) {
    return <NotFoundScreen />
  }
  const ready = product.data && product.isFetchedAfterMount && (!noSkills || !suggestions.isPending)
  const suggested = noSkills ? (suggestions.data ?? []) : []
  return (
    <RegionState query={product} skeleton={<Skeleton className="h-96 w-full" />}>
      {ready && product.data ? (
        <JobForm
          job={job}
          initial={fromJob(job, product.data, suggested.map((skill) => skill.id))}
          known={[
            ...job.skills,
            ...suggested.map((skill) => ({ id: skill.id, name: skill.name, active: true })),
          ]}
          // Display only: `continuesFromJobId` is sent by the first save alone.
          continues={
            job.continuesFrom
              ? { jobId: job.continuesFrom.jobId, title: job.continuesFrom.title, productName: job.continuesFrom.productName }
              : undefined
          }
        />
      ) : (
        // A cached Product is read again, and a new Draft's Skills are suggested, before the form opens.
        <Skeleton className="h-96 w-full" />
      )}
    </RegionState>
  )
}

/**
 * A new Draft: nothing is saved yet, so there is no Product to suggest Skills from. With `?tu-san-pham={productId}` the
 * Product step starts as a copy of that Product (a follow-up); the Draft still gets a new Product of its own. With
 * `?tiep-noi={jobId}` (Story 26.9, "Đăng công việc tiếp nối") the Draft continues that earlier Job: the Product step
 * starts as a copy of the earlier Job's Product, a note names the Job, and the first save sends `continuesFromJobId`.
 * An earlier Job that cannot be read shows its error, never a silent blank form; one that is not Closed shows why it
 * cannot be continued yet, with the way back to its Product, and no form.
 */
function NewForm() {
  const [params] = useSearchParams()
  const continuing = params.get(CONTINUE_PARAM) ?? undefined
  const earlier = useJob(continuing)
  const from = continuing !== undefined ? earlier.data?.productId : (params.get(FOLLOW_UP_PARAM) ?? undefined)
  const source = useProduct(from)
  // FR-38: "Đăng công việc ghép mã" from a failed Final Merge asks a Mentor to merge that code.
  const mergeCode = params.has(MERGE_CODE_PARAM)
  // Story 26.8 Tier 2: beside a branch that is ready in a repository linked at the end, the post names that branch.
  const pushedBranch = mergeBranch(params.get(MERGE_BRANCH_PARAM))
  if (continuing !== undefined) {
    // The earlier Job, then its Product: either read failing says so, with a retry.
    if (!earlier.data) {
      return (
        <RegionState query={earlier} skeleton={<Skeleton className="h-96 w-full" />}>
          {null}
        </RegionState>
      )
    }
    if (earlier.data.state !== 'CLOSED') {
      return <ContinueNotClosed job={earlier.data} />
    }
    if (!source.data) {
      return (
        <RegionState query={source} skeleton={<Skeleton className="h-96 w-full" />}>
          {null}
        </RegionState>
      )
    }
  } else if (from !== undefined && source.isPending) {
    return (
      <RegionState query={source} skeleton={<Skeleton className="h-96 w-full" />}>
        {null}
      </RegionState>
    )
  }
  // A Product that cannot be read only leaves the step empty: the copy is a convenience, not a requirement.
  const copy = source.data
  const blank = empty()
  const start = copy ? { ...blank, product: productValues(copy) } : blank
  return (
    <JobForm
      initial={mergeCode ? mergingCode(start, pushedBranch) : start}
      known={[]}
      // One note: the follow-up's own note already says the Product was copied.
      copiedFrom={continuing !== undefined ? undefined : copy?.name}
      continues={earlier.data ? { jobId: earlier.data.id, title: earlier.data.title, productName: earlier.data.productName } : undefined}
    />
  )
}

/** A Job that is not Closed cannot be continued yet (`reason.job.JOB_NOT_CLOSED`): no form, and the way back to its Product. */
function ContinueNotClosed({ job }: { job: Job }) {
  return (
    <>
      <PageHeading>{t('screen.job.form.newTitle')}</PageHeading>
      <Alert tone="warning">
        <p className="wrap-anywhere">{t('screen.job.form.continueNotClosed', { title: job.title })}</p>
        <Link to={`/san-pham/${job.productId}`} className="w-fit font-semibold wrap-anywhere text-primary underline-offset-4 hover:underline">
          {t('screen.job.form.continueBack', { product: job.productName })}
        </Link>
      </Alert>
    </>
  )
}

function productValues(product: Product): ProductValues {
  return {
    name: product.name,
    description: product.description,
    tools: product.tools,
    demoUrl: product.demoUrl ?? '',
  }
}

function empty(): FormValues {
  return {
    product: { name: '', description: '', tools: [], demoUrl: '' },
    title: '',
    problem: '',
    expected: '',
    appUsers: '',
    doneCheck: '',
    jobTypes: [],
    skillIds: [],
    budget: '',
    deadline: '',
    wantedObjects: [],
    selfMentored: false,
  }
}

/**
 * CUS-6 pre-filled to merge a Job's finished code into the project (FR-38, Story 23.10c): the Customer took it
 * from the Intermediary Repository themselves, and asks a Mentor to merge it.
 */
function mergingCode(values: FormValues, branch?: string): FormValues {
  return {
    ...values,
    title: t('screen.closure.finalMerge.prefill.title'),
    // With a branch the code was copied: it lies in that branch of the Customer's repository, with a history of its own.
    problem: branch
      ? t('screen.closure.finalMerge.prefill.problemBranch', { branch })
      : t('screen.closure.finalMerge.prefill.problem'),
    expected: branch
      ? t('screen.closure.finalMerge.prefill.expectedBranch', { branch })
      : t('screen.closure.finalMerge.prefill.expected'),
    jobTypes: ['MODIFICATION'],
  }
}

function fromJob(job: Job, product: Product, suggestedSkillIds: string[]): FormValues {
  return {
    product: productValues(product),
    title: job.title,
    problem: job.problem ?? '',
    expected: job.expected ?? '',
    appUsers: job.appUsers ?? '',
    doneCheck: job.doneCheck ?? '',
    jobTypes: job.jobTypes,
    // A Draft with no Skill yet starts with the suggested ones; they are saved only when the Customer saves.
    skillIds: job.skills.length > 0 ? job.skills.map((skill) => skill.id) : suggestedSkillIds.slice(0, 10),
    budget: job.budget ?? '',
    deadline: job.deadline ?? '',
    wantedObjects: job.wantedObjects,
    selfMentored: job.selfMentored,
  }
}

function JobForm({
  job,
  initial,
  known,
  copiedFrom,
  continues,
}: {
  job?: Job
  initial: FormValues
  known: { id: string; name: string; active: boolean }[]
  /** The name of the Product the Product step was copied from (a follow-up), shown as a note. */
  copiedFrom?: string
  /**
   * The earlier Job the Draft continues, named in a note: from `?tiep-noi=` on a new Draft, where it is also sent as
   * `continuesFromJobId` on the first save, and from the saved Draft's own `continuesFrom`, where it is display only.
   */
  continues?: { jobId: string; title: string; productName: string }
}) {
  const [values, setValues] = useState(initial)
  const [titleMissing, setTitleMissing] = useState(false)
  const [productProblems, setProductProblems] = useState<ProductErrors>({})
  const [missing, setMissing] = useState<string[]>([])
  const [confirming, setConfirming] = useState(false)
  // N-34's own checkbox, asked again for each publication (FR-85).
  const [understood, setUnderstood] = useState(false)
  const [noticeMissing, setNoticeMissing] = useState(false)
  const notice = useRef<HTMLInputElement>(null)
  const gate = useRef<HTMLDivElement>(null)
  // The mode is offered while the platform has it on; the Draft's own choice decides nothing by itself.
  const session = useSession().data
  const offered = session?.selfMentoredJobs === true
  const selfMentored = offered && values.selfMentored
  // Leading a Self-mentored Job records the Customer as its Mentor, so GitHub must be linked (FR-80, FR-85).
  const gitHubLink = useGitHubLink(selfMentored)
  const needsGitHub = selfMentored && gitHubLink.data?.linked === false
  // A Draft that took the mode while it was on: saving or publishing it now makes it a normal Job, and the form says so.
  const modeOff = session !== undefined && !offered && job?.selfMentored === true
  const save = useSaveJob(job?.id)
  const publish = usePublishJob()
  const toasts = useToasts()
  const navigate = useNavigate()
  const ids = useId()
  const assessment = values.jobTypes.includes('ASSESSMENT')
  const queryClient = useQueryClient()
  // The Skills on screen as the last render left them, for what a link adds after an await.
  const skillsOnScreen = useRef(values.skillIds)
  useEffect(() => {
    skillsOnScreen.current = values.skillIds
  })
  const set = <K extends keyof FormValues>(key: K, value: FormValues[K]) => {
    setValues((current) => ({ ...current, [key]: value }))
    // An answered question leaves the list of unanswered ones.
    setMissing((current) => current.filter((field) => field !== key))
  }
  const errorFor = (field: Required) => (missing.includes(field) ? t(MISSING_AT_FIELD[field]) : undefined)
  const typesError = errorFor('jobTypes')
  const budgetError = errorFor('budget')
  const deadlineError = errorFor('deadline')
  const focusAnswer = (field: Required) => document.getElementById(`${ids}-${field}`)?.focus()
  // A change in the Product step clears that field's error: the next save or publish checks it again.
  const setProduct = <K extends ProductField>(key: K, value: ProductValues[K]) => {
    setValues((current) => ({ ...current, product: { ...current.product, [key]: value } }))
    setProductProblems((current) => ({ ...current, [key]: undefined }))
  }
  // Assessment never combines with another Job Type (FR-9).
  const toggleType = (type: JobType, checked: boolean) => {
    if (assessment && type !== 'ASSESSMENT' && checked) {
      // An Assessment's hint was the form's own ("Liên kết"), not the Customer's choice.
      set('wantedObjects', [])
    }
    if (!checked) {
      set('jobTypes', values.jobTypes.filter((other) => other !== type))
    } else {
      set('jobTypes', type === 'ASSESSMENT' ? ['ASSESSMENT'] : [...values.jobTypes.filter((other) => other !== 'ASSESSMENT'), type])
    }
  }
  const body = (): JobDraft => ({
    product: {
      name: values.product.name.trim(),
      description: values.product.description.trim(),
      tools: values.product.tools,
      demoUrl: values.product.demoUrl.trim() === '' ? undefined : values.product.demoUrl.trim(),
    },
    title: values.title.trim(),
    problem: values.problem,
    expected: values.expected,
    appUsers: values.appUsers,
    doneCheck: values.doneCheck,
    jobTypes: values.jobTypes,
    skillIds: values.skillIds,
    budget: values.budget === '' ? undefined : values.budget,
    deadline: values.deadline === '' ? undefined : values.deadline,
    // An Assessment delivers a link to its report, so it sends that answer itself (FR-9).
    wantedObjects: assessment ? ['LINK'] : values.wantedObjects,
    selfMentored,
    // Only the first save records the earlier Job; the server ignores it on a later save.
    continuesFromJobId: job === undefined ? continues?.jobId : undefined,
  })
  // R82: after a link in a Draft the Skills the repository's languages suggest are added as the first save adds them,
  // unsaved until "Lưu nháp"; none is removed, and a failed read adds nothing.
  const addSuggestedSkills = (productId: string) => {
    void fetchSkillSuggestions(queryClient, productId)
      .then((suggested) => {
        const room = Math.max(0, 10 - skillsOnScreen.current.length)
        const added = suggested
          .map((skill) => skill.id)
          .filter((id) => !skillsOnScreen.current.includes(id))
          .slice(0, room)
        if (added.length > 0) {
          setValues((current) => ({
            ...current,
            skillIds: [...current.skillIds, ...added.filter((id) => !current.skillIds.includes(id))],
          }))
          toasts.success(t('screen.job.link.skillsAdded', { n: added.length }), { keepErrors: true })
        }
      })
      .catch(() => undefined)
  }
  // After the dialog closes, so the field keeps the focus.
  const focusProductField = (field: ProductField) =>
    window.setTimeout(() => document.getElementById(`${ids}-product-${field === 'tools' ? 'tools-first' : field}`)?.focus())
  // The Product step first, then the title: shows each error at its field and puts focus on the first one.
  const checkSaveable = (): boolean => {
    const problems = productErrors(values.product)
    const titleBad = values.title.trim() === ''
    setProductProblems(problems)
    setTitleMissing(titleBad)
    const first = PRODUCT_FIELDS.find((field) => problems[field] !== undefined)
    if (first) {
      focusProductField(first)
    } else if (titleBad) {
      document.getElementById(`${ids}-title`)?.focus()
    }
    return first === undefined && !titleBad
  }
  // "Đăng tin": every answer first, then N-3 (FR-9, UX-DR8). A Self-mentored Job needs GitHub first (FR-85).
  const startPublish = () => {
    if (needsGitHub) {
      gate.current?.focus()
      return
    }
    if (!checkSaveable()) {
      return
    }
    const unanswered = missingAnswers(values)
    setMissing(unanswered)
    const unread = selfMentored && !understood
    setNoticeMissing(unread)
    if (unanswered.length === 0 && !unread) {
      setConfirming(true)
    } else if (unanswered.length === 0) {
      notice.current?.focus()
    } else {
      focusAnswer(unanswered[0])
    }
  }
  // Going to GitHub (the gate, the Source App's install) leaves the page: the Draft is saved first, as "Lưu nháp" does,
  // so nothing typed or added is lost on the way, and the browser stays when the save is refused.
  const saveBeforeLeaving = async (): Promise<boolean> => {
    if (!job || job.state !== 'DRAFT') {
      return true
    }
    if (!checkSaveable()) {
      toasts.error(t('screen.job.link.saveBlocked'))
      return false
    }
    try {
      await save.mutateAsync(body())
      toasts.success(t('screen.job.form.saved'))
      return true
    } catch (error) {
      showSaveProblem(error)
      return false
    }
  }
  // A failed save: the Draft limit and the server's own field errors say what to fix, else the usual sentence.
  const showSaveProblem = (error: unknown) => {
    const fields = serverFieldErrors(error)
    const reported: ProductErrors = {}
    for (const field of PRODUCT_FIELDS) {
      const message = fields[`product.${field}`]
      if (message) {
        reported[field] = message
      }
    }
    const first = PRODUCT_FIELDS.find((field) => reported[field] !== undefined)
    if (first) {
      setProductProblems(reported)
      focusProductField(first)
    }
    toasts.error(saveProblem(error))
  }
  const confirmPublish = async () => {
    let id: string
    try {
      id = await save.mutateAsync(body())
    } catch (error) {
      setConfirming(false)
      showSaveProblem(error)
      return
    }
    try {
      await publish.mutateAsync({ jobId: id, selfMentoredNoticeVersion: selfMentored ? SELF_MENTORED_NOTICE_VERSION : undefined })
      setConfirming(false)
      toasts.success(t(selfMentored ? 'screen.job.form.selfMentored.published' : 'screen.job.form.published'))
      void navigate(`/cong-viec/${id}`)
    } catch (error) {
      setConfirming(false)
      const problem = error instanceof ApiError ? error.problem : undefined
      if (problem?.reason === 'JOB_INCOMPLETE') {
        setMissing(problem.missing ?? [])
        const first = REQUIRED.find((field) => problem.missing?.includes(field))
        if (first) {
          // After the dialog closes, so the field keeps the focus.
          window.setTimeout(() => focusAnswer(first))
        }
      } else {
        const message = problemMessage(error, { module: 'job', action: t('screen.job.form.publishAction') })
        toasts.error(message.text, message.link)
      }
      if (!job) {
        void navigate(`/cong-viec/${id}/sua`, { replace: true })
      }
    }
  }
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!checkSaveable()) {
      return
    }
    save.mutate(
      body(),
      {
        onSuccess: (id) => {
          toasts.success(t('screen.job.form.saved'))
          if (!job) {
            void navigate(`/cong-viec/${id}/sua`, { replace: true, state: { suggestSkills: true } })
          }
        },
        onError: showSaveProblem,
      },
    )
  }
  return (
    <>
      <nav aria-label={t('screen.job.form.breadcrumbJobs')} className="text-caption text-muted-foreground">
        <Link
          to="/cong-viec"
          className="inline-flex min-h-tap-min items-center text-primary underline-offset-4 hover:underline md:min-h-6"
        >
          {t('screen.job.form.breadcrumbJobs')}
        </Link>{' '}
        / {t(job ? 'screen.job.form.editTitle' : 'screen.job.form.newTitle')}
      </nav>
      <div className="flex flex-col gap-1">
        <PageHeading>{t(job ? 'screen.job.form.editTitle' : 'screen.job.form.newTitle')}</PageHeading>
        <p className="text-body-sm text-muted-foreground">
          {t(selfMentored ? 'screen.job.form.selfMentored.lead' : 'screen.job.form.lead')}
        </p>
      </div>
      {continues && (
        <p role="note" className="rounded-md bg-muted p-3 text-body-sm wrap-anywhere">
          {t('screen.job.form.continues', { title: continues.title, product: continues.productName })}
        </p>
      )}
      <form onSubmit={submit} className="flex flex-col gap-6" noValidate>
        <ProductStep
          idPrefix={`${ids}-product`}
          values={values.product}
          errors={productProblems}
          onChange={setProduct}
          copiedFrom={copiedFrom}
          selfMentored={selfMentored}
        />

        <Card as="section" aria-labelledby={`${ids}-need`} className="flex flex-col gap-4">
          <CardHeader id={`${ids}-need`} title={t('screen.job.form.needHeading')} />
          <Question
            id={`${ids}-title`}
            label={t('screen.job.form.titleLabel')}
            example={t('screen.job.form.titleExample')}
            error={titleMissing ? t('screen.job.form.titleRequired') : undefined}
          >
            {(props) => (
              <input
                {...props}
                type="text"
                maxLength={120}
                value={values.title}
                onChange={(event) => {
                  set('title', event.target.value)
                  setTitleMissing(false)
                }}
                className={inputClass}
              />
            )}
          </Question>
          <TextQuestion
            id={`${ids}-problem`}
            field="problem"
            values={values}
            set={set}
            max={2000}
            error={errorFor('problem')}
          />
          <TextQuestion
            id={`${ids}-expected`}
            field="expected"
            values={values}
            set={set}
            max={2000}
            error={errorFor('expected')}
          />
          <TextQuestion
            id={`${ids}-appUsers`}
            field="appUsers"
            values={values}
            set={set}
            max={1000}
            error={errorFor('appUsers')}
          />
          <TextQuestion id={`${ids}-doneCheck`} field="doneCheck" values={values} set={set} max={1000} />

          <fieldset className="flex flex-col gap-2.5" aria-describedby={typesError ? `${ids}-jobTypes-error` : undefined}>
            <legend className="mb-1 text-label font-semibold">{t('screen.job.form.jobTypes')}</legend>
            <div className="grid gap-2 sm:grid-cols-3">
              {JOB_TYPES.map((type, index) => {
                const disabled = type !== 'ASSESSMENT' && assessment
                return (
                  <label
                    key={type}
                    className={cn(
                      'flex min-h-tap-min items-start gap-2 rounded-md border border-border bg-card p-3 text-body-sm md:min-h-control-compact',
                      values.jobTypes.includes(type) && 'border-primary',
                      disabled && 'opacity-60',
                    )}
                  >
                    <input
                      id={index === 0 ? `${ids}-jobTypes` : undefined}
                      type="checkbox"
                      className="mt-1"
                      aria-invalid={typesError ? true : undefined}
                      aria-describedby={typesError ? `${ids}-jobTypes-error` : undefined}
                      checked={values.jobTypes.includes(type)}
                      disabled={disabled}
                      onChange={(event) => toggleType(type, event.target.checked)}
                    />
                    <TermHint term={`jobType${type}`} />
                  </label>
                )
              })}
              {/* A row of its own: its explanation would otherwise stretch the two options beside it. */}
              <label
                className={cn(
                  'flex min-h-tap-min items-start gap-2 rounded-md border border-border bg-card p-3 text-body-sm sm:col-span-full md:min-h-control-compact',
                  assessment && 'border-primary',
                )}
              >
                <input
                  type="checkbox"
                  className="mt-1"
                  checked={assessment}
                  aria-describedby={`${ids}-notSure`}
                  onChange={(event) => set('jobTypes', event.target.checked ? ['ASSESSMENT'] : [])}
                />
                <span className="flex flex-col gap-0.5">
                  <span>{t('screen.job.form.notSure')}</span>
                  <span id={`${ids}-notSure`} className="text-caption text-muted-foreground">
                    {t('screen.job.form.notSureHint')}
                  </span>
                </span>
              </label>
            </div>
            {typesError && <FieldError id={`${ids}-jobTypes-error`}>{typesError}</FieldError>}
          </fieldset>

          <div className="flex flex-col gap-1.5">
            <label htmlFor={`${ids}-skills`} className="text-label font-semibold">
              {t('screen.job.form.skillsLabel')}
            </label>
            <p id={`${ids}-skillsHint`} className="text-caption text-muted-foreground">
              {t('screen.job.form.skillsHint')}
            </p>
            <SkillPicker
              id={`${ids}-skills`}
              value={values.skillIds}
              onChange={(skillIds) => set('skillIds', skillIds)}
              known={known}
              max={10}
              showHints
              describedBy={`${ids}-skillsHint ${ids}-skillsCount`}
            />
            <p id={`${ids}-skillsCount`} className="text-caption text-muted-foreground">
              {t('screen.job.form.skillsCount', { n: values.skillIds.length })}
            </p>
          </div>

          <div className="grid gap-4 sm:grid-cols-2">
            <div className="flex flex-col gap-1">
              <label htmlFor={`${ids}-budget`} className="text-label font-semibold">
                {t('screen.job.form.budgetLabel')}
              </label>
              <select
                id={`${ids}-budget`}
                value={values.budget}
                onChange={(event) => set('budget', event.target.value as Budget | '')}
                aria-describedby={`${ids}-budgetNote${budgetError ? ` ${ids}-budget-error` : ''}`}
                aria-invalid={budgetError ? true : undefined}
                className={inputClass}
              >
                <option value="">{t('screen.job.form.budgetNone')}</option>
                {BUDGETS.map((budget) => (
                  <option key={budget} value={budget}>
                    {t(`screen.job.form.budget${budget}` as MessageKey)}
                  </option>
                ))}
              </select>
              <p id={`${ids}-budgetNote`} className="text-caption text-muted-foreground">
                {t('screen.job.form.budgetNote')}
              </p>
              {budgetError && <FieldError id={`${ids}-budget-error`}>{budgetError}</FieldError>}
            </div>
            <div className="flex flex-col gap-1">
              <label htmlFor={`${ids}-deadline`} className="text-label font-semibold">
                {t('screen.job.form.deadlineLabel')}
              </label>
              <input
                id={`${ids}-deadline`}
                type="date"
                value={values.deadline}
                onChange={(event) => set('deadline', event.target.value)}
                aria-describedby={
                  [values.deadline && `${ids}-deadline-shown`, deadlineError && `${ids}-deadline-error`]
                    .filter(Boolean)
                    .join(' ') || undefined
                }
                aria-invalid={deadlineError ? true : undefined}
                className={inputClass}
              />
              {/* The native field writes the date in the browser's language: it is repeated as the product writes it. */}
              {values.deadline && (
                <p id={`${ids}-deadline-shown`} className="text-caption text-muted-foreground">
                  {t('screen.agreement.due', { date: formatCalendarDate(values.deadline) })}
                </p>
              )}
              {deadlineError && <FieldError id={`${ids}-deadline-error`}>{deadlineError}</FieldError>}
            </div>
          </div>

          <Screenshots job={job} />

          {assessment ? (
            // An Assessment delivers a link to its report, so there is nothing to choose: one fixed line, and `LINK` is sent.
            <div className="flex flex-col gap-1">
              <p className="text-label font-semibold">{t('screen.job.form.wantedTitle')}</p>
              <p className="text-body-sm">{t('screen.job.form.wantedAssessment')}</p>
            </div>
          ) : (
            <fieldset className="flex flex-col gap-2.5" aria-describedby={`${ids}-wantedHint`}>
              <legend className="mb-1 text-label font-semibold">{t('screen.job.form.wantedLabel')}</legend>
              <p id={`${ids}-wantedHint`} className="text-caption text-muted-foreground">
                {t('screen.job.form.wantedHint')}
              </p>
              <div className="grid gap-2 sm:grid-cols-3">
                {WANTED_OBJECTS.map((object) => (
                  <ChoiceTile
                    key={object}
                    checked={values.wantedObjects.includes(object)}
                    label={t(`screen.job.form.wanted${object}` as MessageKey)}
                    onChange={(checked) =>
                      set(
                        'wantedObjects',
                        checked
                          ? WANTED_OBJECTS.filter((other) => other === object || values.wantedObjects.includes(other))
                          : values.wantedObjects.filter((other) => other !== object),
                      )
                    }
                  />
                ))}
              </div>
            </fieldset>
          )}
        </Card>

        {job ? (
          <RepositoryLinkPanel
            job={job}
            returnTo={`/cong-viec/${job.id}/sua`}
            jobTypes={values.jobTypes}
            beforeLeave={saveBeforeLeaving}
            onLinked={job.state === 'DRAFT' ? addSuggestedSkills : undefined}
          />
        ) : (
          <LinkAfterSave advised={linkAdvised(values.jobTypes)} />
        )}

        {offered && (
          <Card>
            <fieldset className="flex flex-col gap-2">
              <legend className="mb-1 text-h3">{t('screen.job.form.selfMentored.question')}</legend>
              {([false, true] as const).map((own) => (
                <label
                  key={String(own)}
                  className={cn(
                    'flex min-h-tap-min cursor-pointer items-start gap-2 rounded-md border border-border bg-card p-3 text-body-sm md:min-h-control-compact',
                    values.selfMentored === own && 'border-primary',
                  )}
                >
                  <input
                    type="radio"
                    name={`${ids}-mode`}
                    className="mt-1"
                    checked={values.selfMentored === own}
                    onChange={() => {
                      set('selfMentored', own)
                      // The acknowledgement belongs to the choice just made: choosing again asks again.
                      setUnderstood(false)
                      setNoticeMissing(false)
                    }}
                  />
                  <span className="flex flex-col">
                    <span className="font-semibold">
                      {t(own ? 'screen.job.form.selfMentored.own' : 'screen.job.form.selfMentored.find')}
                    </span>
                    <span className="text-caption text-muted-foreground">
                      {t(own ? 'screen.job.form.selfMentored.ownHint' : 'screen.job.form.selfMentored.findHint')}
                    </span>
                  </span>
                </label>
              ))}
            </fieldset>
          </Card>
        )}

        {modeOff && <Alert tone="warning">{t('screen.job.form.selfMentored.off')}</Alert>}

        {needsGitHub && (
          <div ref={gate} tabIndex={-1}>
            {job ? (
              <GitHubGate
                action={t('screen.job.form.selfMentored.gateAction')}
                returnTo={`/cong-viec/${job.id}/sua`}
                keepsInput={job.state === 'DRAFT'}
                onLeave={saveBeforeLeaving}
              >
                {null}
              </GitHubGate>
            ) : (
              // A Draft not saved yet would be lost on the way to GitHub: it is saved first, as for the repository link.
              <Card as="section" aria-labelledby={`${ids}-gate`} className="flex flex-col gap-2">
                <CardHeader
                  id={`${ids}-gate`}
                  title={t('screen.githubGate.heading', { action: t('screen.job.form.selfMentored.gateAction') })}
                />
                <p className="text-body-sm">{t('screen.githubGate.why')}</p>
                <p className="text-body-sm text-muted-foreground">{t('screen.job.form.selfMentored.gateSaveFirst')}</p>
              </Card>
            )}
          </div>
        )}

        {selfMentored && !needsGitHub && (
          <Alert tone="info" title={t('screen.job.form.selfMentored.noticeTitle')}>
            <p>{t('screen.job.form.selfMentored.notice')}</p>
            <label className="mt-1 flex items-start gap-2">
              <input
                type="checkbox"
                className="mt-1"
                ref={notice}
                checked={understood}
                aria-invalid={noticeMissing || undefined}
                aria-describedby={noticeMissing ? `${ids}-noticeMissing` : undefined}
                onChange={(event) => {
                  setUnderstood(event.target.checked)
                  setNoticeMissing(false)
                }}
              />
              <span>{t('screen.job.form.selfMentored.understood')}</span>
            </label>
            {noticeMissing && (
              <p id={`${ids}-noticeMissing`} role="alert" className="text-destructive">
                {t('screen.job.form.selfMentored.noticeMissing')}
              </p>
            )}
          </Alert>
        )}

        <Alert tone="warning">
          <p>{t(selfMentored ? 'screen.job.form.selfMentored.confidentiality' : 'screen.job.form.confidentiality')}</p>
          <p>{t('screen.job.form.noCodeDuty')}</p>
        </Alert>

        {missing.length > 0 && (
          <p role="alert" className="text-body-sm text-destructive">
            {missingText(missing)}
          </p>
        )}
        <div className="flex flex-wrap justify-between gap-3">
          <Button type="submit" variant="secondary" disabled={save.isPending}>
            {t(save.isPending ? 'screen.job.form.saving' : 'screen.job.form.save')}
          </Button>
          <Button type="button" onClick={startPublish} disabled={save.isPending || publish.isPending}>
            {t('screen.job.form.publish')}
          </Button>
        </div>
      </form>
      <Dialog.Root open={confirming} onOpenChange={setConfirming}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup tone="warning">
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.job.form.publishTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <Dialog.Description render={<div />} className="flex flex-col gap-2 text-body-sm">
              <p>{t(selfMentored ? 'screen.job.form.selfMentored.confidentiality' : 'screen.job.form.confidentiality')}</p>
              {/* N-36 (R87): what the Customer gives the team outside GitHub is theirs to clean. */}
              <p>{t('screen.job.form.noCodeDuty')}</p>
            </Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.job.form.publishBack')}</Dialog.Close>
              <Button type="button" onClick={() => void confirmPublish()} disabled={save.isPending || publish.isPending}>
                {t(save.isPending || publish.isPending ? 'screen.job.form.publishing' : 'screen.job.form.publish')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
}

/**
 * "Liên kết kho GitHub (không bắt buộc)" on a Draft not saved yet (frame `CUS-6-lien-ket-tuy-chon`): the option is
 * offered, and the step opens once "Lưu nháp" gives the Draft its ID, because the link belongs to the saved Job.
 */
function LinkAfterSave({ advised }: { advised: boolean }) {
  const id = useId()
  return (
    <Card as="section" aria-labelledby={id} className="flex flex-col gap-2">
      <CardHeader id={id} title={t('screen.job.link.title')} description={t('screen.job.link.lead')} />
      {advised && <p className="text-body-sm font-semibold">{t('screen.job.link.advice')}</p>}
      <p className="text-body-sm text-muted-foreground">{t('screen.job.link.saveFirst')}</p>
    </Card>
  )
}

/** One option of a checkbox group, as a bordered tile (the Job Types, the AI tools, what to receive). */
function ChoiceTile({
  checked,
  label,
  onChange,
  id,
  describedBy,
}: {
  checked: boolean
  label: string
  onChange: (checked: boolean) => void
  id?: string
  describedBy?: string
}) {
  return (
    <label
      className={cn(
        'flex min-h-tap-min items-start gap-2 rounded-md border border-border bg-card p-3 text-body-sm md:min-h-control-compact',
        checked && 'border-primary',
      )}
    >
      <input
        id={id}
        type="checkbox"
        className="mt-1"
        checked={checked}
        aria-describedby={describedBy}
        onChange={(event) => onChange(event.target.checked)}
      />
      {label}
    </label>
  )
}

/**
 * "Sản phẩm của bạn", the first step of CUS-6 (2026-12-02): the name, the description, the AI tools used (one at least)
 * and an optional demo address. Saving the Draft creates this Product with it; no repository or GitHub account is asked.
 * In a Self-mentored Job (`selfMentored`) its texts name those who ask to join the Crew as its readers, not a Mentor.
 */
function ProductStep({
  idPrefix,
  values,
  errors,
  onChange,
  copiedFrom,
  selfMentored,
}: {
  idPrefix: string
  values: ProductValues
  errors: ProductErrors
  onChange: <K extends ProductField>(key: K, value: ProductValues[K]) => void
  copiedFrom?: string
  selfMentored: boolean
}) {
  const headingId = `${idPrefix}-heading`
  const toolsId = `${idPrefix}-tools`
  return (
    <Card as="section" aria-labelledby={headingId} className="flex flex-col gap-4">
      <CardHeader
        id={headingId}
        title={t('screen.job.form.product.heading')}
        description={t(selfMentored ? 'screen.job.form.product.leadSelfMentored' : 'screen.job.form.product.lead')}
      />
      {copiedFrom && (
        <p role="note" className="rounded-md bg-muted p-3 text-body-sm wrap-anywhere">
          {t('screen.job.form.product.copied', { name: copiedFrom })}
        </p>
      )}
      <Question id={`${idPrefix}-name`} label={t('screen.job.form.product.nameLabel')} error={errors.name}>
        {(props) => (
          <input
            {...props}
            type="text"
            maxLength={80}
            autoComplete="off"
            value={values.name}
            onChange={(event) => onChange('name', event.target.value)}
            className={inputClass}
          />
        )}
      </Question>
      <Question
        id={`${idPrefix}-description`}
        label={t('screen.job.form.product.descriptionLabel')}
        example={t('screen.job.form.product.descriptionHelper')}
        error={errors.description}
      >
        {(props) => (
          <textarea
            {...props}
            rows={3}
            maxLength={1000}
            value={values.description}
            onChange={(event) => onChange('description', event.target.value)}
            className={cn(inputClass, 'min-h-24')}
          />
        )}
      </Question>
      <fieldset
        className="flex flex-col gap-2"
        aria-describedby={`${toolsId}-helper${errors.tools ? ` ${toolsId}-error` : ''}`}
      >
        <legend className="mb-1 text-label font-semibold">{t('screen.job.form.product.toolsLabel')}</legend>
        <p id={`${toolsId}-helper`} className="text-caption text-muted-foreground">
          {t('screen.job.form.product.toolsHelper')}
        </p>
        <div className="grid gap-2 sm:grid-cols-3">
          {TOOLS.map((tool, index) => (
            <ChoiceTile
              key={tool}
              id={index === 0 ? `${idPrefix}-tools-first` : undefined}
              checked={values.tools.includes(tool)}
              label={t(`screen.product.tools.${tool}` as MessageKey)}
              describedBy={errors.tools ? `${toolsId}-error` : undefined}
              onChange={(checked) =>
                onChange('tools', checked ? [...values.tools, tool] : values.tools.filter((other) => other !== tool))
              }
            />
          ))}
        </div>
        {errors.tools && <FieldError id={`${toolsId}-error`}>{errors.tools}</FieldError>}
      </fieldset>
      <Question
        id={`${idPrefix}-demoUrl`}
        label={t('screen.job.form.product.demoLabel')}
        example={t(selfMentored ? 'screen.job.form.product.demoHelperSelfMentored' : 'screen.job.form.product.demoHelper')}
        error={errors.demoUrl}
      >
        {(props) => (
          <input
            {...props}
            type="url"
            inputMode="url"
            autoComplete="off"
            maxLength={300}
            value={values.demoUrl}
            onChange={(event) => onChange('demoUrl', event.target.value)}
            className={inputClass}
          />
        )}
      </Question>
    </Card>
  )
}

type ControlProps = {
  id: string
  'aria-describedby'?: string
  'aria-invalid'?: boolean
}

/** An error under its field: caption size with an icon (DESIGN.md Form field). */
function FieldError({ id, children }: { id: string; children: ReactNode }) {
  return (
    <p id={id} role="alert" className="flex items-center gap-1 text-caption text-destructive">
      <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
      {children}
    </p>
  )
}

/** One guided question: its label, its example for a non-technical reader, and its control. */
function Question({
  id,
  label,
  example,
  error,
  children,
}: {
  id: string
  label: string
  example?: string
  error?: string
  children: (props: ControlProps) => ReactNode
}) {
  const describedBy = [example ? `${id}-example` : null, error ? `${id}-error` : null].filter(Boolean).join(' ')
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-label font-semibold">
        {label}
      </label>
      {example && (
        <p id={`${id}-example`} className="text-caption text-muted-foreground">
          {example}
        </p>
      )}
      {children({
        id,
        'aria-describedby': describedBy || undefined,
        'aria-invalid': error ? true : undefined,
      })}
      {error && <FieldError id={`${id}-error`}>{error}</FieldError>}
    </div>
  )
}

function TextQuestion({
  id,
  field,
  values,
  set,
  max,
  error,
}: {
  id: string
  field: 'problem' | 'expected' | 'appUsers' | 'doneCheck'
  values: FormValues
  set: (key: 'problem' | 'expected' | 'appUsers' | 'doneCheck', value: string) => void
  max: number
  error?: string
}) {
  return (
    <Question
      id={id}
      label={t(`screen.job.form.${field}Label` as MessageKey)}
      example={t(`screen.job.form.${field}Example` as MessageKey)}
      error={error}
    >
      {(props) => (
        <textarea
          {...props}
          rows={3}
          maxLength={max}
          value={values[field]}
          onChange={(event) => set(field, event.target.value)}
          className={cn(inputClass, 'min-h-24')}
        />
      )}
    </Question>
  )
}

/** The screenshots of a saved Draft, with the N-4 reminder (FR-9, NFR-3). */
function Screenshots({ job }: { job?: Job }) {
  const ids = useId()
  return (
    <div className="flex flex-col gap-2">
      <p id={`${ids}-label`} className="text-label font-semibold">
        {t('screen.job.form.screenshotsLabel')}
      </p>
      {job ? (
        <ScreenshotUpload job={job} labelledBy={`${ids}-label`} />
      ) : (
        <p className="text-body-sm text-muted-foreground">{t('screen.job.form.saveFirst')}</p>
      )}
    </div>
  )
}

function ScreenshotUpload({ job, labelledBy }: { job: Job; labelledBy: string }) {
  const add = useAddScreenshot(job.id)
  const remove = useRemoveScreenshot(job.id)
  const toasts = useToasts()
  const input = useRef<HTMLInputElement>(null)
  const pick = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0]
    event.target.value = ''
    if (file) {
      add.mutate(file, { onError: (error) => toasts.error(problemMessage(error, { module: 'job' }).text) })
    }
  }
  return (
    <>
      <Card padding="none" dashed className="flex flex-col items-center gap-1.5 p-5 text-center">
        <input
          ref={input}
          type="file"
          accept="image/*,application/pdf"
          className="sr-only"
          aria-labelledby={labelledBy}
          onChange={pick}
        />
        <Button type="button" variant="secondary" onClick={() => input.current?.click()} disabled={add.isPending}>
          {t(add.isPending ? 'screen.job.form.uploading' : 'screen.job.form.choose')}
        </Button>
        <p className="text-caption text-muted-foreground">{t('screen.job.form.fileRule')}</p>
        <p className="text-caption text-warning">{t('screen.job.form.personalData')}</p>
      </Card>
      {job.screenshots.length > 0 && (
        <ul className="flex flex-col gap-2">
          {job.screenshots.map((shot) => (
            <li key={shot.fileId} className="flex items-center gap-3 rounded-md border border-border bg-card px-4 py-2.5">
              <FileText aria-hidden="true" className="size-5 shrink-0 text-muted-foreground" />
              <a
                href={shot.url}
                target="_blank"
                rel="noopener noreferrer"
                className="min-w-0 grow text-body-sm wrap-anywhere text-primary underline-offset-4 hover:underline"
              >
                {shot.fileName} · {formatSize(shot.sizeBytes)}
              </a>
              <Button
                type="button"
                variant="ghost"
                aria-label={t('screen.job.form.removeFile', { name: shot.fileName })}
                disabled={remove.isPending}
                onClick={() =>
                  remove.mutate(shot.fileId, {
                    onError: (error) => toasts.error(problemMessage(error, { module: 'job' }).text),
                  })
                }
              >
                {t('screen.job.form.remove')}
              </Button>
            </li>
          ))}
        </ul>
      )}
    </>
  )
}
