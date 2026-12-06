package vn.vibefix.support;

import java.sql.Timestamp;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A Job Draft creates its Product with no linked repository (AD-49). A test whose flow needs a repository (the
 * Agreement's confirmation, the repository's setup, the Source App's stub) links the Job's new Product with this.
 */
public final class TestProducts {

	private TestProducts() {
	}

	/**
	 * Links a repository to the Product, as a Customer's registration does, with the three notices acknowledged and the
	 * Source ready: the table's {@code product_repository_link_check} needs these columns together.
	 * @param repositoryGithubId unique among the live Products
	 */
	public static void link(JdbcClient jdbc, UUID productId, long repositoryGithubId, String fullName) {
		Timestamp now = Timestamp.from(MutableClock.DEFAULT_INSTANT);
		int linked = jdbc.sql("""
				UPDATE product.product
				SET repository_github_id = :github, repository_full_name = :fullName, repository_owner_type = 'User',
				    repository_default_branch = 'main', public_notice_version = '1.0', copy_permission_version = '1.0',
				    detection_notice_version = '1.0', acknowledged_at = :now, source_status = 'READY'
				WHERE id = :id
				""")
			.param("github", repositoryGithubId)
			.param("fullName", fullName)
			.param("now", now)
			.param("id", productId)
			.update();
		if (linked != 1) {
			throw new IllegalStateException("No Product " + productId + " to link");
		}
	}

	/** Takes the repository and everything of the link step off the Product: a Product as a Job Draft creates it. */
	public static void unlink(JdbcClient jdbc, UUID productId) {
		int unlinked = jdbc.sql("""
				UPDATE product.product
				SET repository_github_id = NULL, repository_full_name = NULL, repository_owner_type = NULL,
				    repository_default_branch = NULL, repository_fork_parent = NULL, public_notice_version = NULL,
				    copy_permission_version = NULL, detection_notice_version = NULL, acknowledged_at = NULL,
				    source_status = NULL, source_checked_at = NULL, workflow_blob = NULL
				WHERE id = :id
				""").param("id", productId).update();
		if (unlinked != 1) {
			throw new IllegalStateException("No Product " + productId + " to unlink");
		}
	}

	/** The Product the Job's Draft created: a Job has exactly one (AD-49). */
	public static UUID of(JdbcClient jdbc, UUID jobId) {
		return jdbc.sql("SELECT product_id FROM job.job WHERE id = :job").param("job", jobId).query(UUID.class).single();
	}

}
