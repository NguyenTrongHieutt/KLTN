import { Menu } from '@base-ui/react/menu'
import { BriefcaseBusiness, Plus, type LucideIcon } from 'lucide-react'
import { useNavigate } from 'react-router'
import { buttonVariants } from '@/components/ui/button-variants'
import { NEW_JOB_PATH } from '@/features/job/newJobRoute'
import { t, type MessageKey } from '@/i18n/t'
import { cn } from '@/lib/utils'

const item =
  'flex min-h-control-compact cursor-pointer items-center gap-2.5 rounded-md px-3 text-body-sm data-highlighted:bg-muted'

/**
 * The top bar's "Tạo" menu, from 768 px (changed 2026-12-02, R99): its one item, "Đăng công việc", opens CUS-6 on a new
 * Draft, whose "Sản phẩm của bạn" step creates the Product with the Job. CUS-3 and its "Đăng ký sản phẩm" are retired.
 */
export function CreateMenu() {
  const navigate = useNavigate()
  const items: { label: MessageKey; to: string; icon: LucideIcon }[] = [
    { label: 'shell.createJob', to: NEW_JOB_PATH, icon: BriefcaseBusiness },
  ]
  return (
    <Menu.Root>
      <Menu.Trigger className={cn(buttonVariants({ variant: 'secondary', size: 'compact' }), 'gap-1.5 pr-3.5 pl-2.5')}>
        <Plus aria-hidden="true" className="size-4.5" />
        {t('shell.create')}
      </Menu.Trigger>
      <Menu.Portal>
        <Menu.Positioner align="end" sideOffset={6} className="z-50">
          <Menu.Popup className="w-60 rounded-lg border border-border bg-popover p-1 text-popover-foreground shadow-float">
            {items.map((entry) => (
              <Menu.Item key={entry.label} className={item} onClick={() => navigate(entry.to)}>
                <entry.icon aria-hidden="true" className="size-4.5 text-muted-foreground" />
                {t(entry.label)}
              </Menu.Item>
            ))}
          </Menu.Popup>
        </Menu.Positioner>
      </Menu.Portal>
    </Menu.Root>
  )
}
