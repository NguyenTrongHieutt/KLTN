package vn.vibefix.job;

import java.util.UUID;

import vn.vibefix.shared.DomainEvent;

/**
 * The repository link of a published Job changed before its Agreement was complete (AD-49, R82): another repository,
 * one where there was none, or none any more. {@code matching} tells the Job's open applicants (FR-13, FR-81), and
 * before the Agreement the selected Mentor too; their Applications stay open.
 * @param agreement whether the Job is in Agreement, where {@code job} tells the Mentor itself
 */
public record JobRepositoryLinkChanged(UUID eventId, UUID jobId, boolean agreement) implements DomainEvent {
}
