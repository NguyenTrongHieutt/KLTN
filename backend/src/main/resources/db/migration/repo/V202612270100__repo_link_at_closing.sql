-- Story 26.8, Tier 2 (FR-37, FR-38, AD-11, AD-49, R95, R96): a repository linked while the Job is Closing.
--
-- The Final Merge into such a repository pushes the accepted code's whole history, which has nothing in common with
-- the repository, and a run's own token may push no commit that changes a file under .github/workflows/. A handover
-- is refused when its range leaves such a file changed, but a file added and removed again stays in the history. So
-- each merged handover's history is read once, and the answer is kept here: null while it was not read, an empty
-- list when no commit reachable from the Handover Commit changed a path there, else the paths GitHub named. The
-- runtime role could only insert and delete these rows; it may now set this one column.
--
-- The Sensitive Changes of a Job that started from the platform's own commit are the whole product, and GitHub's
-- compare lists 300 files at most: sensitive_truncated says the list was cut, so the screen never shows a cut list as
-- the Job's Sensitive Changes.
--
-- A Final Merge the Customer confirmed may wait for them too (the Source App or vibefix.yml is no longer in the
-- repository): the run's operation records that wait as the check does, so the closing card names it and the closing
-- choice's Deadline can end a Job whose run can no longer start. The wait was a CHECKING row's alone.
--
-- That Deadline cannot look at GitHub, and the wait on record may be half an hour old: the Customer may have put the
-- Source App back since. So the Deadline ends nothing itself. deadline_passed records that the closing choice's time
-- is over, and the run's operation, which reads GitHub, ends the Final Merge at its next look that finds the
-- repository still out of reach.
--
-- The check of the accepted code was requested under the closing choice's ID, so a check that had ended for good
-- (failed, or found obsolete after an Administrator's retry) was joined by every later request and never ran again:
-- the row stayed "checking" with nothing behind it. check_id is the one check a row asks for, and a new row asks
-- for a new one. Rows from before have none and keep the choice's ID.
-- Personal data: none; paths of workflow files, two flags, an ID of a check, and a reason code.

ALTER TABLE repo.handover_merge
    ADD COLUMN workflow_history TEXT[];

GRANT UPDATE (workflow_history) ON repo.handover_merge TO ${runtime_role};

ALTER TABLE repo.final_merge
    ADD COLUMN sensitive_truncated BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN deadline_passed BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN check_id UUID,
    DROP CONSTRAINT final_merge_wait_check,
    ADD CONSTRAINT final_merge_wait_check CHECK ((waiting_for IS NULL OR status IN ('CHECKING', 'CONFIRMED', 'RUNNING'))
        AND (next_check_at IS NULL OR waiting_for IS NOT NULL)
        AND (waiting_for IS NULL OR waiting_for = 'REVOCATION' OR next_check_at IS NOT NULL));
