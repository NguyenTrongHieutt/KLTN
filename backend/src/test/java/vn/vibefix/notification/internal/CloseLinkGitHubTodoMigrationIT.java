package vn.vibefix.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Story 26.1, part d (R78): {@code V202612061000} closes every open {@code identity.link_github} to-do, keeps the
 * closing time of one already closed, and leaves every other to-do as it was.
 */
class CloseLinkGitHubTodoMigrationIT {

	private static final PostgresTestDatabase database = PostgresTestDatabase.instance();

	private static final String BEFORE = "202612021020";

	private static final String LAN = "00000000-0000-7000-8000-00000000d101";

	private static final String HUNG = "00000000-0000-7000-8000-00000000d102";

	@Test
	void theOpenGitHubToDosCloseAndNothingElseChanges() throws Exception {
		String db = database.createScratchDatabase();
		flyway(db, BEFORE).migrate();
		execute(db, todo("identity.link_github", LAN, "NULL"), todo("identity.link_github", HUNG,
				"TIMESTAMPTZ '2026-11-01 08:00:00+00'"), todo("job.review_agreement", LAN, "NULL"));

		flyway(db, "latest").migrate();

		assertThat(rows(db, """
				SELECT todo_key || ' ' || account_id || ' ' || (closed_at IS NOT NULL) FROM notification.todo
				ORDER BY todo_key, account_id
				""")).containsExactly("identity.link_github " + LAN + " true", "identity.link_github " + HUNG + " true",
				"job.review_agreement " + LAN + " false");
		assertThat(rows(db, """
				SELECT closed_at = TIMESTAMPTZ '2026-11-01 08:00:00+00' FROM notification.todo
				WHERE todo_key = 'identity.link_github' AND account_id = '%s'
				""".formatted(HUNG))).as("a to-do closed before keeps its closing time").containsExactly("t");
	}

	private static String todo(String key, String account, String closedAt) {
		return """
				INSERT INTO notification.todo (id, todo_key, account_id, subject_id, tier, params, link, opened_at, closed_at)
				VALUES (gen_random_uuid(), '%s', '%s', '%s', 1, '{}'::jsonb, '/ho-so/xac-minh', now() - interval '1 day', %s)
				""".formatted(key, account, account, closedAt);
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
