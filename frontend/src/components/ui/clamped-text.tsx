import { useEffect, useId, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'

const CLAMP = {
  3: 'line-clamp-3',
  4: 'line-clamp-4',
  6: 'line-clamp-6',
  10: 'line-clamp-10',
} as const

/**
 * A text someone typed that may be long (an answer of a Job Post, a reason, a note): it shows at most `lines` lines,
 * with "Xem thêm" to open it and "Thu gọn" to fold it again, so one long text does not push the rest of its page
 * down. The whole text stays in the page either way, and line breaks the writer typed are kept. The button shows
 * only when the text is really cut (measured, and measured again when the box changes width), so a short text looks
 * as it always did.
 */
export function ClampedText({
  children,
  lines = 6,
  className,
}: {
  children: string
  lines?: keyof typeof CLAMP
  className?: string
}) {
  const id = useId()
  const ref = useRef<HTMLParagraphElement>(null)
  const [open, setOpen] = useState(false)
  const [cut, setCut] = useState(false)

  useEffect(() => {
    const element = ref.current
    if (!element || open) {
      return undefined
    }
    const measure = () => setCut(element.scrollHeight > element.clientHeight + 1)
    measure()
    if (typeof ResizeObserver === 'undefined') {
      return undefined
    }
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [open, children, lines])

  return (
    <div className="flex min-w-0 flex-col items-start gap-1">
      <p id={id} ref={ref} className={cn('w-full whitespace-pre-line wrap-anywhere', !open && CLAMP[lines], className)}>
        {children}
      </p>
      {(cut || open) && (
        <Button variant="link" size="compact" aria-expanded={open} aria-controls={id} onClick={() => setOpen(!open)}>
          {t(open ? 'state.showLess' : 'state.showMore')}
        </Button>
      )}
    </div>
  )
}
