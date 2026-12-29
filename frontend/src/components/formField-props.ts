/** The accessibility attributes of a field's control. */
export function fieldProps(id: string, error?: string, helper?: string) {
  const describedBy = [helper ? `${id}-helper` : null, error ? `${id}-error` : null].filter(Boolean).join(' ')
  return {
    id,
    name: id,
    'aria-invalid': error ? true : undefined,
    'aria-describedby': describedBy || undefined,
  }
}

/**
 * The text input of the design system, at the one control height (44 px below 768 px). A text area takes the same
 * class without that height: it is as tall as its `rows` or its own `min-h-*` says, which the control height would
 * otherwise override.
 */
export const inputClass =
  '[&:not(textarea)]:min-h-tap-min w-full rounded-lg border border-input bg-card px-3 py-2 text-body md:[&:not(textarea)]:min-h-control-compact md:py-1.5 md:text-body-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring aria-invalid:border-destructive'
