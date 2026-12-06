-- Story 26.1, part d (R78, FR-80, AD-49): a Customer needs GitHub only when they choose a GitHub option of a Job, so
-- the to-do identity.link_github is no longer opened, at the first sign-in or after an unlink. The ones still open
-- would keep telling a person to link GitHub before posting, which is no longer true, so they close now. The type
-- stays in the catalog, so that the closed rows keep their title in the history.
-- Personal data: nothing new is kept.

UPDATE notification.todo
SET closed_at = now()
WHERE todo_key = 'identity.link_github' AND closed_at IS NULL;
