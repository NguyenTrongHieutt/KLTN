package vn.vibefix.job.internal;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

import vn.vibefix.product.ProductDirectory;

/**
 * AD-49, R76: at most one Job that is no Assessment runs on a linked GitHub repository. The rule has no index behind
 * it, because the repository's ID is {@code product}'s (AD-2): its only guard is the repository's transaction-level
 * advisory lock, which J6 and the link at the closing choice both hold when they ask (Story 26.8 Tier 2), so a start
 * and a late link of one repository run one after the other and the second sees what the first committed.
 */
final class RepositoryJobs {

	private RepositoryJobs() {
	}

	/** Takes the repository's advisory lock until the caller's transaction ends; taking it twice is harmless. */
	static void lock(JdbcClient jdbc, long repository) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:repository, 0))")
			.param("repository", ProductDirectory.repositoryLockKey(repository))
			.query(Object.class)
			.single();
	}

	/**
	 * Whether another Job than {@code jobId} that is no Assessment, of a Product linked to the repository, is
	 * Starting, Active or Closing.
	 * @param agreed also count a Job in Agreement whose Agreement is complete: its link is fixed and it starts as soon
	 * as its first Milestone is paid, so a repository given away now would refuse that start and send the payment
	 * back. The link at the closing choice asks this; J6 does not, since two such Jobs may both wait.
	 */
	static boolean taken(JdbcClient jdbc, ProductDirectory products, long repository, UUID jobId, boolean agreed) {
		List<UUID> linked = products.linkedTo(repository);
		if (linked.isEmpty()) {
			return false;
		}
		return jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM job.job WHERE product_id IN (:products) AND id <> :id
				    AND job_types <> ARRAY['ASSESSMENT']::TEXT[]
				    AND (state IN ('STARTING', 'ACTIVE', 'CLOSING')
				        OR (:agreed AND state = 'AGREEMENT' AND agreement_version_no IS NOT NULL)))
				""").param("products", linked).param("id", jobId).param("agreed", agreed).query(Boolean.class).single();
	}

}
