package vn.vibefix.repo.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import vn.vibefix.github.ActionsRuns;
import vn.vibefix.github.ActionsRuns.Correlation;
import vn.vibefix.github.ActionsRuns.Dispatch;
import vn.vibefix.github.ActionsRuns.Dispatched;
import vn.vibefix.github.ActionsRuns.Operation;
import vn.vibefix.github.ActionsRuns.Run;
import vn.vibefix.github.ActionsRuns.RunMarker;
import vn.vibefix.github.ActionsRuns.RunStatus;
import vn.vibefix.github.ActionsRuns.WorkflowRefused;
import vn.vibefix.github.GitHubApps.App;
import vn.vibefix.github.GitHubException;
import vn.vibefix.github.PlatformRepositories;
import vn.vibefix.github.PlatformRepositories.PlatformRepository;
import vn.vibefix.job.JobBusy;
import vn.vibefix.job.JobBusy.BusyJob;
import vn.vibefix.operations.Lane;
import vn.vibefix.operations.OperationHandler;
import vn.vibefix.operations.OperationPolicy;
import vn.vibefix.operations.OperationRun;
import vn.vibefix.operations.Outcome;
import vn.vibefix.product.ProductSources;
import vn.vibefix.product.ProductSources.DispatchTarget;
import vn.vibefix.product.ProductSources.SourceBranch;
import vn.vibefix.repo.internal.FinalMergePreconditions.Read;
import vn.vibefix.repo.internal.FinalMerges.FinalMerge;

/**
 * {@value FinalMerges#MERGE} (FR-37, AD-5, AD-11, AD-44, AD-46, R1, D7, Story 23.9a): the precondition operation the
 * Customer's N-18 confirmation requests, under the {@code FINAL_MERGE} busy marker. vibefix never writes to a Customer
 * repository: the accepted code reaches their project through one run of the published {@code vibefix.yml} on their
 * own GitHub Actions, and they merge the branch themselves on GitHub. Each attempt resumes at the first unfinished
 * step:
 * <ol>
 * <li>the preconditions read again (the Source App binding, the admin right and {@code vibefix.yml} through
 * {@code product}, every Mentor's and Crew member's revocation, J9's guard at the head that was checked) and the two
 * {@code .github/workflows/} trees compared, so the Customer spends no minute of their own Actions on a run GitHub
 * would refuse ({@code WORKFLOW_FILES_CHANGED}, deferred-work 626);</li>
 * <li>{@code vibefix/final-{jobId}} read through the Source App first: at the merge commit the run already pushed it,
 * and at any other commit the Final Merge ends {@code BRANCH_EXISTS}, since the run refuses an existing branch;</li>
 * <li>{@code final-merge} dispatched in the Customer's Source Repository through their Source App installation, with
 * the merge commit, the new branch, the Intermediary and a grant of the Intermediary alone (Contents read, AD-44);
 * the exchange correlation is recorded;</li>
 * <li>the run waited for, never read on an interval (Story 24.5a): the attempt defers to its backstop, the
 * correlation's end of life, and {@link ActionsRunWakes} wakes it on the run's completion as the Source App delivers
 * it, on the exchange's refusal, or at its {@value ActionsRunWakes#KEY} Deadline {@link ActionsRuns#RUN_TIMEOUT} after
 * the dispatch, past which a run read once and still unfinished has its correlation closed and is cancelled;</li>
 * <li>the branch read back through the Source App at exactly the merge commit; only then does J9 apply, with
 * {@code repo.final_branch_ready} for both sides.</li>
 * </ol>
 * Outcomes: the exchange's refusal ends it {@code EXCHANGE_REFUSED}; a run Actions' quota stopped ends it
 * {@code ACTIONS_QUOTA}; a failed guard ends it {@code J9_GUARD}; any other conclusion, the timeout, or a success whose
 * branch does not read back is {@code RUN_FAILED}, which the lane policy dispatches again under a new correlation
 * until its attempts run out, and then ends it. Every ending releases the marker and leaves the closing choice open
 * with that reason, so the Customer receives the code themselves (Story 23.10c). A Source block the Customer can fix
 * only waits, as does a frozen Job (AD-28, Story 9.4).
 */
@Component
class FinalMergeOperation implements OperationHandler {

	/** J7's copy stage's policy (AD-46). */
	static final OperationPolicy POLICY = JobSetupOperation.POLICY;

	/** How long a frozen Job's Final Merge waits before it looks again (AD-28, Story 9.4). */
	static final Duration FROZEN_WAIT = JobSetupOperation.FROZEN_WAIT;

	/** What a run is called once vibefix stopped waiting for it after {@link ActionsRuns#RUN_TIMEOUT}. */
	static final String TIMED_OUT = JobSetupOperation.TIMED_OUT;

	/** What a successful run is called when its branch does not read back at the merge commit. */
	static final String NOT_READ_BACK = JobSetupOperation.NOT_READ_BACK;

	private static final Logger log = LoggerFactory.getLogger(FinalMergeOperation.class);

	/** Looked up on use: {@code operations} collects its handlers before the modules they call exist. */
	private final ObjectProvider<FinalMerges> mergesProvider;

	private final ObjectProvider<FinalMergePreconditions> preconditionsProvider;

	private final ObjectProvider<ProductSources> sourcesProvider;

	private final ObjectProvider<PlatformRepositories> repositoriesProvider;

	private final ObjectProvider<ActionsRuns> runsProvider;

	private final ObjectProvider<JobBusy> busyProvider;

	private final ObjectProvider<WorkflowHistories> historiesProvider;

	private final Clock clock;

	FinalMergeOperation(ObjectProvider<FinalMerges> merges, ObjectProvider<FinalMergePreconditions> preconditions,
			ObjectProvider<ProductSources> sources, ObjectProvider<PlatformRepositories> repositories,
			ObjectProvider<ActionsRuns> runs, ObjectProvider<JobBusy> busy, ObjectProvider<WorkflowHistories> histories,
			Clock clock) {
		this.historiesProvider = histories;
		this.mergesProvider = merges;
		this.preconditionsProvider = preconditions;
		this.sourcesProvider = sources;
		this.repositoriesProvider = repositories;
		this.runsProvider = runs;
		this.busyProvider = busy;
		this.clock = clock;
	}

	@Override
	public String type() {
		return FinalMerges.MERGE;
	}

	@Override
	public Lane lane() {
		return Lane.GITHUB_LONG;
	}

	@Override
	public OperationPolicy policy() {
		return POLICY;
	}

	@Override
	public Outcome run(OperationRun run) {
		UUID authorizationId = UUID.fromString(String.valueOf(run.payload().get("authorizationId")));
		FinalMerge merge = merges().find(authorizationId)
			.filter(found -> FinalMerges.confirmed(found) && run.key().equals(found.operationKey()))
			.orElse(null);
		BusyJob job = merge == null ? null : busy().job(merge.jobId()).orElse(null);
		if (merge == null || job == null
				|| job.busy().filter(marker -> marker.operationKey().equals(run.key())).isEmpty()) {
			return new Outcome.Obsolete("NOT_CONFIRMED");
		}
		if (job.frozen()) {
			// Story 9.4: an open Dispute pauses the dispatch, as it pauses the whole Final Merge.
			return new Outcome.Deferred(this.clock.instant().plus(FROZEN_WAIT));
		}
		try {
			// The Source first and by itself: a look that finds it reachable again ends the Customer's wait before the
			// platform reads its own side, so that an error there is never taken for a Source that did not answer.
			if (sources().check(merge.productId()).block() != null) {
				return blocked(merge);
			}
			if (merge.waitingFor() != null) {
				// The Source App reaches the repository again: the run goes on, and the card says so.
				merges().unblocked(merge.authorizationId());
			}
			Read read = preconditions().behind(merge.jobId());
			switch (read.verdict()) {
				case WAIT_FOR_CUSTOMER -> {
					return blocked(merge);
				}
				case WAIT_FOR_REVOCATION -> {
					return new Outcome.Deferred(this.clock.instant().plus(FinalMergeCheckOperation.SHORT_WAIT));
				}
				case GUARD_FAILED -> {
					return end(merge, "J9_GUARD");
				}
				case HOLD -> {
				}
			}
			String head = Objects.requireNonNull(read.head());
			if (!head.equals(merge.intermediarySha())) {
				// The Intermediary moved after the check: J9's guard decides on the head the Customer confirmed for.
				return end(merge, "J9_GUARD");
			}
			return merge.correlationId() == null || merge.runSpent() ? again(merge, read, head) : poll(merge, head);
		}
		catch (WorkflowRefused refused) {
			// The Customer's vibefix.yml is no published version now: they can add it again before the deadline.
			log.warn("Final Merge {}: the Source Repository's workflow is {}", merge.authorizationId(), refused.refusal());
			return blocked(merge);
		}
		catch (GitHubException failed) {
			// The message names the step and GitHub's status, never a token.
			log.warn("Final Merge {} of Job {}: {}", merge.authorizationId(), merge.jobId(), failed.getMessage());
			// As the row is now: a look that found the Source reachable again has ended the wait before it went on, and
			// an error after that, in the platform's own reads or in the run's, is retried soon and counted.
			boolean waiting = merges().find(merge.authorizationId())
				.map(now -> now.waitingFor() == FinalMerges.Wait.CUSTOMER)
				.orElse(false);
			if (waiting) {
				// The Source was blocked at the last look, and GitHub did not answer this one. The wait goes on as it
				// was and costs no attempt: the looks are made every half hour for as long as the Customer has to lift
				// the block, and a handful of errors among them would otherwise end the run days before its deadline.
				// Once the choice's time is over the look is tried again within the attempts, which bound it.
				Instant at = this.clock.instant().plus(FinalMergeCheckOperation.CUSTOMER_WAIT);
				if (!merges().blocked(merge.authorizationId(), at)) {
					return new Outcome.Deferred(at);
				}
			}
			return new Outcome.Transient(failed.status() == 0 ? "GITHUB_UNAVAILABLE" : "GITHUB_HTTP_" + failed.status());
		}
	}

	/**
	 * Step 2: the branch read before a dispatch. The run refuses an existing {@code vibefix/final-{jobId}}, so a push
	 * vibefix never observed would otherwise fail the next run for the wrong reason: at the merge commit the Final
	 * Merge is done, and at any other commit it ends {@code BRANCH_EXISTS}.
	 */
	private Outcome again(FinalMerge merge, Read read, String head) {
		// The branch first (Story 26.8 Tier 2): a run that was given up may have pushed it all the same, and the
		// branch at the merge commit is the Final Merge done, whatever the workflow files look like by now.
		String branch = FinalMerges.branch(merge.jobId());
		SourceBranch existing = sources().branch(merge.productId(), branch);
		if (existing.block() != null) {
			return blocked(merge);
		}
		if (head.equals(existing.sha())) {
			log.info("Final Merge {}: {} already holds the merge commit; J9 follows", merge.authorizationId(), branch);
			return ready(merge, branch);
		}
		List<String> workflows = FinalMergeCheckOperation.workflows(Objects.requireNonNull(read.setup()).seeded(),
				this.historiesProvider.getObject(), sources(), repositories(), merge.jobId(), merge.productId(),
				Objects.requireNonNull(read.intermediary()), head).orElse(null);
		if (workflows == null) {
			// The Source App no longer reaches the Source Repository: the Customer fixes it, and nothing ends.
			return blocked(merge);
		}
		if (!workflows.isEmpty()) {
			// deferred-work 626: a run's GITHUB_TOKEN can never push a workflow file, so nothing is dispatched. The
			// trees are compared before each dispatch alone, never on every poll of a run that is already out.
			return end(merge, "WORKFLOW_FILES_CHANGED");
		}
		if (existing.sha() != null) {
			log.warn("Final Merge {}: {} already exists in the Source Repository at another commit", merge.authorizationId(),
					branch);
			return end(merge, "BRANCH_EXISTS");
		}
		return dispatch(merge, read, head, branch);
	}

	/** Step 3: {@code final-merge} dispatched through the Customer's own Source App installation. */
	private Outcome dispatch(FinalMerge merge, Read read, String head, String branch) {
		DispatchTarget target = sources().dispatchTarget(merge.productId());
		if (target.block() != null) {
			return blocked(merge);
		}
		PlatformRepository intermediary = Objects.requireNonNull(read.intermediary());
		Map<String, String> inputs = new LinkedHashMap<>();
		inputs.put("operation", Operation.FINAL_MERGE.code());
		inputs.put("sha", head);
		inputs.put("branch", branch);
		inputs.put("intermediary", intermediary.fullName());
		// working stays empty: the final-merge job refuses a Working Repository.
		Dispatched dispatched = runs().dispatch(new Dispatch(App.SOURCE, target.installationId(), Operation.FINAL_MERGE,
				target.repositoryId(), JobSetupOperation.WORKFLOW, inputs, Set.of(intermediary.id()), null));
		Instant dispatchedAt = merges().dispatched(merge, dispatched.correlation(), branch);
		if (dispatchedAt == null) {
			// The Final Merge ended meanwhile: its run is given up, so it never exchanges.
			runs().close(dispatched.correlation());
			return new Outcome.Obsolete("NOT_CONFIRMED");
		}
		// Story 24.5a: nothing reads the run on an interval; its completion, a refusal or its Deadline wakes this. A hint
		// that came while the dispatch still looked for its run found no row to wake, so the run is read at once.
		return new Outcome.Deferred(runs().updated(dispatched.correlation()) ? this.clock.instant()
				: ActionsRunWakes.backstop(dispatchedAt));
	}

	/**
	 * Steps 4 and 5, once woken: the run read, and once it succeeded, the branch read back at the merge commit. A run
	 * not complete before its timeout waits for its backstop again.
	 */
	private Outcome poll(FinalMerge merge, String head) {
		UUID correlationId = Objects.requireNonNull(merge.correlationId());
		Outcome refused = exchangeRefused(merge, correlationId);
		if (refused != null) {
			return refused;
		}
		Run run = runs().run(correlationId).orElse(null);
		Instant now = this.clock.instant();
		Instant dispatchedAt = Objects.requireNonNull(merge.dispatchedAt());
		if (run == null || run.status() != RunStatus.COMPLETED) {
			boolean late = !now.isBefore(dispatchedAt.plus(ActionsRuns.RUN_TIMEOUT));
			merges().runRead(merge, run == null ? null : run.status().name(), late ? TIMED_OUT : null);
			if (late) {
				log.warn("Final Merge {}: the run under correlation {} did not complete within {}; it is given up",
						merge.authorizationId(), correlationId, ActionsRuns.RUN_TIMEOUT);
				// Closed and cancelled, so it never trades for a token beside the run that replaces it.
				runs().close(correlationId);
				return unlessPushed(merge, head, new Outcome.Transient("RUN_FAILED"));
			}
			return new Outcome.Deferred(ActionsRunWakes.backstop(dispatchedAt));
		}
		String conclusion = run.conclusion() == null ? "unknown" : run.conclusion();
		merges().runRead(merge, RunStatus.COMPLETED.name(), conclusion);
		if (run.marker() == RunMarker.ACTIONS_QUOTA) {
			return end(merge, "ACTIONS_QUOTA");
		}
		if (!"success".equals(conclusion)) {
			// A refusal that landed after the first read failed the run: it decides, not the conclusion.
			Outcome late = exchangeRefused(merge, correlationId);
			if (late != null) {
				return late;
			}
			log.warn("Final Merge {}: the run {} concluded {}", merge.authorizationId(), run.id(), conclusion);
			return unlessPushed(merge, head, new Outcome.Transient("RUN_FAILED"));
		}
		String branch = Objects.requireNonNullElseGet(merge.branch(), () -> FinalMerges.branch(merge.jobId()));
		SourceBranch pushed = sources().branch(merge.productId(), branch);
		if (pushed.block() != null) {
			return blocked(merge);
		}
		if (!head.equals(pushed.sha())) {
			// The run is spent: the next attempt reads the branch again, and the attempts running out end it RUN_FAILED.
			log.warn("Final Merge {}: {} reads back {} instead of the merge commit", merge.authorizationId(), branch,
					pushed.sha() == null ? "none" : pushed.sha());
			merges().runRead(merge, RunStatus.COMPLETED.name(), NOT_READ_BACK);
			return new Outcome.Transient("RUN_FAILED");
		}
		return ready(merge, branch);
	}

	/** The resolution: J9 applies, with the Setup's own effects, and both sides get the branch to merge on GitHub. */
	private Outcome ready(FinalMerge merge, String branch) {
		if (!merges().branchReady(merge.authorizationId(), Objects.requireNonNull(merge.operationKey()), branch)) {
			// The row left CONFIRMED or RUNNING meanwhile, so nothing applied J9: the marker's own release decides.
			return new Outcome.Obsolete("NOT_CONFIRMED");
		}
		return new Outcome.Succeeded(Map.of("branch", branch));
	}

	/**
	 * The exchange's refusal of the run, read now: the Final Merge ends {@code EXCHANGE_REFUSED}, since a run without
	 * a token pushes nothing and a second run would be refused the same way.
	 * @return what the refusal decides, or none while the correlation is not refused
	 */
	private @Nullable Outcome exchangeRefused(FinalMerge merge, UUID correlationId) {
		Correlation correlation = runs().correlation(correlationId).orElse(null);
		if (correlation == null || correlation.status() != ActionsRuns.Status.REFUSED) {
			return null;
		}
		log.warn("Final Merge {}: the exchange refused correlation {}: {}", merge.authorizationId(), correlationId,
				correlation.refusal() == null ? "unknown" : correlation.refusal().code());
		return end(merge, "EXCHANGE_REFUSED");
	}

	/**
	 * The run cannot be dispatched, or read, or its branch read back, until the Customer puts the Source App or
	 * {@code vibefix.yml} back: the attempt is deferred, which uses up none, and the row says what it waits for (Story
	 * 26.8 Tier 2). The Customer may fix it until the closing choice's deadline.
	 * <p>
	 * A repository that is gone must not hold the Job in Closing, and only this operation looks at GitHub. So two
	 * things end here. A run that is out and cannot be read is given up once its time is over, as {@link #poll} gives
	 * up a late run, so that the row no longer counts a run as out. And once the closing choice's Deadline has fired
	 * ({@link FinalMerges#timeOver}, which also wakes this operation), a look that still finds the Source blocked with
	 * no run out ends the Final Merge {@value FinalMerges#SOURCE_BLOCKED}; the marker goes, and that Deadline ends the
	 * Job unconfirmed at its next poll. The refusal therefore always follows a look made after the deadline, never a
	 * wait recorded before the Customer's fix.
	 * <p>
	 * Not every block keeps the Source App from reading a branch: a {@code vibefix.yml} removed after the Customer
	 * merged the branch, or a lost admin right, blocks a second run and nothing else. So a run that was dispatched is
	 * first asked for its branch ({@link #pushed}), and one that pushed it ends the Final Merge as done.
	 */
	private Outcome blocked(FinalMerge loaded) {
		// As the row is now: poll may have written the run's conclusion since this attempt loaded it.
		FinalMerge merge = merges().find(loaded.authorizationId()).orElse(loaded);
		UUID correlation = merge.correlationId();
		GitHubException unread = null;
		if (correlation != null) {
			try {
				Outcome pushed = pushed(merge);
				if (pushed != null) {
					return pushed;
				}
			}
			catch (GitHubException failed) {
				// GitHub did not say whether the branch is there. A blocked look was a deferral that cost no attempt, and
				// it stays one: this read is extra, and an error in it must not use up the run's attempts over the days
				// the Customer has to lift the block. Only the look that would refuse needs the answer (below).
				log.warn("Final Merge {} of Job {}: {}", merge.authorizationId(), merge.jobId(), failed.getMessage());
				unread = failed;
			}
		}
		Instant now = this.clock.instant();
		boolean out = correlation != null && merge.runConclusion() == null;
		if (out && !now.isBefore(Objects.requireNonNull(merge.dispatchedAt()).plus(ActionsRuns.RUN_TIMEOUT))) {
			log.warn("Final Merge {}: the run under correlation {} cannot be read and its {} are over; it is given up",
					merge.authorizationId(), correlation, ActionsRuns.RUN_TIMEOUT);
			merges().runRead(merge, merge.runStatus(), TIMED_OUT);
			// Closed and cancelled, so it never trades for a token once the Final Merge is given up or dispatched again.
			runs().close(correlation);
			out = false;
		}
		Instant at = now.plus(FinalMergeCheckOperation.CUSTOMER_WAIT);
		boolean over = merges().blocked(merge.authorizationId(), at);
		if (over && !out) {
			if (unread != null) {
				// Nothing is refused while it is not known whether the run pushed: the look is tried again, and the
				// attempts bound it.
				return new Outcome.Transient(unread.status() == 0 ? "GITHUB_UNAVAILABLE" : "GITHUB_HTTP_" + unread.status());
			}
			log.warn("Final Merge {}: the Source is still blocked after the closing choice's deadline; it ends",
					merge.authorizationId());
			merges().refuse(merge.authorizationId(), FinalMerges.SOURCE_BLOCKED);
			return new Outcome.Aborted(FinalMerges.SOURCE_BLOCKED);
		}
		return new Outcome.Deferred(at);
	}

	/**
	 * The branch of a run that was dispatched, read although the Source is blocked for a new run. At the commit the
	 * Customer confirmed, with J9's guard holding on the platform's side, it is the Final Merge done.
	 * @return the resolution; none when the branch is not there or cannot be read through the Source App, or the
	 * guard does not hold, so that the block decides
	 * @throws GitHubException when GitHub does not answer
	 */
	private @Nullable Outcome pushed(FinalMerge merge) {
		String confirmed = merge.intermediarySha();
		if (confirmed == null) {
			return null;
		}
		String branch = Objects.requireNonNullElseGet(merge.branch(), () -> FinalMerges.branch(merge.jobId()));
		SourceBranch pushed = sources().branch(merge.productId(), branch);
		if (pushed.block() != null || !confirmed.equals(pushed.sha())) {
			return null;
		}
		Read behind = preconditions().behind(merge.jobId());
		if (behind.verdict() != FinalMergePreconditions.Verdict.HOLD || !confirmed.equals(behind.head())) {
			return null;
		}
		log.info("Final Merge {}: {} holds the merge commit although the Source is blocked for a new run; J9 follows",
				merge.authorizationId(), branch);
		return ready(merge, branch);
	}

	/**
	 * A run that did not end well may have pushed its branch all the same: its own check after the push failed, or it
	 * went on past the time vibefix waits. The branch at the merge commit is the Final Merge done; without this read
	 * the last attempt would refuse it as failed, with the code in the Customer's repository.
	 * @param head the Intermediary's head, which the attempt already found to be the commit the Customer confirmed
	 * @throws GitHubException when GitHub does not answer, which costs the attempt the run's failure costs anyway
	 */
	private Outcome unlessPushed(FinalMerge merge, String head, Outcome otherwise) {
		String branch = Objects.requireNonNullElseGet(merge.branch(), () -> FinalMerges.branch(merge.jobId()));
		SourceBranch pushed = sources().branch(merge.productId(), branch);
		if (pushed.block() != null) {
			// The branch cannot be read through the Source App now: the wait is the Customer's, as after a run that
			// ended well, and the look after it reads the branch before anything is dispatched again.
			return blocked(merge);
		}
		if (head.equals(pushed.sha())) {
			log.info("Final Merge {}: {} holds the merge commit although its run did not end well; J9 follows",
					merge.authorizationId(), branch);
			return ready(merge, branch);
		}
		return otherwise;
	}

	/**
	 * The Final Merge ends with its named reason: the marker goes, and the closing choice stays open with it. A run
	 * still out is given up first, closed and cancelled, so it never trades its ID token for one that would push
	 * {@code vibefix/final-{jobId}} into the Customer's repository after the Final Merge was given up.
	 */
	private Outcome end(FinalMerge merge, String refusal) {
		UUID correlation = merge.correlationId();
		if (correlation != null && !merge.runSpent()) {
			runs().close(correlation);
		}
		merges().refuse(merge.authorizationId(), refusal);
		return new Outcome.Aborted(refusal);
	}

	private FinalMerges merges() {
		return this.mergesProvider.getObject();
	}

	private FinalMergePreconditions preconditions() {
		return this.preconditionsProvider.getObject();
	}

	private ProductSources sources() {
		return this.sourcesProvider.getObject();
	}

	private PlatformRepositories repositories() {
		return this.repositoriesProvider.getObject();
	}

	private ActionsRuns runs() {
		return this.runsProvider.getObject();
	}

	private JobBusy busy() {
		return this.busyProvider.getObject();
	}

}
