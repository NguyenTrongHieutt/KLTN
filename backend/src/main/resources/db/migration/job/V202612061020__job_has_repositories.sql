-- Story 26.3 (AD-50 fact 2, R86): whether a Job has repositories is decided once, at J6, from the signed Agreement and
-- the Product's link, and every repository step reads it. Until J6 it is unknown (NULL).
-- Every Job that has started before this story had a linked Product and repositories (an Assessment its read-only
-- copy): a Job past Agreement, or one whose Milestone 1 was funded before it was cancelled.
-- Personal data: none.

ALTER TABLE job.job ADD COLUMN has_repositories BOOLEAN;

UPDATE job.job j
SET has_repositories = TRUE
WHERE j.state IN ('STARTING', 'ACTIVE', 'CLOSING', 'CLOSED')
   OR EXISTS (SELECT 1 FROM job.milestone m WHERE m.job_id = j.id AND m.funded_at IS NOT NULL);
