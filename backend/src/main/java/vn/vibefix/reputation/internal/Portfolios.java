package vn.vibefix.reputation.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.delivery.DeliveryEvidence;
import vn.vibefix.delivery.DeliveryEvidence.CommitLine;
import vn.vibefix.delivery.HandoverFacts;
import vn.vibefix.identity.PersonDirectory;
import vn.vibefix.job.AgreementSkills;
import vn.vibefix.job.Crews;
import vn.vibefix.job.JobPosts;
import vn.vibefix.job.JobPosts.JobPostState;
import vn.vibefix.job.MilestoneStates;
import vn.vibefix.notification.Audience;
import vn.vibefix.notification.NotificationRequest;
import vn.vibefix.notification.Notifications;
import vn.vibefix.notification.Recipient;
import vn.vibefix.notification.TodoRequest;
import vn.vibefix.notification.Todos;
import vn.vibefix.product.ProductDirectory;
import vn.vibefix.product.ProductDirectory.ProductInfo;
import vn.vibefix.repo.DataDeletions;
import vn.vibefix.reputation.internal.Ratings.Viewer;
import vn.vibefix.reputation.internal.Ratings.ViewerRole;
import vn.vibefix.reputation.internal.Ratings.Window;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;

/**
 * Portfolio Entries (FR-50, AD-33, AD-38, AD-41): when a Job with Accepted work reaches Closed or Cancelled, which J9
 * does for both (J10 refuses a Job with Accepted work), one is
 * created for the Mentor, under their history as Mentor, and one for every Crew member whose active window overlaps
 * the work of at least one Accepted Milestone, leavers included, under their history as Crew member
 * ({@code job.activeDuringAcceptedWork}, Story 21.3), with facts frozen from records: the Mentor's Milestones
 * handed over, a Crew member's commits in the accepted Milestone Handovers, and never a Work Item or a review
 * (FR-50, AD-33, Story 24.2). A fact vibefix did not count is frozen as none, never as zero ({@link #counted}). The Mentor drafts the summary,
 * the Customer approves (possibly edited, with or without the Product name) or declines it, all before the Rating
 * Window ends; otherwise there is none. Each entry is published once its person confirmed the data deletion
 * (FR-66).
 *
 * <p>
 * A Self-mentored Job (AD-47 exception 8, R18, R52, Story 25.8) gives its Customer no Mentor entry: leading one's own
 * Job is no Mentor's track record. Its members get their entries, each marked {@code self_mentored} for the tag "Tự
 * hướng dẫn". The Customer writes the summary on the Mentor's command and it is approved at once, by the one account
 * and with the Product-name choice; nobody approves or declines it. With no member's entry there is no summary.
 */
@Component
class Portfolios {

	static final String DRAFT = "reputation.draft_portfolio_summary";

	static final String APPROVE = "reputation.approve_portfolio_summary";

	static final String AWAITING = "reputation.portfolio_summary_awaiting_approval";

	static final String PUBLISHED = "reputation.portfolio_entry_published";

	static final Set<String> ACCEPTED = Set.of("ACCEPTED", "SETTLED");

	enum Status {
		DRAFT_DUE, AWAITING_APPROVAL, APPROVED, DECLINED, LAPSED
	}

	record Summary(UUID jobId, Status status, @Nullable String text, boolean showProductName) {

		boolean pending() {
			return this.status == Status.DRAFT_DUE || this.status == Status.AWAITING_APPROVAL;
		}

	}

	/** @param selfMentored the entry of a member of a Self-mentored Job, which carries the tag "Tự hướng dẫn" */
	record Entry(UUID jobId, UUID accountId, String role, String jobTitle, String productName, List<String> jobTypes,
			List<UUID> skillIds, int milestones, @Nullable Integer commitsAuthored, @Nullable Integer milestonesHandedOver,
			Instant closedAt, @Nullable Instant publishedAt, boolean selfMentored) {
	}

	private final JdbcClient jdbc;

	private final JobPosts posts;

	private final MilestoneStates milestones;

	private final AgreementSkills agreementSkills;

	private final HandoverFacts handovers;

	private final DeliveryEvidence deliveries;

	private final PersonDirectory people;

	private final ProductDirectory products;

	private final DataDeletions deletions;

	private final Ratings ratings;

	private final Crews crews;

	private final Notifications notifications;

	private final Todos todos;

	private final IdGenerator ids;

	private final Clock clock;

	Portfolios(JdbcClient jdbc, JobPosts posts, MilestoneStates milestones, AgreementSkills agreementSkills,
			HandoverFacts handovers, DeliveryEvidence deliveries, PersonDirectory people, ProductDirectory products,
			DataDeletions deletions, Ratings ratings, Crews crews, Notifications notifications, Todos todos,
			IdGenerator ids, Clock clock) {
		this.crews = crews;
		this.jdbc = jdbc;
		this.posts = posts;
		this.milestones = milestones;
		this.agreementSkills = agreementSkills;
		this.handovers = handovers;
		this.deliveries = deliveries;
		this.people = people;
		this.products = products;
		this.deletions = deletions;
		this.ratings = ratings;
		this.notifications = notifications;
		this.todos = todos;
		this.ids = ids;
		this.clock = clock;
	}

	/**
	 * J9, Closed or Cancelled (a Cancelled Job with Accepted work arrives through Closing and J9, since J10 refuses it):
	 * the entries, the summary to draft, and each entry whose person already confirmed; replay-safe. A Job without
	 * Accepted work has none.
	 */
	@Transactional
	void create(UUID jobId) {
		JobPostState post = this.posts.post(jobId).filter(found -> found.mentorId() != null).orElse(null);
		if (post == null || summary(jobId).isPresent()) {
			return;
		}
		List<UUID> acceptedMilestones = this.milestones.statesOf(jobId)
			.entrySet()
			.stream()
			.filter(state -> ACCEPTED.contains(state.getValue()))
			.map(Map.Entry::getKey)
			.toList();
		int accepted = acceptedMilestones.size();
		if (accepted == 0) {
			return;
		}
		UUID mentor = post.mentorId();
		List<UUID> skills = this.agreementSkills.skillIdsOf(jobId);
		if (skills.isEmpty()) {
			skills = post.skillIds();
		}
		String product = this.products.find(post.productId()).map(ProductInfo::name).orElse("");
		Instant now = this.clock.instant();
		// The mode is read from the Job's published view, never from the Mentor being the Customer (AD-47, B-02).
		boolean selfMentored = post.selfMentored();
		if (!selfMentored) {
			insert(post, mentor, "MENTOR", product, skills, accepted, null, this.handovers.milestonesHandedOver(jobId), now);
		}
		List<UUID> crew = this.crews.activeDuringAcceptedWork(jobId);
		Map<UUID, Integer> authored = commitsAuthored(acceptedMilestones, crew);
		boolean counted = counted(acceptedMilestones);
		for (UUID member : crew) {
			insert(post, member, "CREW", product, skills, accepted, counted ? authored.getOrDefault(member, 0) : null,
					null, now);
		}
		if (selfMentored && crew.isEmpty()) {
			// Nobody holds an entry, so there is nothing a summary would be shown on.
			return;
		}
		this.jdbc.sql("""
				INSERT INTO reputation.portfolio_summary (job_id, product_id, status, created_at)
				VALUES (:job, :product, 'DRAFT_DUE', :now)
				""").param("job", jobId).param("product", post.productId()).param("now", Timestamp.from(now)).update();
		Instant due = this.ratings.window(jobId).map(Window::endsAt).orElse(now.plus(Duration.ofDays(Ratings.DEFAULT_DAYS)));
		this.todos.open(new TodoRequest(DRAFT, mentor, Audience.MENTOR, jobId, Map.of("job", post.title()),
				"/cong-viec/" + jobId, due, jobId));
		List<UUID> people = new ArrayList<>();
		if (!selfMentored) {
			people.add(mentor);
		}
		people.addAll(crew);
		for (UUID person : people) {
			if (this.deletions.confirmed(jobId, person)) {
				publish(jobId, person);
			}
		}
	}

	/** The person's entry goes public, once; {@code reputation.portfolio_entry_published} tells them. */
	@Transactional
	void publish(UUID jobId, UUID accountId) {
		this.jdbc.sql("""
				UPDATE reputation.portfolio_entry SET published_at = :now
				WHERE job_id = :job AND account_id = :account AND published_at IS NULL
				RETURNING role, job_title
				""")
			.param("job", jobId)
			.param("account", accountId)
			.param("now", Timestamp.from(this.clock.instant()))
			.query((rs, n) -> new String[] { rs.getString("role"), rs.getString("job_title") })
			.optional()
			.ifPresent(row -> this.notifications.send(new NotificationRequest(PUBLISHED, jobId,
					List.of(new Recipient(accountId, "MENTOR".equals(row[0]) ? Audience.MENTOR : Audience.CREW_EVER_ACTIVE)),
					Map.of("job", row[1]), "/cong-viec/" + jobId, jobId, null)));
	}

	/**
	 * The Mentor's draft, once (FR-50). The Customer of a Self-mentored Job writes it on this command and it is
	 * approved at once (AD-47 exception 3, B-11): the one account is recorded as who drafted and who decided, with the
	 * Product-name choice the Customer of a normal Job makes when approving.
	 * @param showProductName read only in a Self-mentored Job; not shown when absent
	 * @throws ApiException {@code FORBIDDEN MENTOR_ONLY}; {@code GUARD_FAILED NO_PORTFOLIO} or
	 * {@code RATING_WINDOW_CLOSED}; {@code CONFLICT SUMMARY_NOT_AWAITING}
	 */
	@Transactional
	void draft(Viewer viewer, String text, @Nullable Boolean showProductName) {
		boolean alone = viewer.role() == ViewerRole.CUSTOMER_MENTOR;
		if (viewer.role() != ViewerRole.MENTOR && !alone) {
			throw new ApiException(ErrorCode.FORBIDDEN, ReputationReason.MENTOR_ONLY);
		}
		Summary summary = locked(viewer.jobId());
		Window window = this.ratings.openWindow(viewer.jobId());
		if (summary.status() != Status.DRAFT_DUE) {
			throw new ApiException(ErrorCode.CONFLICT, ReputationReason.SUMMARY_NOT_AWAITING);
		}
		if (alone) {
			this.jdbc.sql("""
					UPDATE reputation.portfolio_summary SET status = 'APPROVED', text = :text, show_product_name = :show,
					    drafted_by = :account, drafted_at = :now, decided_by = :account, decided_at = :now
					WHERE job_id = :job
					""")
				.param("job", viewer.jobId())
				.param("text", checked(text))
				.param("show", Boolean.TRUE.equals(showProductName))
				.param("account", viewer.accountId())
				.param("now", Timestamp.from(this.clock.instant()))
				.update();
			this.todos.close(DRAFT, viewer.accountId(), viewer.jobId());
			return;
		}
		this.jdbc.sql("""
				UPDATE reputation.portfolio_summary SET status = 'AWAITING_APPROVAL', text = :text, drafted_by = :mentor,
				    drafted_at = :now
				WHERE job_id = :job
				""")
			.param("job", viewer.jobId())
			.param("text", checked(text))
			.param("mentor", viewer.accountId())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		this.todos.close(DRAFT, viewer.accountId(), viewer.jobId());
		if (window.customerId() != null) {
			String date = Ratings.dayMonth(window.endsAt());
			String link = "/cong-viec/" + viewer.jobId();
			this.notifications.send(new NotificationRequest(AWAITING, viewer.jobId(),
					List.of(new Recipient(window.customerId(), Audience.CUSTOMER)),
					Map.of("job", window.jobTitle(), "date", date), link, viewer.jobId(), null));
			this.todos.open(new TodoRequest(APPROVE, window.customerId(), Audience.CUSTOMER, viewer.jobId(),
					Map.of("job", window.jobTitle()), link, window.endsAt(), viewer.jobId()));
		}
	}

	/**
	 * The Customer approves the summary, possibly edited, and says whether the Product name shows.
	 * @throws ApiException {@code NOT_FOUND} for the Customer of a Self-mentored Job, whose summary takes one step;
	 * {@code FORBIDDEN CUSTOMER_ONLY}; {@code GUARD_FAILED NO_PORTFOLIO} or {@code RATING_WINDOW_CLOSED};
	 * {@code CONFLICT SUMMARY_NOT_AWAITING}
	 */
	@Transactional
	void approve(Viewer viewer, String text, boolean showProductName) {
		decide(viewer);
		this.jdbc.sql("""
				UPDATE reputation.portfolio_summary SET status = 'APPROVED', text = :text, show_product_name = :show,
				    decided_by = :customer, decided_at = :now
				WHERE job_id = :job
				""")
			.param("job", viewer.jobId())
			.param("text", checked(text))
			.param("show", showProductName)
			.param("customer", viewer.accountId())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		this.todos.close(APPROVE, viewer.accountId(), viewer.jobId());
	}

	/** The Customer declines: no summary. Same refusals as {@link #approve}. */
	@Transactional
	void decline(Viewer viewer) {
		decide(viewer);
		this.jdbc.sql("""
				UPDATE reputation.portfolio_summary SET status = 'DECLINED', text = NULL, decided_by = :customer, decided_at = :now
				WHERE job_id = :job
				""")
			.param("job", viewer.jobId())
			.param("customer", viewer.accountId())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		this.todos.close(APPROVE, viewer.accountId(), viewer.jobId());
	}

	/** The Rating Window's end: a summary not drafted or not decided lapses, and its to-dos close. */
	@Transactional
	boolean lapse(UUID jobId) {
		int lapsed = this.jdbc.sql("""
				UPDATE reputation.portfolio_summary SET status = 'LAPSED', text = NULL
				WHERE job_id = :job AND status IN ('DRAFT_DUE', 'AWAITING_APPROVAL')
				""").param("job", jobId).update();
		this.todos.closeAll(DRAFT, jobId);
		this.todos.closeAll(APPROVE, jobId);
		return lapsed > 0;
	}

	Optional<Summary> summary(UUID jobId) {
		return this.jdbc.sql("SELECT job_id, status, text, show_product_name FROM reputation.portfolio_summary WHERE job_id = :job")
			.param("job", jobId)
			.query(Portfolios::summary)
			.optional();
	}

	List<Summary> summaries(Collection<UUID> jobIds) {
		if (jobIds.isEmpty()) {
			return List.of();
		}
		return this.jdbc.sql("""
				SELECT job_id, status, text, show_product_name FROM reputation.portfolio_summary WHERE job_id IN (:jobs)
				""").param("jobs", new LinkedHashSet<>(jobIds)).query(Portfolios::summary).list();
	}

	/** The Product's name as the Job's entries froze it, whoever holds them; none for a Job with no entry. */
	Optional<String> productName(UUID jobId) {
		return this.jdbc.sql("SELECT product_name FROM reputation.portfolio_entry WHERE job_id = :job ORDER BY id LIMIT 1")
			.param("job", jobId)
			.query(String.class)
			.optional();
	}

	Optional<Entry> entry(UUID jobId, UUID accountId) {
		return this.jdbc.sql("SELECT * FROM reputation.portfolio_entry WHERE job_id = :job AND account_id = :account")
			.param("job", jobId)
			.param("account", accountId)
			.query(Portfolios::entry)
			.optional();
	}

	/** The account's published entries, the latest Job first. */
	List<Entry> published(UUID accountId) {
		return this.jdbc.sql("""
				SELECT * FROM reputation.portfolio_entry WHERE account_id = :account AND published_at IS NOT NULL
				ORDER BY closed_at DESC, job_id
				""").param("account", accountId).query(Portfolios::entry).list();
	}

	/** How many published entries each of these people holds, by role ({@code MENTOR}, {@code CREW}). */
	Map<UUID, Map<String, Integer>> publishedCounts(Collection<UUID> accountIds) {
		Map<UUID, Map<String, Integer>> counts = new HashMap<>();
		if (accountIds.isEmpty()) {
			return counts;
		}
		this.jdbc.sql("SELECT account_id, role, count(*) AS n FROM reputation.portfolio_entry"
				+ " WHERE account_id IN (:ids) AND published_at IS NOT NULL GROUP BY account_id, role")
			.param("ids", new LinkedHashSet<>(accountIds))
			.query(rs -> {
				counts.computeIfAbsent(rs.getObject("account_id", UUID.class), id -> new HashMap<>())
					.put(rs.getString("role"), rs.getInt("n"));
			});
		return counts;
	}

	/**
	 * Whether a commit count of this Job is a count at all (FR-50, FR-32, Story 24.2). Two Jobs give no figure, and
	 * both freeze NULL rather than zero, because a published zero is vibefix asserting that a person contributed
	 * nothing:
	 * <ul>
	 * <li>an Assessment Job, which hands over no code, so no accepted Milestone recorded a single commit;</li>
	 * <li>a Job whose contributing Handover hit GitHub's 250-commit compare cut, where
	 * {@link DeliveryEvidence#commitsTruncatedOf} says the range is incomplete and a count over it is a floor.</li>
	 * </ul>
	 * A Code Job whose commits were all recorded gives a count, and zero is then a fact about the person: vibefix
	 * counted, and none of the commits was theirs.
	 */
	private boolean counted(List<UUID> acceptedMilestones) {
		boolean anyCommit = false;
		for (UUID milestone : acceptedMilestones) {
			if (this.deliveries.commitsTruncatedOf(milestone)) {
				return false;
			}
			anyCommit = anyCommit || !this.deliveries.commitsOf(milestone).isEmpty();
		}
		return anyCommit;
	}

	/**
	 * How many commits each of these people authored in the Handovers of the Job's accepted Milestones (FR-50,
	 * AD-33, Story 24.2): the facts a Crew member's entry freezes, read from the records {@code delivery} kept,
	 * never typed by anyone. Every round of an accepted Milestone counts, the revised ones included. A commit
	 * GitHub resolved to no account, or to nobody in {@code people}, counts for nobody. Only {@link #counted} says
	 * whether the result may be frozen as a figure at all.
	 */
	private Map<UUID, Integer> commitsAuthored(List<UUID> acceptedMilestones, List<UUID> people) {
		Map<UUID, Integer> authored = new HashMap<>();
		if (people.isEmpty() || acceptedMilestones.isEmpty()) {
			return authored;
		}
		Map<Long, UUID> byGithub = new HashMap<>();
		this.people.cards(people).forEach(card -> {
			if (card.githubUserId() != null) {
				byGithub.put(card.githubUserId(), card.accountId());
			}
		});
		if (byGithub.isEmpty()) {
			return authored;
		}
		for (UUID milestone : acceptedMilestones) {
			for (CommitLine commit : this.deliveries.commitsOf(milestone)) {
				UUID account = commit.authorGithubId() == null ? null : byGithub.get(commit.authorGithubId());
				if (account != null) {
					authored.merge(account, 1, Integer::sum);
				}
			}
		}
		return authored;
	}

	/** Which of these Mentors have an entry: a Job closed with Accepted work (FR-14). */
	Set<UUID> withEntries(Collection<UUID> mentorIds) {
		if (mentorIds.isEmpty()) {
			return Set.of();
		}
		return new HashSet<>(this.jdbc.sql("""
				SELECT DISTINCT account_id FROM reputation.portfolio_entry WHERE role = 'MENTOR' AND account_id IN (:ids)
				""").param("ids", new LinkedHashSet<>(mentorIds)).query(UUID.class).list());
	}

	private void insert(JobPostState post, UUID account, String role, String product, List<UUID> skills, int accepted,
			@Nullable Integer commits, @Nullable Integer handedOver, Instant now) {
		this.jdbc.sql("""
				INSERT INTO reputation.portfolio_entry (id, job_id, product_id, account_id, role, job_title, product_name, job_types,
				    skill_ids, milestones_accepted, commits_authored, milestones_handed_over, closed_at, created_at,
				    self_mentored)
				VALUES (:id, :job, :product, :account, :role, :title, :productName, :types, :skills, :accepted, :commits,
				    :handedOver, :now, :now, :selfMentored)
				ON CONFLICT (job_id, account_id) DO NOTHING
				""")
			.param("selfMentored", post.selfMentored())
			.param("id", this.ids.newId())
			.param("job", post.jobId())
			.param("product", post.productId())
			.param("account", account)
			.param("role", role)
			.param("title", post.title())
			.param("productName", product)
			.param("types", post.jobTypes().toArray(String[]::new))
			.param("skills", skills.toArray(UUID[]::new))
			.param("accepted", accepted)
			.param("commits", commits)
			.param("handedOver", handedOver)
			.param("now", Timestamp.from(now))
			.update();
	}

	private Summary locked(UUID jobId) {
		return this.jdbc.sql("""
				SELECT job_id, status, text, show_product_name FROM reputation.portfolio_summary WHERE job_id = :job FOR UPDATE
				""")
			.param("job", jobId)
			.query(Portfolios::summary)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.GUARD_FAILED, ReputationReason.NO_PORTFOLIO));
	}

	private void decide(Viewer viewer) {
		if (viewer.role() == ViewerRole.CUSTOMER_MENTOR) {
			// The summary of a Self-mentored Job takes one step: there is nothing to approve or decline (B-11).
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		if (viewer.role() != ViewerRole.CUSTOMER) {
			throw new ApiException(ErrorCode.FORBIDDEN, ReputationReason.CUSTOMER_ONLY);
		}
		Summary summary = locked(viewer.jobId());
		this.ratings.openWindow(viewer.jobId());
		if (summary.status() != Status.AWAITING_APPROVAL) {
			throw new ApiException(ErrorCode.CONFLICT, ReputationReason.SUMMARY_NOT_AWAITING);
		}
	}

	private static String checked(String text) {
		String stripped = text.strip();
		if (stripped.isEmpty() || stripped.length() > 600) {
			throw new ApiException(ErrorCode.VALIDATION);
		}
		return stripped;
	}

	private static Summary summary(ResultSet rs, int n) throws SQLException {
		return new Summary(rs.getObject("job_id", UUID.class), Status.valueOf(rs.getString("status")), rs.getString("text"),
				rs.getBoolean("show_product_name"));
	}

	private static Entry entry(ResultSet rs, int n) throws SQLException {
		Timestamp published = rs.getTimestamp("published_at");
		return new Entry(rs.getObject("job_id", UUID.class), rs.getObject("account_id", UUID.class), rs.getString("role"),
				rs.getString("job_title"), rs.getString("product_name"), strings(rs.getArray("job_types")),
				uuids(rs.getArray("skill_ids")), rs.getInt("milestones_accepted"), integer(rs, "commits_authored"),
				integer(rs, "milestones_handed_over"), rs.getTimestamp("closed_at").toInstant(),
				published == null ? null : published.toInstant(), rs.getBoolean("self_mentored"));
	}

	private static @Nullable Integer integer(ResultSet rs, String column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

	private static List<String> strings(Array array) throws SQLException {
		List<String> values = new ArrayList<>();
		for (Object value : (Object[]) array.getArray()) {
			values.add((String) value);
		}
		return List.copyOf(values);
	}

	private static List<UUID> uuids(Array array) throws SQLException {
		List<UUID> values = new ArrayList<>();
		for (Object value : (Object[]) array.getArray()) {
			values.add((UUID) value);
		}
		return List.copyOf(values);
	}

}
