-- FR-36, FR-87, AD-47 exception 3, R19 (Story 25.7, part b): dates_moved_alone marks a Change Request of a Self-mentored
-- Job that only moved due dates later and took effect at once, with nobody asked. The Agreement version it wrote
-- restates no other date, so the late-funding days of FR-87 are not counted from that version's confirmation
-- (DueDates.plannedStart passes it over). False for every request of a normal Job and for one the members answered.
-- Personal data: none. A mark beside rows the Job's deletion already takes.

ALTER TABLE job.change_request
    ADD COLUMN dates_moved_alone BOOLEAN NOT NULL DEFAULT FALSE;
