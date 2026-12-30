/** The Job states a started Job is in: from Active on (J7, FR-22), where its handovers live. */
const STARTED_STATES = ['ACTIVE', 'CLOSING', 'CLOSED']

export function hasStarted(state: string): boolean {
  return STARTED_STATES.includes(state)
}

/** The states the Crew is recruited in: from J4 until J8 (AD-41). */
const RECRUITING_STATES = ['AGREEMENT', 'STARTING', 'ACTIVE']

export function isRecruiting(state: string): boolean {
  return RECRUITING_STATES.includes(state)
}
