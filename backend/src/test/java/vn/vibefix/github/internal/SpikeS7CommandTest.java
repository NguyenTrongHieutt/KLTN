package vn.vibefix.github.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.mock.env.MockEnvironment;

import tools.jackson.databind.JsonNode;
import vn.vibefix.github.internal.GitHubProperties.AppProperties;
import vn.vibefix.github.internal.SpikeS6Stub.Grant;

/**
 * Spike S7: the probe's three parts against the stand-in GitHub, one test per row of the spec's matrix. Part a
 * starts both repositories from one platform commit (by the contents endpoint, else by the Git database
 * endpoints and one forced move, else it fails and the fallback applies) and hands over once; with
 * {@code --fallback} the first handover is the Intermediary's first content, {@code main} is made its default
 * branch, and a second handover merges. Part b brings the Final Merge into a repository whose history has
 * nothing in common with the Intermediary's. Part c fetches GitHub's archive address with no credential. A case
 * S7 does not ask about is refused with exit 2; every token is narrowed and revoked, and none, no ID token and no
 * archive address (without {@code --print-address}) is ever printed.
 */
class SpikeS7CommandTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-09T03:00:00Z"), ZoneOffset.UTC);

	private static final Path CUSTOMER_WORKFLOW = Path.of("..", "deploy", "customer", "vibefix.yml");

	private static final Path RUNNER_WORKFLOWS = Path.of("..", "deploy", "runner");

	private static final Map<String, String> COPY = Map.of("contents", "write", "workflows", "write");

	private static final String ORGANIZATION = SpikeS6Stub.ORGANIZATION;

	@TempDir
	Path directory;

	private SpikeS6Stub github;

	private GitHubAppsClient apps;

	private GitHubPlatformRepositories repositories;

	private Path sourceKey;

	private final ByteArrayOutputStream out = new ByteArrayOutputStream();

	private final ByteArrayOutputStream err = new ByteArrayOutputStream();

	@BeforeEach
	void aStandInGitHub() throws Exception {
		this.github = new SpikeS6Stub(Files.readString(CUSTOMER_WORKFLOW, StandardCharsets.UTF_8));
		Path platformKey = Files.writeString(this.directory.resolve("github-platform-app-key"), TestKeys.pkcs1());
		this.sourceKey = Files.writeString(this.directory.resolve("github-source-app-key"), TestKeys.pkcs8());
		this.apps = apps(platformKey, SpikeS6Stub.RUNNER_NAME);
		this.repositories = new GitHubPlatformRepositories(this.apps, CLOCK);
	}

	@AfterEach
	void stop() {
		this.github.close();
	}

	// The invocation.

	@Test
	void everyStackButDevIsRefusedBeforeAnyCallWhateverTheArguments() throws Exception {
		assertThat(run("prod,cli", partA("s7-x", false))).isOne();
		assertThat(run("cli", partA("s7-x", false))).as("cli alone").isOne();
		assertThat(run("dev,prod,cli", partB("s7-x"))).as("dev with prod").isOne();
		assertThat(run("prod,cli", "--part=d")).as("a malformed invocation on prod").isOne();
		assertThat(run("prod,cli")).isOne();

		assertThat(errors()).contains("spike-s7 runs on the dev stack only").doesNotContain("Usage");
		assertThat(this.github.seen).as("refused before any call to GitHub").isEmpty();
	}

	@Test
	void aWrongInvocationExitsTwoWithTheUsage() throws Exception {
		assertThat(run("dev,cli")).isEqualTo(2);
		assertThat(run("dev,cli", "--part=d")).isEqualTo(2);
		assertThat(run("dev,cli", without(partA("s7-x", false), "--exchange-url="))).as("part a needs the exchange").isEqualTo(2);
		assertThat(run("dev,cli", without(partA("s7-x", false), "--workflows-dir="))).as("part a needs the runner's file")
			.isEqualTo(2);
		for (String url : List.of("http://tunnel.example", "https://s7.trycloudflare.com/exchange", "ftp://s7.trycloudflare.com")) {
			assertThat(run("dev,cli", replace(partA("s7-x", false), "--exchange-url=", url))).as(url).isEqualTo(2);
		}
		for (String prefix : List.of("..x", ".hidden", "s7.x", "-s7", "s7_x")) {
			assertThat(run("dev,cli", partA(prefix, false))).as("--prefix=" + prefix).isEqualTo(2);
		}
		assertThat(run("dev,cli", partC("s7-x", "--fallback"))).as("--fallback is part a's").isEqualTo(2);
		assertThat(run("dev,cli", partB("s7-x", "--fallback"))).as("--fallback is part a's").isEqualTo(2);
		assertThat(run("dev,cli", partA("s7-x", false, "--print-address"))).as("--print-address is part c's").isEqualTo(2);
		assertThat(run("dev,cli", partB("s7-x", "--wait-expiry"))).as("--wait-expiry is part c's").isEqualTo(2);
		assertThat(run("dev,cli", partA("s7-x", false, "--wait-expiry"))).as("--wait-expiry is part c's").isEqualTo(2);
		assertThat(run("dev,cli", partC("s7-x", "--print-address=yes"))).as("a flag takes no value").isEqualTo(2);
		assertThat(run("dev,cli", without(partB("s7-x"), "--prefix="))).as("part b needs part a's prefix").isEqualTo(2);
		assertThat(run("dev,cli", without(partB("s7-x"), "--source="))).as("part b needs the source").isEqualTo(2);
		assertThat(run("dev,cli", without(partB("s7-x"), "--source-app-id="))).isEqualTo(2);
		assertThat(run("dev,cli", without(partB("s7-x"), "--customer-workflow="))).as("part b needs the published file")
			.isEqualTo(2);
		assertThat(run("dev,cli", without(partC("s7-x"), "--prefix="))).as("part c needs part a's prefix").isEqualTo(2);
		List<String> twice = new ArrayList<>(List.of(partA("s7-x", false)));
		twice.add("--prefix=s7-y");
		assertThat(run("dev,cli", twice.toArray(String[]::new))).as("a prefix given twice").isEqualTo(2);

		assertThat(errors()).contains("--part=a", "--part=b", "--part=c", "--fallback", "--print-address", "--wait-expiry",
				"--exchange-url=", "--customer-workflow=");
		assertThat(this.github.seen).isEmpty();
	}

	@Test
	void anOptionOfAnotherPartOrOfSpikeS6IsAWrongInvocation() throws Exception {
		String source = "--source=" + SpikeS6Stub.SOURCE;
		String appId = "--source-app-id=" + SpikeS6Stub.SOURCE_APP;
		String appKey = "--source-app-key-file=" + this.sourceKey;
		String file = "--customer-workflow=" + CUSTOMER_WORKFLOW;
		for (String option : List.of(source, appId, appKey, file)) {
			assertThat(run("dev,cli", with(partA("s7-x", false), option))).as("part a with " + option).isEqualTo(2);
			assertThat(run("dev,cli", with(partC("s7-x"), option))).as("part c with " + option).isEqualTo(2);
		}
		assertThat(run("dev,cli", with(partB("s7-x"), "--workflows-dir=" + RUNNER_WORKFLOWS))).as("part b with --workflows-dir")
			.isEqualTo(2);
		for (String option : List.of("--workflows-dir=" + RUNNER_WORKFLOWS, "--exchange-url=http://127.0.0.1:1", "--exchange-port=8099")) {
			assertThat(run("dev,cli", with(partC("s7-x"), option))).as("part c with " + option).isEqualTo(2);
		}
		for (String option : List.of("--scan", "--customer=lan-shop", "--tampered-ref=tampered")) {
			assertThat(run("dev,cli", with(partA("s7-x", false), option))).as("part a with " + option).isEqualTo(2);
			assertThat(run("dev,cli", with(partB("s7-x"), option))).as("part b with " + option).isEqualTo(2);
			assertThat(run("dev,cli", with(partC("s7-x"), option))).as("part c with " + option).isEqualTo(2);
		}

		assertThat(errors()).contains("Usage").contains("none of Spike S6's --scan, --customer, --tampered-ref");
		assertThat(this.github.seen).as("refused before any call").isEmpty();
	}

	@Test
	void aBadFileExitsTwoBeforeAnyCallAndPrintsNothingOfIt() throws Exception {
		Path emptyDirectory = Files.createDirectories(this.directory.resolve("no-workflows"));

		assertThat(run("dev,cli", replace(partA("s7-bad", false), "--workflows-dir=", emptyDirectory.toString()))).isEqualTo(2);
		assertThat(run("dev,cli", replace(partB("s7-bad"), "--customer-workflow=", this.directory.resolve("missing.yml").toString())))
			.isEqualTo(2);

		assertThat(output()).isEmpty();
		assertThat(errors()).contains("--workflows-dir holds no readable s6-copy.yml", "--customer-workflow cannot be read");
		assertThat(this.github.seen).isEmpty();
	}

	@Test
	void partANeedsTheRunnerConfiguredButPartsBAndCDoNot() throws Exception {
		assertThat(run("dev,cli", partA("s7-run", false))).as(output() + errors()).isZero();
		this.apps = apps(Files.writeString(this.directory.resolve("platform-key"), TestKeys.pkcs1()), null);
		this.out.reset();

		assertThat(run("dev,cli", partC("s7-run"))).as("part c needs no runner").isZero();
		assertThat(run("dev,cli", partA("s7-none", false))).isOne();

		assertThat(errors()).contains("vibefix.github.runner-repository is not configured; part a needs the runner");
	}

	@Test
	void anExchangePortInUseIsRefusedBeforeAnyCall() throws Exception {
		try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			String[] args = replace(partA("s7-port", false), "--exchange-port=", String.valueOf(taken.getLocalPort()));

			assertThat(run("dev,cli", args)).isOne();
		}
		assertThat(errors()).contains("the exchange cannot listen on port");
		assertThat(this.github.seen).isEmpty();
	}

	// Part a: one commit made by the platform.

	@Test
	void partAMakesOneCommitByTheContentsEndpointAndTheFirstHandoverMerges() throws Exception {
		int exit = run("dev,cli", partA("s7-one", false));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-one-intermediary");
		SpikeS6Stub.Repo working = this.github.repository("vibefix-dev/s7-one-working");
		String start = intermediary.branches.get("main").getFirst();
		List<String> team = working.branches.get("main");
		String h1 = team.getLast();
		String merge = intermediary.branches.get("main").getLast();
		assertThat(team).as("H1 is a child of the platform commit").containsExactly(start, h1);
		assertThat(output.lines().filter(line -> line.contains(" FAIL "))).isEmpty();
		assertThat(line(output, "one commit in both")).contains(" OK ", "one commit, by the contents endpoint: " + start,
				"is the head of vibefix-dev/s7-one-intermediary main and of vibefix-dev/s7-one-working main",
				"both answers kept the dates asked (2026-11-08T03:00:00Z)");
		assertThat(line(output, "platform commit on Intermediary")).contains(" OK ", "HTTP 201", "README.md on vibefix-dev/s7-one-intermediary",
				"author.date 2026-11-08T03:00:00Z and committer.date 2026-11-08T03:00:00Z (asked 2026-11-08T03:00:00Z), 0 parent(s),"
						+ " verification.verified=false reason=unsigned");
		assertThat(line(output, "commit H1 on Working")).contains(" OK ", "H1=" + shortSha(h1), "parent " + shortSha(start));
		assertThat(line(output, "copy H1 to handover, pull request")).contains(" OK ", "token issued to run", "revoked HTTP 204",
				"logs deleted HTTP 204", "report 1 path [spike-s7/handover-1-", "read back vibefix-dev/s7-one-intermediary "
						+ SpikeS6Command.handoverBranch("s7-one", 1) + "=" + shortSha(h1), "pull request #1");
		assertThat(line(output, "merge at the pinned sha")).contains(" OK ", "#1 merge_method=merge sha=" + shortSha(h1),
				"merged=true commit=" + shortSha(merge), "read back merged=true");
		assertThat(line(output, "Actions disabled on both")).contains(" OK ", "s7-one-intermediary enabled=false",
				"s7-one-working enabled=false");
		assertTheTotalsAddUp(line(output, "run durations and billed minutes"), 1);
		assertThat(output).contains("Spike S7 part a: every check passed or was skipped");

		// The same values in both repositories: the content, message, author, committer and dates.
		List<GitHubJson> starts = contentsPuts("README.md");
		assertThat(starts).hasSize(2);
		assertThat(starts.get(0).body().toString()).isEqualTo(starts.get(1).body().toString());
		assertThat(starts.get(0).body().path("author").path("date").asString()).as("a day before the run").isEqualTo("2026-11-08T03:00:00Z");
		assertThat(starts.get(0).body().path("committer")).isEqualTo(starts.get(0).body().path("author"));
		assertThat(starts.get(0).body().has("branch")).as("on an empty repository the default branch is made").isFalse();
		assertThat(this.github.seen).as("no forced move in the first way")
			.noneMatch(request -> request.method().equals("PATCH") || request.path().endsWith("/git/commits"));
		assertThat(intermediary.pulls.get(1).merged).isTrue();
		assertThat(intermediary.pulls).hasSize(1);
		assertThat(this.github.dispatches).hasSize(1);
		JsonNode inputs = this.github.dispatches.getFirst().path("inputs");
		assertThat(inputs.path("from_sha").asString()).as("the range starts at the platform commit").isEqualTo(start);
		assertThat(inputs.path("sha").asString()).isEqualTo(h1);
		assertThat(inputs.path("target_branch").asString()).isEqualTo(SpikeS6Command.handoverBranch("s7-one", 1));
		assertThat(this.github.reported).singleElement().satisfies(posted -> assertThat(posted.status()).isEqualTo(204));
		assertThat(issued()).hasSize(1);
		assertThat(this.github.grants.get(issued().getFirst().token()))
			.isEqualTo(new Grant(SpikeS6Stub.PLATFORM_INSTALLATION, Set.of(working.id, intermediary.id), COPY));
		assertThat(this.github.deletedLogs).as("the runner's run logs are deleted").hasSize(1);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWhenTheDatesAreNotKeptMakesTheCommitWithTheGitDatabaseEndpointsAndOneForcedMove() throws Exception {
		this.github.contentsHonourDates = false;

		int exit = run("dev,cli", partA("s7-git", false));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-git-intermediary");
		SpikeS6Stub.Repo working = this.github.repository("vibefix-dev/s7-git-working");
		String start = intermediary.branches.get("main").getFirst();
		assertThat(working.branches.get("main").getFirst()).as("one commit in both now").isEqualTo(start);
		assertThat(line(output, "one commit in both")).contains(" OK ", "the contents endpoint gave two commits",
				"GitHub changed the dates: the Intermediary's commit answered author.date 2026-11-09T03:00:", "asked 2026-11-08T03:00:00Z",
				"then the Git database endpoints made " + shortSha(start)
						+ " in vibefix-dev/s7-git-working (same tree, message, author, committer and dates, no parent, unsigned)",
				"moved its main to it by force", "equal to the Intermediary's: one commit, by the Git database endpoints")
			.doesNotContain("GitHub signed the commit");
		assertThat(this.github.seen.stream().filter(request -> request.method().equals("PATCH"))).as("the one forced move")
			.singleElement()
			.satisfies(request -> {
				assertThat(request.path()).isEqualTo("/repos/vibefix-dev/s7-git-working/git/refs/heads/main");
				assertThat(request.body().path("force").asBoolean()).isTrue();
				assertThat(request.body().path("sha").asString()).isEqualTo(start);
			});
		JsonNode created = this.github.seen.stream()
			.filter(request -> request.method().equals("POST") && request.path().equals("/repos/vibefix-dev/s7-git-working/git/commits"))
			.findFirst()
			.orElseThrow()
			.body();
		assertThat(created.path("parents")).as("no parent").isEmpty();
		assertThat(created.path("author").path("email").asString()).isEqualTo("vibefix@example.invalid");
		assertThat(line(output, "merge at the pinned sha")).contains(" OK ");
		assertThat(output.lines().filter(line -> line.contains(" FAIL "))).isEmpty();
		assertThat(intermediary.pulls.get(1).merged).isTrue();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWhenNeitherWayGivesOneCommitFailsWithBothShasAndWritesNothingMore() throws Exception {
		this.github.contentsHonourDates = false;
		this.github.gitDatabaseCommitsDiffer = true;

		int exit = run("dev,cli", partA("s7-none", false));

		String output = output();
		assertThat(exit).as(output).isOne();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-none-intermediary");
		SpikeS6Stub.Repo working = this.github.repository("vibefix-dev/s7-none-working");
		String first = intermediary.branches.get("main").getFirst();
		String now = working.branches.get("main").getFirst();
		assertThat(first).isNotEqualTo(now);
		assertThat(line(output, "one commit in both")).contains(" FAIL ", first, now,
				"neither way gave one commit (the second was tried unsigned), R87's fallback applies");
		for (String later : List.of("commit H1 on Working", "copy H1 to handover, pull request", "merge at the pinned sha")) {
			assertThat(line(output, later)).as(later).contains("SKIPPED");
		}
		assertThat(line(output, "Actions disabled on both")).contains(" OK ");
		assertThat(line(output, "run durations and billed minutes")).contains("SKIPPED", "no run completed");
		assertThat(this.github.dispatches).isEmpty();
		assertThat(output).contains("Spike S7 part a: at least one check FAILED");
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWhenGitHubChangesTheDatesTheSameWayInBothIsNotOneCommitByTheContentsEndpoint() throws Exception {
		// Two commits that agree by coincidence, with GitHub's own date and not the one asked: not a success.
		this.github.contentsHonourDates = false;
		this.github.contentsOwnDatesIdentical = true;

		int exit = run("dev,cli", partA("s7-same", false));

		String output = output();
		assertThat(exit).as(output).isOne();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-same-intermediary");
		String start = intermediary.branches.get("main").getFirst();
		assertThat(this.github.repository("vibefix-dev/s7-same-working").branches.get("main").getFirst()).isEqualTo(start);
		assertThat(line(output, "one commit in both")).contains(" FAIL ", "the heads are equal (" + start + ") but GitHub changed the dates",
				"answered author.date 2026-11-09T03:00:00Z and committer.date 2026-11-09T03:00:00Z", "asked 2026-11-08T03:00:00Z",
				"by coincidence", "the first way is not shown to work")
			.doesNotContain("one commit, by the contents endpoint");
		assertThat(line(output, "commit H1 on Working")).contains("SKIPPED");
		assertThat(this.github.seen).noneMatch(request -> request.method().equals("PATCH"));
		assertThat(this.github.dispatches).isEmpty();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWhenGitHubSignsTheCommitsNamesTheSignatureAndMakesTheCopyWithIt() throws Exception {
		this.github.contentsSignCommits = true;

		int exit = run("dev,cli", partA("s7-sig", false));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-sig-intermediary");
		String start = intermediary.branches.get("main").getFirst();
		assertThat(line(output, "platform commit on Intermediary")).contains(" OK ", "verification.verified=true reason=valid",
				"author.date 2026-11-08T03:00:00Z");
		String seven = line(output, "one commit in both");
		assertThat(seven).contains(" OK ", "GitHub signed the commit: verification.verified=true/true reason=valid/valid",
				"with the Intermediary's signature, the Intermediary's commit being signed",
				"equal to the Intermediary's: one commit, by the Git database endpoints").doesNotContain("GitHub changed the dates");
		assertThat(this.github.repository("vibefix-dev/s7-sig-working").branches.get("main").getFirst()).isEqualTo(start);
		JsonNode created = this.github.seen.stream()
			.filter(request -> request.method().equals("POST") && request.path().equals("/repos/vibefix-dev/s7-sig-working/git/commits"))
			.findFirst()
			.orElseThrow()
			.body();
		assertThat(created.path("signature").asString()).startsWith("stub-signature-");
		assertThat(output + errors()).as("neither the signature nor its payload is printed").doesNotContain("stub-signature-",
				"payload of ");
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWhenTheSignedCopyStillDiffersSaysWhichOfTheTwoItTried() throws Exception {
		this.github.contentsSignCommits = true;
		this.github.gitDatabaseCommitsDiffer = true;

		int exit = run("dev,cli", partA("s7-sigdiff", false));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "one commit in both")).contains(" FAIL ", "GitHub signed the commit",
				"neither way gave one commit (the second was tried with the Intermediary's signature, the Intermediary's commit being"
						+ " signed), R87's fallback applies");
		assertThat(this.github.dispatches).isEmpty();
	}

	@Test
	void partAWhenTheFirstHandoversPullRequestIsRefusedFailsWithGitHubsMessage() throws Exception {
		this.github.pullsHaveNoHistory = true;

		int exit = run("dev,cli", partA("s7-nohist", false));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "one commit in both")).contains(" OK ");
		assertThat(line(output, "copy H1 to handover, pull request")).contains(" FAIL ", "HTTP 422", "token issued to run",
				"pull request refused: Validation Failed [The " + SpikeS6Command.handoverBranch("s7-nohist", 1)
						+ " branch has no history in common with main]");
		assertThat(line(output, "merge at the pinned sha")).contains("SKIPPED");
		assertThat(this.github.repository("vibefix-dev/s7-nohist-intermediary").pulls).isEmpty();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWithAPrefixInUseIsRefusedBeforeAnythingIsWritten() throws Exception {
		assertThat(run("dev,cli", partA("s7-twice", false))).as(output() + errors()).isZero();
		int before = this.github.seen.size();
		int dispatches = this.github.dispatches.size();
		this.out.reset();
		this.err.reset();

		int exit = run("dev,cli", partA("s7-twice", false));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: vibefix-dev/s7-twice-intermediary exists: the prefix s7-twice is in use");
		assertThat(this.github.seen.subList(before, this.github.seen.size())).as("nothing is written")
			.noneMatch(request -> request.method().equals("PUT") || request.method().equals("PATCH")
					|| (request.method().equals("POST") && request.path().endsWith("/repos")));
		assertThat(this.github.dispatches).hasSize(dispatches);
		assertThat(output()).doesNotContain("[ 1]", "Spike S7 part a: every check");
	}

	@Test
	void partAWithOnlyTheWorkingRepositoryOfThePrefixInUseIsRefusedToo() throws Exception {
		this.github.addEmptyRepository("vibefix-dev/s7-half-working");

		int exit = run("dev,cli", partA("s7-half", false));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: vibefix-dev/s7-half-working exists: the prefix s7-half is in use");
		assertThat(this.github.repository("vibefix-dev/s7-half-intermediary")).as("nothing is created").isNull();
		assertThat(this.github.seen).noneMatch(request -> request.method().equals("PUT") || request.method().equals("PATCH")
				|| (request.method().equals("POST") && request.path().endsWith("/repos")));
	}

	@Test
	void aRefusalDoesNotHideATokenGitHubDidNotRevoke() throws Exception {
		assertThat(run("dev,cli", partA("s7-hide", false))).as(output() + errors()).isZero();
		this.github.shareHistory("vibefix-dev/s7-hide-intermediary", "main", SpikeS6Stub.SOURCE, "related");
		this.github.revocationStatus = 500;
		this.out.reset();
		this.err.reset();

		int exit = run("dev,cli", partB("s7-hide"));

		assertThat(exit).as("the refusal alone is 2; a token left alive makes it 1").isOne();
		assertThat(errors()).contains("Refused: " + SpikeS6Stub.SOURCE + " already holds the Intermediary's head",
				"Spike S7: ", "token(s) were not revoked", "Spike S7: token not revoked: HTTP 500");
	}

	@Test
	void partAWithTheFallbackHandsOverIntoAnEmptyRepositoryMakesMainTheDefaultBranchAndMergesASecondHandover() throws Exception {
		int exit = run("dev,cli", partA("s7-fb", true));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-fb-intermediary");
		SpikeS6Stub.Repo working = this.github.repository("vibefix-dev/s7-fb-working");
		List<String> team = working.branches.get("main");
		String customersCode = team.get(0);
		String h1 = team.get(1);
		String h2 = team.get(2);
		String first = SpikeS6Command.handoverBranch("s7-fb", 1);
		String second = SpikeS6Command.handoverBranch("s7-fb", 2);
		assertThat(output.lines().filter(line -> line.contains(" FAIL "))).isEmpty();
		for (String skipped : List.of("platform commit on Intermediary", "platform commit on Working", "one commit in both")) {
			assertThat(line(output, skipped)).as(skipped).contains("SKIPPED", "--fallback: both repositories stay empty");
		}
		assertThat(line(output, "first commits on Working")).contains(" OK ", "B=" + shortSha(customersCode) + " (the Customer's code, the root commit",
				"cannot be copied", "H1=" + shortSha(h1) + " on vibefix-dev/s7-fb-working/main, parent " + shortSha(customersCode));
		assertThat(line(output, "copy H1, no pull request")).contains(" OK ", "token issued to run", "read back vibefix-dev/s7-fb-intermediary "
				+ first + "=" + shortSha(h1), "default branch of vibefix-dev/s7-fb-intermediary read back after the first push: " + first
				+ " (the branch pushed: the first branch pushed to an empty repository is its default)",
				"no pull request can open, GitHub answers: Validation Failed [No commits between " + first + " and " + first + "]");
		assertThat(line(output, "main is the default branch")).contains(" OK ", "default branch was " + first + "; main created at "
				+ shortSha(h1) + " (HTTP 201); default_branch set to main (HTTP 200); read back: default_branch=main, main=" + shortSha(h1));
		assertThat(line(output, "commit H2, a child of H1")).contains(" OK ", "H2=" + shortSha(h2), "parent " + shortSha(h1) + " (H1)");
		assertThat(line(output, "copy H2 to handover, pull request")).contains(" OK ", "read back vibefix-dev/s7-fb-intermediary " + second
				+ "=" + shortSha(h2), "pull request #1");
		assertThat(line(output, "merge at the pinned sha")).contains(" OK ", "#1 merge_method=merge sha=" + shortSha(h2),
				"merged=true", "read back merged=true");
		assertThat(line(output, "Actions disabled on both")).contains(" OK ");
		assertTheTotalsAddUp(line(output, "run durations and billed minutes"), 2);
		assertThat(output).contains("Spike S7 part a: every check passed or was skipped");

		assertThat(intermediary.defaultBranch).isEqualTo("main");
		assertThat(intermediary.branches).containsOnlyKeys(first, "main", second);
		assertThat(intermediary.branches.get(first)).as("the first handover is the Intermediary's first content")
			.containsExactly(customersCode, h1);
		assertThat(intermediary.branches.get("main")).contains(h1, h2);
		assertThat(intermediary.pulls).as("no pull request for the first handover").hasSize(1);
		assertThat(intermediary.pulls.get(1).head).isEqualTo(second);
		assertThat(intermediary.pulls.get(1).merged).isTrue();
		assertThat(this.github.seen).as("no platform commit and no Git database endpoint")
			.noneMatch(request -> request.path().endsWith("/git/commits") || request.method().equals("PUT")
					&& request.path().endsWith("/contents/README.md") && request.path().contains("-intermediary"));
		assertThat(this.github.dispatches).hasSize(2);
		assertThat(this.github.dispatches.getFirst().path("inputs").path("from_sha").asString()).isEqualTo(customersCode);
		assertThat(this.github.dispatches.getLast().path("inputs").path("from_sha").asString()).isEqualTo(h1);
		assertThat(this.github.dispatches.getFirst().path("inputs").path("target_branch").asString()).isEqualTo(first);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWithTheFallbackFailsACopyThatCannotPushIntoTheEmptyRepository() throws Exception {
		this.github.failAtStep = "push";

		int exit = run("dev,cli", partA("s7-fbpush", true));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "first commits on Working")).contains(" OK ");
		assertThat(line(output, "copy H1, no pull request")).contains(" FAIL ", " failure,", "token issued to run");
		assertThat(errors()).contains("Spike S7: run ", "did not succeed; failed step 6 (Push the commit)");
		for (String later : List.of("main is the default branch", "commit H2, a child of H1", "copy H2 to handover, pull request",
				"merge at the pinned sha")) {
			assertThat(line(output, later)).as(later).contains("SKIPPED");
		}
		assertThat(this.github.repository("vibefix-dev/s7-fbpush-intermediary").branches).isEmpty();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWithTheFallbackFailsWhenTheFirstPushDoesNotMakeItsBranchTheDefault() throws Exception {
		// The asserted datum of check 9 is the default branch read back, so it can fail on real GitHub too.
		this.github.firstPushKeepsDefault = true;

		int exit = run("dev,cli", partA("s7-fbkeep", true));

		String output = output();
		assertThat(exit).as(output).isOne();
		String first = SpikeS6Command.handoverBranch("s7-fbkeep", 1);
		assertThat(line(output, "copy H1, no pull request")).contains(" FAIL ", "read back after the first push: main (NOT the branch"
				+ " pushed, " + first + ": the fallback's premise does not hold)", "no pull request can open, GitHub answers:");
		assertThat(line(output, "main is the default branch")).contains("SKIPPED");
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWithTheFallbackFailsADefaultBranchThatReadsBackOtherThanMainAfterA200() throws Exception {
		this.github.defaultBranchPatchIgnored = true;

		int exit = run("dev,cli", partA("s7-fbread", true));

		String output = output();
		assertThat(exit).as(output).isOne();
		String first = SpikeS6Command.handoverBranch("s7-fbread", 1);
		assertThat(line(output, "main is the default branch")).contains(" FAIL ", "default_branch set to main (HTTP 200)",
				"read back: default_branch=" + first, "(it must be main at ");
		assertThat(line(output, "commit H2, a child of H1")).contains("SKIPPED");
		assertThat(this.github.repository("vibefix-dev/s7-fbread-intermediary").defaultBranch).isEqualTo(first);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partAWithTheFallbackFailsADefaultBranchThatIsNotMain() throws Exception {
		this.github.defaultBranchRefused = true;

		int exit = run("dev,cli", partA("s7-fbmain", true));

		String output = output();
		assertThat(exit).as(output).isOne();
		String first = SpikeS6Command.handoverBranch("s7-fbmain", 1);
		assertThat(line(output, "main is the default branch")).contains(" FAIL ", "HTTP 422", "default branch was " + first,
				"main created at", "making it the default branch was refused: Validation Failed");
		assertThat(line(output, "commit H2, a child of H1")).contains("SKIPPED");
		assertThat(this.github.repository("vibefix-dev/s7-fbmain-intermediary").defaultBranch).isEqualTo(first);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	// Part b: the Final Merge into a repository with a history of its own.

	@Test
	void partBBringsTheFinalMergeIntoARepositoryWithAHistoryOfItsOwnAndPrintsGitHubsCompareAnswer() throws Exception {
		assertThat(run("dev,cli", partA("s7-fm", false))).as(output() + errors()).isZero();
		this.out.reset();
		long grantsBefore = this.github.grants.size();

		int exit = run("dev,cli", partB("s7-fm"));

		assertFinalMerge(exit, "s7-fm", grantsBefore);
	}

	@Test
	void partBBringsTheFinalMergeIntoANewRepositoryThatHoldsOnlyTheWorkflowFile() throws Exception {
		this.github.onlyTheWorkflow();
		assertThat(run("dev,cli", partA("s7-wf", false))).as(output() + errors()).isZero();
		this.out.reset();
		long grantsBefore = this.github.grants.size();

		int exit = run("dev,cli", partB("s7-wf"));

		assertFinalMerge(exit, "s7-wf", grantsBefore);
		assertThat(this.github.repository(SpikeS6Stub.SOURCE).branches.get("main")).as("one commit, the workflow file alone")
			.hasSize(1);
	}

	private void assertFinalMerge(int exit, String prefix, long grantsBefore) throws IOException {
		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/" + prefix + "-intermediary");
		String merge = intermediary.branches.get("main").getLast();
		long run = onlyRun(SpikeS6Stub.SOURCE);
		String branch = "vibefix/final-" + prefix;
		assertThat(output.lines().filter(line -> line.contains(" FAIL "))).isEmpty();
		assertThat(line(output, "Source App and customer file")).contains(" OK ", "slug=vibefix-dev-source",
				".github/workflows/vibefix.yml on main blob=" + shortSha(publishedBlob()) + ", the published file's");
		assertThat(line(output, "histories have nothing in common")).contains(" OK ", "HTTP 404",
				"the Intermediary's head " + shortSha(merge) + " is not in " + SpikeS6Stub.SOURCE);
		assertThat(line(output, "Final Merge on Customer's Actions")).contains(" OK ", "token issued to run " + run + ", revoked HTTP 204",
				"logs kept (a Customer's run), read back with the Source App " + SpikeS6Stub.SOURCE + " " + branch + "=" + shortSha(merge)
						+ ", the Intermediary's head, with 2 parent(s) (a merge has two)");
		assertThat(line(output, "GitHub's compare answer")).contains(" OK ", "HTTP 404",
				"GitHub answers for main..." + branch + ": No common ancestor between main and " + branch + ".");
		assertTheTotalsAddUp(line(output, "run durations and billed minutes"), 1);
		assertThat(output).contains("Spike S7 part b: every check passed or was skipped");
		assertThat(this.github.head(SpikeS6Stub.SOURCE, branch)).isEqualTo(merge);
		JsonNode dispatch = this.github.dispatches.getLast();
		assertThat(dispatch.path("inputs").path("operation").asString()).isEqualTo("final-merge");
		assertThat(dispatch.path("inputs").path("sha").asString()).isEqualTo(merge);
		assertThat(dispatch.path("inputs").path("branch").asString()).isEqualTo(branch);
		assertThat(dispatch.path("inputs").path("intermediary").asString()).isEqualTo("vibefix-dev/" + prefix + "-intermediary");
		assertThat(this.github.exchanged.getLast().status()).isEqualTo(200);
		assertThat(this.github.grants.get(this.github.exchanged.getLast().token()))
			.isEqualTo(new Grant(SpikeS6Stub.PLATFORM_INSTALLATION, Set.of(intermediary.id), Map.of("contents", "read")));
		assertThat(this.github.deletedLogs).as("a Customer's run logs stay").hasSize(1);
		long source = this.github.repository(SpikeS6Stub.SOURCE).id;
		assertThat(grantsOf(SpikeS6Stub.SOURCE_INSTALLATION)).allSatisfy(
				grant -> assertThat(grant.repositoryIds().equals(Set.of(source)) || grant.permissions().equals(Map.of("metadata", "read")))
					.as(grant.toString())
					.isTrue());
		assertThat(this.github.grants).hasSizeGreaterThan((int) grantsBefore);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partBRefusesASourceWhoseHistoryHoldsTheIntermediarysHead() throws Exception {
		assertThat(run("dev,cli", partA("s7-rel", false))).as(output() + errors()).isZero();
		this.github.shareHistory("vibefix-dev/s7-rel-intermediary", "main", SpikeS6Stub.SOURCE, "related");
		this.out.reset();
		this.err.reset();
		int dispatches = this.github.dispatches.size();

		int exit = run("dev,cli", partB("s7-rel"));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: " + SpikeS6Stub.SOURCE + " already holds the Intermediary's head",
				"its history is related to the Intermediary's, which is not the case S7 asks about");
		assertThat(line(output(), "Source App and customer file")).contains(" OK ");
		assertThat(output()).doesNotContain("Final Merge on Customer's Actions", "Spike S7 part b:");
		assertThat(this.github.dispatches).as("nothing is dispatched").hasSize(dispatches);
		assertThat(this.github.head(SpikeS6Stub.SOURCE, "vibefix/final-s7-rel")).isNull();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partBRefusesABranchThatExistsOnTheSource() throws Exception {
		assertThat(run("dev,cli", partA("s7-there", false))).as(output() + errors()).isZero();
		this.github.commitFile(SpikeS6Stub.SOURCE, "vibefix/final-s7-there", "other.txt", "someone's work\n");
		this.out.reset();
		this.err.reset();
		int dispatches = this.github.dispatches.size();

		int exit = run("dev,cli", partB("s7-there"));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: vibefix/final-s7-there exists on " + SpikeS6Stub.SOURCE);
		assertThat(output()).doesNotContain("Spike S7 part b:");
		assertThat(this.github.dispatches).as("nothing is dispatched").hasSize(dispatches);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partBPrintsTheFailedStepOfAFinalMergeRunThatFailed() throws Exception {
		assertThat(run("dev,cli", partA("s7-fail", false))).as(output() + errors()).isZero();
		this.github.failAtStep = "push";
		this.out.reset();

		int exit = run("dev,cli", partB("s7-fail"));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "Final Merge on Customer's Actions")).contains(" FAIL ", " failure,", "token issued to run");
		assertThat(line(output, "GitHub's compare answer")).contains("SKIPPED");
		assertThat(errors()).contains("did not succeed; failed step 4 (Bring the Final Merge back)");
		assertThat(this.github.head(SpikeS6Stub.SOURCE, "vibefix/final-s7-fail")).isNull();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partBWithACustomerFileThatIsNotThePublishedOneDispatchesNothing() throws Exception {
		assertThat(run("dev,cli", partA("s7-file", false))).as(output() + errors()).isZero();
		this.github.commitFile(SpikeS6Stub.SOURCE, "main", SpikeS6Stub.CUSTOMER_PATH, "name: vibefix\non: push\n");
		this.out.reset();
		int dispatches = this.github.dispatches.size();

		int exit = run("dev,cli", partB("s7-file"));

		String output = output();
		assertThat(exit).isOne();
		assertThat(line(output, "Source App and customer file")).contains(" FAIL ", "while the published file's is " + shortSha(publishedBlob()));
		for (String later : List.of("histories have nothing in common", "Final Merge on Customer's Actions", "GitHub's compare answer")) {
			assertThat(line(output, later)).as(later).contains("SKIPPED");
		}
		assertThat(this.github.dispatches).hasSize(dispatches);
	}

	/** Since Stories 24.5a and 24.6 the stack's Source App subscribes to AD-10's events; the Final Merge runs all the same. */
	@Test
	void partBTakesASourceAppSubscribedToTheEventsAD10Names() throws Exception {
		this.github.sourceAppEvents = List.of("workflow_run", "push", "repository");
		assertThat(run("dev,cli", partA("s7-events", false))).as(output() + errors()).isZero();
		this.out.reset();
		long grantsBefore = this.github.grants.size();

		int exit = run("dev,cli", partB("s7-events"));

		assertFinalMerge(exit, "s7-events", grantsBefore);
		assertThat(line(output(), "Source App and customer file")).contains(" OK ", "events=[workflow_run, push, repository];");
	}

	@Test
	void partBFailsASourceAppSubscribedToAnEventAD10DoesNotName() throws Exception {
		assertThat(run("dev,cli", partA("s7-event", false))).as(output() + errors()).isZero();
		this.github.sourceAppEvents = List.of("workflow_run", "issues");
		this.out.reset();
		int dispatches = this.github.dispatches.size();

		int exit = run("dev,cli", partB("s7-event"));

		String output = output();
		assertThat(exit).isOne();
		assertThat(line(output, "Source App and customer file")).contains(" FAIL ", "events=[workflow_run, issues]",
				"and no event outside [installation, installation_repositories, installation_target, meta, push, repository,"
						+ " security_advisory, workflow_run]");
		for (String later : List.of("histories have nothing in common", "Final Merge on Customer's Actions", "GitHub's compare answer")) {
			assertThat(line(output, later)).as(later).contains("SKIPPED");
		}
		assertThat(this.github.dispatches).hasSize(dispatches);
	}

	@Test
	void partBAndCRefuseAPrefixWhosePartAHasNotRun() throws Exception {
		assertThat(run("dev,cli", partB("s7-ghost"))).isEqualTo(2);
		assertThat(run("dev,cli", partC("s7-ghost"))).isEqualTo(2);
		this.github.addEmptyRepository("vibefix-dev/s7-bare-intermediary");
		assertThat(run("dev,cli", partB("s7-bare"))).isEqualTo(2);

		assertThat(errors()).contains("Refused: no vibefix-dev/s7-ghost-intermediary: run part a with --prefix=s7-ghost first",
				"Refused: vibefix-dev/s7-bare-intermediary holds no commit on main: part a did not run for s7-bare");
		assertThat(this.github.dispatches).isEmpty();
	}

	@Test
	void partBAndCTellAFailedReadOfTheIntermediarysHeadFromAPartAThatDidNotRun() throws Exception {
		assertThat(run("dev,cli", partA("s7-5xx", false))).as(output() + errors()).isZero();
		this.github.refReadsFail = "vibefix-dev/s7-5xx-intermediary";
		this.out.reset();
		this.err.reset();
		int dispatches = this.github.dispatches.size();

		assertThat(run("dev,cli", partB("s7-5xx"))).as("a failed read is no refusal").isOne();
		assertThat(line(output(), "Intermediary's head")).contains(" FAIL ", "HTTP 502", "GitHub answered HTTP 502 to the read of vibefix-dev/s7-5xx-intermediary main");
		this.out.reset();
		assertThat(run("dev,cli", partC("s7-5xx"))).isOne();
		assertThat(line(output(), "Intermediary's head")).contains(" FAIL ", "HTTP 502");
		assertThat(output()).contains("Spike S7 part c: at least one check FAILED");

		assertThat(errors()).doesNotContain("Refused", "part a did not run");
		assertThat(this.github.dispatches).hasSize(dispatches);
		assertThat(this.github.seen).noneMatch(request -> request.path().contains("/zipball/"));
	}

	@Test
	void partBRunAgainOnTheSamePrefixIsRefusedForItsOwnBranchAndNotForARelatedHistory() throws Exception {
		assertThat(run("dev,cli", partA("s7-again", false))).as(output() + errors()).isZero();
		assertThat(run("dev,cli", partB("s7-again"))).as(output() + errors()).isZero();
		this.out.reset();
		this.err.reset();
		int dispatches = this.github.dispatches.size();

		int exit = run("dev,cli", partB("s7-again"));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: vibefix/final-s7-again exists on " + SpikeS6Stub.SOURCE,
				"delete it, or run part b with another --prefix").doesNotContain("related");
		assertThat(output()).contains("Source App and customer file").doesNotContain("histories have nothing in common");
		assertThat(this.github.dispatches).as("nothing is dispatched").hasSize(dispatches);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	// Part c: the archive address, with no credential.

	@Test
	void partCFetchesTheArchiveAddressWithNoCredentialWhileItsTokenIsAliveAndAfterTheRevocation() throws Exception {
		assertThat(run("dev,cli", partA("s7-zip", false))).as(output() + errors()).isZero();
		this.out.reset();
		SpikeS6Stub.Repo intermediary = this.github.repository("vibefix-dev/s7-zip-intermediary");
		String merge = intermediary.branches.get("main").getLast();

		int exit = run("dev,cli", partC("s7-zip"));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		String file = "file name vibefix-dev-s7-zip-intermediary-" + merge.substring(0, 7) + ".zip";
		assertThat(line(output, "archive address")).contains(" OK ", "HTTP 302", "a Location on host 127.0.0.1 for vibefix-dev/s7-zip-intermediary at "
				+ shortSha(merge) + " (token narrowed to it, contents read, still alive); the address is not printed here");
		assertThat(line(output, "fetch, token alive")).contains(" OK ", "HTTP 200", "no Authorization header and no cookie, the token that"
				+ " asked for the address still alive: HTTP 200, content type application/zip, " + file, " bytes, the bytes begin as a zip file");
		assertThat(line(output, "token revoked")).contains(" OK ", "HTTP 204", "the token that asked for the address is revoked");
		assertThat(line(output, "fetch, token revoked")).contains(" OK ", "HTTP 200", "no Authorization header and no cookie, after the token"
				+ " was revoked: HTTP 200, content type application/zip, " + file, " bytes, the bytes begin as a zip file");
		assertThat(line(output, "fetch after the wait")).contains("SKIPPED", "no --wait-expiry");
		assertThat(output).contains("Spike S7 part c: every check passed or was skipped");
		assertThat(output + errors()).as("the address carries a credential of GitHub's own: never printed without the flag")
			.doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL, "/blob-zip/", "sig=");
		assertThat(this.github.archiveAuthorizations).as("no Authorization header, either time").containsExactly("none", "none");
		assertThat(this.github.archiveCookies).as("no cookie, either time").containsExactly("none", "none");
		for (String fetched : output.lines().filter(line -> line.contains("] fetch, token")).toList()) {
			Matcher size = Pattern.compile("file name \\S+, (\\d+) bytes").matcher(fetched);
			assertThat(size.find()).as(fetched).isTrue();
			assertThat(Long.parseLong(size.group(1))).isPositive();
		}
		// The one token: narrowed to the Intermediary, contents read, alive for the first fetch, revoked before the second.
		List<SpikeS6Stub.Seen> requests = this.github.seen;
		int zipball = indexOf(requests, request -> request.path().endsWith("/zipball/" + merge));
		assertThat(zipball).isNotNegative();
		String authorization = requests.get(zipball).authorization();
		assertThat(authorization).isNotNull();
		assertThat(this.github.grants.get(authorization.substring("Bearer ".length())))
			.isEqualTo(new Grant(SpikeS6Stub.PLATFORM_INSTALLATION, Set.of(intermediary.id), Map.of("contents", "read")));
		List<Integer> storage = indexesOf(requests, request -> request.path().startsWith("/blob-zip/"));
		List<Integer> revocation = indexesOf(requests,
				request -> request.path().equals("/installation/token") && authorization.equals(request.authorization()));
		assertThat(storage).as("both fetches").hasSize(2);
		assertThat(revocation).as("the token's revocation").hasSize(1);
		assertThat(storage.get(0)).as("fetched while the token is alive").isGreaterThan(zipball).isLessThan(revocation.getFirst());
		assertThat(storage.get(1)).as("fetched again after the revocation").isGreaterThan(revocation.getFirst());
		assertThat(this.github.dispatches).hasSize(1);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCPrintsTheAddressOnlyWithPrintAddress() throws Exception {
		assertThat(run("dev,cli", partA("s7-print", false))).as(output() + errors()).isZero();
		this.out.reset();
		String merge = this.github.repository("vibefix-dev/s7-print-intermediary").branches.get("main").getLast();

		int exit = run("dev,cli", partC("s7-print", "--print-address"));

		String output = output();
		assertThat(exit).as(output + errors()).isZero();
		String address = this.github.apiUrl() + "/blob-zip/vibefix-dev/s7-print-intermediary/" + merge + "?sig=" + SpikeS6Stub.ZIP_CREDENTIAL;
		assertThat(output).contains("the address, issued 2026-11-09T03:00:00Z, good for about five minutes",
				"the token that asked for it is already revoked", "your own private browser window", "     " + address);
		assertThat(output.indexOf(address)).as("printed after check 4").isGreaterThan(output.indexOf("] fetch, token revoked"));
		assertThat(output.split(Pattern.quote(SpikeS6Stub.ZIP_CREDENTIAL), -1)).as("printed once").hasSize(2);
		assertThat(errors()).doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCFailsAnAddressThatAnotherStatusAnswers() throws Exception {
		assertThat(run("dev,cli", partA("s7-404", false))).as(output() + errors()).isZero();
		this.github.zipAnswer = SpikeS6Stub.ZipAnswer.NOT_FOUND;
		this.out.reset();

		int exit = run("dev,cli", partC("s7-404"));

		assertThat(exit).as(output()).isOne();
		assertThat(line(output(), "fetch, token alive")).contains(" FAIL ", "HTTP 404", "content type text/html", "the bytes do not begin as a zip file",
				"GitHub does not serve the zip file to a browser with no session");
		assertThat(line(output(), "token revoked")).as("the token is revoked on a failed fetch too").contains(" OK ", "HTTP 204");
		assertThat(line(output(), "fetch, token revoked")).contains(" FAIL ", "not served before the revocation either", "HTTP 404")
			.doesNotContain("stopped working");
		assertThat(output() + errors()).doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL, "/blob-zip/");
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCTellsAnAddressThatDiedWithItsTokenFromOneThatGitHubDoesNotServeToABrowser() throws Exception {
		assertThat(run("dev,cli", partA("s7-dies", false))).as(output() + errors()).isZero();
		this.github.zipDiesOnRevoke = true;
		this.out.reset();

		int exit = run("dev,cli", partC("s7-dies", "--wait-expiry"));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "fetch, token alive")).contains(" OK ", "HTTP 200", "the bytes begin as a zip file")
			.doesNotContain("no session");
		assertThat(line(output, "token revoked")).contains(" OK ", "HTTP 204");
		assertThat(line(output, "fetch, token revoked")).contains(" FAIL ", "HTTP 404", "the address stopped working when its token was"
				+ " revoked: the platform must keep that token until the download ends").doesNotContain("no session");
		assertThat(line(output, "fetch after the wait")).as("no wait for an address that is dead").contains("SKIPPED");
		assertThat(this.github.archiveFetches.get()).isEqualTo(2);
		assertThat(output + errors()).doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCFailsACheckThatCannotFollowTheRedirectAndStillRevokesItsToken() throws Exception {
		assertThat(run("dev,cli", partA("s7-nored", false))).as(output() + errors()).isZero();
		this.github.zipballStatus = 500;
		this.out.reset();

		int exit = run("dev,cli", partC("s7-nored"));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "archive address")).contains(" FAIL ", "HTTP 500", "GitHub did not answer a redirect with a Location: Server Error");
		assertThat(line(output, "fetch, token alive")).contains("SKIPPED");
		assertThat(line(output, "token revoked")).as("revoked though no address was got").contains(" OK ", "HTTP 204");
		assertThat(line(output, "fetch, token revoked")).contains("SKIPPED");
		assertThat(this.github.archiveFetches.get()).isZero();
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCFailsAnAddressThatIsNeitherHttpsNorTheApisSchemeWithoutPrintingIt() throws Exception {
		assertThat(run("dev,cli", partA("s7-ftp", false))).as(output() + errors()).isZero();
		this.github.zipAddressOverride = "ftp://archive.example.invalid/zip";
		this.out.reset();

		int exit = run("dev,cli", partC("s7-ftp", "--print-address"));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "archive address")).contains(" FAIL ", "the redirect's Location is not https");
		assertThat(line(output, "token revoked")).contains(" OK ", "HTTP 204");
		assertThat(output + errors()).as("an address that was not accepted is never printed, flag or no flag")
			.doesNotContain("ftp://", "archive.example.invalid", SpikeS6Stub.ZIP_CREDENTIAL);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCNeverPrintsTheAddressOfAFetchThatFailedToConnect() throws Exception {
		assertThat(run("dev,cli", partA("s7-conn", false))).as(output() + errors()).isZero();
		// Nothing listens on port 1 of loopback: the fetch throws, and its message must not carry the address.
		this.github.zipAddressOverride = "http://127.0.0.1:1/zip";
		this.out.reset();

		int exit = run("dev,cli", partC("s7-conn"));

		String output = output();
		assertThat(exit).as(output).isOne();
		assertThat(line(output, "archive address")).contains(" OK ", "a Location on host 127.0.0.1");
		assertThat(line(output, "fetch, token alive")).contains(" FAIL ").doesNotContain("127.0.0.1:1", "http://");
		assertThat(line(output, "token revoked")).contains(" OK ", "HTTP 204");
		assertThat(output + errors()).doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL, "127.0.0.1:1/zip");
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void partCFailsASignInPageServedInPlaceOfTheZipFile() throws Exception {
		assertThat(run("dev,cli", partA("s7-page", false))).as(output() + errors()).isZero();
		this.github.zipAnswer = SpikeS6Stub.ZipAnswer.SIGN_IN_PAGE;
		this.out.reset();

		int exit = run("dev,cli", partC("s7-page", "--wait-expiry"));

		assertThat(exit).as(output()).isOne();
		assertThat(line(output(), "fetch, token alive")).contains(" FAIL ", "HTTP 200, content type text/html; charset=utf-8",
				"the bytes do not begin as a zip file", "GitHub does not serve the zip file to a browser with no session");
		assertThat(line(output(), "fetch, token revoked")).contains(" FAIL ", "not served before the revocation either");
		assertThat(line(output(), "fetch after the wait")).as("no third fetch of an address that was not served").contains("SKIPPED");
		assertThat(this.github.archiveFetches.get()).isEqualTo(2);
	}

	@Test
	void partCRefusesAnEmptyIntermediary() throws Exception {
		this.github.addEmptyRepository("vibefix-dev/s7-empty-intermediary");

		int exit = run("dev,cli", partC("s7-empty"));

		assertThat(exit).isEqualTo(2);
		assertThat(errors()).contains("Refused: nothing to download: vibefix-dev/s7-empty-intermediary holds no commit on main"
				+ " (part a did not run for s7-empty)");
		assertThat(output()).doesNotContain("[ 1]", "Spike S7 part c:");
		assertThat(this.github.seen).noneMatch(request -> request.path().contains("/zipball/"));
		assertThat(this.github.tokens).as("no token for a refused run, but the lookups' own").allSatisfy(
				token -> assertThat(this.github.grants.get(token).permissions()).isNotEqualTo(Map.of("contents", "write")));
	}

	@ParameterizedTest(name = "an address served {0} time(s) before it expires")
	@ValueSource(ints = { 2, 3 })
	void partCFetchesTheAddressAgainAfterTheWaitAndRecordsEitherAnswer(int served) throws Exception {
		assertThat(run("dev,cli", partA("s7-wait" + served, false))).as(output() + errors()).isZero();
		this.github.zipServedBeforeExpiry = served;
		this.out.reset();

		int exit = run("dev,cli", partC("s7-wait" + served, "--wait-expiry"));

		String output = output();
		assertThat(exit).as("either answer is recorded, neither is a failure: " + output + errors()).isZero();
		assertThat(output).contains("     waiting 5 ms before the address is fetched again");
		assertThat(line(output, "fetch after the wait")).contains(" OK ", "after 5 ms GitHub " + (served == 2
				? "no longer serves the address: HTTP 404, content type text/html"
				: "still serves the address: HTTP 200, content type application/zip"));
		assertThat(this.github.archiveFetches.get()).as("while alive, after the revocation, after the wait").isEqualTo(3);
		assertThat(this.github.archiveAuthorizations).containsExactly("none", "none", "none");
		assertThat(this.github.archiveCookies).containsExactly("none", "none", "none");
		assertThat(output + errors()).doesNotContain(SpikeS6Stub.ZIP_CREDENTIAL);
		assertEveryTokenRevokedAndNeverPrinted();
	}

	@Test
	void aTokenGitHubDoesNotRevokeFailsPartC() throws Exception {
		assertThat(run("dev,cli", partA("s7-keep", false))).as(output() + errors()).isZero();
		this.github.revocationStatus = 500;
		this.out.reset();
		this.err.reset();

		int exit = run("dev,cli", partC("s7-keep"));

		assertThat(exit).isOne();
		assertThat(line(output(), "token revoked")).contains(" FAIL ", "HTTP 500", "it is still alive: the fetch after the revocation is skipped");
		assertThat(line(output(), "fetch, token revoked")).contains("SKIPPED");
		assertThat(output()).contains("token(s) were not revoked");
		assertThat(errors()).contains("Spike S7: token not revoked: HTTP 500");
		for (String token : this.github.tokens) {
			assertThat(output() + errors()).doesNotContain(token);
		}
	}

	// Helpers.

	private record GitHubJson(String path, JsonNode body) {
	}

	/** The contents PUTs of one file, in the order they were made. */
	private List<GitHubJson> contentsPuts(String file) {
		return this.github.seen.stream()
			.filter(request -> request.method().equals("PUT") && request.path().endsWith("/contents/" + file))
			.map(request -> new GitHubJson(request.path(), request.body()))
			.toList();
	}

	private static int indexOf(List<SpikeS6Stub.Seen> requests, java.util.function.Predicate<SpikeS6Stub.Seen> match) {
		for (int i = 0; i < requests.size(); i++) {
			if (match.test(requests.get(i))) {
				return i;
			}
		}
		return -1;
	}

	private static List<Integer> indexesOf(List<SpikeS6Stub.Seen> requests, java.util.function.Predicate<SpikeS6Stub.Seen> match) {
		List<Integer> found = new ArrayList<>();
		for (int i = 0; i < requests.size(); i++) {
			if (match.test(requests.get(i))) {
				found.add(i);
			}
		}
		return found;
	}

	private static String[] with(String[] args, String... more) {
		List<String> all = new ArrayList<>(List.of(args));
		all.addAll(List.of(more));
		return all.toArray(String[]::new);
	}

	private List<SpikeS6Stub.Exchanged> issued() {
		return this.github.exchanged.stream().filter(answer -> answer.status() == 200).toList();
	}

	/** The durations line: each run's milliseconds and minutes add up to its totals. */
	private static void assertTheTotalsAddUp(String line, int runs) {
		Matcher each = Pattern.compile("([a-z0-9-]+)=(\\d+) ms billed=(\\d+) min \\(([a-z.]+)\\)").matcher(line);
		long durations = 0;
		long minutes = 0;
		int counted = 0;
		while (each.find()) {
			durations += Long.parseLong(each.group(2));
			minutes += Long.parseLong(each.group(3));
			counted++;
		}
		Matcher total = Pattern.compile("total=(\\d+) ms billed=(\\d+) min").matcher(line);
		assertThat(total.find()).as(line).isTrue();
		assertThat(counted).as(line).isEqualTo(runs);
		assertThat(Long.parseLong(total.group(1))).as(line).isEqualTo(durations);
		assertThat(Long.parseLong(total.group(2))).as(line).isEqualTo(minutes);
	}

	private void assertEveryTokenRevokedAndNeverPrinted() {
		assertThat(this.github.tokens).isNotEmpty();
		assertThat(this.github.revoked).as("every token is revoked").containsExactlyInAnyOrderElementsOf(this.github.tokens);
		String output = output() + errors();
		assertThat(output).doesNotContain("token not revoked");
		for (String token : this.github.tokens) {
			assertThat(output).doesNotContain(token);
		}
		for (String idToken : this.github.idTokens) {
			assertThat(output).as("no ID token is printed").doesNotContain(idToken).doesNotContain(idToken.split("\\.")[2]);
		}
		assertThat(this.github.logAuthorizations).as("the logs' storage never sees a token").allSatisfy(
				authorization -> assertThat(authorization).isEqualTo("none"));
	}

	private long onlyRun(String repository) {
		List<Long> runs = this.github.runRepositories().entrySet().stream()
			.filter(run -> run.getValue().equals(repository))
			.map(Map.Entry::getKey)
			.toList();
		assertThat(runs).hasSize(1);
		return runs.getFirst();
	}

	private List<Grant> grantsOf(long installation) {
		synchronized (this.github.grants) {
			return this.github.grants.values().stream().filter(grant -> grant.installation() == installation).toList();
		}
	}

	/** The one printed line of a check. */
	private static String line(String output, String check) {
		List<String> lines = output.lines().filter(line -> line.contains("] " + check)).toList();
		assertThat(lines).as(check + " in\n" + output).hasSize(1);
		return lines.getFirst();
	}

	private static String publishedBlob() throws IOException {
		return OidcExchange.blobSha(Files.readString(CUSTOMER_WORKFLOW, StandardCharsets.UTF_8));
	}

	private GitHubAppsClient apps(Path platformKey, String runner) {
		return new GitHubAppsClient(new GitHubProperties(this.github.apiUrl(), null, ORGANIZATION,
				new AppProperties(SpikeS6Stub.PLATFORM_APP, SpikeS6Stub.PLATFORM_INSTALLATION, platformKey), null, runner), CLOCK);
	}

	private String[] partA(String prefix, boolean fallback, String... more) throws IOException {
		List<String> args = new ArrayList<>(
				List.of("--part=a", "--prefix=" + prefix, "--workflows-dir=" + RUNNER_WORKFLOWS));
		args.addAll(exchange());
		if (fallback) {
			args.add("--fallback");
		}
		args.addAll(List.of(more));
		return args.toArray(String[]::new);
	}

	private String[] partB(String prefix, String... more) throws IOException {
		List<String> args = new ArrayList<>(List.of("--part=b", "--prefix=" + prefix, "--source=" + SpikeS6Stub.SOURCE,
				"--source-app-id=" + SpikeS6Stub.SOURCE_APP, "--source-app-key-file=" + this.sourceKey,
				"--customer-workflow=" + CUSTOMER_WORKFLOW));
		args.addAll(exchange());
		args.addAll(List.of(more));
		return args.toArray(String[]::new);
	}

	private String[] partC(String prefix, String... more) {
		List<String> args = new ArrayList<>(List.of("--part=c", "--prefix=" + prefix));
		args.addAll(List.of(more));
		return args.toArray(String[]::new);
	}

	/** A free loopback port for each run's exchange, and the URL its runs post to. */
	private static List<String> exchange() throws IOException {
		int port;
		try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			port = free.getLocalPort();
		}
		return List.of("--exchange-url=http://127.0.0.1:" + port, "--exchange-port=" + port);
	}

	private static String[] replace(String[] args, String option, String value) {
		return List.of(args).stream().map(arg -> arg.startsWith(option) ? option + value : arg).toArray(String[]::new);
	}

	private static String[] without(String[] args, String option) {
		return List.of(args).stream().filter(arg -> !arg.startsWith(option)).toArray(String[]::new);
	}

	private int run(String profiles, String... args) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles(profiles.split(","));
		environment.setProperty("vibefix.cli.command", SpikeS6Command.COMMAND_S7);
		SpikeS6Command command = new SpikeS6Command(this.apps, this.repositories, environment, CLOCK,
				new SpikeS6Command.Waits(Duration.ofMillis(5), Duration.ofMillis(300), Duration.ofMillis(5), Duration.ofMillis(100),
						Duration.ofMillis(5)),
				new SpikeS6Command.Listening(new OidcExchange.Issuer(this.github.issuer(), this.github.jwks()),
						InetAddress.getLoopbackAddress()),
				new PrintStream(this.out, true, StandardCharsets.UTF_8), new PrintStream(this.err, true, StandardCharsets.UTF_8));
		command.run(new DefaultApplicationArguments(args));
		return command.getExitCode();
	}

	private String output() {
		return this.out.toString(StandardCharsets.UTF_8);
	}

	private String errors() {
		return this.err.toString(StandardCharsets.UTF_8);
	}

	private static String shortSha(String sha) {
		return sha.substring(0, 12);
	}

}
