-- FR-52 to FR-54, FR-59, AD-47 exception 7, B-08 (Story 25.7, part c): the sides of a Dispute of a Self-mentored Job
-- are the Customer and the Crew. A member opens one (opened_by CREW) and the Crew sends one statement (side CREW).
-- The Crew side is fixed when the Dispute opens and never changes: one row per member, the counted ACTIVE members at
-- that time or, with none, the members who were ACTIVE since the Held Milestone's M1 (job.disputeCrewSideOf).
-- A normal Job's Dispute has no row here. self_mentored records the Job's mode at the opening, which fixed the sides:
-- the Dispute's grant then reads the Crew Chat in place of the Job Chat (AD-20).
-- Personal data: the member's account. Cleared on erasure and deleted with the Product (DisputePersonalData).

ALTER TABLE dispute.dispute DROP CONSTRAINT dispute_opened_by_check;

ALTER TABLE dispute.dispute
    ADD CONSTRAINT dispute_opened_by_check CHECK (opened_by IN ('CUSTOMER', 'MENTOR', 'SYSTEM', 'CREW')),
    ADD COLUMN self_mentored BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT dispute_crew_opener_check CHECK (opened_by <> 'CREW' OR self_mentored);

ALTER TABLE dispute.statement DROP CONSTRAINT statement_side_check;

ALTER TABLE dispute.statement
    ADD CONSTRAINT statement_side_check CHECK (side IN ('CUSTOMER', 'MENTOR', 'CREW'));

CREATE TABLE dispute.crew_side
(
    id                UUID PRIMARY KEY,
    dispute_id        UUID        NOT NULL REFERENCES dispute.dispute (id),
    member_account_id UUID,
    created_at        TIMESTAMPTZ NOT NULL,
    UNIQUE (dispute_id, member_account_id)
);

-- An erasure and its blocker look a member up across Disputes.
CREATE INDEX crew_side_member_idx ON dispute.crew_side (member_account_id) WHERE member_account_id IS NOT NULL;

GRANT SELECT, INSERT, DELETE ON dispute.crew_side TO ${runtime_role};

GRANT UPDATE (member_account_id) ON dispute.crew_side TO ${runtime_role};
