import { ArrowLeft } from 'lucide-react'
import { Link } from 'react-router'
import { buttonVariants } from '@/components/ui/button-variants'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'

/**
 * Below 1024 px a chosen item takes the place of its list; this leads back to it. A list whose choice is in the route
 * passes `to`; one that keeps it in state passes `onClick`.
 */
export function BackToList(props: { to: string } | { onClick: () => void }) {
  const className = cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'self-start px-2 lg:hidden')
  const content = (
    <>
      <ArrowLeft aria-hidden="true" className="size-4" />
      {t('screen.admin.shell.backToList')}
    </>
  )
  return 'to' in props ? (
    <Link to={props.to} className={className}>
      {content}
    </Link>
  ) : (
    <button type="button" onClick={props.onClick} className={className}>
      {content}
    </button>
  )
}
