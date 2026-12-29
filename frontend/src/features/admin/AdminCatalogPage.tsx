import { Dialog } from '@base-ui/react/dialog'
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ArrowDown, ArrowUp, Tags } from 'lucide-react'
import { useId, useState, type FormEvent } from 'react'
import { useSearchParams } from 'react-router'
import type { components } from '@/api/schema'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/ui/empty-state'
import { TabNav } from '@/components/ui/tab-nav'
import { t } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { chipClass } from './listStyles'
import { SkillSuggestionsPanel } from './SkillSuggestionsPanel'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'

type Category = components['schemas']['CatalogCategoryView']
type Skill = components['schemas']['CatalogSkillView']

const KEY = ['admin', 'catalog'] as const

/** Comma- or line-separated values, trimmed, without empties. */
function list(text: string): string[] {
  return text
    .split(/[,\n]/)
    .map((value) => value.trim())
    .filter((value) => value !== '')
}

/**
 * ADM-12 (`/quan-tri/ky-nang`, FR-72, UX-DR76, UX-DR69): the Skill Categories in display order, which the
 * picker's groups follow, and the Skills with Category and status chips, a search that ignores accents,
 * and paging. "Ngừng dùng" takes a Skill out of every picker, filter, and suggestion while records keep
 * it; nothing is ever deleted. The tab "Đề xuất" (`?tab=de-xuat`, Story 16.4) decides the Skills people
 * suggested.
 */
export function AdminCatalogPage() {
  usePageTitle(t('screen.admin.catalog.title'))
  const [params] = useSearchParams()
  const suggestions = params.get('tab') === 'de-xuat'
  const categories = useQuery({
    queryKey: [...KEY, 'categories'],
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/catalog/categories')),
    retry: false,
  })
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.catalog.heading')}</PageHeading>
      <CatalogTabs suggestions={suggestions} />
      <RegionState query={categories} skeleton={<Skeleton className="h-64 w-full" />}>
        {categories.data &&
          (suggestions ? (
            <SkillSuggestionsPanel categories={categories.data} />
          ) : (
            <div className="flex flex-col gap-6 lg:flex-row lg:items-start">
              <Categories categories={categories.data} />
              <Skills categories={categories.data} />
            </div>
          ))}
      </RegionState>
    </div>
  )
}

function CatalogTabs({ suggestions }: { suggestions: boolean }) {
  return (
    <TabNav
      label={t('screen.admin.catalog.heading')}
      current={suggestions ? 'suggestions' : 'catalog'}
      items={[
        { key: 'catalog', to: '/quan-tri/ky-nang', label: t('screen.admin.catalog.tabCatalog') },
        { key: 'suggestions', to: '/quan-tri/ky-nang?tab=de-xuat', label: t('screen.admin.catalog.tabSuggestions') },
      ]}
    />
  )
}

function useCatalogCommand<T>(run: (input: T) => Promise<unknown>, done: string) {
  const queryClient = useQueryClient()
  const toasts = useToasts()
  return useMutation({
    mutationFn: run,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: KEY })
      toasts.success(done)
    },
  })
}

function Categories({ categories }: { categories: Category[] }) {
  const ids = useId()
  const [name, setName] = useState('')
  const [renaming, setRenaming] = useState<Category>()
  const [error, setError] = useState<string>()
  const fail = (failure: unknown) => setError(problemMessage(failure, { module: 'catalog' }).text)
  const create = useCatalogCommand(
    (value: string) => unwrap(apiClient.POST('/api/v1/admin/catalog/categories', { body: { name: value } })),
    t('screen.admin.catalog.categorySaved'),
  )
  const reorder = useCatalogCommand(
    (order: string[]) => unwrap(apiClient.PUT('/api/v1/admin/catalog/categories/order', { body: { ids: order } })),
    t('screen.admin.catalog.reordered'),
  )
  const activate = useCatalogCommand(
    ({ id, active }: { id: string; active: boolean }) =>
      unwrap(
        apiClient.POST('/api/v1/admin/catalog/categories/{categoryId}/active', {
          params: { path: { categoryId: id } },
          body: { active },
        }),
      ),
    t('screen.admin.catalog.categorySaved'),
  )

  function move(index: number, by: number) {
    const order = categories.map((category) => category.id)
    const [moved] = order.splice(index, 1)
    order.splice(index + by, 0, moved)
    reorder.mutate(order, { onError: fail })
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    if (name.trim() !== '') {
      create.mutate(name.trim(), { onSuccess: () => setName(''), onError: fail })
    }
  }

  return (
    <Card as="section" aria-labelledby={`${ids}-heading`} className="flex flex-col gap-3 lg:w-[340px] lg:shrink-0">
      <h2 id={`${ids}-heading`} className="text-h3">
        {t('screen.admin.catalog.categories')}
      </h2>
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      <ul className="flex flex-col divide-y divide-border text-body-sm">
        {categories.map((category, index) => (
          <li key={category.id} className="flex flex-wrap items-center gap-2 py-2">
            {/* The name has its own line, so every row's buttons stand in the same place. */}
            <span className={cn('w-full wrap-anywhere', !category.active && 'text-muted-foreground line-through')}>
              {category.name}
              <span className="ml-1 text-caption text-muted-foreground">
                {t('screen.admin.catalog.activeSkills', { n: category.activeSkills })}
              </span>
            </span>
            <div className="flex flex-wrap items-center gap-2">
              <Button
                type="button"
                variant="ghost"
                size="compact"
                className="min-w-tap-min md:min-w-0"
                aria-label={t('screen.admin.catalog.up', { name: category.name })}
                disabled={index === 0 || reorder.isPending}
                onClick={() => move(index, -1)}
              >
                <ArrowUp aria-hidden="true" className="size-4" />
              </Button>
              <Button
                type="button"
                variant="ghost"
                size="compact"
                className="min-w-tap-min md:min-w-0"
                aria-label={t('screen.admin.catalog.down', { name: category.name })}
                disabled={index === categories.length - 1 || reorder.isPending}
                onClick={() => move(index, 1)}
              >
                <ArrowDown aria-hidden="true" className="size-4" />
              </Button>
              <Button type="button" variant="secondary" size="compact" onClick={() => setRenaming(category)}>
                {t('screen.admin.catalog.rename')}
              </Button>
              <Button
                type="button"
                variant="secondary"
                size="compact"
                onClick={() => activate.mutate({ id: category.id, active: !category.active }, { onError: fail })}
              >
                {t(category.active ? 'screen.admin.catalog.retire' : 'screen.admin.catalog.restore')}
              </Button>
            </div>
          </li>
        ))}
      </ul>
      <form onSubmit={submit} className="flex flex-wrap items-end gap-2">
        <div className="flex min-w-0 grow flex-col gap-1">
          <label htmlFor={`${ids}-new`} className="text-label">
            {t('screen.admin.catalog.newCategory')}
          </label>
          <input id={`${ids}-new`} value={name} maxLength={60} onChange={(event) => setName(event.target.value)} className={inputClass} />
        </div>
        <Button type="submit" disabled={create.isPending || name.trim() === ''}>
          {t('screen.admin.catalog.add')}
        </Button>
      </form>
      {renaming && <RenameDialog category={renaming} onClose={() => setRenaming(undefined)} />}
    </Card>
  )
}

function RenameDialog({ category, onClose }: { category: Category; onClose: () => void }) {
  const ids = useId()
  const [name, setName] = useState(category.name)
  const [error, setError] = useState<string>()
  const rename = useCatalogCommand(
    (value: string) =>
      unwrap(
        apiClient.PUT('/api/v1/admin/catalog/categories/{categoryId}', {
          params: { path: { categoryId: category.id } },
          body: { name: value },
        }),
      ),
    t('screen.admin.catalog.categorySaved'),
  )
  return (
    <Dialog.Root open onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup size="sm">
          <form
            onSubmit={(event) => {
              event.preventDefault()
              rename.mutate(name.trim(), {
                onSuccess: onClose,
                onError: (failure) => setError(problemMessage(failure, { module: 'catalog' }).text),
              })
            }}
            className="flex flex-col gap-4"
          >
            <Dialog.Title className="text-h2">{t('screen.admin.catalog.renameTitle')}</Dialog.Title>
            <label htmlFor={`${ids}-name`} className="text-label">
              {t('screen.admin.catalog.name')}
            </label>
            <input id={`${ids}-name`} value={name} maxLength={60} onChange={(event) => setName(event.target.value)} className={inputClass} />
            {error && (
              <p role="alert" className="text-body-sm text-destructive">
                {error}
              </p>
            )}
            <div className="flex justify-end gap-2">
              <Dialog.Close render={<Button type="button" variant="secondary" />}>{t('screen.admin.catalog.back')}</Dialog.Close>
              <Button type="submit" disabled={rename.isPending || name.trim() === ''}>
                {t('screen.admin.catalog.save')}
              </Button>
            </div>
          </form>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}

function Skills({ categories }: { categories: Category[] }) {
  const ids = useId()
  const [text, setText] = useState('')
  const [query, setQuery] = useState('')
  const [categoryId, setCategoryId] = useState<string>()
  const [active, setActive] = useState<boolean>()
  const [page, setPage] = useState(0)
  const [editing, setEditing] = useState<Skill | 'new'>()
  const [error, setError] = useState<string>()
  const skills = useQuery({
    queryKey: [...KEY, 'skills', query, categoryId, active, page],
    queryFn: () =>
      unwrap(
        apiClient.GET('/api/v1/admin/catalog/skills', { params: { query: { q: query || undefined, categoryId, active, page } } }),
      ),
    retry: false,
    // The rows and the pager stay while the next page loads.
    placeholderData: keepPreviousData,
  })
  const toggle = useCatalogCommand(
    ({ id, value }: { id: string; value: boolean }) =>
      unwrap(
        apiClient.POST('/api/v1/admin/catalog/skills/{skillId}/active', { params: { path: { skillId: id } }, body: { active: value } }),
      ),
    t('screen.admin.catalog.skillSaved'),
  )
  const pages = Math.max(1, Math.ceil((skills.data?.total ?? 0) / (skills.data?.size ?? 25)))

  return (
    <Card as="section" aria-labelledby={`${ids}-heading`} className="flex grow flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id={`${ids}-heading`} className="text-h3">
          {t('screen.admin.catalog.skills')}
        </h2>
        <Button type="button" onClick={() => setEditing('new')}>
          {t('screen.admin.catalog.addSkill')}
        </Button>
      </div>
      <form
        role="search"
        onSubmit={(event) => {
          event.preventDefault()
          setQuery(text.trim())
          setPage(0)
        }}
        className="flex flex-wrap items-end gap-2"
      >
        <div className="flex min-w-0 grow flex-col gap-1">
          <label htmlFor={`${ids}-search`} className="text-label">
            {t('screen.admin.catalog.search')}
          </label>
          <input id={`${ids}-search`} type="search" value={text} onChange={(event) => setText(event.target.value)} className={inputClass} />
        </div>
        <Button type="submit">{t('screen.admin.catalog.find')}</Button>
      </form>
      <div role="group" aria-label={t('screen.admin.catalog.categoryFilter')} className="flex flex-wrap gap-2">
        <button
          type="button"
          aria-pressed={categoryId === undefined}
          onClick={() => {
            setCategoryId(undefined)
            setPage(0)
          }}
          className={chipClass(categoryId === undefined)}
        >
          {t('screen.admin.catalog.filterAll')}
        </button>
        {categories.map((category) => (
          <button
            key={category.id}
            type="button"
            aria-pressed={categoryId === category.id}
            onClick={() => {
              setCategoryId(categoryId === category.id ? undefined : category.id)
              setPage(0)
            }}
            className={chipClass(categoryId === category.id)}
          >
            {category.name}
          </button>
        ))}
      </div>
      <div role="group" aria-label={t('screen.admin.catalog.statusFilter')} className="flex flex-wrap gap-2">
        <button
          type="button"
          aria-pressed={active === undefined}
          onClick={() => {
            setActive(undefined)
            setPage(0)
          }}
          className={chipClass(active === undefined)}
        >
          {t('screen.admin.catalog.filterAll')}
        </button>
        {[true, false].map((value) => (
          <button
            key={String(value)}
            type="button"
            aria-pressed={active === value}
            onClick={() => {
              setActive(active === value ? undefined : value)
              setPage(0)
            }}
            className={chipClass(active === value)}
          >
            {t(value ? 'screen.admin.catalog.inUse' : 'screen.admin.catalog.retired')}
          </button>
        ))}
      </div>
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      <RegionState query={skills} skeleton={<Skeleton className="h-64 w-full" />}>
        {skills.data &&
          (skills.data.items.length === 0 ? (
            <EmptyState compact bare icon={Tags} title={t('screen.admin.catalog.empty')} />
          ) : (
            <ul aria-label={t('screen.admin.catalog.skills')} className="flex flex-col divide-y divide-border text-body-sm">
              {skills.data.items.map((skill) => (
                <li key={skill.id} className="flex flex-wrap items-start justify-between gap-3 py-3">
                  <div className="flex min-w-0 flex-[1_1_15rem] flex-col gap-0.5">
                    <span className={cn('text-label font-semibold wrap-anywhere', !skill.active && 'text-muted-foreground line-through')}>
                      {skill.name}
                    </span>
                    <span className="text-caption text-muted-foreground">
                      {skill.categoryName}
                      {skill.active ? '' : ` · ${t('screen.admin.catalog.retired')}`}
                    </span>
                    <span className="wrap-anywhere">{skill.hint}</span>
                    {(skill.matchLanguages.length > 0 || skill.matchTools.length > 0) && (
                      <span className="text-caption text-muted-foreground wrap-anywhere">
                        {t('screen.admin.catalog.matches', { keys: [...skill.matchLanguages, ...skill.matchTools].join(', ') })}
                      </span>
                    )}
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <Button type="button" variant="secondary" size="compact" onClick={() => setEditing(skill)}>
                      {t('screen.admin.catalog.edit')}
                    </Button>
                    <Button
                      type="button"
                      variant="secondary"
                      size="compact"
                      onClick={() =>
                        toggle.mutate(
                          { id: skill.id, value: !skill.active },
                          { onError: (failure) => setError(problemMessage(failure, { module: 'catalog' }).text) },
                        )
                      }
                    >
                      {t(skill.active ? 'screen.admin.catalog.retire' : 'screen.admin.catalog.restore')}
                    </Button>
                  </div>
                </li>
              ))}
            </ul>
          ))}
      </RegionState>
      {pages > 1 && (
        <nav aria-label={t('screen.admin.catalog.pagination')} className="flex items-center justify-between gap-2">
          <Button variant="secondary" size="compact" disabled={page === 0} onClick={() => setPage(page - 1)}>
            {t('screen.admin.catalog.previous')}
          </Button>
          <span className="text-caption">{t('screen.admin.catalog.page', { page: page + 1, pages })}</span>
          <Button variant="secondary" size="compact" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>
            {t('screen.admin.catalog.next')}
          </Button>
        </nav>
      )}
      {editing && (
        <SkillDialog
          skill={editing === 'new' ? undefined : editing}
          categories={categories}
          onClose={() => setEditing(undefined)}
        />
      )}
    </Card>
  )
}

function SkillDialog({ skill, categories, onClose }: { skill?: Skill; categories: Category[]; onClose: () => void }) {
  const ids = useId()
  const [name, setName] = useState(skill?.name ?? '')
  const [categoryId, setCategoryId] = useState(skill?.categoryId ?? categories.find((category) => category.active)?.id ?? '')
  const [hint, setHint] = useState(skill?.hint ?? '')
  const [languages, setLanguages] = useState(skill?.matchLanguages.join(', ') ?? '')
  const [tools, setTools] = useState(skill?.matchTools.join(', ') ?? '')
  const [error, setError] = useState<string>()
  const save = useCatalogCommand(
    () => {
      const body = { categoryId, name: name.trim(), hint: hint.trim(), matchLanguages: list(languages), matchTools: list(tools) }
      return skill
        ? unwrap(apiClient.PUT('/api/v1/admin/catalog/skills/{skillId}', { params: { path: { skillId: skill.id } }, body }))
        : unwrap(apiClient.POST('/api/v1/admin/catalog/skills', { body }))
    },
    t('screen.admin.catalog.skillSaved'),
  )
  return (
    <Dialog.Root open onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup size="lg">
          <form
            onSubmit={(event) => {
              event.preventDefault()
              save.mutate(undefined, {
                onSuccess: onClose,
                onError: (failure) => setError(problemMessage(failure, { module: 'catalog' }).text),
              })
            }}
            className="flex flex-col gap-3"
          >
            <Dialog.Title className="text-h2">{t(skill ? 'screen.admin.catalog.editTitle' : 'screen.admin.catalog.addTitle')}</Dialog.Title>
            <label htmlFor={`${ids}-name`} className="text-label">
              {t('screen.admin.catalog.name')}
            </label>
            <input id={`${ids}-name`} value={name} maxLength={60} onChange={(event) => setName(event.target.value)} className={inputClass} />
            <label htmlFor={`${ids}-category`} className="text-label">
              {t('screen.admin.catalog.category')}
            </label>
            <select id={`${ids}-category`} value={categoryId} onChange={(event) => setCategoryId(event.target.value)} className={inputClass}>
              {categories.map((category) => (
                <option key={category.id} value={category.id}>
                  {category.name}
                </option>
              ))}
            </select>
            <label htmlFor={`${ids}-hint`} className="text-label">
              {t('screen.admin.catalog.hint')}
            </label>
            <textarea id={`${ids}-hint`} value={hint} maxLength={160} onChange={(event) => setHint(event.target.value)} className={inputClass} />
            <label htmlFor={`${ids}-languages`} className="text-label">
              {t('screen.admin.catalog.languages')}
            </label>
            <input id={`${ids}-languages`} value={languages} onChange={(event) => setLanguages(event.target.value)} className={inputClass} />
            <label htmlFor={`${ids}-tools`} className="text-label">
              {t('screen.admin.catalog.tools')}
            </label>
            <input id={`${ids}-tools`} value={tools} onChange={(event) => setTools(event.target.value)} className={inputClass} />
            {error && (
              <p role="alert" className="text-body-sm text-destructive">
                {error}
              </p>
            )}
            <div className="flex justify-end gap-2">
              <Dialog.Close render={<Button type="button" variant="secondary" />}>{t('screen.admin.catalog.back')}</Dialog.Close>
              <Button type="submit" disabled={save.isPending || name.trim() === '' || hint.trim() === '' || categoryId === ''}>
                {t('screen.admin.catalog.save')}
              </Button>
            </div>
          </form>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
