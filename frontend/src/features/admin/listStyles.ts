import { cn } from '@/lib/utils'

/** A filter chip of the Admin screens (DESIGN.md: the only clickable pill), 44 px tall on phones. */
export function chipClass(active: boolean): string {
  return cn(
    'min-h-tap-min md:min-h-control-compact rounded-full border px-3 py-1.5 text-label focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring',
    active ? 'border-primary bg-primary-soft text-foreground' : 'border-border bg-card text-muted-foreground hover:bg-muted',
  )
}

/** One row of a list card (ADM-2, ADM-4, ADM-5, ADM-6): the chosen row is tinted. */
export function rowClass(active: boolean): string {
  return cn(
    'flex flex-col gap-0.5 p-3 text-body-sm hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring',
    active && 'bg-primary-soft',
  )
}
