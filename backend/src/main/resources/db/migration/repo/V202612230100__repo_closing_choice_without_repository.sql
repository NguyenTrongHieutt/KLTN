-- Story 26.8 (R95, R97, FR-37, FR-38): the closing choice of a Job that has repositories and no linked repository.
-- The row is the choice's identity and the anchor of its deadline, its to-do and its reminder, and such a Job needs
-- all of them to receive its code by download, so the row no longer needs a Source Repository: both columns are
-- empty for a Job with none, and a Final Merge is never prepared for it. The two columns are set together or not at
-- all. The index that keeps one open row per Source Repository skips the rows that name none.
--
-- A row may also end NO_CODE: one that the earlier rule opened at the closure proposal of a Job that holds no accepted
-- code has nothing to choose, so J8 ends it and the Job ends as one with no code to receive.
-- Personal data: none added.

ALTER TABLE repo.final_merge_authorization
    ALTER COLUMN repository_github_id DROP NOT NULL,
    ALTER COLUMN repository_name DROP NOT NULL,
    ADD CONSTRAINT final_merge_authorization_repository_check
        CHECK ((repository_github_id IS NULL) = (repository_name IS NULL));

ALTER TABLE repo.final_merge_authorization
    DROP CONSTRAINT final_merge_authorization_end_reason_check,
    ADD CONSTRAINT final_merge_authorization_end_reason_check
        CHECK (end_reason IN ('PROPOSAL_ENDED', 'CANCELLED', 'DEADLINE', 'NO_CODE'));
