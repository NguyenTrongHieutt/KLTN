package vn.vibefix.dispute.internal;

import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import vn.vibefix.notification.Audience;
import vn.vibefix.notification.RecipientLookup;

/**
 * Confirms {@link Audience#DISPUTE_SIDE} (AD-20, AD-47 exception 7, B-08): an account on the Crew side stored on a
 * Self-mentored Job's Dispute when it opened, in whatever Crew state it is now. The Dispute is the request's subject
 * record; the class is never held on a Job alone.
 */
@Component
class DisputeSideRecipients implements RecipientLookup {

	private final Disputes disputes;

	DisputeSideRecipients(Disputes disputes) {
		this.disputes = disputes;
	}

	@Override
	public Set<Audience> audiences() {
		return Set.of(Audience.DISPUTE_SIDE);
	}

	@Override
	public boolean holds(UUID accountId, Audience audience, @Nullable UUID jobId) {
		return false;
	}

	@Override
	public boolean holdsOnRecord(UUID accountId, Audience audience, UUID recordId) {
		return audience == Audience.DISPUTE_SIDE && this.disputes.onCrewSide(recordId, accountId);
	}

}
