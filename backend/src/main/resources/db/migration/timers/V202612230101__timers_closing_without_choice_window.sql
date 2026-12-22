-- Story 26.8 (R95, AD-7): Story 26.7 ended a Job that started from the platform's commit with a Deadline of its own,
-- repo.closing_without_choice, scheduled twice: 'window' for the end of the closing period and 'nothing' for now when
-- the Job held no accepted code. Such a Job now gets the closing choice's own row and deadline, and the kind is kept
-- for the one case with nothing to choose: no accepted code. A 'window' row still waiting belongs to a Job in Closing
-- that has no row yet. It is made due now, so its handler opens the choice (with the full period from then) or, with
-- no accepted code, ends the Job; a paused one is due as soon as its Job thaws.

UPDATE timers.deadline SET due_at = now()
WHERE kind = 'repo.closing_without_choice' AND generation = 'window' AND status = 'PENDING';

UPDATE timers.deadline SET remaining_ms = 0
WHERE kind = 'repo.closing_without_choice' AND generation = 'window' AND status = 'PAUSED';
