import { Tabs } from '@base-ui/react/tabs'
import { useEffect, useRef, useState, type ReactNode } from 'react'
import { cn } from '@/lib/utils'

/** The width of a faded edge, which the open tab is kept clear of. */
const FADE_PX = 40

/**
 * Tabs that switch a panel on the same page (DESIGN.md: the underline variant, as `TabNav` draws the route tabs), with
 * the arrow keys and a panel named by its tab. Arrow keys only move the focus: a tab opens on Enter, Space, or a click,
 * since opening an evidence tab is an audited read. Only the open tab's panel is mounted. Below 768 px the tabs stay in
 * one row that scrolls sideways, as in `TabNav`: the edge that hides some of them fades, and the open tab is scrolled
 * clear of the fade. From 768 px they wrap, so every tab of an Evidence Package is in view beside the list.
 */
export function PanelTabs<T extends string>({
  label,
  items,
  value,
  onChange,
  panelClassName,
  children,
}: {
  label: string
  items: { value: T; label: string }[]
  value: T
  onChange: (value: T) => void
  panelClassName?: string
  children: ReactNode
}) {
  const row = useRef<HTMLDivElement>(null)
  const [fade, setFade] = useState<{ start: boolean; end: boolean }>({ start: false, end: false })

  useEffect(() => {
    const list = row.current
    if (!list) {
      return undefined
    }
    const update = () =>
      setFade({ start: list.scrollLeft > 1, end: list.scrollLeft + list.clientWidth < list.scrollWidth - 1 })
    update()
    list.addEventListener('scroll', update, { passive: true })
    const observer = typeof ResizeObserver === 'undefined' ? undefined : new ResizeObserver(update)
    observer?.observe(list)
    return () => {
      list.removeEventListener('scroll', update)
      observer?.disconnect()
    }
  }, [items.length])

  // The open tab whole and clear of the fade: a tap on a half-hidden tab opens its panel but does not scroll the row.
  useEffect(() => {
    const list = row.current
    const tab = list?.querySelector<HTMLElement>('[aria-selected="true"]')
    if (!list || !tab) {
      return
    }
    const from = tab.offsetLeft - FADE_PX
    const to = tab.offsetLeft + tab.offsetWidth + FADE_PX
    if (from < list.scrollLeft) {
      list.scrollLeft = Math.max(0, from)
    } else if (to > list.scrollLeft + list.clientWidth) {
      list.scrollLeft = to - list.clientWidth
    }
  }, [value])

  return (
    <Tabs.Root value={value} onValueChange={(next) => onChange(next as T)} className="flex min-w-0 flex-col gap-3">
      <div className="min-w-0 border-b border-border">
        <Tabs.List
          ref={row}
          aria-label={label}
          className={cn(
            'relative flex gap-1 overflow-x-auto overflow-y-hidden [scrollbar-width:none] md:flex-wrap md:overflow-visible [&::-webkit-scrollbar]:hidden',
            fade.end && !fade.start && '[mask-image:linear-gradient(to_right,black_calc(100%-40px),transparent)]',
            fade.start && !fade.end && '[mask-image:linear-gradient(to_left,black_calc(100%-40px),transparent)]',
            fade.start &&
              fade.end &&
              '[mask-image:linear-gradient(to_right,transparent,black_40px,black_calc(100%-40px),transparent)]',
          )}
        >
          {items.map((item) => (
            <Tabs.Tab
              key={item.value}
              value={item.value}
              className={cn(
                'relative flex min-h-tap-min md:min-h-10 shrink-0 scroll-mx-10 items-center rounded-t-md px-3 text-label whitespace-nowrap transition-colors focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring',
                'after:absolute after:inset-x-2 after:bottom-0 after:h-0.5 after:rounded-full',
                value === item.value
                  ? 'font-semibold text-primary after:bg-primary'
                  : 'text-muted-foreground after:bg-transparent hover:bg-muted hover:text-foreground',
              )}
            >
              {item.label}
            </Tabs.Tab>
          ))}
        </Tabs.List>
      </div>
      {/* Positioned: a panel that scrolls then also clips what is hidden for the eye only (position: absolute) in it,
          which would otherwise make the whole page taller. */}
      <Tabs.Panel key={value} value={value} className={cn('relative', panelClassName)}>
        {children}
      </Tabs.Panel>
    </Tabs.Root>
  )
}
