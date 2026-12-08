-- R84, AD-11 (Story 26.6): "Xem mã trên GitHub", the Customer's read of the Intermediary Repository, is a switch. Its
-- value is the latest Setup attempt's customer_read: J6's first attempt records it on when the Product links a
-- repository and off otherwise, and "Thử lại" copies it. A Setup from before this story reads as it stands: a done one
-- is on only while the Customer holds a live read (not REVOKING, REVOKED or LAPSED), so a Setup that never granted
-- them, or a read a lock is revoking, reads off; one not done yet stays on, and Setup's grant decides it.
-- Each switch-on grants the Customer anew, so their key holds only among live rows: a revoked or lapsed read leaves
-- its row as history beside the next one. The team's key is unchanged.
-- Personal data: none new (the switch is the Job's; repo.job_grant's personal data is as before).

ALTER TABLE repo.job_setup ADD COLUMN customer_read BOOLEAN NOT NULL DEFAULT TRUE;

UPDATE repo.job_setup s SET customer_read = FALSE
WHERE s.status = 'DONE'
  AND NOT EXISTS (SELECT 1 FROM repo.job_grant g
                  WHERE g.job_id = s.job_id AND g.role = 'CUSTOMER'
                    AND g.status NOT IN ('REVOKING', 'REVOKED', 'LAPSED'));

DO $$
DECLARE
    found RECORD;
BEGIN
    FOR found IN SELECT conname FROM pg_constraint
                 WHERE conrelid = 'repo.job_grant'::regclass AND contype = 'u'
    LOOP
        EXECUTE format('ALTER TABLE repo.job_grant DROP CONSTRAINT %I', found.conname);
    END LOOP;
END $$;

CREATE UNIQUE INDEX job_grant_team_key ON repo.job_grant (job_id, account_id, repository_github_id)
    WHERE role <> 'CUSTOMER';

CREATE UNIQUE INDEX job_grant_customer_live_key ON repo.job_grant (job_id, account_id, repository_github_id)
    WHERE role = 'CUSTOMER' AND status NOT IN ('REVOKED', 'LAPSED');
