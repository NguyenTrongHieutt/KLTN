import { Search, X } from 'lucide-react'
import { useId, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Pager } from '@/components/Pager'
import { SkillPicker } from '@/components/SkillPicker'
import { categoryValue, splitSkillPickerValue } from '@/components/skillPickerValue'
import { TestTag } from '@/components/TestTag'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/ui/empty-state'
import { personPath } from '@/features/identity/personText'
import { useSession } from '@/features/identity/useSession'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatCalendarDayMonth, formatDayMonth, formatMonthYear } from '@/lib/dates'
import { cardInteractive, cardSurface } from '@/components/ui/card-surface'
import { useMatchMedia } from '@/lib/useMatchMedia'
import { cn } from '@/lib/utils'
import { isLive, useMyApplications } from '@/features/matching/applicationApi'
import { useMyCrewApplications } from '@/features/matching/crewApplicationApi'
import { useJobPostRecommendations, type RecommendedPost } from '@/features/matching/recommendationApi'
import { SignalChips } from '@/features/matching/SignalChips'
import { DeadlineChip } from '@/features/notification/DeadlineChip'
import { FindWorkGate } from './FindWorkGate'
import { KEYWORD_PARAM, MAX_KEYWORD, PAGE_PARAM, TOP_SEARCH_QUERY } from './findWorkUrl'
import { BUDGETS, JOB_TYPES, type Budget, type JobType } from './jobApi'
import {
  useCustomerRatings,
  useJobPosts,
  useLastJobPosts,
  type JobPostFilter,
  type JobPostSummary,
  type ListedPhase,
  type PostCustomerRating,
} from './jobPostApi'
import { PhaseBadge } from './PhaseBadge'
import { PostRepository } from './PostRepository'
import { needText, phaseText } from './phaseText'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

/** MEN-2's keyword and filters in the URL (UX-DR47, UX-DR72, UX-DR97): shareable, and kept by the back button. */
const PARAMS = {
  q: KEYWORD_PARAM,
  phase: 'tinh-trang',
  type: 'loai',
  skills: 'ky-nang',
  categories: 'nhom-ky-nang',
  budget: 'ngan-sach',
  within: 'han',
  page: PAGE_PARAM,
}

/** "Tình trạng" in the URL: the three phases of a Job that needs people (UX-DR97). */
const PHASE_SLUGS: Record<ListedPhase, string> = {
  FINDING_MENTOR: 'tim-nguoi-huong-dan',
  FINDING_CREW: 'tim-nhom',
  RECRUITING: 'tuyen-them',
}

const PHASES = Object.keys(PHASE_SLUGS) as ListedPhase[]

function readFilter(params: URLSearchParams): JobPostFilter {
  const list = (key: string) => (params.get(key) ?? '').split(',').filter((value) => value !== '')
  const q = (params.get(PARAMS.q) ?? '').trim().slice(0, MAX_KEYWORD)
  const phase = PHASES.find((value) => PHASE_SLUGS[value] === params.get(PARAMS.phase))
  const type = params.get(PARAMS.type)
  const budget = params.get(PARAMS.budget)
  const within = params.get(PARAMS.within)
  const page = Number.parseInt(params.get(PARAMS.page) ?? '1', 10)
  return {
    q: q === '' ? undefined : q,
    phase,
    type: JOB_TYPES.includes(type as JobType) ? (type as JobType) : undefined,
    skills: list(PARAMS.skills),
    categories: list(PARAMS.categories),
    budget: BUDGETS.includes(budget as Budget) ? (budget as Budget) : undefined,
    within: within === '14' ? 14 : within === '30' ? 30 : undefined,
    page: Number.isFinite(page) && page > 1 ? page - 1 : 0,
  }
}

function writeFilter(filter: JobPostFilter): URLSearchParams {
  const params = new URLSearchParams()
  if (filter.q) params.set(PARAMS.q, filter.q)
  if (filter.phase) params.set(PARAMS.phase, PHASE_SLUGS[filter.phase])
  if (filter.type) params.set(PARAMS.type, filter.type)
  if (filter.skills.length > 0) params.set(PARAMS.skills, filter.skills.join(','))
  if (filter.categories.length > 0) params.set(PARAMS.categories, filter.categories.join(','))
  if (filter.budget) params.set(PARAMS.budget, filter.budget)
  if (filter.within) params.set(PARAMS.within, String(filter.within))
  if (filter.page > 0) params.set(PARAMS.page, String(filter.page + 1))
  return params
}

/** Whether a filter other than the keyword is set. */
function filtered(filter: JobPostFilter): boolean {
  return !!(
    filter.phase ||
    filter.type ||
    filter.skills.length > 0 ||
    filter.categories.length > 0 ||
    filter.budget ||
    filter.within
  )
}

/**
 * MEN-2 Tìm việc (`/tim-viec`, FR-12, UX-DR47, UX-DR72, UX-DR97) for every user: the Jobs that need people, Open or
 * recruiting their Crew, 20 a page, newest first, or by relevance to a keyword that only Enter or "Tìm" runs; the
 * "Tình trạng" (phase), Job Type, Skill (Skills or whole Categories), budget, and deadline filters that apply at
 * once; all of it in the URL. Each row shows its phase, what it needs, and the Customer's kind, month joined and
 * Rating summary, and carries no action. Without GitHub linked, the GitHub gate stands in for all of it (X1).
 */
export function JobPostsPage() {
  usePageTitle(t('screen.jobPost.title'))
  const account = useSession().data?.account
  if (account && !account.capabilities.githubVerified) {
    return <FindWorkGate returnTo="/tim-viec" />
  }
  return <JobPostList />
}

function JobPostList() {
  const [params, setParams] = useSearchParams()
  const filter = readFilter(params)
  const posts = useJobPosts(filter)
  const last = useLastJobPosts()
  // "Đề xuất cho bạn" stands over the first page alone, and not beside a keyword or a filter it does not follow.
  const recommend =
    filter.q === undefined && filter.page === 0 && !filter.phase && !filter.type && !filter.budget && !filter.within
  const recommendations = useJobPostRecommendations({ skills: filter.skills, categories: filter.categories }, recommend)
  const update = (next: Partial<JobPostFilter>) => setParams(writeFilter({ ...filter, page: 0, ...next }), { replace: true })
  // Searching too fast keeps the earlier results on screen (UX-DR27).
  const limited = posts.error instanceof ApiError && posts.error.status === 429 ? posts.error : undefined
  const retryAfter = limited ? (limited.retryAfter ?? 60) : undefined
  const topSearch = useMatchMedia(TOP_SEARCH_QUERY)
  const results = (data: NonNullable<typeof posts.data>) => (
    // A new filter or page keeps the old results until its own arrive: they are faded, so the choice is seen to work.
    <div aria-busy={posts.isPlaceholderData} className={cn(posts.isPlaceholderData && 'opacity-60')}>
      <Results
        data={data}
        filter={filter}
        clearFilters={() =>
          update({ phase: undefined, type: undefined, skills: [], categories: [], budget: undefined, within: undefined })
        }
        clearAll={() => setParams(new URLSearchParams(), { replace: true })}
        go={(page) => setParams(writeFilter({ ...filter, page }))}
      />
    </div>
  )
  return (
    <Page>
      <PageHeading inNavigation>{t('screen.jobPost.heading')}</PageHeading>
      {/* From 768 px the top bar's field is this page's Search bar, so the panel holds the filters alone and the
          rate-limit message stands under it. Below that the top bar has no search, and the keyword is the panel's
          first row. It runs on Enter or "Tìm" only, since searching as one types would run into the search rate limit
          (UX-DR27, UX-DR47). */}
      <Card padding="none" className="flex flex-col divide-y divide-border">
        {!topSearch && (
          <SearchBar
            key={filter.q ?? ''}
            keyword={filter.q}
            retryAfter={retryAfter}
            search={(q) => update({ q })}
          />
        )}
        <Filters filter={filter} update={update} />
      </Card>
      {topSearch && retryAfter !== undefined && (
        <p role="status" className="text-body-sm text-warning">
          {t('screen.jobPost.tooFast', { seconds: retryAfter })}
        </p>
      )}
      <PhaseChips phase={filter.phase} choose={(phase) => update({ phase })} />
      {recommend && recommendations.data && recommendations.data.length > 0 && (
        <Recommended posts={recommendations.data} />
      )}
      {limited ? (
        last.data ? (
          results(last.data)
        ) : (
          // The wait is already said above the chips or in the Search bar: only the way to try again is left.
          <Button type="button" variant="secondary" className="w-fit" onClick={() => void posts.refetch()}>
            {t('state.retry')}
          </Button>
        )
      ) : (
        <RegionState query={posts} skeleton={<Skeleton className="h-64 w-full" />}>
          {posts.data && results(posts.data)}
        </RegionState>
      )}
    </Page>
  )
}

/**
 * The Search bar (UX-DR47): only Enter or "Tìm" runs it, "Tìm" waits for a keyword, input stops at
 * 100 characters, and "Xóa từ khóa" returns to the default view. Searching too fast replaces the
 * helper with the wait from `Retry-After`.
 */
function SearchBar({
  keyword,
  retryAfter,
  search,
}: {
  keyword: string | undefined
  retryAfter: number | undefined
  search: (q: string | undefined) => void
}) {
  const ids = useId()
  const [input, setInput] = useState(keyword ?? '')
  const submit = (event: FormEvent) => {
    event.preventDefault()
    const q = input.trim()
    if (q !== '') {
      search(q)
    }
  }
  return (
    <form role="search" onSubmit={submit} className="flex flex-col gap-1.5 px-4 py-3">
      {/* The page's heading, the magnifier and "Tìm" already say what the field is for: its label is for a screen reader. */}
      <label htmlFor={`${ids}-q`} className="sr-only">
        {t('screen.jobPost.searchLabel')}
      </label>
      <div className="flex gap-2">
        <div className="relative min-w-0 grow">
          <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 left-3 size-5 -translate-y-1/2 text-muted-foreground" />
          <input
            id={`${ids}-q`}
            type="search"
            maxLength={MAX_KEYWORD}
            value={input}
            onChange={(event) => setInput(event.target.value)}
            placeholder={t('screen.jobPost.searchPlaceholder')}
            aria-describedby={`${ids}-help`}
            className={cn(inputClass, 'pl-10')}
          />
        </div>
        <Button type="submit" disabled={input.trim() === ''}>
          {t('screen.jobPost.searchButton')}
        </Button>
        {keyword && (
          // Icon only, so the field keeps room for the keyword on a phone.
          <Button type="button" variant="secondary" aria-label={t('screen.jobPost.clearKeyword')} onClick={() => search(undefined)}>
            <X aria-hidden="true" className="size-4" />
          </Button>
        )}
      </div>
      <p id={`${ids}-help`} className={cn('text-caption', retryAfter ? 'text-warning' : 'text-muted-foreground')}>
        {retryAfter ? t('screen.jobPost.tooFast', { seconds: retryAfter }) : t('screen.jobPost.searchHelper')}
      </p>
    </form>
  )
}

function Results({
  data,
  filter,
  clearFilters,
  clearAll,
  go,
}: {
  data: { items: JobPostSummary[]; page: number; size: number; total: number }
  filter: JobPostFilter
  clearFilters: () => void
  clearAll: () => void
  go: (page: number) => void
}) {
  const mine = useMyApplications()
  const crew = useMyCrewApplications()
  // A bid or a Crew Application still open marks the Job as applied to.
  const applied = new Set([
    ...(mine.data ?? []).filter(isLive).map((application) => application.jobId),
    ...(crew.data ?? [])
      .filter((application) => application.status === 'PENDING' || application.status === 'PICKED')
      .map((application) => application.jobId),
  ])
  // One call for the page's Customer Rating summaries (SG-43), never one a row.
  const ratings = useCustomerRatings(data.items.map((post) => post.id))
  const ratingOf = new Map((ratings.data ?? []).map((rating) => [rating.postId, rating]))
  if (data.total === 0) {
    if (filter.q) {
      // Without a filter there is none to drop: the advice and the button are about the keyword alone.
      return (
        <EmptyState
          icon={Search}
          title={
            <span aria-live="polite" className="wrap-anywhere">
              {t('screen.jobPost.noMatchKeyword', { q: filter.q })}
            </span>
          }
          description={t(filtered(filter) ? 'screen.jobPost.noMatchKeywordBody' : 'screen.jobPost.noMatchKeywordOnlyBody')}
          action={
            <Button type="button" variant="secondary" onClick={filtered(filter) ? clearFilters : clearAll}>
              {t(filtered(filter) ? 'screen.jobPost.clearFilters' : 'screen.jobPost.clearKeyword')}
            </Button>
          }
        />
      )
    }
    return filtered(filter) ? (
      <EmptyState
        icon={Search}
        title={t('screen.jobPost.noMatch')}
        description={t('screen.jobPost.noMatchBody')}
        action={
          <Button type="button" variant="secondary" onClick={clearAll}>
            {t('screen.jobPost.clearFilters')}
          </Button>
        }
      />
    ) : (
      <EmptyState icon={Search} title={t('screen.jobPost.empty')} />
    )
  }
  // A page past the end, from a shared or old address: the count is above zero and this page holds nothing.
  if (data.items.length === 0 && data.page > 0) {
    return (
      <EmptyState
        icon={Search}
        title={t('screen.jobPost.pastEndTitle')}
        action={
          <Button type="button" variant="secondary" onClick={() => go(0)}>
            {t('screen.jobPost.firstPage')}
          </Button>
        }
      />
    )
  }
  return (
    <section aria-labelledby="job-posts" className="flex flex-col gap-3">
      {filter.q ? (
        <div className="flex flex-col gap-0.5">
          <h2 id="job-posts" aria-live="polite" className="text-h2 wrap-anywhere">
            {t('screen.jobPost.resultsHeading', { q: filter.q, n: data.total })}
          </h2>
          <p className="text-caption text-muted-foreground">{t('screen.jobPost.resultsNote')}</p>
        </div>
      ) : (
        <h2 id="job-posts" className="text-h2">
          {t('screen.jobPost.listHeading')}{' '}
          <span className="font-normal text-muted-foreground">{t('screen.jobPost.count', { n: data.total })}</span>
        </h2>
      )}
      <ul className="grid gap-3 lg:grid-cols-2">
        {data.items.map((post) => (
          <PostItem key={post.id} post={post} applied={applied.has(post.id)} rating={ratingOf.get(post.id)} />
        ))}
      </ul>
      <Pager page={data.page} pages={Math.ceil(data.total / data.size)} go={go} />
    </section>
  )
}

/**
 * "Tình trạng" as a row of chips over the list (the layout of 2026-11-23): "Mọi tình trạng" and the three phases of
 * a Job that needs people, one of them chosen. They are radio buttons, so the arrow keys move between them, and the
 * row wraps on narrow screens instead of scrolling sideways. The choice applies at once, like every filter.
 */
function PhaseChips({ phase, choose }: { phase: ListedPhase | undefined; choose: (phase: ListedPhase | undefined) => void }) {
  const ids = useId()
  const options: { value: ListedPhase | undefined; label: string }[] = [
    { value: undefined, label: t('screen.jobPost.phaseAll') },
    ...PHASES.map((value) => ({ value, label: phaseText(value) })),
  ]
  return (
    <fieldset className="m-0 flex min-w-0 flex-wrap gap-2 border-0 p-0">
      <legend className="sr-only">{t('screen.jobPost.phaseFilter')}</legend>
      {options.map((option) => (
        <label key={option.value ?? 'all'} className="cursor-pointer">
          <input
            type="radio"
            name={`${ids}-phase`}
            checked={phase === option.value}
            onChange={() => choose(option.value)}
            className="peer sr-only"
          />
          <span className="inline-flex min-h-tap-min items-center rounded-lg bg-card px-3.5 text-label text-foreground shadow-card transition-colors peer-checked:bg-primary peer-checked:font-semibold peer-checked:text-primary-foreground peer-hover:bg-muted peer-checked:peer-hover:bg-primary peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ring md:min-h-control-compact">
            {option.label}
          </span>
        </label>
      ))}
    </fieldset>
  )
}

function Filters({ filter, update }: { filter: JobPostFilter; update: (next: Partial<JobPostFilter>) => void }) {
  const ids = useId()
  const skills = [...filter.categories.map(categoryValue), ...filter.skills]
  return (
    <div role="group" aria-label={t('screen.jobPost.filters')} className="flex flex-col gap-3 px-4 py-3">
      {/* One compact row from 1024 px, the Skill field twice as wide; two columns from 640 px (2026-11-23). */}
      <div className="grid items-start gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,1fr)_minmax(0,2fr)_minmax(0,1fr)_minmax(0,1fr)]">
        <div className="flex min-w-0 flex-col gap-1 sm:col-span-2 lg:col-span-1">
          <label htmlFor={`${ids}-type`} className="text-caption">
            {t('screen.jobPost.type')}
          </label>
          <select
            id={`${ids}-type`}
            value={filter.type ?? ''}
            onChange={(event) => update({ type: (event.target.value || undefined) as JobType | undefined })}
            className={inputClass}
          >
            <option value="">{t('screen.jobPost.typeAll')}</option>
            {JOB_TYPES.map((type) => (
              <option key={type} value={type}>
                {t(`term.jobType${type}.label` as MessageKey)}
              </option>
            ))}
          </select>
        </div>
        <div className="flex min-w-0 flex-col gap-1 sm:col-span-2 lg:col-span-1">
          <label htmlFor={`${ids}-skills`} className="text-caption">
            {t('screen.jobPost.skills')}
          </label>
          <SkillPicker
            id={`${ids}-skills`}
            value={skills}
            onChange={(values) => update(splitSkillPickerValue(values))}
            max={20}
            wholeCategories
            describedBy={`${ids}-hint`}
          />
        </div>
        <div className="flex min-w-0 flex-col gap-1">
          <label htmlFor={`${ids}-budget`} className="text-caption">
            {t('screen.jobPost.budget')}
          </label>
          <select
            id={`${ids}-budget`}
            value={filter.budget ?? ''}
            onChange={(event) => update({ budget: (event.target.value || undefined) as Budget | undefined })}
            className={inputClass}
          >
            <option value="">{t('screen.jobPost.budgetAll')}</option>
            {BUDGETS.map((budget) => (
              <option key={budget} value={budget}>
                {t(`screen.job.form.budget${budget}` as MessageKey)}
              </option>
            ))}
          </select>
        </div>
        <div className="flex min-w-0 flex-col gap-1">
          <label htmlFor={`${ids}-within`} className="text-caption">
            {t('screen.jobPost.within')}
          </label>
          <select
            id={`${ids}-within`}
            value={filter.within ? String(filter.within) : ''}
            onChange={(event) =>
              update({ within: event.target.value === '14' ? 14 : event.target.value === '30' ? 30 : undefined })
            }
            className={inputClass}
          >
            <option value="">{t('screen.jobPost.withinAll')}</option>
            <option value="14">{t('screen.jobPost.within14')}</option>
            <option value="30">{t('screen.jobPost.within30')}</option>
          </select>
        </div>
      </div>
      <p id={`${ids}-hint`} className="text-caption text-muted-foreground">
        {t('screen.jobPost.filtersHint')}
      </p>
    </div>
  )
}

/**
 * "Đề xuất cho bạn" (FR-14, AD-17, UX-DR47): listed Jobs where the user holds no role and has no bid, by shared
 * Skills, then Job Types from their history in either role, then newest, each with its phase and what it needs;
 * shown only without a keyword. A Customer's invitation reads "Bạn được mời".
 */
function Recommended({ posts }: { posts: RecommendedPost[] }) {
  return (
    <section aria-labelledby="recommended-posts" className="flex flex-col gap-3">
      <h2 id="recommended-posts" className="text-h2">
        {t('screen.jobPost.recommend.title')}
      </h2>
      <ul className="grid gap-3 lg:grid-cols-2">
        {posts.map((post) => {
          return (
            <li key={post.id} className="min-w-0">
              <Link
                to={`/tim-viec/${post.id}`}
                className={cn('flex h-full flex-col gap-2 p-4 text-inherit no-underline md:p-5', cardSurface, cardInteractive)}
              >
                <span className="flex flex-wrap items-start justify-between gap-2">
                  <span className="min-w-0 text-h3 wrap-anywhere">{post.title}</span>
                  {post.invited && (
                    <StatusBadge tone="waiting">
                      {t('screen.jobPost.recommend.invited')}
                    </StatusBadge>
                  )}
                </span>
                <span className="flex flex-wrap items-center gap-2">
                  <PhaseBadge phase={post.phase} />
                  {post.need !== 'MENTOR' && (
                    <span className="text-body-sm font-semibold">{needText(post.need, post.openSlots)}</span>
                  )}
                </span>
                <span className="text-caption text-muted-foreground wrap-anywhere">{postMeta(post)}</span>
                <SignalChips signals={post.signals} />
              </Link>
            </li>
          )
        })}
      </ul>
    </section>
  )
}

/**
 * The Product, the Job Types and the budget, with "đăng {date}" only while the Job looks for a Mentor: a recruiting
 * Job is listed by when its recruitment opened, so its posting date would read out of order.
 */
function postMeta(post: {
  productName: string
  jobTypes: string[]
  budget?: string
  openedAt: string
  phase?: JobPostSummary['phase']
}): ReactNode {
  const product = post.productName
  const types = post.jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(', ')
  const budget = post.budget ? t(`screen.job.form.budget${post.budget}` as MessageKey) : undefined
  // FR-45, UX-DR20: the test-money tag stands after every amount.
  const amount = budget && (
    <>
      {budget} <TestTag />
    </>
  )
  if (post.phase !== 'FINDING_MENTOR') {
    return amount
      ? rich('screen.jobPost.metaUndated', { product, types, budget: amount })
      : t('screen.jobPost.metaUndatedNoBudget', { product, types })
  }
  const date = formatDayMonth(post.openedAt)
  return amount
    ? rich('screen.jobPost.meta', { product, types, budget: amount, date })
    : t('screen.jobPost.metaNoBudget', { product, types, date })
}

/** "Khách hàng: Doanh nghiệp · từ 07/2026 · 4,8 sao (5 lượt)", never the Customer's name (FR-12). */
function customerText(post: JobPostSummary, rating: PostCustomerRating | undefined): string | undefined {
  const facts: string[] = []
  if (post.customerJoinedAt) {
    const month = formatMonthYear(post.customerJoinedAt)
    facts.push(
      post.customerKind
        ? t('screen.jobPost.detail.customerSince', {
            kind: t(post.customerKind === 'BUSINESS' ? 'screen.jobPost.detail.business' : 'screen.jobPost.detail.individual'),
            month,
          })
        : t('screen.jobPost.detail.customerJoined', { month }),
    )
  }
  if (rating) {
    facts.push(
      rating.count > 0 && rating.average != null
        ? t('screen.jobPost.rating', {
            average: rating.average.toLocaleString('vi-VN', { maximumFractionDigits: 1 }),
            n: rating.count,
          })
        : t('screen.jobPost.noRating'),
    )
  }
  return facts.length > 0 ? t('screen.jobPost.customer', { facts: facts.join(' · ') }) : undefined
}

/** The Skills a list card names before "+{n}". */
const CARD_SKILLS = 5

/**
 * One card of the list (UX-DR97; a card since the layout of 2026-11-23): the title opens MEN-3, and the whole card with it; the Mentor's name, once there is one, opens
 * their public profile. No action is taken from the list.
 */
function PostItem({
  post,
  applied,
  rating,
}: {
  post: JobPostSummary
  applied: boolean
  rating: PostCustomerRating | undefined
}) {
  const customer = customerText(post, rating)
  return (
    <Card as="li" className={cn('relative flex h-full flex-wrap items-start gap-3', cardInteractive)}>
      <div className="flex min-w-60 grow basis-0 flex-col gap-1.5">
        <span className="flex flex-wrap items-center gap-2">
          <Link
            to={`/tim-viec/${post.id}`}
            className="line-clamp-3 min-w-0 text-h3 wrap-anywhere text-inherit no-underline after:absolute after:inset-0 after:rounded-lg hover:underline"
          >
            {post.title}
          </Link>
          <PhaseBadge phase={post.phase} />
        </span>
        {/* The phase badge already says a Mentor is sought; the line stays only for the Crew's open places. */}
        {post.need !== 'MENTOR' && (
          <span className="text-body-sm font-semibold">{needText(post.need, post.recruitment?.openSlots)}</span>
        )}
        <span className="text-caption text-muted-foreground wrap-anywhere">{postMeta(post)}</span>
        <PostRepository repository={post.repository} compact />
        {post.skills.length > 0 && (
          <span className="flex flex-wrap gap-1.5">
            {post.skills.slice(0, CARD_SKILLS).map((skill) => (
              <span key={skill} className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
                {skill}
              </span>
            ))}
            {post.skills.length > CARD_SKILLS && (
              // The Job Post lists them all.
              <span className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
                <span aria-hidden="true">{t('screen.jobPost.moreSkillsShort', { n: post.skills.length - CARD_SKILLS })}</span>
                <span className="sr-only">{t('screen.jobPost.moreSkills', { n: post.skills.length - CARD_SKILLS })}</span>
              </span>
            )}
          </span>
        )}
        {post.recruitment && post.recruitment.skills.length > 0 && (
          <span className="line-clamp-2 text-caption wrap-anywhere">
            {t('screen.jobPost.sought', { skills: post.recruitment.skills.join(', ') })}
          </span>
        )}
        {post.recruitment?.note && (
          <span className="line-clamp-2 text-caption wrap-anywhere whitespace-pre-line text-muted-foreground">
            {post.recruitment.note}
          </span>
        )}
        {post.mentor && (
          <span className="text-caption wrap-anywhere">
            {rich(post.selfMentored ? 'screen.jobPost.selfMentor' : 'screen.jobPost.mentor', {
              name: post.mentor.githubLogin ? (
                <Link
                  to={personPath(post.mentor.githubLogin)}
                  className="relative z-10 text-primary underline-offset-4 hover:underline"
                >
                  {post.mentor.displayName}
                </Link>
              ) : (
                post.mentor.displayName
              ),
            })}
          </span>
        )}
        {customer && <span className="text-caption text-muted-foreground wrap-anywhere">{customer}</span>}
      </div>
      {(applied || post.deadline) && (
        <div className="flex flex-wrap items-center gap-2">
          {applied && <StatusBadge tone="done">{t('screen.matching.appliedBadge')}</StatusBadge>}
          {post.deadline && (
            <DeadlineChip
              deadlineAt={post.deadline}
              near={false}
              text={t('screen.jobPost.due', { date: formatCalendarDayMonth(post.deadline) })}
            />
          )}
        </div>
      )}
    </Card>
  )
}
