import { Tabs } from '@base-ui/react/tabs'
import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'

/**
 * Tabs that switch a panel on the same page (DESIGN.md: the underline variant, as `TabNav` draws the route tabs), with
 * the arrow keys and a panel named by its tab. Arrow keys only move the focus: a tab opens on Enter, Space, or a click,
 * since opening an evidence tab is an audited read. Only the open tab's panel is mounted.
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
  return (
    <Tabs.Root value={value} onValueChange={(next) => onChange(next as T)} className="flex min-w-0 flex-col gap-3">
      <Tabs.List aria-label={label} className="flex flex-wrap gap-1 border-b border-border">
        {items.map((item) => (
          <Tabs.Tab
            key={item.value}
            value={item.value}
            className={cn(
              'relative flex min-h-tap-min md:min-h-10 items-center rounded-t-md px-3 text-label transition-colors focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring',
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
      {/* Positioned: a panel that scrolls then also clips what is hidden for the eye only (position: absolute) in it,
          which would otherwise make the whole page taller. */}
      <Tabs.Panel key={value} value={value} className={cn('relative', panelClassName)}>
        {children}
      </Tabs.Panel>
    </Tabs.Root>
  )
}
