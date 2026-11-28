-- FR-36, AD-47 exception 3, R56, R57 (Story 25.7, part b): in a Self-mentored Job the Customer, who is the Mentor,
-- proposes a Change Request. A later due date takes effect at once. Any other change needs the agreement of every Crew
-- member who counted when it was proposed (job.proposal_answer, proposal_kind CHANGE_REQUEST), within the period that
-- already sets a cancellation's confirmation, and lapses otherwise. answer_by is that period's end, set when the request
-- asks the members and empty in a normal Job, whose request has no date.
-- dates_moved_alone marks a request that only moved due dates later and took effect at once with nobody asked (R19):
-- the Agreement version it wrote restates no other date, so FR-87's late-funding days are not counted from it.
-- Personal data: none. A date and a mark beside rows the Job's deletion already takes.

ALTER TABLE job.change_request
    ADD COLUMN answer_by TIMESTAMPTZ,
    ADD COLUMN dates_moved_alone BOOLEAN NOT NULL DEFAULT FALSE;
