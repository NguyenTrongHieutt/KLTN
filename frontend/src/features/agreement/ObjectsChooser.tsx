import { CircleAlert } from 'lucide-react'
import { useId } from 'react'
import { t, type MessageKey } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { HANDOVER_OBJECTS, orderedObjects, type HandoverObject } from './agreementChecks'

/**
 * "Giai đoạn này bàn giao" (R90): the things a Milestone hands over, one checkbox each, at least one required. `CODE`
 * needs no linked repository (Story 26.7): with none linked, a note under the group says the Job then starts from a new
 * repository. It cannot be added only where `codeAllowed` is `false`, in a Change Request of a Job that started with no
 * repositories (R88). An Assessment's report is always a link, with a file optional and no code. Every note and the
 * error sit below the group and are tied to it, so the group reads them with its legend.
 */
export function ObjectsChooser({
  value,
  onChange,
  legend,
  assessment = false,
  codeAllowed = true,
  repositoryLinked,
  selfMentored = false,
}: {
  value: HandoverObject[]
  onChange: (next: HandoverObject[]) => void
  legend: string
  assessment?: boolean
  /** `false` only for a Job that started with no repositories, which never gets its first code (R88). */
  codeAllowed?: boolean
  /** `false` only when the Agreement is known to name no linked repository (R87). */
  repositoryLinked?: boolean
  /** A Self-mentored Job: its Customer drafts alone and talks to the team in the Crew Chat (AD-47). */
  selfMentored?: boolean
}) {
  const ids = useId()
  const noCode = !assessment && !codeAllowed
  const missing = value.length === 0
  // R87: code with no linked repository is no problem, but both sides should know how the Job then starts.
  const newRepository = !assessment && codeAllowed && repositoryLinked === false && value.includes('CODE')
  const options = assessment ? HANDOVER_OBJECTS.filter((object) => object !== 'CODE') : HANDOVER_OBJECTS
  const describedBy = [
    assessment && `${ids}-assessment`,
    noCode && `${ids}-no-code`,
    newRepository && `${ids}-new-repo`,
    missing && `${ids}-missing`,
  ]
    .filter(Boolean)
    .join(' ')
  const toggle = (object: HandoverObject, checked: boolean) =>
    onChange(orderedObjects(checked ? [...value, object] : value.filter((other) => other !== object)))
  return (
    <fieldset className="flex min-w-0 flex-col gap-2" aria-describedby={describedBy || undefined}>
      <legend className="mb-1 text-label font-semibold">{legend}</legend>
      <div className="grid gap-2 sm:grid-cols-3">
        {options.map((object) => {
          const checked = value.includes(object)
          // A stale `CODE` stays removable; a Job with no repositories just cannot gain one.
          const disabled = (object === 'LINK' && assessment) || (object === 'CODE' && noCode && !checked)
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
                  object === 'CODE' && noCode ? `${ids}-no-code` : object === 'LINK' && assessment ? `${ids}-assessment` : undefined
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
      {noCode && (
        <p id={`${ids}-no-code`} className="text-caption text-muted-foreground">
          {t('screen.agreement.objects.noRepositories')}
        </p>
      )}
      {newRepository && (
        <p id={`${ids}-new-repo`} className="text-caption text-muted-foreground">
          {t(selfMentored ? 'screen.agreement.alone.newRepository' : 'screen.agreement.objects.newRepository')}
        </p>
      )}
      {missing && (
        <p id={`${ids}-missing`} className="flex items-center gap-1 text-caption text-destructive">
          <CircleAlert aria-hidden="true" className="size-3.5 shrink-0" />
          {t('screen.agreement.objects.missing')}
        </p>
      )}
    </fieldset>
  )
}
