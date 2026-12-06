import { CircleAlert } from 'lucide-react'
import { useId } from 'react'
import { t, type MessageKey } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { HANDOVER_OBJECTS, orderedObjects, type HandoverObject } from './agreementChecks'

/**
 * "Giai đoạn này bàn giao" (R90): the things a Milestone hands over, one checkbox each, at least one required. `CODE`
 * waits for a linked repository (`repositoryLinked === false`); an Assessment's report is always a link, with a file
 * optional and no code. The error sits below the group and is tied to it, so the group reads it with its legend.
 */
export function ObjectsChooser({
  value,
  onChange,
  legend,
  assessment = false,
  repositoryLinked,
}: {
  value: HandoverObject[]
  onChange: (next: HandoverObject[]) => void
  legend: string
  assessment?: boolean
  /** `false` only when the Product is known to have no linked repository. */
  repositoryLinked?: boolean
}) {
  const ids = useId()
  const noRepository = !assessment && repositoryLinked === false
  const missing = value.length === 0
  // Story 26.2: code still ticked while it cannot be named keeps the draft or the request from being sent.
  const codeUnavailable = noRepository && value.includes('CODE')
  const options = assessment ? HANDOVER_OBJECTS.filter((object) => object !== 'CODE') : HANDOVER_OBJECTS
  const describedBy = [
    assessment && `${ids}-assessment`,
    noRepository && `${ids}-no-repo`,
    missing && `${ids}-missing`,
    codeUnavailable && `${ids}-code`,
  ]
    .filter(Boolean)
    .join(' ')
  const toggle = (object: HandoverObject, checked: boolean) =>
    onChange(orderedObjects(checked ? [...value, object] : value.filter((other) => other !== object)))
  return (
    <fieldset className="flex flex-col gap-2" aria-describedby={describedBy || undefined}>
      <legend className="mb-1 text-label font-semibold">{legend}</legend>
      <div className="grid gap-2 sm:grid-cols-3">
        {options.map((object) => {
          const checked = value.includes(object)
          // A stale `CODE` stays removable; an unlinked Product just cannot gain one.
          const disabled = (object === 'LINK' && assessment) || (object === 'CODE' && noRepository && !checked)
          return (
            <label
              key={object}
              className={cn(
                'flex min-h-tap-min items-start gap-2 rounded-md border border-border p-3 text-body-sm md:min-h-control-compact',
                disabled ? 'bg-muted text-muted-foreground' : 'bg-card',
                checked && 'border-primary',
              )}
            >
              <input
                type="checkbox"
                className="mt-1"
                checked={checked}
                disabled={disabled}
                aria-describedby={
                  object === 'CODE' && noRepository ? `${ids}-no-repo` : object === 'LINK' && assessment ? `${ids}-assessment` : undefined
                }
                onChange={(event) => toggle(object, event.target.checked)}
              />
              {t(`screen.agreement.objects.${object}` as MessageKey)}
            </label>
          )
        })}
      </div>
      {assessment && (
        <p id={`${ids}-assessment`} className="text-caption text-muted-foreground">
          {t('screen.agreement.objects.assessment')}
        </p>
      )}
      {noRepository && (
        <p id={`${ids}-no-repo`} className="text-caption text-muted-foreground">
          {t('screen.agreement.objects.noRepository')}
        </p>
      )}
      {missing && (
        <p id={`${ids}-missing`} className="flex items-center gap-1 text-caption text-destructive">
          <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
          {t('screen.agreement.objects.missing')}
        </p>
      )}
      {codeUnavailable && (
        <p id={`${ids}-code`} className="flex items-center gap-1 text-caption text-destructive">
          <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
          {t('screen.agreement.objects.codeUnavailable')}
        </p>
      )}
    </fieldset>
  )
}
