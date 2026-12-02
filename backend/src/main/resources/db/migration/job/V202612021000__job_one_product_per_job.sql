-- AD-49, R73, R74 (Story 26.1): a Job Draft creates its own Product, so a Product has exactly one Job. The index on
-- product_id becomes unique; job.job keeps product_id NOT NULL, and every other table keeps its product_id as it is.
-- A Job left as a bare row by a Product deleted while a Milestone Split was open (product_deleted_at) keeps its
-- product_id, which no new Job can take: Product IDs are never reused.
-- No row is moved: the development database is reset at this cut-over (R77), and no production data exists. On a
-- database that holds a Product with several Jobs this migration fails, which is the intended stop.
DROP INDEX job.job_product_idx;
CREATE UNIQUE INDEX job_product_idx ON job.job (product_id);

-- R90, FR-9: "Bạn muốn nhận gì?" on the posting form. A hint only: it is shown on the Job Post and pre-fills the
-- Agreement draft (Story 26.2), and binds nobody. Empty when the Customer answered nothing.
-- Personal data: none.
ALTER TABLE job.job
    ADD COLUMN wanted_objects TEXT[] NOT NULL DEFAULT '{}'
        CONSTRAINT job_wanted_objects_check CHECK (wanted_objects <@ ARRAY['CODE', 'FILE', 'LINK']::TEXT[]);
