package vn.vibefix.dispute.internal;

import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.notification.Audience;
import vn.vibefix.notification.RecipientLookup;

/**
 * Confirms {@link Audience#DISPUTE_SIDE} (AD-20, AD-47 exception 7, B-08): an account on the Crew side stored on a
 * Self-mentored Job's Dispute when it opened, in whatever Crew state it is now. The Dispute is the request's subject
 * record; the class is never held on a Job alone. It reads the stored side itself: {@code notification} builds its
 * registry from every lookup, so a lookup cannot wait for a bean that sends notifications.
 */
@Component
class DisputeSideRecipients implements RecipientLookup {

	private final JdbcClient jdbc;

	DisputeSideRecipients(JdbcClient jdbc) {
		this.jdbc = jdbc;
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
		return audience == Audience.DISPUTE_SIDE && this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM dispute.crew_side WHERE dispute_id = :dispute AND member_account_id = :account)
				""").param("dispute", recordId).param("account", accountId).query(Boolean.class).single();
	}

}
