-- R72 (FR-33, FR-82, SG-29): a failed acceptance merge may have merged on GitHub all the same, and the daily
-- reconciliation finds out. not_merged_at is when that read-back last showed the pull request unmerged. Until it is
-- set, a FAILED acceptance of the handover a Submitted Milestone stands on keeps the members of a Self-mentored Job
-- from leaving (job.CrewLeaveHold), because the read-back would accept for the members who are there then.

ALTER TABLE delivery.handover_acceptance ADD COLUMN not_merged_at TIMESTAMPTZ;
