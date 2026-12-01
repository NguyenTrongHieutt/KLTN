package vn.vibefix.delivery.internal;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.job.CrewLeaveHold;

/**
 * {@link CrewLeaveHold} (R72): an acceptance of the handover holds the members while its merge runs, and after its merge
 * failed until the daily read-back shows the pull request unmerged ({@link AcceptanceMerges#reconcile}). A failed merge
 * may have merged on GitHub all the same; the read-back then accepts for the members who are there, so none may have
 * left in between. {@code job} asks only about the handover a Submitted Milestone stands on.
 */
@Component
class UnresolvedAcceptances implements CrewLeaveHold {

	private final JdbcClient jdbc;

	UnresolvedAcceptances(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(readOnly = true)
	public boolean holds(UUID handoverId) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM delivery.handover_acceptance WHERE handover_id = :handover
				    AND (status = 'MERGING' OR (status = 'FAILED' AND not_merged_at IS NULL)))
				""").param("handover", handoverId).query(Boolean.class).single();
	}

}
