-- R84, Story 26.6 default 8, the author's decision of 2026-12-10: "Xem mã trên GitHub" turns on at most three times per
-- Job in 24 hours, since each switch-on invites the Customer again through the Platform App and sends an e-mail. Each
-- row is one switch-on the Customer's command made (off to on); the command counts them under the Job's latest Setup
-- attempt lock and deletes the rows older than 24 hours. A Product's deletion deletes its Jobs' rows.
-- Personal data: none (the Job and a time only).

CREATE TABLE repo.read_switch_on
(
    id             UUID PRIMARY KEY,
    job_id         UUID        NOT NULL,
    switched_on_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX read_switch_on_job_idx ON repo.read_switch_on (job_id, switched_on_at);

GRANT SELECT, INSERT, DELETE ON repo.read_switch_on TO ${runtime_role};
