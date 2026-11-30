package vn.vibefix.job.internal;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.shared.PlatformCounts;

/**
 * ADM-9's users by the roles they hold per Job (FR-62, UX-DR110, Story 20.3), on {@code job}'s own tables by
 * the relations {@code job.roleOf} reads (AD-43): {@code CUSTOMER} is the Customer of any Job they do not mentor,
 * {@code MENTOR} the Mentor recorded on any Job that is not Self-mentored, {@code SELF_MENTOR} the Customer who
 * mentors a Job of their own (the combined role, AD-47), and {@code CREW} a member of any Job's Crew whose row was
 * activated. A user is counted once in each role they hold in any Job, so one person may count under several keys; an
 * account holds no role of its own.
 */
@Component
class JobRoleCounts implements PlatformCounts {

	static final String USERS_BY_JOB_ROLE = "usersByJobRole";

	private final JdbcClient jdbc;

	JobRoleCounts(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(readOnly = true)
	public List<Count> counts() {
		return this.jdbc.sql("""
				SELECT (SELECT count(DISTINCT customer_account_id) FROM job.job WHERE product_deleted_at IS NULL
				            AND NOT (self_mentored AND mentor_account_id IS NOT NULL)) AS customers,
				       (SELECT count(DISTINCT mentor_account_id) FROM job.job WHERE mentor_account_id IS NOT NULL
				            AND NOT self_mentored AND product_deleted_at IS NULL) AS mentors,
				       (SELECT count(DISTINCT customer_account_id) FROM job.job WHERE self_mentored
				            AND mentor_account_id IS NOT NULL AND product_deleted_at IS NULL) AS self_mentors,
				       (SELECT count(DISTINCT member_account_id) FROM job.crew_row WHERE activated_at IS NOT NULL) AS crew
				""")
			.query((rs, n) -> List.of(new Count(USERS_BY_JOB_ROLE, "CUSTOMER", rs.getLong("customers")),
					new Count(USERS_BY_JOB_ROLE, "MENTOR", rs.getLong("mentors")),
					// AD-47 exception 10 (B-19): a Customer who mentors their own Job holds one role in it, the combined
					// one, so that Job counts them here once: not as a Customer and never as a Mentor. A Job they
					// have not started to mentor (a Draft, or one with no Mentor yet) counts them as its Customer.
					new Count(USERS_BY_JOB_ROLE, "SELF_MENTOR", rs.getLong("self_mentors")),
					new Count(USERS_BY_JOB_ROLE, "CREW", rs.getLong("crew"))))
			.single();
	}

}
