import { useEffect } from 'react'
import { useSession } from '@/features/identity/useSession'
import { applyTheme, DEFAULT_THEME } from '@/theme/accountTheme'

/** The account's theme while a signed-in shell is on screen; light again after signing out (UX-DR5). */
export function useAccountTheme() {
  const theme = useSession().data?.account?.theme
  useEffect(() => {
    if (!theme) {
      return undefined
    }
    applyTheme(theme)
    return () => applyTheme(DEFAULT_THEME)
  }, [theme])
}
