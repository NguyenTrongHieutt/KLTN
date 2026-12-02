-- AD-49, R73, R78 (Story 26.1): a Product is created by its Job Draft with no GitHub repository. The repository
-- columns, the three statements the Customer accepts at the link step, their time, and the Source App and workflow
-- status become nullable together: a Product either has a linked repository with all of them, or none of them.
-- repository_fork_parent, source_checked_at and workflow_blob were nullable already; an unlinked Product has none.
-- source_status keeps its default 'READY' for the rows that name a repository and no status (the fixtures of the
-- tests written before the status existed); a Product created with no repository sets it to NULL itself, and the
-- check below refuses one that does not.
-- Personal data: none added.
ALTER TABLE product.product
    ALTER COLUMN repository_github_id DROP NOT NULL,
    ALTER COLUMN repository_full_name DROP NOT NULL,
    ALTER COLUMN repository_owner_type DROP NOT NULL,
    ALTER COLUMN repository_default_branch DROP NOT NULL,
    ALTER COLUMN public_notice_version DROP NOT NULL,
    ALTER COLUMN copy_permission_version DROP NOT NULL,
    ALTER COLUMN detection_notice_version DROP NOT NULL,
    ALTER COLUMN acknowledged_at DROP NOT NULL,
    ALTER COLUMN source_status DROP NOT NULL,
    ADD CONSTRAINT product_repository_link_check CHECK (
        (repository_github_id IS NULL AND repository_full_name IS NULL AND repository_owner_type IS NULL
            AND repository_default_branch IS NULL AND repository_fork_parent IS NULL
            AND public_notice_version IS NULL AND copy_permission_version IS NULL
            AND detection_notice_version IS NULL AND acknowledged_at IS NULL AND source_status IS NULL
            AND source_checked_at IS NULL AND workflow_blob IS NULL)
        OR (repository_github_id IS NOT NULL AND repository_full_name IS NOT NULL
            AND repository_owner_type IS NOT NULL AND repository_default_branch IS NOT NULL
            AND public_notice_version IS NOT NULL AND copy_permission_version IS NOT NULL
            AND detection_notice_version IS NOT NULL AND acknowledged_at IS NOT NULL
            AND source_status IS NOT NULL));
