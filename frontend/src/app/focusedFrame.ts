import { createContext } from 'react'

/** True inside `FocusedLayout`, so a screen shared with the other shells can take the focused column's width. */
export const FocusedFrame = createContext(false)
