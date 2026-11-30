/**
 * Disputes (FR-52, FR-54, AD-31): the Customer or the Mentor opens one on a running Job (in a Self-mentored Job, the
 * Customer or an active Crew member, the Crew being the other side: AD-47 exception 7), which freezes
 * its money and pausable Deadlines (§4.0 freeze rule) until an Administrator decides and the System
 * executes the decision (Story 9.5). The other side gets a statement period (Story 15.1), and the assignee
 * reads the Evidence Package, assembled on demand from the owning modules' queries and the grant pushed down
 * to {@code chat} and {@code job}, each view audited (Story 15.2). A decision keeps an evidence snapshot of IDs,
 * versions, counts, and totals that outlives the NFR-10 retirement of the Job's data (Story 15.3). Its "criteria" tab
 * shows each handover's images and links, and the module answers {@code delivery}'s port
 * {@link vn.vibefix.delivery.HandoverEvidenceReaders} so the assignee opens those images: a check of the case, audited,
 * never a grant (Story 24.3b).
 * <p>
 * Team Issues (FR-79, AD-40, Tier 3), kept apart from Disputes: a Crew member raises one with the Job's
 * Mentor about their share of a Held Milestone, which holds the two parties' parts through {@code payment},
 * or about the Rating the Mentor gave them. They never freeze the Job, and the Customer never sees them.
 * <p>
 * Split Resolutions (FR-84, AD-40): a party other than the Mentor asks an Administrator to decide a Milestone Split, which holds
 * the whole Milestone's money in {@code job} and {@code payment} until it is withdrawn or decided, from the Split Evidence
 * Package assembled from {@code job}, {@code delivery}, {@code chat} and {@code identity}, its "Bàn giao" tab the Milestone's
 * handovers (Story 24.3b). They never freeze the
 * Job or read its state, carry on after it ends, and the Customer never sees them.
 * <p>
 * Public API: {@link vn.vibefix.dispute.DisputeQueue}, the Disputes awaiting a decision for ADM-1. The
 * HTTP endpoints, the execution, and the personal-data participant are wiring in {@code dispute.internal}.
 */
@ApplicationModule(allowedDependencies = { "shared", "audit", "identity", "notification", "operations", "timers", "job",
		"payment", "reputation", "delivery", "repo", "chat" })
package vn.vibefix.dispute;

import org.springframework.modulith.ApplicationModule;
