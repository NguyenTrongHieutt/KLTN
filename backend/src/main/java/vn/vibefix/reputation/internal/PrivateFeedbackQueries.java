package vn.vibefix.reputation.internal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.reputation.PrivateFeedback;

/**
 * {@link PrivateFeedback} (FR-78, FR-62): only Administrator surfaces call it (Story 10.1). The
 * statistics stay empty below 5 feedbacks across 3 Mentors, so no figure points to one author. Feedback on the
 * Customer of a Self-mentored Job ({@code subject_role = 'CUSTOMER'}) follows the same thresholds, counted apart.
 */
@Component
class PrivateFeedbackQueries implements PrivateFeedback {

	static final int THRESHOLD_COUNT = 3;

	static final BigDecimal THRESHOLD_AVERAGE = new BigDecimal("3");

	static final int STATISTICS_COUNT = 5;

	static final int STATISTICS_MENTORS = 3;

	private final JdbcClient jdbc;

	PrivateFeedbackQueries(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	static final String MENTOR = "MENTOR";

	static final String CUSTOMER = "CUSTOMER";

	@Override
	public Optional<Summary> summary(UUID mentorId) {
		return summaries(MENTOR, mentorId).stream().findFirst();
	}

	@Override
	public List<Summary> belowThreshold() {
		return below(MENTOR);
	}

	@Override
	public Optional<Statistics> statistics() {
		return statistics(MENTOR);
	}

	@Override
	public Optional<Summary> customerSummary(UUID customerId) {
		return summaries(CUSTOMER, customerId).stream().findFirst();
	}

	@Override
	public List<Summary> customersBelowThreshold() {
		return below(CUSTOMER);
	}

	@Override
	public Optional<Statistics> customerStatistics() {
		return statistics(CUSTOMER);
	}

	private List<Summary> below(String subjectRole) {
		return summaries(subjectRole, null).stream()
			.filter(summary -> summary.count() >= THRESHOLD_COUNT && summary.average().compareTo(THRESHOLD_AVERAGE) < 0)
			.toList();
	}

	private Optional<Statistics> statistics(String subjectRole) {
		return this.jdbc.sql("""
				SELECT round(avg(stars), 1) AS average, count(*) AS n, count(DISTINCT mentor_account_id) AS mentors
				FROM reputation.private_feedback WHERE subject_role = :role
				""").param("role", subjectRole)
			.query((rs, n) -> new Statistics(rs.getObject("average", BigDecimal.class), rs.getInt("n"), rs.getInt("mentors")))
			.optional()
			.filter(stats -> stats.count() >= STATISTICS_COUNT && stats.mentors() >= STATISTICS_MENTORS);
	}

	/** One role's feedback only: feedback on a Customer who mentors never enters a figure about Mentors (R60). */
	private List<Summary> summaries(String subjectRole, @Nullable UUID mentorId) {
		var statement = this.jdbc.sql("""
				SELECT mentor_account_id, round(avg(stars), 1) AS average, count(*) AS n,
				       coalesce(array_agg(comment ORDER BY created_at, id) FILTER (WHERE comment IS NOT NULL), '{}') AS comments
				FROM reputation.private_feedback
				WHERE subject_role = :role
				""" + (mentorId == null ? "" : " AND mentor_account_id = :mentor") + """

				GROUP BY mentor_account_id ORDER BY mentor_account_id
				""").param("role", subjectRole);
		if (mentorId != null) {
			statement = statement.param("mentor", mentorId);
		}
		return statement.query((rs, n) -> {
			List<String> comments = new ArrayList<>();
			for (Object comment : (Object[]) rs.getArray("comments").getArray()) {
				comments.add((String) comment);
			}
			return new Summary(rs.getObject("mentor_account_id", UUID.class), rs.getObject("average", BigDecimal.class),
					rs.getInt("n"), List.copyOf(comments));
		}).list();
	}

}
