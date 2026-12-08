-- AD-49, R75, R99 (Story 26.9): a follow-up Job records the Job it continues from: an Assessment's follow-up Draft,
-- or a Draft posted from a Closed Job's Product page. A Product and its Job are created together, so the Job row
-- carries the continuation. Deleting the earlier Job (its Product's deletion, NFR-10) clears it. Assessment
-- follow-ups opened before this version keep none: there is no production data, and the development database is
-- reset (R77).
-- Personal data: none.
ALTER TABLE job.job ADD COLUMN continues_from_job_id UUID REFERENCES job.job (id) ON DELETE SET NULL;

CREATE INDEX job_continues_from_idx ON job.job (continues_from_job_id) WHERE continues_from_job_id IS NOT NULL;
