-- Story 26.7 (R86, R87, AD-11, AD-50, FR-18; Spike S7 part A, 2026-12-22): a Job whose Agreement names code and whose
-- Product has no linked repository gets both platform repositories from one commit of the platform's own, a README
-- naming the Job. Such a Setup is "seeded": it checks no Source App and no vibefix.yml, asks the Customer for no
-- self-confirmation, and dispatches no copy run. J6 starts it RUNNING at once, under the JOB_SETUP marker. The
-- contents endpoint makes each repository's first commit, the Git database endpoints make the Intermediary's commit
-- again in the Working Repository, and the Working Repository's default branch is moved to it, before anybody is
-- invited. approved_sha, head_sha and default_branch then hold that commit and its branch, so the handover's range,
-- the pull request's base and the Final Merge's precondition read them as they do for a copied start.
-- The CHECKs that tie a running attempt, its repositories and its head to a confirmation are relaxed for a seeded row
-- only; a row that is not seeded is held to exactly what it was. A seeded row is never an assessment, never waits for
-- the Customer, and holds no confirmation, Source name or run. When the lane's retries run out it blocks SEED_FAILED.
-- Old rows: every Setup there is copied a Source Repository, so the default false is right for all of them.
-- Personal data: none; repo.job_setup holds internal IDs, repository names and times only.

ALTER TABLE repo.job_setup
    ADD COLUMN seeded BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE repo.job_setup
    DROP CONSTRAINT job_setup_blocked_reason_check,
    DROP CONSTRAINT job_setup_running_check,
    DROP CONSTRAINT job_setup_intermediary_check,
    DROP CONSTRAINT job_setup_confirmed_check;

ALTER TABLE repo.job_setup
    ADD CONSTRAINT job_setup_blocked_reason_check CHECK (blocked_reason IN ('SOURCE_APP_MISSING',
        'SOURCE_APP_WRONG_REPOSITORY', 'WORKFLOW_MISSING', 'WORKFLOW_MISMATCH', 'WORKFLOW_TOO_OLD',
        'NO_ADMIN_PERMISSION', 'EXCHANGE_REFUSED', 'RUN_FAILED', 'ACTIONS_QUOTA', 'SEED_FAILED')),
    -- A seeded attempt runs from its start: there is no confirmation to wait for.
    ADD CONSTRAINT job_setup_running_check CHECK (status <> 'RUNNING' OR confirmation_id IS NOT NULL OR seeded),
    ADD CONSTRAINT job_setup_intermediary_check CHECK (intermediary_at IS NULL
        OR ((confirmed_at IS NOT NULL OR seeded) AND intermediary_github_id IS NOT NULL)),
    -- approved_sha is the commit the repositories start from: the head the Customer confirmed, or a seeded attempt's own.
    ADD CONSTRAINT job_setup_confirmed_check CHECK ((seeded OR (confirmed_at IS NULL) = (approved_sha IS NULL))
        AND (confirmed_at IS NULL OR checked_at IS NOT NULL) AND (confirmation_id IS NULL OR confirmed_at IS NOT NULL)),
    ADD CONSTRAINT job_setup_seeded_check CHECK (NOT seeded OR (NOT assessment AND status <> 'CONFIRMING'
        AND checked_at IS NULL AND confirmed_at IS NULL AND confirmation_id IS NULL AND source_full_name IS NULL
        AND correlation_id IS NULL AND exchange_reason IS NULL
        AND (blocked_reason IS NULL OR blocked_reason = 'SEED_FAILED')
        -- The seed is recorded once both repositories were read back, with its branch.
        AND (approved_sha IS NULL OR (working_at IS NOT NULL AND default_branch IS NOT NULL AND head_sha = approved_sha))
        AND (copied_at IS NULL OR approved_sha IS NOT NULL))),
    ADD CONSTRAINT job_setup_seed_failed_check CHECK (blocked_reason IS DISTINCT FROM 'SEED_FAILED' OR seeded);
