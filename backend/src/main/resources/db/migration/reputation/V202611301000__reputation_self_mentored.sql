-- A Self-mentored Job after it ends (FR-49, FR-50, FR-78, AD-47 exception 8, Story 25.8). Its Customer is its Mentor,
-- so the Rating Window records the mode: there is no Customer-Mentor pair, and the Customer rates each member with the
-- Mentor's Rating of a member. A member's private feedback is then about the Customer, and is kept apart from feedback
-- on Mentors (R60): subject_role says which, while mentor_account_id keeps naming the person it is about. The Customer
-- gets no Mentor Portfolio Entry, and a member's entry from such a Job carries the tag "Tự hướng dẫn" (R52).
--
-- Rows written before this migration keep the defaults. reputation may not read job's mode column here, and no
-- Self-mentored Job has ended outside a development database.
-- Personal data: no new kind. The columns say which role a piece of feedback is about and how an entry is tagged;
-- they are exported, erased and deleted with their rows, as before (ReputationPersonalData).

ALTER TABLE reputation.rating_window
    ADD COLUMN self_mentored BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE reputation.private_feedback
    ADD COLUMN subject_role TEXT NOT NULL DEFAULT 'MENTOR'
        CONSTRAINT private_feedback_subject_role_check CHECK (subject_role IN ('MENTOR', 'CUSTOMER'));

ALTER TABLE reputation.portfolio_entry
    ADD COLUMN self_mentored BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE reputation.portfolio_entry
    ADD CONSTRAINT portfolio_entry_no_mentor_of_own_job_check CHECK (NOT (self_mentored AND role = 'MENTOR'));
