-- AD-29, AD-33, the money check's M-09 (decided by the author on 2026-12-01): a Milestone keeps when the handover it
-- waits on was sent. In a Self-mentored Job a Crew row that became ACTIVE after that time is no split party of the
-- release that answers the handover. submitted_at cannot say it: M2 writes submitted_at when it applies, which for a
-- Code Job is after the runner copied the Handover Commit. A signature moves the Job's version, so the copy's M2 is
-- refused as stale today and no such member reaches a release; the rule must not rest on that refusal, which a
-- handover that names the later version passes and a later change of M2's version check would remove.
-- M2 writes the column at every handover, from the send time delivery passes (never later than M2's own time), and
-- nothing clears it: it is read only while the Milestone is Submitted.
-- Milestones handed over before this migration take submitted_at, the best record there is; the rule reads the
-- earlier of the two times, so a row that has only submitted_at keeps the limit it had.
-- Personal data: none.

ALTER TABLE job.milestone
    ADD COLUMN handover_sent_at TIMESTAMPTZ;

UPDATE job.milestone SET handover_sent_at = submitted_at WHERE submitted_at IS NOT NULL;
