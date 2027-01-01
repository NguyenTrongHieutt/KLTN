-- FR-36, FR-87, AD-47 exception 3 (R72): agreed_at is the moment the agreement of a Self-mentored Job's Change Request
-- became complete: the last member who counts agreed, or the one who had not answered left. The request takes effect
-- then, or later where the Job is busy or a Dispute freezes it, so the day its Agreement version is confirmed can be
-- weeks after the parties stated its dates. The late-funding days of FR-87 are counted from agreed_at for such a
-- version (DueDates.plannedStart), since nobody could pay during a freeze. Empty for a request of a normal Job, for
-- one nobody was asked about, and for every request agreed before this column: those count from the confirmation.
-- Personal data: none. A date beside rows the Job's deletion already takes.

ALTER TABLE job.change_request
    ADD COLUMN agreed_at TIMESTAMPTZ;

GRANT UPDATE (agreed_at) ON job.change_request TO ${runtime_role};
