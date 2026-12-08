package vn.vibefix.job;

import java.util.UUID;

import vn.vibefix.shared.DomainEvent;

/**
 * The repository link of a published Job changed before its Agreement was complete (AD-49, R82): another repository,
 * one where there was none, or none any more. {@code matching} tells the Job's open applicants (FR-13, FR-81); their
 * Applications stay open.
 */
public record JobRepositoryLinkChanged(UUID eventId, UUID jobId) implements DomainEvent {
}
