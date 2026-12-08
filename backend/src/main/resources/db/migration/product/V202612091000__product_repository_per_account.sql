-- AD-49, R76, R85 (Story 26.5): one Customer may link the same GitHub repository to several of their Products, one per
-- Job, and a repository held by another account's live Product is still refused (REPO_ALREADY_LINKED). The rule per
-- account is checked by product under a transaction-level advisory lock on the repository ID, so the unique index on
-- the live repository ID goes; a plain index keeps the lookup by repository ID.
-- The linked repository's languages, as GitHub gave them at the link, are shown on the Job Post; none without a link.
-- Personal data: none added (a repository's languages say nothing of a person).
DROP INDEX product.product_repository_live_idx;

CREATE INDEX product_repository_idx ON product.product (repository_github_id)
    WHERE deleted_at IS NULL AND repository_github_id IS NOT NULL;

ALTER TABLE product.product
    ADD COLUMN repository_languages TEXT[],
    ADD CONSTRAINT product_repository_languages_check CHECK (repository_github_id IS NOT NULL OR repository_languages IS NULL);
