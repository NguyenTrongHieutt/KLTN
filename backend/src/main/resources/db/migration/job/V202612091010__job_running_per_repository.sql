-- AD-49, R76 (Story 26.5): at most one non-Assessment Job linked to a repository runs at a time, counted per linked
-- repository and no longer per Product. With one Product per Job the partial unique index on job.job (product_id)
-- refuses nothing; J6 checks the rule under a transaction-level advisory lock on the permanent repository ID, its only
-- guard, because the repository ID is product's (AD-2).
-- Personal data: none.
DROP INDEX job.job_code_job_running_idx;
