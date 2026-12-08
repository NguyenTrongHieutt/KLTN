package vn.vibefix.authz;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;

/**
 * One row of {@code src/test/resources/authz/matrix.csv} (AD-20): an endpoint, a caller, the
 * caller's state, an optional request body, and the expected answer.
 * <p>
 * The file has the header {@code endpoint,caller,subject_state,body,expect,check}; lines starting with
 * {@code #} and blank lines are ignored. Fields hold no commas.
 * <ul>
 * <li>{@code endpoint}: {@code METHOD /path}, where {@code {name}} is a path variable a fixture
 * seeds, for example {@code GET /api/v1/jobs/{jobId}}.</li>
 * <li>{@code caller}: a {@link MatrixCaller}.</li>
 * <li>{@code subject_state}: {@code key=value} pairs separated by {@code ;}. A world-binding key ({@link Binding})
 * rebinds a placeholder before the runner expands the path and the body, and no realizer sees it:
 * {@code job=crew} makes {@code {jobId}} name the crew Job, the Active Job whose {@code {boardId}} it already is,
 * instead of the Customer's Draft; {@code job=post} makes it name the Open Job Post's Job, whose {@code {postId}} it
 * is and where {@code {applicationId}} lives; {@code teamIssue=escalated} makes {@code {teamIssueId}} name the
 * escalated Team Issue that {@code ADMIN_TEAM_ISSUE_GRANT} took, instead of the one waiting for the Mentor's
 * answer; {@code rating=former} and {@code rating=cross} make {@code {ratingId}} the Mentor's Rating of the crew Job's
 * former or cross-role member instead of the active member's; {@code file=upload}, {@code file=chat} and {@code file=screenshot} make
 * {@code {fileId}} name one of the crew Job's stored files (the Mentor's screenshot upload waiting for the next
 * handover, a Crew Chat attachment, a handover's screenshot) instead of the Open Job Post's
 * public screenshot; {@code file=handover} and {@code file=handover-upload} a file the handover carries as its object
 * "Tệp" or the Mentor's file waiting for the next handover (Story 26.4);
 * {@code file=proof} and {@code file=proof-upload} make it name the post's bid's proof file or the
 * Bidder's proof upload no bid took yet (Story 21.2); {@code job=recruit} and {@code post=recruit} make {@code {jobId}}
 * and {@code {postId}} the recruiting Job, where {@code {crewApplicationId}} lives, and {@code file=crew-proof} and
 * {@code file=crew-proof-upload} make {@code {fileId}} its Crew Application's proof file or the applicant's waiting
 * upload (Story 21.4); {@code split=resolution} and {@code split=decided} make {@code {splitId}} the crew Job's split under an
 * open Split Resolution or the one an Administrator decided (Story 22.3). The
 * fixture that realizes the caller must understand every other key; since Story 20.5 no caller takes one: a
 * locked account is the caller {@code LOCKED}, and the GitHub link tells {@code USER} from
 * {@code USER_UNVERIFIED}.</li>
 * <li>{@code body}: the name of a JSON file under {@code authz/bodies/}, with the same
 * {@code {name}} placeholders; any other file there (for example {@code upload.png}) is sent
 * as the multipart part {@code file}, byte for byte.</li>
 * <li>{@code expect}: an {@link Expectation}.</li>
 * <li>{@code check} (optional): the global gate the Mentor endpoint applies (AD-19), {@value #GITHUB_LINKED}
 * for new-work commands (bidding, the Mentor's NDA) and for reading "Tìm việc" (X1), or {@value #ACTIVE_ACCOUNT}
 * for everything else. Every row of an endpoint under {@value #MENTOR_PATH} names one, and no other row does,
 * so a Mentor endpoint cannot be added without deciding which.</li>
 * </ul>
 */
public record MatrixRow(HttpMethod method, String path, MatrixCaller caller, Map<String, String> state,
		@Nullable String body, Expectation expect, @Nullable String check) {

	public static final String RESOURCE = "authz/matrix.csv";

	static final List<String> HEADER = List.of("endpoint", "caller", "subject_state", "body", "expect", "check");

	static final String GITHUB_LINKED = "requireGitHubLinked";

	static final String ACTIVE_ACCOUNT = "requireActiveAccount";

	/** Where the Mentor's own endpoints live, each behind one of the two global gates. */
	static final String MENTOR_PATH = "/api/v1/mentor/";

	/**
	 * The placeholders that name a Job or an object of one (Story 20.5): a Job, a Job Post, or an object
	 * of the crew Job, its stored files included (review iteration 4). An endpoint whose path or body holds one is
	 * Job-scoped, so every caller of a Job runs it.
	 */
	public static final Set<String> JOB_SCOPED = Set.of("jobId", "boardId", "postId", "applicationId", "crewChatId",
			"messageId", "handoverId", "followUpId", "changeRequestId",
			"teamIssueId", "crewMilestoneId", "crewCriterionId", "crewRowId", "milestoneId", "paymentOrderId",
			"accessId", "screenshotId", "disputeId", "reportId", "fileId", "crewApplicationId", "splitId", "resolutionId");

	private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9]*)}");

	/**
	 * The placeholders a {@code job=self} row reads from the mode world: a Job's own objects, and the Product, the
	 * Customer, the Rating, a split's parties and a case's step-up code that belong to that world's people. The only
	 * other placeholder a mode row may name is a constant ({@link #CONSTANTS}), so no mode row reads an object of the
	 * normal world.
	 */
	public static final Set<String> SELF_WORLD;

	/** The placeholders that name no object of any world: {@code {item}} is a data-deletion duty's name. */
	public static final Set<String> CONSTANTS = Set.of("item");

	static {
		Set<String> names = new TreeSet<>(JOB_SCOPED);
		names.addAll(Set.of("productId", "customerId", "ratingId", "username", "activePartyId", "formerPartyId",
				"mentorPartyId", "resolutionActivePartyId", "resolutionFormerPartyId", "resolutionMentorPartyId",
				"cancellationProposalId", "memberId",
				"resolutionStepUpCode", "teamIssueStepUpCode"));
		SELF_WORLD = Set.copyOf(names);
	}

	/**
	 * {@code pending=25.x} (R63): the row holds the decision the finished mode gives, which Story 25.x makes pass. The
	 * suite sends a pending row and scans it, fails it once it answers that decision, and otherwise reports it as
	 * skipped ({@link MatrixRowRunner#run}); the story removes the mark. Only a {@code job=self} row carries it.
	 */
	public static final String PENDING = "pending";

	/**
	 * {@code shows=CANARY} (D11, R69, Story 25.2a part 4): the answer must carry that canary. A canary no answer carries
	 * proves nothing when it is hidden from someone, so the row of a caller who reads it says so, and the suite fails
	 * when the answer does not hold it. Only a {@code job=self} row that is not pending carries it.
	 */
	public static final String SHOWS = "shows";

	private static final Pattern PENDING_STORY = Pattern.compile("25\\.(2b|[3-8])");

	/**
	 * A world-binding key of {@code subject_state} (Story 20.5, review iteration 1): {@code key=value} makes the
	 * placeholder name the world's value {@code worldValue} instead of its own.
	 */
	public enum Binding {

		/** {@code job=crew}: {@code {jobId}} names the crew Job, where every caller of a Job holds its role. */
		CREW_JOB("job", "crew", "jobId", "crewJobId"),

		/**
		 * {@code job=self}: the row runs in the mode world (AD-20, AD-47, Story 25.2a). {@code {jobId}} names its first
		 * Self-mentored Job, and every other placeholder of {@link MatrixRow#SELF_WORLD} names the mode world's object
		 * of that name ({@link MatrixRow#rebound()}).
		 */
		SELF_JOB("job", "self", "jobId", "selfJobId"),

		/**
		 * {@code job=self-member}: {@code {jobId}} names the normal Job of the mode world where the Customer who mentors
		 * is an {@code ACTIVE} member, which {@code CROSS_ROLE_SELF} runs on (AD-20, AD-47).
		 */
		SELF_MEMBER_JOB("job", "self-member", "jobId", "selfMemberJobId"),

		/**
		 * {@code selfJob=stalled}, beside {@code job=self}: {@code {boardId}} names the mode world's second Job, in
		 * Agreement with its FR-40 stall passed and no member yet, which its Customer cancels alone (AD-47 exception 3,
		 * B-07, Story 25.4). In the mode world the value reads {@code selfStalledBoardId} ({@link MatrixRow#rebound()}).
		 */
		STALLED_SELF_JOB("selfJob", "stalled", "boardId", "stalledBoardId"),

		/**
		 * {@code selfJob=asking}, beside {@code job=self}: {@code {boardId}} names the mode world's third Job, Active and
		 * not frozen, whose Customer's cancellation proposal waits for its two members' answers
		 * ({@code {selfCancellationProposalId}}; AD-47 exception 6, B-04, Story 25.7). {@code CREW_ACTIVE} is there one
		 * of the members asked ({@link MatrixWorld#askingJob()}).
		 */
		ASKING_SELF_JOB("selfJob", "asking", "boardId", "askingBoardId"),

		/**
		 * {@code selfJob=closed}, beside {@code job=self}: {@code {boardId}} names the mode world's Closed Job, whose
		 * Rating Window is open (AD-20's Closed Job, AD-47 exception 8, Story 25.8). Its Customer rates the member
		 * {@code {selfMemberId}}, and its members give their private feedback about the Customer: the first Job's
		 * active and former members were on its Crew too, and the member of its split gave theirs already.
		 */
		CLOSED_SELF_JOB("selfJob", "closed", "boardId", "closedBoardId"),

		/**
		 * {@code ratee=self}, beside {@code job=self}: {@code {memberId}}, the member a Rating's body names, is the
		 * Customer who mentors, so the row asserts that nobody rates themselves (B-17).
		 */
		SELF_RATEE("ratee", "self", "memberId", "customerId"),

		/**
		 * {@code selfHandover=returned}, beside {@code job=self}: {@code {handoverId}} names the handover of the mode
		 * world's held Milestone that its Customer returned (FR-86, AD-20's world, Story 25.5), where every other mode
		 * row reads the handover waiting for a decision. In the mode world the value reads
		 * {@code selfReturnedHandoverId} ({@link MatrixRow#rebound()}).
		 */
		RETURNED_SELF_HANDOVER("selfHandover", "returned", "handoverId", "returnedHandoverId"),

		/**
		 * {@code job=post}: {@code {jobId}} names the Open Job Post's Job, where the bid {@code {applicationId}} and its
		 * {@code BIDDER} live (review iteration 2): the post's bid, invitation and selection endpoints run on it.
		 */
		POST_JOB("job", "post", "jobId", "postJobId"),

		/** {@code teamIssue=escalated}: {@code {teamIssueId}} names the escalated Team Issue an Administrator took. */
		ESCALATED_TEAM_ISSUE("teamIssue", "escalated", "teamIssueId", "escalatedTeamIssueId"),

		/**
		 * {@code rating=former}: {@code {ratingId}} names the Mentor's Rating of the crew Job's former member, which only
		 * that member contests (FR-79), instead of the active member's.
		 */
		FORMER_RATING("rating", "former", "ratingId", "formerRatingId"),

		/** {@code rating=cross}: {@code {ratingId}} names the Mentor's Rating of the crew Job's cross-role member. */
		CROSS_RATING("rating", "cross", "ratingId", "crossRatingId"),

		/**
		 * {@code file=upload}: {@code {fileId}} names the crew Job's Mentor's screenshot upload that waits for the next
		 * handover (review iteration 3), which only that Mentor removes.
		 */
		HANDOVER_UPLOAD("file", "upload", "fileId", "handoverUploadId"),

		/**
		 * {@code file=chat}: {@code {fileId}} names a file sent in the crew Job's Crew Chat after the former members'
		 * windows ended, which {@code ChatAttachmentFiles} serves.
		 */
		CHAT_FILE("file", "chat", "fileId", "chatFileId"),

		/**
		 * {@code file=screenshot}: {@code {fileId}} names a screenshot attached to the crew Job's handover, which
		 * {@code HandoverScreenshotFiles} serves to the Delivery Report's readers.
		 */
		HANDOVER_FILE("file", "screenshot", "fileId", "handoverScreenshotFileId"),

		/**
		 * {@code file=handover}: {@code {fileId}} names a file the crew Job's handover carries as its object "Tệp" (Story
		 * 26.4), which {@code HandoverFileReadPolicy} serves to the Delivery Report's readers and then to the assignee of
		 * the Job's Dispute only.
		 */
		HANDOVER_DELIVERED_FILE("file", "handover", "fileId", "handoverFileId"),

		/**
		 * {@code file=handover-upload}: {@code {fileId}} names the crew Job's Mentor's file that waits for the next
		 * handover (Story 26.4), which only that Mentor reads and removes.
		 */
		HANDOVER_FILE_UPLOAD("file", "handover-upload", "fileId", "handoverFileUploadId"),

		/**
		 * {@code file=proof}: {@code {fileId}} names the stored file of the Open post's bid's proof, which
		 * {@code BidProofFiles} serves to the Bidder and the Job's Customer only (Story 21.2).
		 */
		BID_PROOF_FILE("file", "proof", "fileId", "proofFileId"),

		/**
		 * {@code file=proof-upload}: {@code {fileId}} names the Bidder's proof upload on the post that no bid took yet,
		 * which only the Bidder reads and removes (Story 21.2).
		 */
		PROOF_UPLOAD("file", "proof-upload", "fileId", "proofUploadId"),

		/**
		 * {@code user=member}: {@code {username}} names the crew Job's member who hides their student name, whose PUB-4
		 * must never show it (X9, Story 21.3), instead of the crew Job's Mentor.
		 */
		MEMBER_PROFILE("user", "member", "username", "memberUsername"),

		/**
		 * {@code job=recruit}: {@code {jobId}} names the recruiting Job (Story 21.4), an Agreement Job whose Mentor is
		 * {@code MENTOR}, where {@code {crewApplicationId}} and its {@code CREW_APPLICANT} live.
		 */
		RECRUIT_JOB("job", "recruit", "jobId", "recruitJobId"),

		/** {@code post=recruit}: {@code {postId}} names the recruiting Job, which FND-2 applies to (Story 21.4). */
		RECRUIT_POST("post", "recruit", "postId", "recruitJobId"),

		/**
		 * {@code split=resolution}: {@code {splitId}} names the crew Job's split under an open Split Resolution (Story 22.3),
		 * instead of the one out for confirmation.
		 */
		SPLIT_IN_RESOLUTION("split", "resolution", "splitId", "resolutionSplitId"),

		/** {@code split=decided}: {@code {splitId}} names the crew Job's split an Administrator decided (Story 22.3). */
		SPLIT_DECIDED("split", "decided", "splitId", "decidedSplitId"),

		/** {@code resolution=decided}: {@code {resolutionId}} names the decided Split Resolution, whose record every Administrator reads. */
		RESOLUTION_DECIDED("resolution", "decided", "resolutionId", "decidedResolutionId"),

		/**
		 * {@code file=crew-proof}: {@code {fileId}} names the stored file of the recruiting Job's Crew Application proof,
		 * which {@code CrewApplicationProofFiles} serves to the applicant and the Job's Mentor only (Story 21.4).
		 */
		CREW_PROOF_FILE("file", "crew-proof", "fileId", "crewProofFileId"),

		/**
		 * {@code file=crew-proof-upload}: {@code {fileId}} names the Crew applicant's proof upload on the recruiting Job
		 * that no application took yet, which only the applicant reads and removes (Story 21.4).
		 */
		CREW_PROOF_UPLOAD("file", "crew-proof-upload", "fileId", "crewProofUploadId");

		private final String key;

		private final String value;

		private final String placeholder;

		private final String worldValue;

		Binding(String key, String value, String placeholder, String worldValue) {
			this.key = key;
			this.value = value;
			this.placeholder = placeholder;
			this.worldValue = worldValue;
		}

		public String key() {
			return this.key;
		}

		public String value() {
			return this.value;
		}

		/** The placeholder it rebinds. */
		public String placeholder() {
			return this.placeholder;
		}

		/** The name of the world's value the placeholder takes. */
		public String worldValue() {
			return this.worldValue;
		}

		/** {@code key=value}, as a row's {@code subject_state} holds it. */
		public String state() {
			return this.key + "=" + this.value;
		}

		/** The bindings of {@code key}, of which a row's {@code key=value} must name one; empty for another key. */
		static List<Binding> ofKey(String key) {
			return Arrays.stream(values()).filter(binding -> binding.key.equals(key)).toList();
		}

	}

	private static final Set<HttpMethod> METHODS = Set.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
			HttpMethod.PATCH, HttpMethod.DELETE);

	public MatrixRow {
		state = Map.copyOf(state);
		state.forEach((key, value) -> {
			List<Binding> bindings = Binding.ofKey(key);
			if (!bindings.isEmpty() && bindings.stream().noneMatch(binding -> binding.value().equals(value))) {
				throw new IllegalArgumentException("subject_state " + key + " binds the world as "
						+ bindings.stream().map(Binding::state).toList() + ", not " + key + "=" + value);
			}
		});
		String pending = state.get(PENDING);
		if (pending != null && !PENDING_STORY.matcher(pending).matches()) {
			throw new IllegalArgumentException("pending names a story from 25.2b to 25.8, not " + pending);
		}
		if (pending != null && !Binding.SELF_JOB.value().equals(state.get(Binding.SELF_JOB.key()))) {
			throw new IllegalArgumentException("only a " + Binding.SELF_JOB.state() + " row is pending");
		}
		String shows = state.get(SHOWS);
		if (shows != null && (pending != null || !Binding.SELF_JOB.value().equals(state.get(Binding.SELF_JOB.key()))
				|| !shows.startsWith(Canaries.MODE_PREFIX))) {
			throw new IllegalArgumentException("only a " + Binding.SELF_JOB.state() + " row that is not pending shows a "
					+ Canaries.MODE_PREFIX + "* canary");
		}
		if (state.get(Binding.STALLED_SELF_JOB.key()) != null
				&& !Binding.SELF_JOB.value().equals(state.get(Binding.SELF_JOB.key()))) {
			throw new IllegalArgumentException("selfJob=" + state.get(Binding.STALLED_SELF_JOB.key())
					+ " names a Job of the mode world, beside "
					+ Binding.SELF_JOB.state());
		}
		if (Binding.SELF_RATEE.value().equals(state.get(Binding.SELF_RATEE.key()))
				&& !Binding.SELF_JOB.value().equals(state.get(Binding.SELF_JOB.key()))) {
			throw new IllegalArgumentException(Binding.SELF_RATEE.state() + " names a person of the mode world, beside "
					+ Binding.SELF_JOB.state());
		}
		if (Binding.RETURNED_SELF_HANDOVER.value().equals(state.get(Binding.RETURNED_SELF_HANDOVER.key()))
				&& !Binding.SELF_JOB.value().equals(state.get(Binding.SELF_JOB.key()))) {
			throw new IllegalArgumentException(Binding.RETURNED_SELF_HANDOVER.state()
					+ " names a handover of the mode world, beside " + Binding.SELF_JOB.state());
		}
		if (!path.startsWith("/")) {
			throw new IllegalArgumentException("A path starts with '/': " + path);
		}
		if (check != null && !check.equals(GITHUB_LINKED) && !check.equals(ACTIVE_ACCOUNT)) {
			throw new IllegalArgumentException("check is " + GITHUB_LINKED + " or " + ACTIVE_ACCOUNT + ", not " + check);
		}
		boolean gated = path.startsWith(MENTOR_PATH);
		if (gated && check == null) {
			throw new IllegalArgumentException("a Mentor endpoint names its check, " + GITHUB_LINKED + " or "
					+ ACTIVE_ACCOUNT + " (AD-19): " + path);
		}
		if (!gated && check != null) {
			throw new IllegalArgumentException("only a Mentor endpoint under " + MENTOR_PATH
					+ " that a gate guards names a check: " + path);
		}
	}

	/** The world-binding keys the row holds. */
	public Set<Binding> bindings() {
		Set<Binding> bindings = new LinkedHashSet<>();
		for (Binding binding : Binding.values()) {
			if (binding.value().equals(this.state.get(binding.key()))) {
				bindings.add(binding);
			}
		}
		return bindings;
	}

	/** Whether the row holds the world-binding key {@code binding}. */
	public boolean binds(Binding binding) {
		return binding.value().equals(this.state.get(binding.key()));
	}

	/**
	 * The placeholders the row rebinds, each to the name of the world's value it takes. A {@code job=self} row reads
	 * the mode world: every placeholder of {@link #SELF_WORLD} it names takes the mode world's value of that name
	 * ({@code {handoverId}} reads {@code selfHandoverId}), and another binding's value its mode twin ({@code file=chat}
	 * reads {@code selfChatFileId}).
	 */
	public Map<String, String> rebound() {
		Map<String, String> rebound = new LinkedHashMap<>();
		bindings().forEach(binding -> rebound.put(binding.placeholder(), binding.worldValue()));
		if (selfWorld()) {
			rebound.replaceAll((placeholder, value) -> selfName(value));
			placeholders().stream()
				.filter(SELF_WORLD::contains)
				.forEach(placeholder -> rebound.putIfAbsent(placeholder, selfName(placeholder)));
		}
		if (binds(Binding.SELF_MEMBER_JOB)) {
			// The Job is its own {boardId}, as everywhere.
			rebound.put("boardId", Binding.SELF_MEMBER_JOB.worldValue());
		}
		return rebound;
	}

	/** The mode world's name of the world value {@code name}: {@code handoverId} is {@code selfHandoverId}. */
	public static String selfName(String name) {
		return name.startsWith("self") ? name : "self" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	/** Whether the row runs on the mode world's Self-mentored Job ({@code job=self}). */
	public boolean selfWorld() {
		return binds(Binding.SELF_JOB);
	}

	/**
	 * Whether the row needs the mode world seeded: one on its Self-mentored Job or on its normal Job, and every row of
	 * the two callers who are that world's Customer.
	 */
	public boolean modeWorld() {
		return selfWorld() || binds(Binding.SELF_MEMBER_JOB) || this.caller == MatrixCaller.CUSTOMER_MENTOR
				|| this.caller == MatrixCaller.CROSS_ROLE_SELF;
	}

	/** The story that makes the row pass ({@link #PENDING}), or {@code null} for a row the suite runs. */
	public @Nullable String pending() {
		return this.state.get(PENDING);
	}

	/** The canary the answer must carry ({@link #SHOWS}), or {@code null}. */
	public @Nullable String shows() {
		return this.state.get(SHOWS);
	}

	/**
	 * The row's {@code subject_state} without its world-binding keys, its pending mark and the canary it shows: what the
	 * caller's realizer sees.
	 */
	public Map<String, String> callerState() {
		Map<String, String> callerState = new LinkedHashMap<>(this.state);
		bindings().forEach(binding -> callerState.remove(binding.key()));
		callerState.remove(PENDING);
		callerState.remove(SHOWS);
		return callerState;
	}

	/** The placeholders of the path and, when it has one, of the JSON body. */
	public Set<String> placeholders() {
		Set<String> names = new TreeSet<>(placeholders(this.path));
		if (this.body != null && this.body.endsWith(".json")) {
			names.addAll(placeholders(MatrixRowRunner.body(this.body)));
		}
		return names;
	}

	/** The placeholders of {@code template}. */
	public static Set<String> placeholders(String template) {
		Set<String> names = new TreeSet<>();
		Matcher matcher = PLACEHOLDER.matcher(template);
		while (matcher.find()) {
			names.add(matcher.group(1));
		}
		return names;
	}

	/** Whether the path or the body names a Job or an object of one ({@link #JOB_SCOPED}). */
	public boolean jobScoped() {
		return placeholders().stream().anyMatch(JOB_SCOPED::contains);
	}

	/**
	 * {@code METHOD /path}, the form the coverage check compares with the handlers: a query the path carries, such as
	 * {@code ?username={username}} (Story 21.3), is sent with the request but names no other endpoint.
	 */
	public String endpoint() {
		int query = this.path.indexOf('?');
		return this.method.name() + " " + (query < 0 ? this.path : this.path.substring(0, query));
	}

	@Override
	public String toString() {
		return endpoint() + " as " + this.caller + (this.state.isEmpty() ? "" : " " + this.state) + " -> "
				+ this.expect;
	}

	/**
	 * The rows of the normal world: every row but the mode world's ({@code job=self}, {@code job=self-member}), whose own rules
	 * {@code MatrixFilesTest} keeps apart. The rules written for the crew Job, the post and the Draft read these.
	 */
	public static List<MatrixRow> loadNormal() {
		return loadMatrix().stream().filter(row -> !row.modeWorld()).toList();
	}

	/** Every row of the matrix file. */
	public static List<MatrixRow> loadMatrix() {
		try (InputStream in = MatrixRow.class.getClassLoader().getResourceAsStream(RESOURCE)) {
			if (in == null) {
				throw new IllegalStateException(RESOURCE + " is missing");
			}
			return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	static List<MatrixRow> parse(String csv) {
		List<MatrixRow> rows = new ArrayList<>();
		boolean headerSeen = false;
		int number = 0;
		for (String line : csv.lines().toList()) {
			number++;
			String trimmed = line.strip();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			List<String> fields = List.of(trimmed.split(",", -1)).stream().map(String::strip).toList();
			if (!headerSeen) {
				if (!fields.equals(HEADER)) {
					throw new IllegalArgumentException("The matrix header must be " + String.join(",", HEADER));
				}
				headerSeen = true;
				continue;
			}
			try {
				rows.add(row(fields));
			}
			catch (IllegalArgumentException ex) {
				throw new IllegalArgumentException("matrix line " + number + ": " + ex.getMessage(), ex);
			}
		}
		if (!headerSeen) {
			throw new IllegalArgumentException("The matrix has no header");
		}
		return rows;
	}

	private static MatrixRow row(List<String> fields) {
		if (fields.size() != HEADER.size() && fields.size() != HEADER.size() - 1) {
			throw new IllegalArgumentException("expected " + (HEADER.size() - 1) + " or " + HEADER.size()
					+ " fields, found " + fields.size());
		}
		String[] endpoint = fields.get(0).split("\\s+", 2);
		if (endpoint.length != 2) {
			throw new IllegalArgumentException("endpoint must be 'METHOD /path', not '" + fields.get(0) + "'");
		}
		HttpMethod method = HttpMethod.valueOf(endpoint[0]);
		if (!METHODS.contains(method)) {
			throw new IllegalArgumentException("unsupported method " + method);
		}
		return new MatrixRow(method, endpoint[1], MatrixCaller.valueOf(fields.get(1)), state(fields.get(2)),
				fields.get(3).isEmpty() ? null : fields.get(3), Expectation.parse(fields.get(4)),
				fields.size() < HEADER.size() || fields.get(5).isEmpty() ? null : fields.get(5));
	}

	private static Map<String, String> state(String text) {
		Map<String, String> state = new LinkedHashMap<>();
		if (text.isEmpty()) {
			return state;
		}
		for (String pair : text.split(";")) {
			String[] keyValue = pair.split("=", 2);
			if (keyValue.length != 2 || keyValue[0].isBlank()) {
				throw new IllegalArgumentException("subject_state must be key=value;..., not '" + text + "'");
			}
			if (state.put(keyValue[0].strip(), keyValue[1].strip()) != null) {
				throw new IllegalArgumentException("subject_state repeats " + keyValue[0]);
			}
		}
		return state;
	}

}
