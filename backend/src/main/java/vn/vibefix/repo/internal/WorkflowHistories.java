package vn.vibefix.repo.internal;

import java.sql.Array;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import vn.vibefix.github.GitHubException;
import vn.vibefix.github.PlatformRepositories;
import vn.vibefix.github.PlatformRepositories.PlatformRepository;

/**
 * Whether the code a Job's handovers merged into the Intermediary Repository ever held a file under
 * {@code .github/workflows/} (FR-37, AD-11, R96, Story 26.8 Tier 2). A Final Merge into a repository linked at the end
 * pushes that whole history, and the run refuses it when any of its commits changed such a file (Spike S7 part B, the
 * extra run): a run's own token may never push one. The handover copy refuses a range that leaves such a file
 * changed, but it compares two trees, so a file added and removed again passes it and stays in the history.
 * <p>
 * Each merged handover is read once, from its Handover Commit, and the answer is kept on its
 * {@code repo.handover_merge} row: a merge is never undone, so the history reachable from it never changes. The read
 * is GitHub's own listing of the commits of a path, asked from the Handover Commit and from every parent of every
 * merge commit below it ({@link PlatformRepositories#workflowHistory}), so that a file added and removed inside one
 * branch that was merged afterwards is found too. The run's own scan of the pushed range stays the last guard.
 */
@Component
class WorkflowHistories {

	private final JdbcClient jdbc;

	private final ObjectProvider<JobSetups> setups;

	private final PlatformRepositories repositories;

	WorkflowHistories(JdbcClient jdbc, ObjectProvider<JobSetups> setups, PlatformRepositories repositories) {
		this.jdbc = jdbc;
		this.setups = setups;
		this.repositories = repositories;
	}

	/**
	 * What is on record, with no read of GitHub: the workflow paths the accepted code's history holds, by path.
	 * @return the paths as soon as one merged handover's history holds any, which already decides it; else none while
	 * a merged handover was not read yet; an empty list for a history with no workflow file, and for a Job with no
	 * merged handover
	 */
	@Transactional(readOnly = true)
	Optional<List<String>> known(UUID jobId) {
		List<@Nullable List<String>> histories = this.jdbc
			.sql("SELECT workflow_history FROM repo.handover_merge WHERE job_id = :job")
			.param("job", jobId)
			.query((rs, n) -> paths(rs.getArray("workflow_history")))
			.list();
		TreeSet<String> paths = new TreeSet<>();
		boolean unread = false;
		for (List<String> history : histories) {
			if (history == null) {
				unread = true;
			}
			else {
				paths.addAll(history);
			}
		}
		return unread && paths.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(paths));
	}

	/**
	 * Reads from GitHub every merged handover not read yet, records each answer, and answers what is then on record.
	 * It reads with no row locked and outside any transaction (AD-6), and each answer is recorded on its own: reading
	 * again reads only what is still missing.
	 * @return the workflow paths the accepted code's history holds, by path; none when a handover is unread and the
	 * Job has no Intermediary Repository to read it from
	 * @throws GitHubException when GitHub cannot be reached, or does not know a Handover Commit
	 * @throws IllegalStateException when called inside a transaction
	 */
	Optional<List<String>> read(UUID jobId) {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("A workflow history is read from GitHub and never inside a transaction (AD-6)");
		}
		Optional<List<String>> known = known(jobId);
		if (known.isPresent()) {
			// Every merged handover was read, or one already holds a workflow file, which decides it whatever the
			// others hold: GitHub not answering for another one does not turn that refusal into "try again later".
			return known;
		}
		List<Unread> unread = this.jdbc.sql("""
				SELECT pull_number, handover_sha FROM repo.handover_merge
				WHERE job_id = :job AND workflow_history IS NULL ORDER BY pull_number
				""").param("job", jobId).query((rs, n) -> new Unread(rs.getInt("pull_number"), rs.getString("handover_sha"))).list();
		if (!unread.isEmpty()) {
			PlatformRepository intermediary = this.setups.getObject()
				.latest(jobId)
				.map(JobSetups.Setup::intermediary)
				.orElse(null);
			if (intermediary == null) {
				return Optional.empty();
			}
			// One set for the handovers in turn: each holds the history of the one before it.
			Set<String> asked = new HashSet<>();
			for (Unread handover : unread) {
				List<String> paths = this.repositories.workflowHistory(intermediary, handover.sha(), asked);
				this.jdbc.sql("""
						UPDATE repo.handover_merge SET workflow_history = :paths
						WHERE job_id = :job AND pull_number = :pull AND workflow_history IS NULL
						""")
					.param("paths", paths.toArray(String[]::new))
					.param("job", jobId)
					.param("pull", handover.pullNumber())
					.update();
			}
		}
		return known(jobId);
	}

	private record Unread(int pullNumber, String sha) {
	}

	private static @Nullable List<String> paths(@Nullable Array array) throws java.sql.SQLException {
		if (array == null) {
			return null;
		}
		List<String> paths = new ArrayList<>();
		for (Object path : (Object[]) array.getArray()) {
			paths.add(String.valueOf(path));
		}
		return paths;
	}

}
