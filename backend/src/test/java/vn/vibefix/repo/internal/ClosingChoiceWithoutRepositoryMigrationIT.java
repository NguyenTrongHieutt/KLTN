package vn.vibefix.repo.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import vn.vibefix.support.PostgresTestDatabase;

/**
 * Story 26.8's two migrations on a database from before them (R95, AD-7).
 * <p>
 * {@code repo}: a closing-choice row may name no Source Repository, with both columns empty together, and a row that
 * names one is left as it was. {@code timers}: a {@code repo.closing_without_choice} Deadline that Story 26.7
 * scheduled for the end of the closing period ({@code window}) is made due, so that its handler opens the closing
 * choice of a Job in Closing that has no row yet; the one due at once ({@code nothing}), a finished one and every
 * other kind are left alone.
 */
class ClosingChoiceWithoutRepositoryMigrationIT {

	private static final PostgresTestDatabase database = PostgresTestDatabase.instance();

	/** The migration before these: Story 26.7's seeded Setup. */
	private static final String BEFORE = "202612221500";

	private static final String JOB = "00000000-0000-7000-8000-00000000e001";

	private static final String PRODUCT = "00000000-0000-7000-8000-00000000e002";

	@Test
	void aChoiceMayNameNoRepositoryAndTheDeadlinesOfThePeriodAreMadeDue() throws Exception {
		String db = database.createScratchDatabase();
		flyway(db, BEFORE).migrate();
		execute(db, """
				INSERT INTO repo.final_merge_authorization (id, job_id, product_id, repository_github_id, repository_name,
				    status, requested_at)
				VALUES (gen_random_uuid(), '%s', '%s', 4711, 'quan-may/so-dat-ban', 'REQUESTED', now())
				""".formatted(JOB, PRODUCT),
				deadline("repo.closing_without_choice", "window", "PENDING", "now() + interval '6 days'", "NULL", "NULL"),
				deadline("repo.closing_without_choice", "window", "PAUSED", "NULL", "432000000", "NULL"),
				deadline("repo.closing_without_choice", "window", "FIRED", "NULL", "NULL", "now() - interval '1 day'"),
				deadline("repo.closing_without_choice", "nothing", "PENDING", "now() + interval '3 days'", "NULL", "NULL"),
				deadline("repo.final_merge_deadline", "window", "PENDING", "now() + interval '6 days'", "NULL", "NULL"));

		flyway(db, "latest").migrate();

		assertThat(rows(db, """
				SELECT generation || ' ' || status || ' ' || CASE WHEN due_at <= now() THEN 'due' WHEN due_at IS NULL THEN '-'
				    ELSE 'later' END || ' ' || coalesce(remaining_ms::text, '-')
				FROM timers.deadline WHERE kind = 'repo.closing_without_choice' ORDER BY generation, status
				""")).as("the period's Deadlines are due, pending or as soon as their Job thaws; the others are as they were")
			.containsExactly("nothing PENDING later -", "window FIRED - -", "window PAUSED - 0", "window PENDING due -");
		assertThat(rows(db, """
				SELECT CASE WHEN due_at > now() THEN 'later' ELSE 'due' END FROM timers.deadline
				WHERE kind = 'repo.final_merge_deadline'
				""")).as("another kind's generation of the same name is not touched").containsExactly("later");

		assertThat(rows(db, "SELECT repository_github_id || ' ' || repository_name FROM repo.final_merge_authorization"))
			.as("a row that names its Source Repository keeps it").containsExactly("4711 quan-may/so-dat-ban");
		execute(db, """
				INSERT INTO repo.final_merge_authorization (id, job_id, product_id, status, requested_at)
				VALUES (gen_random_uuid(), gen_random_uuid(), '%s', 'REQUESTED', now())
				""".formatted(PRODUCT), """
				INSERT INTO repo.final_merge_authorization (id, job_id, product_id, status, requested_at)
				VALUES (gen_random_uuid(), gen_random_uuid(), '%s', 'REQUESTED', now())
				""".formatted(PRODUCT));
		assertThat(rows(db, "SELECT count(*)::text FROM repo.final_merge_authorization WHERE repository_github_id IS NULL"))
			.as("two open choices with no repository do not collide on the one-per-repository index").containsExactly("2");
		assertThatThrownBy(() -> execute(db, """
				INSERT INTO repo.final_merge_authorization (id, job_id, product_id, repository_github_id, status, requested_at)
				VALUES (gen_random_uuid(), gen_random_uuid(), '%s', 4712, 'REQUESTED', now())
				""".formatted(PRODUCT))).as("an ID with no name is refused")
			.hasMessageContaining("final_merge_authorization_repository_check");
		execute(db, """
				UPDATE repo.final_merge_authorization SET status = 'ENDED', end_reason = 'NO_CODE', ended_at = now()
				WHERE repository_github_id = 4711
				""");
		assertThat(rows(db, "SELECT end_reason FROM repo.final_merge_authorization WHERE repository_github_id = 4711"))
			.as("a row may end as one with no code to receive").containsExactly("NO_CODE");
		assertThatThrownBy(() -> execute(db, """
				UPDATE repo.final_merge_authorization SET status = 'ENDED', end_reason = 'SOMETHING_ELSE', ended_at = now()
				WHERE repository_github_id IS NULL
				""")).hasMessageContaining("final_merge_authorization_end_reason_check");
		assertThatThrownBy(() -> execute(db, """
				INSERT INTO repo.final_merge_authorization (id, job_id, product_id, repository_name, status, requested_at)
				VALUES (gen_random_uuid(), gen_random_uuid(), '%s', 'quan-may/khac', 'REQUESTED', now())
				""".formatted(PRODUCT))).as("a name with no ID is refused")
			.hasMessageContaining("final_merge_authorization_repository_check");
	}

	private static String deadline(String kind, String generation, String status, String dueAt, String remainingMs,
			String finishedAt) {
		return """
				INSERT INTO timers.deadline (id, kind, owner, subject_id, generation, job_id, pausable, status, due_at,
				    remaining_ms, created_at, finished_at)
				VALUES (gen_random_uuid(), '%s', 'repo', '%s', '%s', '%s', true, '%s', %s, %s, now(), %s)
				""".formatted(kind, JOB, generation, JOB, status, dueAt, remainingMs, finishedAt);
	}

	private static Flyway flyway(String db, String target) {
		return Flyway.configure()
			.dataSource(database.jdbcUrl(db), PostgresTestDatabase.MIGRATOR, database.migratorPassword())
			.schemas("platform")
			.defaultSchema("platform")
			.createSchemas(true)
			.locations("classpath:db/migration")
			.placeholders(Map.of("runtime_role", PostgresTestDatabase.APP, "environment", "dev"))
			.target(target)
			.load();
	}

	private static void execute(String db, String... statements) throws SQLException {
		try (Connection connection = database.migratorConnection(db); Statement statement = connection.createStatement()) {
			for (String sql : statements) {
				statement.execute(sql);
			}
		}
	}

	private static List<String> rows(String db, String sql) throws SQLException {
		List<String> values = new ArrayList<>();
		try (Connection connection = database.superuserConnection(db); Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery(sql)) {
			while (result.next()) {
				values.add(result.getString(1));
			}
		}
		return values;
	}

}
