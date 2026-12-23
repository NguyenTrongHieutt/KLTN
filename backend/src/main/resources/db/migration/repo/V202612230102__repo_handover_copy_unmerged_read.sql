-- Story 26.8 (second review): a handover's pull request with no recorded merge is read back from GitHub before a
-- Job ends as holding no code and before an archive of its code is named. One GitHub shows unmerged belongs to a
-- handover that was returned or revised, or never accepted; the time of that answer is kept here, so the same pull
-- request is not asked for again on every download, and a Job whose pull requests were all read can end.
-- It is set only once the Job is Closing or has ended, when no handover is merged any more.
-- Personal data: none.

ALTER TABLE repo.handover_copy
    ADD COLUMN unmerged_read_at TIMESTAMPTZ;
