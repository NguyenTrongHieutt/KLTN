-- Story 26.2 (AD-50, D10, R90): each Milestone names what it delivers in the Agreement: "Mã nguồn" (CODE), "Tệp"
-- (FILE), "Liên kết" (LINK), one or more. The draft keeps them on job.milestone, as it keeps the title and the price;
-- each Agreement version stores them in its content. An empty set is a draft not finished yet: sharing or confirming
-- it is refused.
-- The Milestones that exist already delivered code, an Assessment's its report link, so they get that object. The
-- versions stored before this story name none; reading one, job takes the same object (Agreements.Content).
-- Personal data: none.

ALTER TABLE job.milestone
    ADD COLUMN handover_objects TEXT[] NOT NULL DEFAULT '{}'
        CONSTRAINT milestone_handover_objects_check CHECK (handover_objects <@ ARRAY['CODE', 'FILE', 'LINK']::TEXT[]);

UPDATE job.milestone m
SET handover_objects = CASE WHEN 'ASSESSMENT' = ANY (j.job_types) THEN ARRAY['LINK'] ELSE ARRAY['CODE'] END
FROM job.job j
WHERE j.id = m.job_id;
