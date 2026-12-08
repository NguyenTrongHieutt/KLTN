package vn.vibefix;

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
 * Story 26.6's forward migration (R84, AD-11) on Setups from before the read switch. A done Setup reads on only while
 * its Customer holds a live read: an accepted one, or one GitHub granted at once ({@code MEMBER_DRIFT}); a Setup that
 * never granted the Customer, one whose read lapsed, and one whose read a lock is revoking read off. A Setup not done
 * yet stays on, for Setup's grant to decide. Afterwards the Customer's key holds among live reads only, so a new read
 * may follow an ended one, never a second live one; the team's key is unchanged.
 */
class IntermediaryReadSwitchMigrationIT {

	private static final PostgresTestDatabase database = PostgresTestDatabase.instance();

	private static final String BEFORE = "202612091010";

	private static final String AFTER = "202612091100";

	private static final String ACCEPTED = "00000000-0000-7000-8000-00000000f201";

	private static final String NEVER = "00000000-0000-7000-8000-00000000f202";

	private static final String LAPSED = "00000000-0000-7000-8000-00000000f203";

	private static final String REVOKING = "00000000-0000-7000-8000-00000000f204";

	private static final String DRIFT = "00000000-0000-7000-8000-00000000f205";

	private static final String WAITING = "00000000-0000-7000-8000-00000000f206";

	private static final String SHA = "cd".repeat(20);

	@Test
	void oldSetupsReadAsTheyStandAndTheCustomersKeyHoldsAmongLiveReads() throws Exception {
		String db = database.createScratchDatabase();
		flyway(db, BEFORE).migrate();
		for (String setup : List.of(ACCEPTED, NEVER, LAPSED, REVOKING, DRIFT)) {
			execute(db, done(setup));
		}
		execute(db, """
				INSERT INTO repo.job_setup (id, job_id, product_id, status, assessment, self_mentored, started_at)
				VALUES ('%s', gen_random_uuid(), gen_random_uuid(), 'CONFIRMING', FALSE, FALSE, now())
				""".formatted(WAITING));
		execute(db, customer(ACCEPTED, "ACCEPTED"), customer(LAPSED, "LAPSED"), customer(REVOKING, "REVOKING"),
				customer(DRIFT, "MEMBER_DRIFT"), team(ACCEPTED));

		flyway(db, AFTER).migrate();

		assertThat(rows(db, "SELECT id || ' ' || customer_read FROM repo.job_setup ORDER BY id")).containsExactly(
				ACCEPTED + " true", NEVER + " false", LAPSED + " false", REVOKING + " false", DRIFT + " true",
				WAITING + " true");

		// A new read follows an ended one; a second live one, and a second team row, are refused.
		execute(db, customer(LAPSED, "INVITING"));
		assertThatThrownBy(() -> execute(db, customer(ACCEPTED, "INVITING"))).as("one live read per Customer")
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("job_grant_customer_live_key");
		assertThatThrownBy(() -> execute(db, customer(REVOKING, "INVITING")))
			.as("a read being revoked is still live: the next one waits for its read-back")
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("job_grant_customer_live_key");
		assertThatThrownBy(() -> execute(db, team(ACCEPTED))).as("the team's key is the repository's for good")
			.isInstanceOf(SQLException.class)
			.hasMessageContaining("job_grant_team_key");
		assertThat(rows(db, "SELECT count(*) FROM pg_constraint WHERE conrelid = 'repo.job_grant'::regclass AND contype = 'u'"))
			.as("the old table-wide key is gone").containsExactly("0");
	}

	/** A done Setup of its own Job, with both repositories: as J7 leaves one. */
	private static String done(String setup) {
		return """
				INSERT INTO repo.job_setup (id, job_id, product_id, status, assessment, self_mentored, source_full_name,
				    default_branch, head_sha, head_read_at, approved_sha, confirmed_at, intermediary_github_id,
				    intermediary_name, working_github_id, working_name, checked_at, intermediary_at, working_at, copied_at,
				    started_at, finished_at)
				VALUES ('%1$s', gen_random_uuid(), gen_random_uuid(), 'DONE', FALSE, FALSE, 'lan-dev/quan-may', 'main', '%2$s',
				    now(), '%2$s', now(), 9001, 'vibefix-dev/job-intermediary', 9002, 'vibefix-dev/job-working', now(), now(),
				    now(), now(), now(), now())
				""".formatted(setup, SHA);
	}

	/** The Customer's read on the Setup's Intermediary, in {@code status}; one Customer account per Job. */
	private static String customer(String setup, String status) {
		boolean accepted = "ACCEPTED".equals(status);
		return """
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, github_user_id,
				    repository_github_id, repository_name, crew_change, read_only, status, accepted_at, created_at)
				SELECT gen_random_uuid(), s.job_id, s.product_id, ('00000000-0000-7000-8000-' || right(s.id::text, 12))::uuid,
				    'CUSTOMER', 'lan-dev', 7001, 9001, 'vibefix-dev/job-intermediary', FALSE, FALSE, '%2$s', %3$s, now()
				FROM repo.job_setup s WHERE s.id = '%1$s'
				""".formatted(setup, status, accepted ? "now()" : "NULL");
	}

	/** A Crew member invited to the Setup's Working Repository. */
	private static String team(String setup) {
		return """
				INSERT INTO repo.job_grant (id, job_id, product_id, account_id, role, github_login, github_user_id,
				    repository_github_id, repository_name, crew_change, read_only, status, created_at)
				SELECT gen_random_uuid(), s.job_id, s.product_id, '00000000-0000-7000-8000-0000000c0001', 'CREW', 'thao-vy',
				    7002, 9002, 'vibefix-dev/job-working', FALSE, FALSE, 'INVITING', now()
				FROM repo.job_setup s WHERE s.id = '%s'
				""".formatted(setup);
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
