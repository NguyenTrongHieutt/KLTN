package vn.vibefix.github.internal;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;

/**
 * A stand-in for GitHub's REST API and git hosting, on loopback and {@code file://}: installation
 * tokens, organization reads, repository creation with its settings ({@code private}, the features, and
 * {@code allow_forking}, answered on read), each repository's Actions permissions under the
 * organization's policy, the runner, and invitations. It records every request and every token it handed
 * out. As GitHub does (Spike S4, Spike S6), it leaves a pending invitation at the permission it was sent
 * with, and on a private organization repository it refuses a pull-request call to a token without
 * {@code contents} read (422) and hides a branch's ref from one (404). It also answers an App's webhook
 * reads: its deliveries, newest first and paged by {@code cursor} in the {@code Link} header, their
 * redelivery, and the webhook's configuration. Its compare lists 300 files at most, as GitHub's does. For the
 * Actions exchange (Story 23.4) it serves a file's contents with its blob SHA, workflow dispatches and their runs, an
 * OIDC key set, and a revocation that can fail; a run's triggering actor is the bot of the App whose token dispatched
 * it, and its jobs show whether any started (Story 23.6a). For the Source App (Stories 23.5 and 23.5b) it serves a
 * Customer's installations, a repository's contributors, and a renamed repository's 301 to its ID. A test may
 * answer what the platform no longer calls, such as Spike S4's forks and rulesets, through {@link #extra}.
 */
public final class GitHubStub implements AutoCloseable {

	public static final String ORGANIZATION = "vibefix-dev";

	public static final long INSTALLATION = 7;

	/** One request as GitHub would have received it. */
	public record Seen(String method, String path, String authorization, JsonNode body) {
	}

	public final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());

	/** Runs before a request is answered, for a test that changes the world in the middle of an operation. */
	public volatile Consumer<Seen> beforeAnswer = request -> {
	};

	/** A route a test adds: it answers the request and returns {@code true}, or leaves it to the stub. */
	@FunctionalInterface
	public interface Route {

		boolean answer(HttpExchange exchange, Seen request, @org.jspecify.annotations.Nullable String query) throws Exception;

	}

	/** Answers before the stub's own routes, for GitHub behaviour only a spike's test needs (Spike S4's forks and rulesets). */
	public volatile Route extra = (exchange, request, query) -> false;

	/** The public metadata of repositories outside the organization, as a Customer's token reads them. */
	private final Map<Long, Published> published = Collections.synchronizedMap(new LinkedHashMap<>());

	final List<String> tokens = Collections.synchronizedList(new ArrayList<>());

	/** Each token's request: its {@code repository_ids} and {@code permissions}. */
	private final Map<String, JsonNode> grants = Collections.synchronizedMap(new LinkedHashMap<>());

	final AtomicInteger revoked = new AtomicInteger();

	/** {@code GET /app}'s body; tests replace it to show another registration. */
	volatile String app = "{\"slug\":\"vibefix-dev-platform\",\"permissions\":{\"contents\":\"write\",\"metadata\":\"read\"},"
			+ "\"events\":[\"push\",\"pull_request\"]}";

	/** The Source App's ID (Story 23.5): a JWT that it issued is answered as the Source App, and only such a JWT. */
	public static final long SOURCE_APP = 2222;

	/** The slug of the Source App's own registration. */
	public static final String SOURCE_SLUG = "vibefix-dev-source";

	/**
	 * {@code GET /app}'s body for the Source App's JWT: AD-10's Source App, which sends {@code workflow_run} (Story 24.5a),
	 * {@code push} and {@code repository} (Story 24.6).
	 */
	public volatile String sourceApp = "{\"slug\":\"" + SOURCE_SLUG + "\",\"permissions\":{\"contents\":\"read\","
			+ "\"metadata\":\"read\",\"actions\":\"write\"},\"events\":[\"workflow_run\",\"push\",\"repository\"]}";

	/** The App ID a JWT in {@code authorization} ({@code Bearer …}) names as its {@code iss}; none for an installation token. */
	public static @org.jspecify.annotations.Nullable Long issuerOf(@org.jspecify.annotations.Nullable String authorization) {
		if (authorization == null || !authorization.startsWith("Bearer ")) {
			return null;
		}
		String[] parts = authorization.substring("Bearer ".length()).split("\\.");
		if (parts.length != 3) {
			return null;
		}
		try {
			JsonNode claims = GitHubHttp.JSON.readTree(java.util.Base64.getUrlDecoder().decode(parts[1]));
			String issuer = claims.path("iss").asString("");
			return issuer.matches("[0-9]{1,18}") ? Long.parseLong(issuer) : null;
		}
		catch (RuntimeException notAJwt) {
			return null;
		}
	}

	/** {@code GET /app/hook/config}'s body, or none for an App whose webhook is not active (404). */
	volatile String hookConfig = "{\"url\":\"https://vibefix.test/webhooks\",\"content_type\":\"json\",\"insecure_ssl\":\"0\"}";

	/** The same for the Source App's JWT (Story 24.5a): each App has a webhook of its own. */
	volatile String sourceHookConfig = "{\"url\":\"https://vibefix.test/webhooks\",\"content_type\":\"json\",\"insecure_ssl\":\"0\"}";

	/** The App's webhook deliveries, newest first, as {@code GET /app/hook/deliveries} lists them. */
	final List<Map<String, Object>> deliveries = Collections.synchronizedList(new ArrayList<>());

	/** The Source App's own deliveries, which only its JWT lists (Story 24.5a). */
	final List<Map<String, Object>> sourceDeliveries = Collections.synchronizedList(new ArrayList<>());

	/** The delivery IDs asked for again through {@code POST /app/hook/deliveries/{id}/attempts}. */
	final List<Long> redelivered = Collections.synchronizedList(new ArrayList<>());

	/** The same, asked for with the Source App's JWT. */
	final List<Long> sourceRedelivered = Collections.synchronizedList(new ArrayList<>());

	final Path gitRoot;

	private final HttpServer server;

	private final AtomicLong ids = new AtomicLong(1000);

	private final Map<String, Long> repositories = new LinkedHashMap<>();

	/**
	 * Each organization repository's settings by name, as {@code GET /repos/{org}/{name}} shows them:
	 * {@code private}, {@code has_wiki}, {@code has_issues}, {@code has_projects}, {@code has_discussions}, and
	 * {@code allow_forking}.
	 */
	private final Map<String, Map<String, Object>> settings = Collections.synchronizedMap(new LinkedHashMap<>());

	/** Per repository: pending invitations by invitee, with their permission, and collaborators who accepted. */
	private final Map<String, Map<String, String>> invitations = Collections.synchronizedMap(new LinkedHashMap<>());

	private final Map<String, Map<String, String>> collaborators = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The organization's owners, as {@code members?role=admin} lists them. */
	public final java.util.Set<String> owners = Collections.synchronizedSet(new java.util.TreeSet<>(java.util.Set.of("vibefix-operator")));

	/** Open pull requests per repository: number to the login that opened it. */
	public final Map<String, Map<Integer, String>> pulls = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The pull requests closed, as {@code name#number}. */
	public final List<String> closedPulls = Collections.synchronizedList(new ArrayList<>());

	/** The actors of each repository's recent events: a login (a PushEvent), or {@code {type}:{login}}. */
	public final Map<String, List<String>> eventActors = Collections.synchronizedMap(new LinkedHashMap<>());

	/** {@code GET /app/installations/{id}}'s repository selection. */
	public volatile String repositorySelection = "all";

	/** The organization's Actions policy, {@code enabled_repositories}: {@code none}, {@code all}, or {@code selected}. */
	public volatile String actionsEnabled = "none";

	/** The repositories {@code selected} lets run Actions, by name. */
	public final List<String> actionsRepositories = Collections.synchronizedList(new ArrayList<>());

	/** The organization's {@code allowed_actions}: {@code local_only}, {@code all}, or {@code selected}. */
	public volatile String actionsAllowed = "local_only";

	/** {@code GET /orgs/{org}/actions/permissions/workflow}: the default token permissions, and pull request approvals. */
	public volatile String defaultWorkflowPermissions = "read";

	public volatile boolean workflowsApprovePullRequests;

	/** {@code GET /orgs/{org}}'s {@code members_can_fork_private_repositories}, which a new private repository's {@code allow_forking} follows. */
	public volatile boolean membersCanForkPrivateRepositories;

	/** Organization members: GitHub adds them at once, without an invitation (AD-11's MEMBER_DRIFT). */
	public final java.util.Set<String> members = Collections.synchronizedSet(new java.util.HashSet<>());

	/** Outside collaborators without two-factor authentication, as {@code filter=2fa_disabled} lists them. */
	public final java.util.Set<String> withoutTwoFactor = Collections.synchronizedSet(new java.util.HashSet<>());

	/**
	 * GitHub accounts by numeric ID, as {@code GET /user/{id}} answers them (AD-10 "Logins by ID"); a test
	 * renames an account by putting its new login. An ID not here has the login the tests' accounts carry,
	 * {@code user-{id}} ({@code IdentityTestSupport}), unless it is {@link #goneUsers gone}.
	 */
	public final Map<Long, String> logins = Collections.synchronizedMap(new LinkedHashMap<>());

	/** GitHub accounts deleted on GitHub: {@code GET /user/{id}} answers 404. */
	public final java.util.Set<Long> goneUsers = Collections.synchronizedSet(new java.util.HashSet<>());

	public GitHubStub(Path gitRoot) throws IOException {
		this.gitRoot = gitRoot;
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", this::handle);
		this.server.start();
	}

	public URI apiUrl() {
		return URI.create("http://127.0.0.1:" + this.server.getAddress().getPort());
	}

	/** The address the stub answers an archive request with: its own host, as GitHub answers one of its download host. */
	public String archiveAddress(String repository, String sha) {
		return apiUrl() + "/codeload/" + ORGANIZATION + "/" + repository + "/legacy.zip/" + sha + "?token=signed-by-the-stub";
	}

	/** An HTTP status the stub answers an archive request with, in place of the redirect. */
	public volatile Integer archiveRefusal;

	/** The stub answers an archive request with a redirect that names no address. */
	public volatile boolean archiveWithoutAddress;

	/** An address the stub names in place of its own, for example one that is not https. */
	public volatile String archiveAddress;

	/** The status of the stub's redirect for an archive: GitHub answers 302, and 301 for a repository that moved. */
	public volatile int archiveRedirect = 302;

	public URI gitUrl() {
		return this.gitRoot.toUri();
	}

	/** A public source repository whose default branch holds {@code .github/workflows/ci.yml}. */
	public void source(String owner, String name) throws Exception {
		Path work = Files.createTempDirectory("spike-s4-source-");
		try (Git git = Git.init().setDirectory(work.toFile()).setInitialBranch("main").call()) {
			Files.createDirectories(work.resolve(".github/workflows"));
			Files.writeString(work.resolve(".github/workflows/ci.yml"), "on: push\n");
			Files.writeString(work.resolve("README.md"), "# Quán Mây\n");
			git.add().addFilepattern(".").call();
			git.commit().setMessage("First commit").setAuthor("Lan", "lan@example.test").setCommitter("Lan", "lan@example.test").call();
		}
		Git.cloneRepository().setURI(work.toUri().toString()).setBare(true)
			.setDirectory(this.gitRoot.resolve(owner).resolve(name + ".git").toFile()).call().close();
	}

	public Repository repository(String owner, String name) throws IOException {
		return Git.open(this.gitRoot.resolve(owner).resolve(name + ".git").toFile()).getRepository();
	}

	/** A repository outside the organization, as a Customer's token or a public read shows it. */
	private record Published(String owner, String name, long id, long ownerId, boolean publicRepository, boolean admin,
			boolean archived) {

		String json() {
			return "{\"id\":" + this.id + ",\"full_name\":\"" + this.owner + "/" + this.name + "\",\"html_url\":\"https://github.com/"
					+ this.owner + "/" + this.name + "\",\"owner\":{\"id\":" + this.ownerId + ",\"type\":\"User\"},\"private\":"
					+ !this.publicRepository + ",\"visibility\":\"" + (this.publicRepository ? "public" : "private")
					+ "\",\"archived\":" + this.archived + ",\"size\":10,\"default_branch\":\"main\",\"permissions\":{\"admin\":"
					+ this.admin + "}}";
		}

	}

	/**
	 * {@code owner/name} as {@code GET /repos/{owner}/{name}} and {@code GET /repositories/{id}} show it:
	 * public or not, owned by the user {@code ownerId}, with the token's admin permission.
	 */
	public void publish(String owner, String name, long id, long ownerId, boolean publicRepository, boolean admin) {
		this.published.put(id, new Published(owner, name, id, ownerId, publicRepository, admin, false));
	}

	/** The repository with {@code id} is archived. */
	public void archive(long id) {
		this.published.computeIfPresent(id, (key, repository) -> new Published(repository.owner(), repository.name(), key,
				repository.ownerId(), repository.publicRepository(), repository.admin(), true));
	}

	/** The repository with {@code id} is unarchived (Story 24.6). */
	public void unarchive(long id) {
		this.published.computeIfPresent(id, (key, repository) -> new Published(repository.owner(), repository.name(), key,
				repository.ownerId(), repository.publicRepository(), repository.admin(), false));
	}

	/** The repository with {@code id} is renamed or transferred, its git data copied to the new name. */
	public void rename(long id, String owner, String name) throws IOException {
		Published before = this.published.get(id);
		Path from = this.gitRoot.resolve(before.owner()).resolve(before.name() + ".git");
		Path to = this.gitRoot.resolve(owner).resolve(name + ".git");
		// A copy, not a move: JGit keeps pack files open on Windows.
		try (java.util.stream.Stream<Path> paths = Files.walk(from)) {
			for (Path path : (Iterable<Path>) paths::iterator) {
				Path target = to.resolve(from.relativize(path).toString());
				if (Files.isDirectory(path)) {
					Files.createDirectories(target);
				}
				else {
					Files.copy(path, target);
				}
			}
		}
		this.published.put(id, new Published(owner, name, id, before.ownerId(), before.publicRepository(), before.admin(),
				before.archived()));
		// The Source App's selection and its lookup follow the repository, and so do its served files (Story 23.5).
		String oldName = before.owner() + "/" + before.name();
		String newName = owner + "/" + name;
		synchronized (this.mergeInstallations) {
			for (MergeInstallation installation : this.mergeInstallations.values()) {
				synchronized (installation.repositories) {
					installation.repositories.replaceAll(repository -> Long.valueOf(id)
						.equals(((Number) repository.get("id")).longValue())
								? Map.of("id", id, "full_name", newName, "owner", repository.get("owner")) : repository);
				}
			}
		}
		Long installation = this.repositoryInstallations.remove(oldName.toLowerCase(java.util.Locale.ROOT));
		if (installation != null) {
			this.repositoryInstallations.put(newName.toLowerCase(java.util.Locale.ROOT), installation);
		}
		// GitHub redirects the old name to the repository's ID (Story 23.5b), and its contributors follow it.
		this.movedRepositories.put(oldName.toLowerCase(java.util.Locale.ROOT), id);
		List<Long> contributed = this.contributors.remove(oldName);
		if (contributed != null) {
			this.contributors.put(newName, contributed);
		}
		synchronized (this.sourceFiles) {
			for (String key : List.copyOf(this.sourceFiles.keySet())) {
				if (key.startsWith(oldName + ":")) {
					this.sourceFiles.put(newName + key.substring(oldName.length()), this.sourceFiles.remove(key));
				}
			}
		}
	}

	private @org.jspecify.annotations.Nullable Published published(String owner, String name) {
		synchronized (this.published) {
			return this.published.values()
				.stream()
				.filter(repository -> repository.owner().equals(owner) && repository.name().equals(name))
				.findFirst()
				.orElse(null);
		}
	}

	/** The ID GitHub gave {@code name} in the organization. */
	public Long organizationRepositoryId(String name) {
		return this.repositories.get(name);
	}

	/** The organization repository with that ID, by name, or none. */
	private @org.jspecify.annotations.Nullable String organizationRepositoryName(long id) {
		synchronized (this.repositories) {
			return this.repositories.entrySet()
				.stream()
				.filter(entry -> entry.getValue() == id)
				.map(Map.Entry::getKey)
				.findFirst()
				.orElse(null);
		}
	}

	/** One setting of an organization repository changes, as someone on GitHub would change it ({@code has_issues}, {@code private}…). */
	public void setting(String name, String key, Object value) {
		this.settings.computeIfAbsent(name, repository -> Collections.synchronizedMap(new LinkedHashMap<>())).put(key, value);
	}

	/** One setting of an organization repository as GitHub shows it now, or none. */
	public @org.jspecify.annotations.Nullable Object setting(String name, String key) {
		return this.settings.getOrDefault(name, Map.of()).get(key);
	}

	/** Whether the organization repository is private. */
	public boolean isPrivate(String name) {
		return Boolean.TRUE.equals(setting(name, "private"));
	}

	/** The settings AD-11 gives a platform repository: private, with the features and forking off. */
	private void privateSettings(String name) {
		Map<String, Object> shown = Collections.synchronizedMap(new LinkedHashMap<>());
		shown.put("private", true);
		for (String feature : List.of("has_wiki", "has_issues", "has_projects", "has_discussions")) {
			shown.put(feature, false);
		}
		shown.put("allow_forking", false);
		this.settings.put(name, shown);
	}

	/** The published runner workflow, {@code deploy/runner/s6-copy.yml}, with LF line ends as GitHub stores it. */
	public static final Path RUNNER_WORKFLOW = Path.of("..", "deploy", "runner", "s6-copy.yml");

	/** The published Customer workflow, {@code deploy/customer/vibefix.yml}. */
	public static final Path CUSTOMER_WORKFLOW = Path.of("..", "deploy", "customer", "vibefix.yml");

	/** A published workflow's text, its CRLF line ends read as LF. */
	public static String published(Path file) throws IOException {
		return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
	}

	/** {@code git hash-object} of {@code content}'s exact bytes: the blob SHA GitHub reports for the committed file. */
	public static String blobSha(String content) {
		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		try {
			java.security.MessageDigest sha1 = java.security.MessageDigest.getInstance("SHA-1");
			sha1.update(("blob " + bytes.length + "\0").getBytes(StandardCharsets.US_ASCII));
			return java.util.HexFormat.of().formatHex(sha1.digest(bytes));
		}
		catch (java.security.NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * The runner (AD-46): a private repository of the organization whose default branch holds only
	 * {@code .github/workflows/s6-copy.yml}, the published file (an accepted blob, Story 23.4), with no
	 * collaborator, and the only one the organization's Actions policy ("Selected repositories") lets run.
	 */
	public void runner(String name) throws Exception {
		Path work = Files.createTempDirectory("stub-runner-");
		try (Git git = Git.init().setDirectory(work.toFile()).setInitialBranch("main").call()) {
			Files.createDirectories(work.resolve(".github/workflows"));
			Files.writeString(work.resolve(".github/workflows/s6-copy.yml"), published(RUNNER_WORKFLOW));
			Files.writeString(work.resolve("README.md"), "# vibefix-runner\n");
			git.add().addFilepattern(".").call();
			git.commit().setMessage("The runner").setAuthor("Vibefix", "ops@example.test").setCommitter("Vibefix", "ops@example.test")
				.call();
		}
		Path bare = this.gitRoot.resolve(ORGANIZATION).resolve(name + ".git");
		if (!Files.isDirectory(bare)) {
			Git.cloneRepository().setURI(work.toUri().toString()).setBare(true).setDirectory(bare.toFile()).call().close();
			this.repositories.put(name, this.ids.incrementAndGet());
		}
		privateSettings(name);
		collaboratorsOf(name).clear();
		invitationsOf(name).clear();
		this.actionsEnabled = "selected";
		this.actionsRepositories.clear();
		this.actionsRepositories.add(name);
	}

	public boolean hasFile(String owner, String name, String branch, String path) throws IOException {
		try (Repository repository = repository(owner, name); RevWalk walk = new RevWalk(repository)) {
			var head = repository.resolve("refs/heads/" + branch);
			if (head == null) {
				return false;
			}
			RevCommit commit = walk.parseCommit(head);
			try (TreeWalk tree = TreeWalk.forPath(repository, path, commit.getTree())) {
				return tree != null;
			}
		}
	}

	@Override
	public void close() {
		this.server.stop(0);
	}

	/** A new commit on {@code branch} of {@code owner/name}, as someone pushing it; returns its SHA. */
	public String push(String owner, String name, String branch, String file, String content) throws Exception {
		return push(owner, name, branch, file, content, "Push " + file, "vy@example.test");
	}

	/**
	 * A new commit with its message and its author's email; {@link #userIds} decides whether GitHub
	 * resolves the author to an account. {@code file} may lie in folders.
	 */
	public String push(String owner, String name, String branch, String file, String content, String message,
			String authorEmail) throws Exception {
		return push(owner, name, branch, Map.of(file, content), List.of(), message, authorEmail);
	}

	/**
	 * One new commit that writes every file of {@code files} (path to content; paths may lie in folders)
	 * and removes every path of {@code removed}, a file or a whole folder, such as a push that changes
	 * hundreds of files at once. Returns its SHA.
	 */
	public String push(String owner, String name, String branch, Map<String, String> files, List<String> removed,
			String message, String authorEmail) throws Exception {
		Path work = Files.createTempDirectory("stub-push-");
		try (Git git = Git.cloneRepository().setURI(this.gitRoot.resolve(owner).resolve(name + ".git").toUri().toString())
			.setDirectory(work.toFile()).setBranch(branch).call()) {
			for (Map.Entry<String, String> file : files.entrySet()) {
				Path target = work.resolve(file.getKey());
				Files.createDirectories(target.getParent());
				Files.writeString(target, file.getValue());
			}
			git.add().addFilepattern(".").call();
			for (String path : removed) {
				git.rm().addFilepattern(path).call();
			}
			String author = authorEmail.substring(0, authorEmail.indexOf('@'));
			RevCommit commit = git.commit().setMessage(message).setAuthor(author, authorEmail)
				.setCommitter(author, authorEmail).call();
			git.push().call();
			return commit.name();
		}
	}

	/**
	 * A branch merged into {@code branch} of {@code owner/name} with a merge commit, as a pull request merged without
	 * squashing leaves it (Story 26.8): the branch starts at {@code branch}'s head, one commit writes {@code written}
	 * (path to content), a second one, when {@code removed} names any path, removes those, and the merge follows.
	 * Returns the merge commit's SHA.
	 */
	public String mergedBranch(String owner, String name, String branch, Map<String, String> written, List<String> removed,
			String authorEmail) throws Exception {
		Path work = Files.createTempDirectory("stub-merge-");
		try (Git git = Git.cloneRepository().setURI(this.gitRoot.resolve(owner).resolve(name + ".git").toUri().toString())
			.setDirectory(work.toFile()).setBranch(branch).call()) {
			String author = authorEmail.substring(0, authorEmail.indexOf('@'));
			git.checkout().setCreateBranch(true).setName("nhanh-phu").call();
			for (Map.Entry<String, String> file : written.entrySet()) {
				Path target = work.resolve(file.getKey());
				Files.createDirectories(target.getParent());
				Files.writeString(target, file.getValue());
			}
			git.add().addFilepattern(".").call();
			RevCommit side = git.commit().setMessage("Thêm trên nhánh phụ").setAuthor(author, authorEmail)
				.setCommitter(author, authorEmail).call();
			if (!removed.isEmpty()) {
				for (String path : removed) {
					git.rm().addFilepattern(path).call();
				}
				side = git.commit().setMessage("Bỏ trên nhánh phụ").setAuthor(author, authorEmail)
					.setCommitter(author, authorEmail).call();
			}
			git.checkout().setName(branch).call();
			org.eclipse.jgit.api.MergeResult merged = git.merge().include(side)
				.setFastForward(org.eclipse.jgit.api.MergeCommand.FastForwardMode.NO_FF)
				.setMessage("Merge nhánh phụ").call();
			if (!merged.getMergeStatus().isSuccessful()) {
				throw new IllegalStateException("The branch was not merged: " + merged.getMergeStatus());
			}
			git.push().call();
			return merged.getNewHead().name();
		}
	}

	/**
	 * The Source App leaves {@code owner/name}, as when its owner uninstalls it or deletes the repository made for one
	 * push. Returns what puts it back as it was.
	 */
	public Runnable sourceAppLeaves(String owner, String name, long installation) {
		String key = (owner + "/" + name).toLowerCase(java.util.Locale.ROOT);
		MergeInstallation installed = this.mergeInstallations.remove(installation);
		Long repository = this.repositoryInstallations.remove(key);
		return () -> {
			if (installed != null) {
				this.mergeInstallations.put(installation, installed);
			}
			if (repository != null) {
				this.repositoryInstallations.put(key, repository);
			}
		};
	}

	/**
	 * A platform repository as a seeded Setup leaves it (R87, Story 26.7): private, with the features and forking off,
	 * holding one commit of the platform's own on {@code main}, a README and no workflow file; and its ID.
	 */
	public long seededRepository(String name) throws Exception {
		Path work = Files.createTempDirectory("stub-seed-");
		try (Git git = Git.init().setDirectory(work.toFile()).setInitialBranch("main").call()) {
			Files.writeString(work.resolve("README.md"), "# Mã của công việc\n");
			git.add().addFilepattern(".").call();
			git.commit().setMessage("Bắt đầu công việc").setAuthor("vibefix", "bot@example.test")
				.setCommitter("vibefix", "bot@example.test").call();
		}
		Git.cloneRepository().setURI(work.toUri().toString()).setBare(true)
			.setDirectory(this.gitRoot.resolve(ORGANIZATION).resolve(name + ".git").toFile()).call().close();
		long id = this.ids.incrementAndGet();
		this.repositories.put(name, id);
		privateSettings(name);
		return id;
	}

	/**
	 * A platform repository as Setup leaves it: a private bare copy of {@code fromOwner/fromName}, with the
	 * features and forking off, and its ID.
	 */
	public long platformRepository(String name, String fromOwner, String fromName) throws Exception {
		Git.cloneRepository().setURI(this.gitRoot.resolve(fromOwner).resolve(fromName + ".git").toUri().toString()).setBare(true)
			.setDirectory(this.gitRoot.resolve(ORGANIZATION).resolve(name + ".git").toFile()).call().close();
		long id = this.ids.incrementAndGet();
		this.repositories.put(name, id);
		privateSettings(name);
		return id;
	}

	/**
	 * What J7's copy run on the Customer's GitHub Actions leaves behind, since the stub runs no workflow (Story 23.6b):
	 * exactly {@code sha} of {@code fromOwner/fromName} on {@code branch} of the organization repository {@code toName},
	 * with the commit IDs kept, as {@code git push SHA:refs/heads/BRANCH} would.
	 */
	public void copyCommit(String fromOwner, String fromName, String sha, String toName, String branch) throws Exception {
		pushCommit(fromOwner, fromName, sha, ORGANIZATION, toName, branch);
	}

	/**
	 * What the Final Merge run on the Customer's GitHub Actions leaves behind, since the stub runs no workflow (Story
	 * 23.9a): exactly {@code sha} of {@code fromOwner/fromName} on {@code branch} of {@code toOwner/toName}, which may
	 * lie outside the organization, as {@code git push SHA:refs/heads/BRANCH} would.
	 */
	public void pushCommit(String fromOwner, String fromName, String sha, String toOwner, String toName, String branch)
			throws Exception {
		try (Git git = Git.open(this.gitRoot.resolve(toOwner).resolve(toName + ".git").toFile())) {
			git.fetch()
				.setRemote(this.gitRoot.resolve(fromOwner).resolve(fromName + ".git").toUri().toString())
				.setRefSpecs(new org.eclipse.jgit.transport.RefSpec("+refs/heads/*:refs/copied/*"))
				.call();
			Repository repository = git.getRepository();
			org.eclipse.jgit.lib.RefUpdate update = repository.updateRef("refs/heads/" + branch);
			update.setNewObjectId(org.eclipse.jgit.lib.ObjectId.fromString(sha));
			update.setForceUpdate(true);
			org.eclipse.jgit.lib.RefUpdate.Result result = update.update();
			if (!java.util.Set.of(org.eclipse.jgit.lib.RefUpdate.Result.NEW, org.eclipse.jgit.lib.RefUpdate.Result.FORCED,
					org.eclipse.jgit.lib.RefUpdate.Result.FAST_FORWARD, org.eclipse.jgit.lib.RefUpdate.Result.NO_CHANGE)
				.contains(result)) {
				throw new IllegalStateException("The copy of " + sha + " to " + toName + " " + branch + " was refused: " + result);
			}
			for (org.eclipse.jgit.lib.Ref copied : repository.getRefDatabase().getRefsByPrefix("refs/copied/")) {
				org.eclipse.jgit.lib.RefUpdate delete = repository.updateRef(copied.getName());
				delete.setForceUpdate(true);
				delete.delete();
			}
		}
	}

	/** The head of {@code branch}, or none. */
	public String head(String owner, String name, String branch) throws IOException {
		try (Repository repository = repository(owner, name)) {
			var head = repository.resolve("refs/heads/" + branch);
			return head == null ? null : head.name();
		}
	}

	private void handle(HttpExchange exchange) throws IOException {
		String method = exchange.getRequestMethod();
		String path = exchange.getRequestURI().getPath();
		String query = exchange.getRequestURI().getQuery();
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		JsonNode json = body.isBlank() ? GitHubHttp.JSON.createObjectNode() : GitHubHttp.JSON.readTree(body);
		Seen request = new Seen(method, path, exchange.getRequestHeaders().getFirst("Authorization"), json);
		this.seen.add(request);
		this.beforeAnswer.accept(request);
		if (this.unavailable.stream().anyMatch(prefix -> (method + " " + path).startsWith(prefix))) {
			send(exchange, 502, "{\"message\":\"Bad Gateway\"}");
			return;
		}
		try {
			if (!this.extra.answer(exchange, request, query)) {
				route(exchange, method, path, query, json);
			}
		}
		catch (Exception ex) {
			send(exchange, 500, "{\"message\":\"" + ex.getClass().getSimpleName() + "\"}");
		}
	}

	/** Every pull-request call on an organization repository: open, look up, list, read, merge, close, and comment. */
	private static final Pattern PULL_CALL = Pattern
		.compile("/repos/" + ORGANIZATION + "/([^/]+)/(?:pulls(?:/\\d+(?:/merge)?)?|issues/\\d+/comments)");

	private void route(HttpExchange exchange, String method, String path, String query, JsonNode body) throws Exception {
		Matcher matcher;
		if ((matcher = PULL_CALL.matcher(path)).matches() && isPrivate(matcher.group(1)) && !readsContents(exchange)) {
			// Spike S6 Part C: on a private repository GitHub needs contents read besides pull_requests.
			send(exchange, 422, "{\"message\":\"Validation Failed\",\"errors\":[{\"resource\":\"PullRequest\",\"field\":\"head\","
					+ "\"code\":\"invalid\"}]}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/user/(\\d+)").matcher(path)).matches()) {
			long id = Long.parseLong(matcher.group(1));
			if (this.goneUsers.contains(id)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("id", id, "login", loginOf(id))));
		}
		else if (method.equals("GET") && path.equals("/.well-known/jwks")) {
			// GitHub Actions' OIDC issuer, when a test names this stub as the issuer (Story 23.4).
			String keys = this.jwks;
			send(exchange, keys == null ? 404 : 200, keys == null ? "{\"message\":\"Not Found\"}" : keys);
		}
		else if (method.equals("POST")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/workflows/([^/]+)/dispatches").matcher(path))
					.matches()) {
			dispatch(exchange, matcher.group(1), matcher.group(2), matcher.group(3), body);
		}
		else if (method.equals("POST")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/runs/(\\d+)/cancel").matcher(path)).matches()) {
			// A run cancelled (Story 23.6b): 202, and it concludes cancelled; 409 once it completed, as GitHub answers.
			long id = Long.parseLong(matcher.group(3));
			Map<String, Object> run = this.runs.get(id);
			boolean here = run != null && (matcher.group(1) + "/" + matcher.group(2)).equals(run.get("repository_full_name"));
			if (!here) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			if ("completed".equals(run.get("status"))) {
				send(exchange, 409, "{\"message\":\"Cannot cancel a workflow run that is completed.\"}");
				return;
			}
			completeRun(id, "cancelled");
			send(exchange, 202, "{}");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/runs/(\\d+)").matcher(path)).matches()) {
			Map<String, Object> run = this.runs.get(Long.parseLong(matcher.group(3)));
			boolean here = run != null && (matcher.group(1) + "/" + matcher.group(2)).equals(run.get("repository_full_name"));
			send(exchange, here ? 200 : 404, here ? GitHubHttp.JSON.writeValueAsString(run) : "{\"message\":\"Not Found\"}");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/runs/(\\d+)/jobs").matcher(path)).matches()) {
			// A run's jobs (Story 23.6a): a failure none of whose jobs started is a run Actions' quota stopped.
			long id = Long.parseLong(matcher.group(3));
			Map<String, Object> run = this.runs.get(id);
			boolean here = run != null && (matcher.group(1) + "/" + matcher.group(2)).equals(run.get("repository_full_name"));
			if (!here) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			List<Map<String, Object>> jobs = jobsOf(id);
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("total_count", jobs.size(), "jobs", jobs)));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/runs/(\\d+)/attempts/(\\d+)(/jobs)?").matcher(path))
					.matches()) {
			// One attempt of a run, or its jobs (Story 23.6a): the latest as the run shows it, the first as it was before
			// a re-run.
			long id = Long.parseLong(matcher.group(3));
			int attempt = Integer.parseInt(matcher.group(4));
			Map<String, Object> run = this.runs.get(id);
			boolean here = run != null && (matcher.group(1) + "/" + matcher.group(2)).equals(run.get("repository_full_name"));
			int latest = here ? ((Number) run.getOrDefault("run_attempt", 1)).intValue() : 0;
			Map<String, Object> shown = !here ? null : attempt == latest ? run : attempt == 1 ? this.firstAttempts.get(id) : null;
			if (shown == null) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			if (matcher.group(5) == null) {
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(shown));
				return;
			}
			List<Map<String, Object>> jobs = attempt == latest ? jobsOf(id) : this.firstAttemptJobs.getOrDefault(id, List.of());
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("total_count", jobs.size(), "jobs", jobs)));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/runs").matcher(path)).matches()) {
			// AD-46, R30 (Story 23.8b): every run of one repository, whichever workflow, for its monthly minutes,
			// one page at a time as GitHub pages a listing.
			this.runListQueries.add(query == null ? "" : query);
			String repository = matcher.group(1) + "/" + matcher.group(2);
			List<Map<String, Object>> listed = new ArrayList<>();
			synchronized (this.runs) {
				this.runs.values()
					.stream()
					.filter(run -> !this.runsHidden && repository.equals(run.get("repository_full_name")))
					.forEach(listed::add);
			}
			int runsPerPage = Integer.parseInt(parameter(query, "per_page", "30"));
			int runsPage = Integer.parseInt(parameter(query, "page", "1"));
			List<Map<String, Object>> shownRuns = listed.subList(Math.min((runsPage - 1) * runsPerPage, listed.size()),
					Math.min(runsPage * runsPerPage, listed.size()));
			send(exchange, 200,
					GitHubHttp.JSON.writeValueAsString(Map.of("total_count", listed.size(), "workflow_runs", shownRuns)));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/actions/workflows/([^/]+)/runs").matcher(path))
					.matches()) {
			this.runListQueries.add(query == null ? "" : query);
			String repository = matcher.group(1) + "/" + matcher.group(2);
			String workflowPath = ".github/workflows/" + matcher.group(3);
			List<Map<String, Object>> listed = new ArrayList<>();
			synchronized (this.runs) {
				this.runs.values()
					.stream()
					.filter(run -> !this.runsHidden && repository.equals(run.get("repository_full_name"))
							&& workflowPath.equals(run.get("path")))
					.forEach(run -> listed.add(0, run));
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("total_count", listed.size(), "workflow_runs", listed)));
		}
		else if (method.equals("POST") && path.equals("/app/installations/" + INSTALLATION + "/access_tokens")
				&& this.mintRefused.test(body)) {
			send(exchange, 500, "{\"message\":\"Server Error\"}");
		}
		else if (method.equals("POST") && path.equals("/app/installations/" + INSTALLATION + "/access_tokens")) {
			String token = this.tokenFormat.apply(this.tokens.size());
			this.tokens.add(token);
			this.grants.put(token, body);
			send(exchange, 201, "{\"token\":\"" + token + "\",\"expires_at\":\"2026-10-19T04:00:00Z\"}");
		}
		else if (method.equals("POST") && (matcher = Pattern.compile("/app/installations/(\\d+)/access_tokens").matcher(path)).matches()
				&& this.mergeInstallations.containsKey(Long.parseLong(matcher.group(1)))) {
			if (!ownJwt(this.mergeInstallations.get(Long.parseLong(matcher.group(1))), exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			String token = "ghs_stubtoken_" + this.tokens.size() + "_m3rg3";
			this.tokens.add(token);
			this.grants.put(token, body);
			this.tokenInstallations.put(token, Long.parseLong(matcher.group(1)));
			send(exchange, 201, "{\"token\":\"" + token + "\",\"expires_at\":\"2026-10-19T04:00:00Z\"}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/app/installations/(\\d+)").matcher(path)).matches()
				&& Long.parseLong(matcher.group(1)) != INSTALLATION) {
			MergeInstallation installation = this.mergeInstallations.get(Long.parseLong(matcher.group(1)));
			if (installation == null || !ownJwt(installation, exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(installation.json(Long.parseLong(matcher.group(1)))));
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/installation").matcher(path))
			.matches()) {
			// The Source App's installation that reaches a Customer's repository (Story 23.5), read with its own JWT only.
			String fullName = (matcher.group(1) + "/" + matcher.group(2)).toLowerCase(java.util.Locale.ROOT);
			Long id = this.repositoryInstallations.get(fullName);
			Long moved = this.movedRepositories.get(fullName);
			if (id == null && moved != null) {
				// As GitHub does for a renamed or transferred repository (Story 23.5b): a 301 naming its place by ID.
				send(exchange, 301, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Moved Permanently", "url",
						apiUrl() + "/repositories/" + moved + "/installation")));
				return;
			}
			MergeInstallation installation = id == null ? null : this.mergeInstallations.get(id);
			boolean found = installation != null && ownJwt(installation, exchange);
			send(exchange, found ? 200 : 404, found ? GitHubHttp.JSON.writeValueAsString(installation.json(id))
					: "{\"message\":\"Not Found\"}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repositories/(\\d+)/installation").matcher(path))
			.matches()) {
			// The same lookup by the repository's ID, where a moved repository's 301 points (Story 23.5b).
			Published repository = this.published.get(Long.parseLong(matcher.group(1)));
			Long id = repository == null ? null
					: this.repositoryInstallations.get((repository.owner() + "/" + repository.name()).toLowerCase(java.util.Locale.ROOT));
			MergeInstallation installation = id == null ? null : this.mergeInstallations.get(id);
			boolean found = installation != null && ownJwt(installation, exchange);
			send(exchange, found ? 200 : 404, found ? GitHubHttp.JSON.writeValueAsString(installation.json(id))
					: "{\"message\":\"Not Found\"}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/contributors").matcher(path))
			.matches() && !matcher.group(1).equals(ORGANIZATION)) {
			// A Customer's repository's contributors (Story 23.5b): 200 with each one's ID, 204 for an empty
			// repository, and 404 for a repository the stub was not told of, as GitHub answers a repository it hides.
			List<Long> ids = this.contributors.get(matcher.group(1) + "/" + matcher.group(2));
			if (ids == null) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			if (ids.isEmpty()) {
				send(exchange, 204, "");
				return;
			}
			int size = Integer.parseInt(parameter(query, "per_page", "30"));
			int page = Integer.parseInt(parameter(query, "page", "1"));
			List<Long> shown = ids.subList(Math.min((page - 1) * size, ids.size()), Math.min(page * size, ids.size()));
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(shown.stream()
				.map(id -> Map.of("id", id, "login", loginOf(id), "type", "User", "contributions", 1))
				.toList()));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/collaborators/([^/]+)/permission").matcher(path)).matches()
				&& !matcher.group(1).equals(ORGANIZATION)) {
			// A Customer's repository (Story 23.5): the owner, or an account the published repository grants admin, is admin.
			String repository = matcher.group(1) + "/" + matcher.group(2);
			String login = java.net.URLDecoder.decode(matcher.group(3), StandardCharsets.UTF_8);
			Published published = published(matcher.group(1), matcher.group(2));
			String fallback = published != null && (loginOf(published.ownerId()).equals(login) || published.admin()) ? "admin"
					: "read";
			String permission = this.sourcePermissions.getOrDefault(repository, Map.of()).getOrDefault(login, fallback);
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("permission", permission, "role_name", permission,
					"user", Map.of("login", login))));
		}
		else if (method.equals("DELETE") && (matcher = Pattern.compile("/app/installations/(\\d+)").matcher(path)).matches()) {
			long id = Long.parseLong(matcher.group(1));
			if (this.mergeInstallations.remove(id) == null) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			this.removedInstallations.add(id);
			send(exchange, 204, "");
		}
		else if (method.equals("GET") && path.equals("/installation/repositories")) {
			String authorization = exchange.getRequestHeaders().getFirst("Authorization");
			Long id = authorization == null ? null : this.tokenInstallations.get(authorization.replaceFirst("^Bearer ", ""));
			MergeInstallation installation = id == null ? null : this.mergeInstallations.get(id);
			if (installation == null) {
				send(exchange, 401, "{\"message\":\"Bad credentials\"}");
				return;
			}
			List<Map<String, Object>> repositories;
			synchronized (installation.repositories) {
				repositories = List.copyOf(installation.repositories);
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("total_count", repositories.size(), "repositories",
					repositories)));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/contents/\\.github/workflows").matcher(path)).matches()) {
			// A Source Repository's workflows (SG-19), or a platform repository's, such as the runner's one workflow.
			// Each entry carries its blob SHA, as GitHub's contents API does, so two trees can be compared without a
			// byte of content (Story 23.9a); ref is a branch or a 40-hex commit.
			String ref = java.net.URLDecoder.decode(parameter(query, "ref", "main"), StandardCharsets.UTF_8);
			List<Map<String, Object>> files = new ArrayList<>();
			try (Repository git = repository(matcher.group(1), matcher.group(2)); RevWalk walk = new RevWalk(git)) {
				var head = git.resolve(ref.matches("[0-9a-f]{40}") ? ref : "refs/heads/" + ref);
				if (head != null && git.getObjectDatabase().has(head)) {
					try (TreeWalk tree = new TreeWalk(git)) {
						tree.addTree(walk.parseCommit(head).getTree());
						tree.setRecursive(true);
						while (tree.next()) {
							if (tree.getPathString().startsWith(".github/workflows/")) {
								files.add(Map.of("name", tree.getNameString(), "path", tree.getPathString(), "type", "file", "sha",
										tree.getObjectId(0).name()));
							}
						}
					}
				}
			}
			if (files.isEmpty()) {
				send(exchange, 404, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Not Found")));
				return;
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(files));
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/contents/(.+)").matcher(path)).matches()) {
			// One file at a branch or a commit, as the contents API shows it: its blob SHA and base64 content
			// (Story 23.4's accepted workflow blobs). A private organization repository hides it from a token
			// without contents read.
			boolean hidden = matcher.group(1).equals(ORGANIZATION) && isPrivate(matcher.group(2)) && !readsContents(exchange);
			String ref = java.net.URLDecoder.decode(parameter(query, "ref", "main"), StandardCharsets.UTF_8);
			String served = this.sourceFiles.get(matcher.group(1) + "/" + matcher.group(2) + ":" + matcher.group(3));
			Map<String, Object> file = hidden ? null
					: served != null ? servedFile(matcher.group(3), served) : file(matcher.group(1), matcher.group(2), ref, matcher.group(3));
			send(exchange, file == null ? 404 : 200,
					file == null ? "{\"message\":\"Not Found\"}" : GitHubHttp.JSON.writeValueAsString(file));
		}
		else if ((method.equals("GET") || method.equals("POST"))
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/pulls").matcher(path)).matches()
				&& !matcher.group(1).equals(ORGANIZATION)) {
			String repository = matcher.group(1) + "/" + matcher.group(2);
			Map<Integer, Map<String, String>> pulls = this.sourcePulls.computeIfAbsent(repository,
					name -> Collections.synchronizedMap(new LinkedHashMap<>()));
			if (method.equals("GET")) {
				String head = parameter(query, "head", "");
				String branch = java.net.URLDecoder.decode(head, StandardCharsets.UTF_8);
				branch = branch.substring(branch.indexOf(':') + 1);
				List<Map<String, Object>> open = new ArrayList<>();
				synchronized (pulls) {
					for (var entry : pulls.entrySet()) {
						if (entry.getValue().get("head").equals(branch) && !"true".equals(entry.getValue().get("merged"))) {
							open.add(Map.of("number", entry.getKey(), "html_url", "https://github.com/" + repository + "/pull/"
									+ entry.getKey()));
						}
					}
				}
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(open));
				return;
			}
			int number = pulls.size() + 1;
			pulls.put(number, new java.util.concurrent.ConcurrentHashMap<>(Map.of("head", body.path("head").asString(), "base",
					body.path("base").asString(), "merged", "false")));
			send(exchange, 201, GitHubHttp.JSON.writeValueAsString(Map.of("number", number, "html_url",
					"https://github.com/" + repository + "/pull/" + number)));
		}
		else if (method.equals("PUT")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/pulls/(\\d+)/merge").matcher(path)).matches()
				&& !matcher.group(1).equals(ORGANIZATION)) {
			String repository = matcher.group(1) + "/" + matcher.group(2);
			Map<String, String> pull = this.sourcePulls.getOrDefault(repository, Map.of()).get(Integer.parseInt(matcher.group(3)));
			Integer refusal = this.sourceMergeRefusal;
			if (pull == null) {
				send(exchange, 404, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Not Found")));
				return;
			}
			if (refusal != null) {
				send(exchange, refusal, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Repository rule violations found")));
				return;
			}
			try (Repository git = repository(matcher.group(1), matcher.group(2)); RevWalk walk = new RevWalk(git);
					org.eclipse.jgit.lib.ObjectInserter inserter = git.newObjectInserter()) {
				RevCommit base = walk.parseCommit(git.resolve("refs/heads/" + pull.get("base")));
				RevCommit head = walk.parseCommit(git.resolve("refs/heads/" + pull.get("head")));
				if (!head.name().equals(body.path("sha").asString())) {
					send(exchange, 409, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Head branch was modified")));
					return;
				}
				org.eclipse.jgit.merge.ThreeWayMerger merger = org.eclipse.jgit.merge.MergeStrategy.RECURSIVE.newMerger(git, true);
				if (!merger.merge(base, head)) {
					send(exchange, 405, GitHubHttp.JSON.writeValueAsString(Map.of("message", "Pull Request is not mergeable")));
					return;
				}
				org.eclipse.jgit.lib.CommitBuilder commit = new org.eclipse.jgit.lib.CommitBuilder();
				commit.setTreeId(merger.getResultTreeId());
				commit.setParentIds(base, head);
				org.eclipse.jgit.lib.PersonIdent bot = new org.eclipse.jgit.lib.PersonIdent("vibefix-merge[bot]", "bot@example.test");
				commit.setAuthor(bot);
				commit.setCommitter(bot);
				commit.setMessage(body.path("commit_title").asString("Merge"));
				var merged = inserter.insert(commit);
				inserter.flush();
				org.eclipse.jgit.lib.RefUpdate update = git.updateRef("refs/heads/" + pull.get("base"));
				update.setNewObjectId(merged);
				update.setExpectedOldObjectId(base);
				update.update();
				pull.put("merged", "true");
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("sha", merged.name(), "merged", true)));
			}
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/pulls/(\\d+)").matcher(path)).matches()
				&& !matcher.group(1).equals(ORGANIZATION)) {
			Map<String, String> pull = this.sourcePulls.getOrDefault(matcher.group(1) + "/" + matcher.group(2), Map.of())
				.get(Integer.parseInt(matcher.group(3)));
			send(exchange, pull == null ? 404 : 200, GitHubHttp.JSON.writeValueAsString(pull == null ? Map.of("message", "Not Found")
					: Map.of("number", Integer.parseInt(matcher.group(3)), "merged", "true".equals(pull.get("merged")))));
		}
		else if (method.equals("DELETE")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/git/refs/heads/(.+)").matcher(path)).matches()
				&& !matcher.group(1).equals(ORGANIZATION)) {
			try (Repository git = repository(matcher.group(1), matcher.group(2))) {
				org.eclipse.jgit.lib.RefUpdate delete = git.updateRef("refs/heads/" + matcher.group(3));
				delete.setForceUpdate(true);
				var result = delete.delete();
				send(exchange, result == org.eclipse.jgit.lib.RefUpdate.Result.NO_CHANGE ? 422 : 204, "");
			}
		}
		else if (method.equals("DELETE") && path.equals("/installation/token")) {
			int status = this.revocationStatus;
			if (status == 204) {
				this.revoked.incrementAndGet();
				String authorization = exchange.getRequestHeaders().getFirst("Authorization");
				this.revokedTokens.add(authorization == null ? "" : authorization.replaceFirst("^Bearer ", ""));
			}
			send(exchange, status, status == 204 ? "" : "{\"message\":\"Server Error\"}");
		}
		else if (method.equals("GET") && path.equals("/app")) {
			// Each App reads its own registration: the Source App's JWT gets the Source App's (Story 23.5).
			Long issuer = issuerOf(exchange.getRequestHeaders().getFirst("Authorization"));
			send(exchange, 200, issuer != null && issuer == SOURCE_APP ? this.sourceApp : this.app);
		}
		else if (method.equals("GET") && path.equals("/app/hook/config")) {
			// Each App reads its own webhook (Story 24.5a).
			String config = sourceJwt(exchange) ? this.sourceHookConfig : this.hookConfig;
			send(exchange, config == null ? 404 : 200, config == null ? "{\"message\":\"Not Found\"}" : config);
		}
		else if (method.equals("GET") && path.equals("/app/hook/deliveries")) {
			int size = Integer.parseInt(parameter(query, "per_page", "30"));
			int from = Integer.parseInt(parameter(query, "cursor", "0"));
			List<Map<String, Object>> listed = sourceJwt(exchange) ? this.sourceDeliveries : this.deliveries;
			List<Map<String, Object>> page;
			int total;
			synchronized (listed) {
				total = listed.size();
				page = List.copyOf(listed.subList(Math.min(from, total), Math.min(from + size, total)));
			}
			String next = from + size < total
					? "<" + apiUrl() + "/app/hook/deliveries?per_page=" + size + "&cursor=" + (from + size) + ">; rel=\"next\""
					: null;
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(page), next);
		}
		else if (method.equals("POST") && (matcher = Pattern.compile("/app/hook/deliveries/(\\d+)/attempts").matcher(path)).matches()) {
			(sourceJwt(exchange) ? this.sourceRedelivered : this.redelivered).add(Long.parseLong(matcher.group(1)));
			send(exchange, 202, "{}");
		}
		else if (method.equals("GET") && path.equals("/app/installations/" + INSTALLATION)) {
			send(exchange, 200, "{\"id\":" + INSTALLATION + ",\"repository_selection\":\"" + this.repositorySelection + "\"}");
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION)) {
			send(exchange, 200, "{\"login\":\"" + ORGANIZATION
					+ "\",\"two_factor_requirement_enabled\":true,\"default_repository_permission\":\"none\","
					+ "\"members_can_fork_private_repositories\":" + this.membersCanForkPrivateRepositories + "}");
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION + "/actions/permissions")) {
			send(exchange, 200, "{\"enabled_repositories\":\"" + this.actionsEnabled + "\",\"allowed_actions\":\""
					+ this.actionsAllowed + "\"}");
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION + "/actions/permissions/workflow")) {
			send(exchange, 200, "{\"default_workflow_permissions\":\"" + this.defaultWorkflowPermissions
					+ "\",\"can_approve_pull_request_reviews\":" + this.workflowsApprovePullRequests + "}");
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION + "/actions/permissions/repositories")) {
			List<Map<String, Object>> listed = new ArrayList<>();
			synchronized (this.actionsRepositories) {
				for (String name : this.actionsRepositories) {
					listed.add(Map.of("id", this.repositories.getOrDefault(name, 0L), "name", name, "full_name",
							ORGANIZATION + "/" + name));
				}
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("total_count", listed.size(), "repositories", listed)));
		}
		else if (method.equals("POST") && path.equals("/orgs/" + ORGANIZATION + "/repos")) {
			String name = body.path("name").asString();
			Git.init().setBare(true).setInitialBranch("main")
				.setDirectory(this.gitRoot.resolve(ORGANIZATION).resolve(name + ".git").toFile()).call().close();
			long id = this.ids.incrementAndGet();
			this.repositories.put(name, id);
			// As GitHub records them: public unless asked, the features on and forking allowed unless turned off.
			Map<String, Object> shown = Collections.synchronizedMap(new LinkedHashMap<>());
			shown.put("private", body.path("private").asBoolean(false));
			for (String feature : List.of("has_wiki", "has_issues", "has_projects", "has_discussions")) {
				shown.put(feature, body.path(feature).asBoolean(true));
			}
			// GitHub's create takes no allow_forking: a private repository follows the organization's setting.
			shown.put("allow_forking", !Boolean.TRUE.equals(shown.get("private")) || this.membersCanForkPrivateRepositories);
			this.settings.put(name, shown);
			send(exchange, 201, organizationRepository(name, id));
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/actions/permissions").matcher(path)).matches()) {
			String name = matcher.group(1);
			if (!this.repositories.containsKey(name)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			// The organization's policy decides: "selected" enables only the repositories it lists.
			boolean enabled = "all".equals(this.actionsEnabled) || ("selected".equals(this.actionsEnabled)
					&& this.actionsRepositories.stream().anyMatch(name::equalsIgnoreCase));
			send(exchange, 200, enabled ? "{\"enabled\":true,\"allowed_actions\":\"" + this.actionsAllowed + "\"}"
					: "{\"enabled\":false}");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/git/matching-refs/(heads|tags)").matcher(path))
					.matches()) {
			List<Map<String, Object>> refs = new ArrayList<>();
			try (Repository repository = repository(ORGANIZATION, matcher.group(1))) {
				for (org.eclipse.jgit.lib.Ref ref : repository.getRefDatabase().getRefsByPrefix("refs/" + matcher.group(2) + "/")) {
					refs.add(Map.of("ref", ref.getName(), "object", Map.of("sha", ref.getObjectId().name())));
				}
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(refs));
		}
		else if ((matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/collaborators/([^/]+)/permission").matcher(path))
			.matches()) {
			String permission = collaboratorsOf(matcher.group(1)).getOrDefault(matcher.group(2), "none");
			send(exchange, 200, "{\"permission\":\"" + permission + "\",\"role_name\":\"" + permission + "\"}");
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION + "/outside_collaborators")) {
			List<Map<String, Object>> list = new ArrayList<>();
			if (query != null && query.contains("filter=2fa_disabled")) {
				this.withoutTwoFactor.forEach(login -> list.add(user(login)));
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(list));
		}
		else if (method.equals("GET") && path.equals("/orgs/" + ORGANIZATION + "/members")) {
			boolean admins = query != null && query.contains("role=admin");
			List<Map<String, String>> list = new ArrayList<>();
			(admins ? this.owners : this.members).forEach(login -> list.add(Map.of("login", login)));
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(list));
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/orgs/" + ORGANIZATION + "/members/([^/]+)").matcher(path))
			.matches()) {
			send(exchange, this.members.contains(matcher.group(1)) ? 204 : 404, "");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/collaborators").matcher(path))
			.matches()) {
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(collaboratorsOf(matcher.group(1)).entrySet()
				.stream()
				.map(collaborator -> {
					Map<String, Object> user = user(collaborator.getKey());
					user.put("role_name", collaborator.getValue());
					return user;
				})
				.toList()));
		}
		else if ((matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/collaborators/([^/]+)").matcher(path)).matches()) {
			Map<String, String> collaborators = collaboratorsOf(matcher.group(1));
			Map<String, String> invitations = invitationsOf(matcher.group(1));
			String login = matcher.group(2);
			String permission = body.path("permission").asString("").equals("push") ? "write" : "read";
			if (method.equals("DELETE")) {
				collaborators.remove(login);
				send(exchange, 204, "");
			}
			else if (!method.equals("GET") && this.members.contains(login) && !collaborators.containsKey(login)) {
				// An organization member is added at once: 204 without an invitation.
				collaborators.put(login, permission);
				send(exchange, 204, "");
			}
			else if (method.equals("GET")) {
				send(exchange, collaborators.containsKey(login) ? 204 : 404, "");
			}
			else if (collaborators.containsKey(login)) {
				collaborators.put(login, permission);
				send(exchange, 204, "");
			}
			else {
				// A pending invitation keeps the permission it was sent with.
				invitations.putIfAbsent(login, permission);
				send(exchange, 201, "{\"id\":1}");
			}
		}
		else if (method.equals("DELETE")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/invitations/(\\d+)").matcher(path)).matches()) {
			Map<String, String> invitations = invitationsOf(matcher.group(1));
			String login = this.invitationIds.remove(Long.parseLong(matcher.group(2)));
			if (login != null) {
				invitations.remove(login);
			}
			send(exchange, 204, "");
		}
		else if (method.equals("DELETE") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)").matcher(path)).matches()) {
			this.repositories.remove(matcher.group(1));
			this.deleted.add(matcher.group(1));
			send(exchange, 204, "");
		}
		else if ((matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/invitations").matcher(path)).matches()) {
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(invitationsOf(matcher.group(1)).entrySet()
				.stream()
				.map(invitation -> Map.of("id", invitationId(invitation.getKey()), "invitee", Map.of("login", invitation.getKey()),
						"permissions", invitation.getValue()))
				.toList()));
		}
		else if (method.equals("POST") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls").matcher(path))
			.matches()) {
			int number = this.pullNumbers.incrementAndGet();
			this.pulls.computeIfAbsent(matcher.group(1), name -> Collections.synchronizedMap(new LinkedHashMap<>()))
				.put(number, "vibefix-dev-platform[bot]");
			this.pullHeads.computeIfAbsent(matcher.group(1), name -> Collections.synchronizedMap(new LinkedHashMap<>()))
				.put(number, body.path("head").asString());
			this.pullTitles.put(matcher.group(1) + "#" + number, body.path("title").asString(""));
			send(exchange, 201, "{\"number\":" + number + "}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls").matcher(path))
			.matches() && query != null && query.contains("head=")) {
			String head = java.net.URLDecoder.decode(parameter(query, "head", ""), StandardCharsets.UTF_8);
			String branch = head.substring(head.indexOf(':') + 1);
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(this.pullHeads.getOrDefault(matcher.group(1), Map.of()).entrySet()
				.stream()
				.filter(pull -> pull.getValue().equals(branch))
				.map(pull -> Map.of("number", pull.getKey(), "head", Map.of("ref", pull.getValue())))
				.toList()));
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls").matcher(path))
			.matches()) {
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(this.pulls.getOrDefault(matcher.group(1), Map.of()).entrySet()
				.stream()
				.map(pull -> Map.of("number", pull.getKey(), "user", user(pull.getValue())))
				.toList()));
		}
		else if (method.equals("PUT")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls/(\\d+)/merge").matcher(path)).matches()) {
			String repository = matcher.group(1);
			int number = Integer.parseInt(matcher.group(2));
			String head = this.pullHeads.getOrDefault(repository, Map.of()).get(number);
			if (head == null || this.mergedPulls.contains(repository + "#" + number)) {
				send(exchange, 405, "{\"message\":\"Pull Request is not mergeable\"}");
				return;
			}
			Integer refusal = this.mergeRefusals.get(repository);
			if (refusal != null) {
				send(exchange, refusal, GitHubHttp.JSON.writeValueAsString(Map.of("message",
						refusal == 405 ? "Pull Request is not mergeable" : "Validation Failed")));
				return;
			}
			try (Repository git = repository(ORGANIZATION, repository)) {
				var tip = git.resolve("refs/heads/" + head);
				if (tip == null || !tip.name().equals(body.path("sha").asString())) {
					send(exchange, 409, "{\"message\":\"Head branch was modified\"}");
					return;
				}
				// The default branch takes the handed-over commit, as a merge would bring it in.
				org.eclipse.jgit.lib.RefUpdate update = git.updateRef("refs/heads/main");
				update.setNewObjectId(tip);
				update.forceUpdate();
			}
			this.mergedPulls.add(repository + "#" + number);
			this.mergeCommits.put(repository + "#" + number, body.path("sha").asString());
			this.pulls.getOrDefault(repository, new LinkedHashMap<>()).remove(number);
			send(exchange, 200, "{\"merged\":true}");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls/(\\d+)").matcher(path)).matches()) {
			String pull = matcher.group(1) + "#" + matcher.group(2);
			boolean merged = this.mergedPulls.contains(pull);
			boolean closed = merged || this.closedPulls.contains(pull);
			Map<String, Object> shown = new LinkedHashMap<>();
			shown.put("number", Integer.parseInt(matcher.group(2)));
			shown.put("merged", merged);
			shown.put("state", closed ? "closed" : "open");
			shown.put("title", this.pullTitles.getOrDefault(pull, ""));
			if (merged) {
				// GitHub names the commit the merge left on the base branch, and when. A pull request a test marked
				// merged by hand, with no merge here, names the default branch's head.
				String commit = this.mergeCommits.get(pull);
				if (!this.mergedWithoutCommit.contains(pull)) {
					shown.put("merge_commit_sha", commit != null ? commit : head(ORGANIZATION, matcher.group(1), "main"));
				}
				shown.put("merged_at", MERGED_AT);
			}
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(shown));
		}
		else if (method.equals("PATCH")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/pulls/(\\d+)").matcher(path)).matches()) {
			String pull = matcher.group(1) + "#" + matcher.group(2);
			if (body.path("title").isString()) {
				this.pullTitles.put(pull, body.path("title").asString());
			}
			if ("closed".equals(body.path("state").asString(""))) {
				this.pulls.getOrDefault(matcher.group(1), new LinkedHashMap<>()).remove(Integer.parseInt(matcher.group(2)));
				this.closedPulls.add(pull);
			}
			boolean closed = this.mergedPulls.contains(pull) || this.closedPulls.contains(pull);
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("state", closed ? "closed" : "open", "title",
					this.pullTitles.getOrDefault(pull, ""))));
		}
		else if ((matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/issues/(\\d+)/comments").matcher(path))
			.matches()) {
			// A pull request's conversation, as GitHub's issue comments API serves it.
			List<String> comments = this.pullComments.computeIfAbsent(matcher.group(1) + "#" + matcher.group(2),
					pull -> Collections.synchronizedList(new ArrayList<>()));
			if (method.equals("POST")) {
				comments.add(body.path("body").asString(""));
				send(exchange, 201, GitHubHttp.JSON.writeValueAsString(Map.of("id", this.ids.incrementAndGet(), "body",
						body.path("body").asString(""))));
			}
			else {
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(List.copyOf(comments).stream()
					.map(comment -> Map.of("body", comment))
					.toList()));
			}
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/events").matcher(path))
			.matches()) {
			// An entry is an actor's login, a PushEvent of theirs, or "{type}:{login}" for another event type.
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(this.eventActors.getOrDefault(matcher.group(1), List.of())
				.stream()
				.map(entry -> entry.contains(":")
						? Map.of("type", entry.substring(0, entry.indexOf(':')), "actor",
								Map.of("login", entry.substring(entry.indexOf(':') + 1)))
						: Map.of("type", "PushEvent", "actor", Map.of("login", entry)))
				.toList()));
		}
		else if ((matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)").matcher(path)).matches()) {
			// A private repository is hidden from a token that reads neither its metadata nor its contents, and every
			// repository from a token narrowed to others (Story 23.6a).
			Long id = isPrivate(matcher.group(1)) && !readsMetadata(exchange) ? null : this.repositories.get(matcher.group(1));
			if (id != null && method.equals("GET") && !reaches(exchange, id)) {
				id = null;
			}
			send(exchange, id == null ? 404 : 200, id == null ? "{\"message\":\"Not Found\"}"
					: organizationRepository(matcher.group(1), id));
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repositories/(\\d+)").matcher(path)).matches()) {
			long id = Long.parseLong(matcher.group(1));
			Published repository = this.published.get(id);
			String platform = organizationRepositoryName(id);
			boolean reached = reaches(exchange, id);
			if (repository == null && platform != null && reached && (!isPrivate(platform) || readsMetadata(exchange))) {
				// An organization repository by its ID, as the Actions dispatch reads its target (Story 23.4).
				send(exchange, 200, organizationRepository(platform, id));
				return;
			}
			// A private one shows to a token that reads its metadata, as the Source App's dispatch reads its target (Story 23.6a).
			boolean visible = repository != null && reached && (repository.publicRepository() || readsMetadata(exchange));
			send(exchange, visible ? 200 : 404, visible ? repository.json() : "{\"message\":\"Not Found\"}");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/compare/([0-9a-f]{40})\\.\\.\\.(.+)").matcher(path)).matches()) {
			try (Repository repository = repository(matcher.group(1), matcher.group(2)); RevWalk walk = new RevWalk(repository)) {
				var base = repository.resolve(matcher.group(3));
				var head = repository.resolve("refs/heads/" + matcher.group(4));
				if (head == null && matcher.group(4).matches("[0-9a-f]{40}")) {
					head = repository.resolve(matcher.group(4));
				}
				if (base == null || head == null || !repository.getObjectDatabase().has(base)
						|| !repository.getObjectDatabase().has(head)) {
					send(exchange, 404, "{\"message\":\"Not Found\"}");
					return;
				}
				walk.markStart(walk.parseCommit(head));
				walk.markUninteresting(walk.parseCommit(base));
				List<Map<String, Object>> commits = new ArrayList<>();
				for (RevCommit commit : walk) {
					Map<String, Object> entry = new LinkedHashMap<>();
					entry.put("sha", commit.name());
					entry.put("commit", Map.of("message", commit.getFullMessage()));
					Long user = this.userIds.get(commit.getAuthorIdent().getEmailAddress());
					entry.put("author", user == null ? null : Map.of("id", user, "login", commit.getAuthorIdent().getName()));
					commits.add(0, entry);
				}
				List<Map<String, String>> files = new ArrayList<>();
				try (RevWalk trees = new RevWalk(repository); DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
					diff.setRepository(repository);
					for (DiffEntry change : diff.scan(trees.parseCommit(base).getTree(), trees.parseCommit(head).getTree())) {
						files.add(Map.of("filename",
								change.getChangeType() == DiffEntry.ChangeType.DELETE ? change.getOldPath() : change.getNewPath()));
					}
				}
				// As GitHub does, the list stops at 300 files, in path order: what sorts later is not shown.
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("ahead_by", commits.size(), "total_commits",
						commits.size(), "commits", commits, "files", files.subList(0, Math.min(files.size(), COMPARE_FILES)))));
			}
		}
		else if (method.equals("PUT")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/contents/([^/]+)").matcher(path)).matches()) {
			// The first commit of an empty platform repository (R87, Story 26.7), by the contents endpoint: GitHub stamps
			// its own time on it, whatever date is asked (Spike S7 part A), so two repositories seeded alike hold two
			// commits. A repository that already has a commit needs the file's sha, which the platform never sends.
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !writesContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name)) {
				if (git.resolve("refs/heads/main") != null) {
					send(exchange, 422, "{\"message\":\"Invalid request.\\n\\n\\\"sha\\\" wasn't supplied.\"}");
					return;
				}
				java.time.Instant stamped = this.contentsHonourDates
						? java.time.Instant.parse(body.path("committer").path("date").asString())
						: SEED_EPOCH.plusSeconds(this.contentCommits.incrementAndGet());
				org.eclipse.jgit.lib.ObjectId made;
				org.eclipse.jgit.lib.ObjectId tree;
				try (org.eclipse.jgit.lib.ObjectInserter inserter = git.newObjectInserter()) {
					org.eclipse.jgit.lib.ObjectId blob = inserter.insert(org.eclipse.jgit.lib.Constants.OBJ_BLOB,
							java.util.Base64.getDecoder().decode(body.path("content").asString()));
					org.eclipse.jgit.lib.TreeFormatter entries = new org.eclipse.jgit.lib.TreeFormatter();
					entries.append(matcher.group(2), org.eclipse.jgit.lib.FileMode.REGULAR_FILE, blob);
					tree = inserter.insert(entries);
					org.eclipse.jgit.lib.CommitBuilder commit = new org.eclipse.jgit.lib.CommitBuilder();
					commit.setTreeId(tree);
					commit.setAuthor(person(body.path("author"), stamped));
					commit.setCommitter(person(body.path("committer"), stamped));
					commit.setMessage(body.path("message").asString());
					made = inserter.insert(commit);
					inserter.flush();
				}
				org.eclipse.jgit.lib.RefUpdate update = git.updateRef("refs/heads/main");
				update.setNewObjectId(made);
				update.update();
				send(exchange, 201, GitHubHttp.JSON.writeValueAsString(Map.of("content", Map.of("path", matcher.group(2)),
						"commit", commitJson(git, made))));
			}
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/zipball/([0-9a-f]{40})").matcher(path)).matches()) {
			// The archive of a repository at a commit: GitHub answers a redirect to an address of its download host,
			// which opens with no credential for a few minutes (Spike S7 part C). Nothing is served at that address here.
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !readsContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name)) {
				if (!git.getObjectDatabase().has(org.eclipse.jgit.lib.ObjectId.fromString(matcher.group(2)))) {
					send(exchange, 404, "{\"message\":\"Not Found\"}");
					return;
				}
			}
			Integer refusal = this.archiveRefusal;
			if (refusal != null) {
				send(exchange, refusal, "{\"message\":\"Server Error\"}");
				return;
			}
			if (!this.archiveWithoutAddress) {
				exchange.getResponseHeaders().add("Location", this.archiveAddress != null ? this.archiveAddress
						: archiveAddress(name, matcher.group(2)));
			}
			send(exchange, this.archiveRedirect, "");
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/commits").matcher(path)).matches()) {
			// The commits reachable from sha, newest first, of one path when path is given (Story 26.8). As GitHub and
			// git do for a path, the walk follows one parent of a merge whose tree holds the same files there.
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !readsContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			String from = java.net.URLDecoder.decode(parameter(query, "sha", "main"), StandardCharsets.UTF_8);
			String folder = java.net.URLDecoder.decode(parameter(query, "path", ""), StandardCharsets.UTF_8);
			int size = Integer.parseInt(parameter(query, "per_page", "30"));
			int page = Integer.parseInt(parameter(query, "page", "1"));
			try (Repository git = repository(ORGANIZATION, name); RevWalk walk = new RevWalk(git)) {
				var start = git.resolve(from.matches("[0-9a-f]{40}") ? from : "refs/heads/" + from);
				if (start == null || !git.getObjectDatabase().has(start)) {
					send(exchange, 404, "{\"message\":\"Not Found\"}");
					return;
				}
				walk.markStart(walk.parseCommit(start));
				if (!folder.isEmpty()) {
					walk.setTreeFilter(org.eclipse.jgit.treewalk.filter.AndTreeFilter.create(
							org.eclipse.jgit.treewalk.filter.PathFilterGroup.createFromStrings(folder),
							org.eclipse.jgit.treewalk.filter.TreeFilter.ANY_DIFF));
				}
				List<Map<String, Object>> commits = new ArrayList<>();
				int skipped = 0;
				for (RevCommit commit : walk) {
					if (skipped < (page - 1) * size) {
						skipped++;
						continue;
					}
					if (commits.size() == size) {
						break;
					}
					// A walk of one path rewrites the parents it follows, so they are named for a whole history only.
					List<Map<String, String>> parents = new ArrayList<>();
					if (folder.isEmpty()) {
						for (RevCommit parent : commit.getParents()) {
							parents.add(Map.of("sha", parent.name()));
						}
					}
					commits.add(Map.of("sha", commit.name(), "parents", parents));
				}
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(commits));
			}
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/commits/([0-9a-f]{40})")
			.matcher(path)).matches()) {
			// One commit with the files it changed against its first parent, as GitHub shows a commit (Story 26.8).
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !readsContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name); RevWalk walk = new RevWalk(git);
					DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
				org.eclipse.jgit.lib.ObjectId wanted = org.eclipse.jgit.lib.ObjectId.fromString(matcher.group(2));
				if (!git.getObjectDatabase().has(wanted)) {
					send(exchange, 404, "{\"message\":\"Not Found\"}");
					return;
				}
				RevCommit commit = walk.parseCommit(wanted);
				diff.setRepository(git);
				List<Map<String, String>> files = new ArrayList<>();
				for (DiffEntry change : diff.scan(
						commit.getParentCount() == 0 ? null : walk.parseCommit(commit.getParent(0)).getTree(), commit.getTree())) {
					files.add(Map.of("filename",
							change.getChangeType() == DiffEntry.ChangeType.DELETE ? change.getOldPath() : change.getNewPath()));
				}
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("sha", commit.name(), "files",
						files.subList(0, Math.min(files.size(), COMPARE_FILES)))));
			}
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/git/commits/([0-9a-f]{40})")
			.matcher(path)).matches()) {
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !readsContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name)) {
				org.eclipse.jgit.lib.ObjectId commit = org.eclipse.jgit.lib.ObjectId.fromString(matcher.group(2));
				if (!git.getObjectDatabase().has(commit)) {
					send(exchange, 404, "{\"message\":\"Not Found\"}");
					return;
				}
				send(exchange, 200, GitHubHttp.JSON.writeValueAsString(commitJson(git, commit)));
			}
		}
		else if (method.equals("POST")
				&& (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/git/commits").matcher(path)).matches()) {
			// The Git database's commit: every value as asked, so the same values give the same commit in another
			// repository; an empty repository is refused, as GitHub refuses it (Spike S7 part A).
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !writesContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name)) {
				if (git.getRefDatabase().getRefsByPrefix("refs/").isEmpty()) {
					send(exchange, 409, "{\"message\":\"Git Repository is empty.\"}");
					return;
				}
				org.eclipse.jgit.lib.ObjectId tree = org.eclipse.jgit.lib.ObjectId.fromString(body.path("tree").asString());
				if (!git.getObjectDatabase().has(tree)) {
					send(exchange, 422, "{\"message\":\"Tree SHA does not exist\"}");
					return;
				}
				org.eclipse.jgit.lib.CommitBuilder commit = new org.eclipse.jgit.lib.CommitBuilder();
				commit.setTreeId(tree);
				for (JsonNode parent : body.path("parents")) {
					commit.addParentId(org.eclipse.jgit.lib.ObjectId.fromString(parent.asString()));
				}
				// A GitHub that changes a value, as a signature would: the commit made is another one.
				long shift = this.gitCommitsDiffer ? 1 : 0;
				commit.setAuthor(person(body.path("author"),
						java.time.Instant.parse(body.path("author").path("date").asString())));
				commit.setCommitter(person(body.path("committer"),
						java.time.Instant.parse(body.path("committer").path("date").asString()).plusSeconds(shift)));
				commit.setMessage(body.path("message").asString());
				org.eclipse.jgit.lib.ObjectId made;
				try (org.eclipse.jgit.lib.ObjectInserter inserter = git.newObjectInserter()) {
					made = inserter.insert(commit);
					inserter.flush();
				}
				send(exchange, 201, GitHubHttp.JSON.writeValueAsString(commitJson(git, made)));
			}
		}
		else if (method.equals("PATCH") && (matcher = Pattern.compile("/repos/" + ORGANIZATION + "/([^/]+)/git/refs/heads/(.+)")
			.matcher(path)).matches()) {
			// A branch moved to a commit: only forward, unless forced.
			String name = matcher.group(1);
			Long id = this.repositories.get(name);
			if (id == null || !reaches(exchange, id) || !writesContents(exchange)) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			try (Repository git = repository(ORGANIZATION, name)) {
				org.eclipse.jgit.lib.ObjectId target = org.eclipse.jgit.lib.ObjectId.fromString(body.path("sha").asString());
				if (git.resolve("refs/heads/" + matcher.group(2)) == null || !git.getObjectDatabase().has(target)) {
					send(exchange, 422, "{\"message\":\"Reference does not exist\"}");
					return;
				}
				org.eclipse.jgit.lib.RefUpdate update = git.updateRef("refs/heads/" + matcher.group(2));
				update.setNewObjectId(target);
				update.setForceUpdate(body.path("force").asBoolean(false));
				org.eclipse.jgit.lib.RefUpdate.Result result = update.update();
				boolean moved = result == org.eclipse.jgit.lib.RefUpdate.Result.FORCED
						|| result == org.eclipse.jgit.lib.RefUpdate.Result.FAST_FORWARD
						|| result == org.eclipse.jgit.lib.RefUpdate.Result.NO_CHANGE;
				send(exchange, moved ? 200 : 422, moved
						? "{\"ref\":\"refs/heads/" + matcher.group(2) + "\",\"object\":{\"type\":\"commit\",\"sha\":\""
								+ target.getName() + "\"}}"
						: "{\"message\":\"Update is not a fast forward\"}");
			}
		}
		else if (method.equals("GET")
				&& (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)/git/ref/heads/(.+)").matcher(path)).matches()) {
			// A branch's ref (branchHead): the Source Repository's default branch J7 copies, or the Working
			// Repository's that a handover reads. A private repository hides it from a token without contents read.
			boolean hidden = matcher.group(1).equals(ORGANIZATION) && isPrivate(matcher.group(2)) && !readsContents(exchange);
			String head = !hidden && Files.isDirectory(this.gitRoot.resolve(matcher.group(1)).resolve(matcher.group(2) + ".git"))
					? head(matcher.group(1), matcher.group(2), matcher.group(3)) : null;
			send(exchange, head == null ? 404 : 200, head == null ? "{\"message\":\"Not Found\"}"
					: "{\"ref\":\"refs/heads/" + matcher.group(3) + "\",\"object\":{\"type\":\"commit\",\"sha\":\"" + head
							+ "\"}}");
		}
		else if (method.equals("GET") && (matcher = Pattern.compile("/repos/([^/]+)/([^/]+)").matcher(path)).matches()) {
			Published found = published(matcher.group(1), matcher.group(2));
			// Hidden from a token narrowed to other repositories (Story 23.6a).
			Published repository = found != null && reaches(exchange, found.id()) ? found : null;
			send(exchange, repository == null ? 404 : 200, repository == null ? "{\"message\":\"Not Found\"}" : repository.json());
		}
		else {
			send(exchange, 404, "{\"message\":\"Not Found\",\"path\":\"" + path + (query == null ? "" : "?" + query) + "\"}");
		}
	}

	/** GitHub lists at most this many files of a compare, and says nothing of the rest. */
	static final int COMPARE_FILES = 300;

	long repositoryId(String name) {
		return this.repositories.get(name);
	}

	/** The invitee accepts, on every repository that invited them: a collaborator with the invitation's permission. */
	public void accept(String login) {
		synchronized (this.invitations) {
			this.invitations.forEach((repository, pending) -> {
				String permission = pending.remove(login);
				if (permission != null) {
					collaboratorsOf(repository).put(login, permission);
				}
			});
		}
	}

	/** The invitee declines, on every repository that invited them: no invitation is left, and no collaborator. */
	public void decline(String login) {
		synchronized (this.invitations) {
			this.invitations.values().forEach(pending -> pending.remove(login));
		}
	}

	/** The collaborator leaves the repository. */
	public void leave(String repository, String login) {
		collaboratorsOf(repository).remove(login);
	}

	/** Requests answered 502, as GitHub down: each a prefix of {@code "METHOD /path"}. */
	public final java.util.Set<String> unavailable = Collections.synchronizedSet(new java.util.HashSet<>());

	/** What {@code DELETE /installation/token} answers: 204, or a failure a test asks for. */
	public volatile int revocationStatus = 204;

	/** The tokens {@code DELETE /installation/token} revoked, in order. */
	public final List<String> revokedTokens = Collections.synchronizedList(new ArrayList<>());

	/** The value of the {@code n}-th installation token of {@link #INSTALLATION}. */
	public volatile java.util.function.IntFunction<String> tokenFormat = n -> "ghs_stubtoken_" + n + "_d41d8cd98f";

	/** GitHub Actions OIDC's key set, served at {@code /.well-known/jwks} when a test names this stub the issuer. */
	public volatile String jwks;

	/**
	 * GitHub Actions runs by ID, as {@code GET /repos/{owner}/{name}/actions/runs/{id}} shows them: each dispatch
	 * adds one, queued, with its title from the workflow's {@code run-name} and the dispatching App's bot as its
	 * triggering actor. A test changes a run to show another one, or completes it ({@link #completeRun}).
	 */
	public final Map<Long, Map<String, Object>> runs = Collections.synchronizedMap(new LinkedHashMap<>());

	/** Whether a dispatch answers 200 with the run's ID ({@code return_run_details}) or 204, as GitHub once did. */
	public volatile boolean runDetails = true;

	/** Whether a workflow's run list shows none yet, as right after a dispatch GitHub has not queued. */
	public volatile boolean runsHidden;

	/** Which mint requests of {@link #INSTALLATION}, by their body, GitHub answers 500. */
	public volatile java.util.function.Predicate<JsonNode> mintRefused = body -> false;

	/**
	 * Each run's jobs, as {@code GET /repos/{owner}/{name}/actions/runs/{id}/jobs} lists them (Story 23.6a): a dispatch
	 * adds one, queued, with no steps and no runner; it gets a runner and steps once the run starts.
	 */
	public final Map<Long, List<Map<String, Object>>> runJobs = Collections.synchronizedMap(new LinkedHashMap<>());

	/** Each re-run run's first attempt as it was before the re-run, and its jobs. */
	private final Map<Long, Map<String, Object>> firstAttempts = Collections.synchronizedMap(new LinkedHashMap<>());

	private final Map<Long, List<Map<String, Object>>> firstAttemptJobs = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The query of each list of a workflow's runs, in order, as GitHub received it. */
	public final List<String> runListQueries = Collections.synchronizedList(new ArrayList<>());

	/**
	 * Someone re-runs the run on GitHub, as a Customer may on their own Actions: its latest attempt, which
	 * {@code /actions/runs/{id}} shows, starts again on a runner; its first attempt stays as it was.
	 */
	public void rerun(long id) {
		Map<String, Object> run = this.runs.get(id);
		synchronized (run) {
			this.firstAttempts.putIfAbsent(id, new LinkedHashMap<>(run));
		}
		List<Map<String, Object>> first = new ArrayList<>();
		jobsOf(id).forEach(job -> {
			synchronized (job) {
				first.add(new LinkedHashMap<>(job));
			}
		});
		this.firstAttemptJobs.putIfAbsent(id, first);
		run.put("run_attempt", ((Number) run.getOrDefault("run_attempt", 1)).intValue() + 1);
		run.put("status", "in_progress");
		run.put("conclusion", null);
		Map<String, Object> job = Collections.synchronizedMap(new LinkedHashMap<>());
		job.put("id", this.ids.incrementAndGet());
		job.put("run_id", id);
		job.put("name", run.get("name"));
		job.put("status", "in_progress");
		job.put("conclusion", null);
		onARunner(job);
		this.runJobs.put(id, Collections.synchronizedList(new ArrayList<>(List.of(job))));
	}

	/** The run starts: in progress, its job on a runner. */
	public void startRun(long id) {
		this.runs.get(id).put("status", "in_progress");
		jobsOf(id).forEach(job -> {
			job.put("status", "in_progress");
			onARunner(job);
		});
	}

	/** The run is over, with {@code conclusion}, its job having run on a runner. */
	public void completeRun(long id, String conclusion) {
		Map<String, Object> run = this.runs.get(id);
		run.put("status", "completed");
		run.put("conclusion", conclusion);
		jobsOf(id).forEach(job -> {
			job.put("status", "completed");
			job.put("conclusion", conclusion);
			onARunner(job);
		});
	}

	/**
	 * The {@code workflow_run} delivery GitHub sends for the run as it stands (Story 24.5a): {@code completed} once it
	 * completed, else {@code requested} or {@code in_progress}, with its ID, title, status and conclusion, the
	 * installation the App sends it for, and the repository it ran in.
	 */
	public byte[] workflowRun(long id, long installation) {
		Map<String, Object> run = this.runs.get(id);
		String status;
		Map<String, Object> shown = new LinkedHashMap<>();
		synchronized (run) {
			status = String.valueOf(run.get("status"));
			for (String field : List.of("id", "name", "path", "event", "head_branch", "head_sha", "status", "conclusion",
					"display_title", "triggering_actor", "html_url", "run_attempt")) {
				shown.put(field, run.get(field));
			}
		}
		String action = switch (status) {
			case "completed" -> "completed";
			case "in_progress" -> "in_progress";
			default -> "requested";
		};
		String repository = String.valueOf(run.get("repository_full_name"));
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("action", action);
		payload.put("workflow_run", shown);
		payload.put("repository", Map.of("full_name", repository, "name", repository.substring(repository.indexOf('/') + 1)));
		payload.put("installation", Map.of("id", installation));
		payload.put("sender", run.get("triggering_actor"));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/**
	 * The {@code push} delivery GitHub sends the Source App for {@code installation} (Story 24.6): a push to {@code ref}
	 * of the repository with {@code id}, as the stub shows it now (its name and default branch), the commit the ref
	 * points at after it ({@code after}, 40 zeros for a deleted ref), and the pushed commits, oldest first.
	 */
	public byte[] pushEvent(long installation, long id, String ref, String after, List<String> commits) {
		return pushEvent(installation, id, ref, after, commits, null, "main");
	}

	/**
	 * The same delivery, dated {@code pushedAt} in {@code repository.pushed_at} (epoch seconds, as GitHub dates a push;
	 * left out when null), its repository's default branch named {@code defaultBranch} (Story 24.6).
	 */
	public byte[] pushEvent(long installation, long id, String ref, String after, List<String> commits,
			@org.jspecify.annotations.Nullable Long pushedAt, String defaultBranch) {
		Map<String, Object> repository = new LinkedHashMap<>(repositoryPayload(id));
		repository.put("default_branch", defaultBranch);
		if (pushedAt != null) {
			repository.put("pushed_at", pushedAt);
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("ref", ref);
		payload.put("before", "0".repeat(40));
		payload.put("after", after);
		payload.put("created", false);
		payload.put("deleted", after.equals("0".repeat(40)));
		payload.put("forced", false);
		payload.put("commits", commits.stream().map(sha -> Map.of("id", sha, "message", "Lovable sync", "distinct", true))
			.toList());
		payload.put("head_commit", commits.isEmpty() ? null : Map.of("id", commits.getLast()));
		payload.put("repository", repository);
		payload.put("installation", Map.of("id", installation));
		payload.put("sender", Map.of("id", this.published.get(id).ownerId(), "login", this.published.get(id).owner()));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/**
	 * The {@code repository} delivery GitHub sends the Source App for {@code installation} (Story 24.6): {@code action}
	 * ({@code renamed}, {@code transferred}, {@code archived}, {@code deleted}, {@code privatized}, …) on the
	 * repository with {@code id}, as the stub shows it now.
	 */
	public byte[] repositoryEvent(String action, long installation, long id) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("action", action);
		payload.put("repository", repositoryPayload(id));
		payload.put("installation", Map.of("id", installation));
		payload.put("sender", Map.of("id", this.published.get(id).ownerId(), "login", this.published.get(id).owner()));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/**
	 * The {@code installation} delivery GitHub sends every App (Story 24.6): {@code action} ({@code deleted},
	 * {@code suspend}, {@code unsuspend}, {@code created}, …) on {@code installation}, listing no repository.
	 */
	public byte[] installationEvent(String action, long installation) {
		return installationEvent(action, installation, List.of());
	}

	/**
	 * The same delivery listing the repositories with {@code ids} in {@code repositories}, as the stub shows them now,
	 * as GitHub lists an installation's selection (Story 24.6).
	 */
	public byte[] installationEvent(String action, long installation, List<Long> ids) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("action", action);
		payload.put("installation", Map.of("id", installation, "repository_selection", "selected"));
		payload.put("repositories", listed(ids));
		payload.put("sender", Map.of("id", 1, "login", "lan-dev"));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/**
	 * The {@code installation_target} delivery GitHub sends every App when the account an installation is on is
	 * renamed (Story 24.6): {@code action} {@code renamed}, the account's new {@code login} and the one it had.
	 */
	public byte[] installationTargetEvent(String action, long installation, long accountId, String login, String from) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("action", action);
		payload.put("account", Map.of("id", accountId, "login", login, "type", "User"));
		payload.put("changes", Map.of("login", Map.of("from", from)));
		payload.put("target_type", "User");
		payload.put("installation", Map.of("id", installation));
		payload.put("sender", Map.of("id", accountId, "login", login));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/**
	 * The {@code installation_repositories} delivery GitHub sends every App (Story 24.6): {@code action} ({@code removed}
	 * or {@code added}) on {@code installation}, listing the repositories with {@code ids}, as the stub shows them now,
	 * as removed or added.
	 */
	public byte[] installationRepositoriesEvent(String action, long installation, List<Long> ids) {
		List<Map<String, Object>> repositories = listed(ids);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("action", action);
		payload.put("installation", Map.of("id", installation, "repository_selection", "selected"));
		payload.put("repository_selection", "selected");
		payload.put("repositories_added", "added".equals(action) ? repositories : List.of());
		payload.put("repositories_removed", "removed".equals(action) ? repositories : List.of());
		payload.put("sender", Map.of("id", 1, "login", "lan-dev"));
		return GitHubHttp.JSON.writeValueAsBytes(payload);
	}

	/** Repositories outside the organization as an installation delivery lists them, by ID and full name. */
	private List<Map<String, Object>> listed(List<Long> ids) {
		return ids.stream()
			.map(id -> Map.<String, Object>of("id", id, "full_name",
					this.published.get(id).owner() + "/" + this.published.get(id).name(), "private", true))
			.toList();
	}

	/** A repository outside the organization as a delivery names it: its ID, name, owner and default branch. */
	private Map<String, Object> repositoryPayload(long id) {
		Published repository = this.published.get(id);
		return Map.of("id", id, "name", repository.name(), "full_name", repository.owner() + "/" + repository.name(),
				"private", !repository.publicRepository(), "archived", repository.archived(), "default_branch", "main",
				"owner", Map.of("id", repository.ownerId(), "login", repository.owner()));
	}

	/** Whether the request carries a JWT the Source App issued (Story 23.5). */
	private static boolean sourceJwt(HttpExchange exchange) {
		Long issuer = issuerOf(exchange.getRequestHeaders().getFirst("Authorization"));
		return issuer != null && issuer == SOURCE_APP;
	}

	/**
	 * The run fails before any of its jobs starts, as GitHub ends a run whose account has no Actions minutes or spending
	 * left: the run and its job concluded {@code failure}, the job with no steps and no runner.
	 */
	public void failBeforeAnyJob(long id) {
		Map<String, Object> run = this.runs.get(id);
		run.put("status", "completed");
		run.put("conclusion", "failure");
		jobsOf(id).forEach(job -> {
			job.put("status", "completed");
			job.put("conclusion", "failure");
		});
	}

	private List<Map<String, Object>> jobsOf(long id) {
		List<Map<String, Object>> jobs = this.runJobs.get(id);
		if (jobs == null) {
			return List.of();
		}
		synchronized (jobs) {
			return List.copyOf(jobs);
		}
	}

	private static void onARunner(Map<String, Object> job) {
		job.put("runner_id", 1);
		job.put("runner_name", "GitHub Actions 1");
		job.put("steps", List.of(Map.of("name", "Set up job", "status", "completed", "conclusion", "success", "number", 1)));
	}

	/**
	 * The slug of the App whose installation token made the request: the Source App's for a token of one of its
	 * installations (Story 23.6a), the Platform App's for any other.
	 */
	private String slugOf(HttpExchange exchange) {
		String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		Long installation = authorization == null ? null : this.tokenInstallations.get(authorization.replaceFirst("^Bearer ", ""));
		MergeInstallation installed = installation == null ? null : this.mergeInstallations.get(installation);
		boolean source = installed != null && installed.appId != null && installed.appId == SOURCE_APP;
		return GitHubHttp.JSON.readTree(source ? this.sourceApp : this.app).path("slug").asString();
	}

	/**
	 * {@code POST /repos/{owner}/{name}/actions/workflows/{workflow}/dispatches}: a run of the workflow at the
	 * head of {@code ref}, titled as the published files' {@code run-name} titles it, and triggered by the bot of the App
	 * whose token dispatched it. 404 when the workflow is not on that branch, as GitHub answers.
	 */
	private void dispatch(HttpExchange exchange, String owner, String name, String workflow, JsonNode body)
			throws IOException {
		String ref = body.path("ref").asString("");
		String path = ".github/workflows/" + workflow;
		String head = Files.isDirectory(this.gitRoot.resolve(owner).resolve(name + ".git")) ? head(owner, name, ref) : null;
		if (head == null || file(owner, name, head, path) == null) {
			send(exchange, 404, "{\"message\":\"Not Found\"}");
			return;
		}
		JsonNode inputs = body.path("inputs");
		String stem = workflow.replaceFirst("\\.ya?ml$", "");
		String operation = inputs.path("operation").asString("");
		long id = this.ids.incrementAndGet();
		Map<String, Object> run = Collections.synchronizedMap(new LinkedHashMap<>());
		run.put("id", id);
		run.put("name", stem);
		run.put("path", path);
		run.put("event", "workflow_dispatch");
		run.put("head_branch", ref);
		run.put("head_sha", head);
		run.put("status", "queued");
		run.put("conclusion", null);
		run.put("display_title", stem + (operation.isEmpty() ? "" : " " + operation) + " "
				+ inputs.path("correlation").asString(""));
		run.put("triggering_actor", Map.of("login", slugOf(exchange) + "[bot]", "type", "Bot"));
		run.put("repository_full_name", owner + "/" + name);
		run.put("html_url", "https://github.com/" + owner + "/" + name + "/actions/runs/" + id);
		run.put("run_attempt", 1);
		run.put("inputs", GitHubHttp.JSON.convertValue(inputs, Map.class));
		Map<String, Object> job = Collections.synchronizedMap(new LinkedHashMap<>());
		job.put("id", this.ids.incrementAndGet());
		job.put("run_id", id);
		job.put("name", stem);
		job.put("status", "queued");
		job.put("conclusion", null);
		job.put("steps", List.of());
		job.put("runner_id", null);
		job.put("runner_name", null);
		this.runJobs.put(id, Collections.synchronizedList(new ArrayList<>(List.of(job))));
		this.runs.put(id, run);
		if (this.runDetails && body.path("return_run_details").asBoolean(false)) {
			send(exchange, 200, GitHubHttp.JSON.writeValueAsString(Map.of("workflow_run_id", id, "run_url",
					apiUrl() + "/repos/" + owner + "/" + name + "/actions/runs/" + id, "html_url", run.get("html_url"))));
		}
		else {
			send(exchange, 204, "");
		}
	}

	/**
	 * {@code path} at {@code ref} (a branch, or a 40-hex commit) as the contents API shows a file: its blob SHA
	 * and base64 content; none when there is no such file.
	 */
	private @org.jspecify.annotations.Nullable Map<String, Object> file(String owner, String name, String ref, String path)
			throws IOException {
		if (!Files.isDirectory(this.gitRoot.resolve(owner).resolve(name + ".git"))) {
			return null;
		}
		try (Repository repository = repository(owner, name); RevWalk walk = new RevWalk(repository)) {
			var commit = repository.resolve(ref.matches("[0-9a-f]{40}") ? ref : "refs/heads/" + ref);
			if (commit == null || !repository.getObjectDatabase().has(commit)) {
				return null;
			}
			try (TreeWalk tree = TreeWalk.forPath(repository, path, walk.parseCommit(commit).getTree())) {
				if (tree == null || tree.isSubtree()) {
					return null;
				}
				var blob = tree.getObjectId(0);
				byte[] bytes = repository.open(blob).getBytes();
				Map<String, Object> file = new LinkedHashMap<>();
				file.put("type", "file");
				file.put("name", path.substring(path.lastIndexOf('/') + 1));
				file.put("path", path);
				file.put("sha", blob.name());
				file.put("encoding", "base64");
				file.put("content", java.util.Base64.getMimeEncoder().encodeToString(bytes));
				return file;
			}
		}
	}

	/**
	 * Whether the request's JWT may read the installation: one of a known App answers only that App's JWT, as on
	 * GitHub, where another App's JWT finds nothing.
	 */
	private static boolean ownJwt(MergeInstallation installation, HttpExchange exchange) {
		Long app = installation.appId;
		if (app == null) {
			return true;
		}
		Long issuer = issuerOf(exchange.getRequestHeaders().getFirst("Authorization"));
		return issuer != null && issuer.longValue() == app.longValue();
	}

	/** A {@link #sourceFiles} file as the contents API shows it: GitHub's blob SHA of its exact bytes, and its content. */
	private static Map<String, Object> servedFile(String path, String content) {
		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		Map<String, Object> file = new LinkedHashMap<>();
		file.put("type", "file");
		file.put("name", path.substring(path.lastIndexOf('/') + 1));
		file.put("path", path);
		file.put("sha", blobSha(content));
		file.put("encoding", "base64");
		file.put("content", java.util.Base64.getMimeEncoder().encodeToString(bytes));
		return file;
	}

	/** GitHub numeric IDs of commit authors by email; an author missing here is unresolved, as on GitHub. */
	public final Map<String, Long> userIds = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * An installation the installation endpoints serve: the Platform App's own on the organization, and a Customer's
	 * of the Source App (Story 23.5). Its account, its selection, the permissions it accepted, and whether it is
	 * suspended. Tests change it to show a wider selection, a suspension, or a permission not accepted. The name is
	 * the retired Merge App's (Story 23.9b); renaming it reaches about forty call sites and is deferred work.
	 */
	public static final class MergeInstallation {

		public final long accountId;

		public final String accountLogin;

		/** {@code User} or {@code Organization}. */
		public volatile String accountType = "User";

		/** The App it belongs to, whose JWT alone reads it and mints its tokens; unset, any JWT reads it. */
		public volatile @org.jspecify.annotations.Nullable Long appId;

		public volatile boolean all;

		public volatile boolean suspended;

		/** The permissions it accepted: the Source App's by default (AD-10). */
		public final Map<String, String> permissions = Collections
			.synchronizedMap(new LinkedHashMap<>(Map.of("contents", "read", "metadata", "read", "actions", "write")));

		/** Each selected repository as GitHub lists it: {@code id}, {@code full_name}, {@code owner.id}. */
		public final List<Map<String, Object>> repositories = Collections.synchronizedList(new ArrayList<>());

		public MergeInstallation(long accountId, String accountLogin) {
			this.accountId = accountId;
			this.accountLogin = accountLogin;
		}

		/** Selects a repository. */
		public MergeInstallation repository(long id, String fullName, long ownerId) {
			this.repositories.add(Map.of("id", id, "full_name", fullName, "owner", Map.of("id", ownerId)));
			return this;
		}

		/** Deselects a repository. */
		public MergeInstallation deselect(long id) {
			this.repositories.removeIf(repository -> Long.valueOf(id).equals(((Number) repository.get("id")).longValue()));
			return this;
		}

		/** The installation as {@code GET /app/installations/{id}} and {@code GET /repos/{owner}/{name}/installation} show it. */
		Map<String, Object> json(long id) {
			Map<String, Object> json = new LinkedHashMap<>();
			json.put("id", id);
			json.put("account", Map.of("id", this.accountId, "login", this.accountLogin, "type", this.accountType));
			json.put("repository_selection", this.all ? "all" : "selected");
			json.put("suspended_at", this.suspended ? "2026-10-22T00:00:00Z" : "");
			synchronized (this.permissions) {
				json.put("permissions", Map.copyOf(this.permissions));
			}
			return json;
		}

	}

	/**
	 * The Source App's installation that reaches each repository outside the organization, by {@code owner/name} in
	 * lower case, as {@code GET /repos/{owner}/{name}/installation} finds it with the App's JWT (Story 23.5). The
	 * installation itself is in {@link #mergeInstallations}.
	 */
	public final Map<String, Long> repositoryInstallations = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * Each account's permission on a repository outside the organization, by {@code owner/name} and login, as the
	 * collaborator-permission endpoint reads it (Story 23.5). Unlisted, the repository's owner and an account the
	 * published repository grants admin read {@code admin}, anyone else {@code read}.
	 */
	public final Map<String, Map<String, String>> sourcePermissions = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * Files of repositories outside the organization served by the contents API before their git data, by
	 * {@code owner/name:path}, with GitHub's blob SHA of their bytes: the Customer's {@code vibefix.yml} (Story 23.5).
	 */
	public final Map<String, String> sourceFiles = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * The contributors of repositories outside the organization, by {@code owner/name}, as GitHub numeric IDs (Story
	 * 23.5b): an empty list answers 204 (an empty repository), and a repository not listed here answers 404.
	 */
	public final Map<String, List<Long>> contributors = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * Repositories renamed or transferred, by their old {@code owner/name} in lower case, to their ID: the Source
	 * App's lookup by the old name answers 301 to {@code /repositories/{id}/installation} (Story 23.5b).
	 */
	public final Map<String, Long> movedRepositories = Collections.synchronizedMap(new LinkedHashMap<>());

	/**
	 * The Source App installed on exactly one repository: its installation, selecting it, reaches it, and only the
	 * Source App's JWT ({@link #SOURCE_APP}) reads it.
	 */
	public long installSource(String owner, String name, long repositoryId, long ownerId) {
		long installation = this.ids.incrementAndGet();
		MergeInstallation installed = new MergeInstallation(ownerId, owner).repository(repositoryId, owner + "/" + name, ownerId);
		installed.appId = SOURCE_APP;
		this.mergeInstallations.put(installation, installed);
		this.repositoryInstallations.put((owner + "/" + name).toLowerCase(java.util.Locale.ROOT), installation);
		return installation;
	}

	/**
	 * Pull requests on repositories outside the organization, a Customer's Source Repository among them
	 * (Story 8.8): by {@code owner/name}, each number's {@code head}, {@code base}, and {@code merged}.
	 */
	public final Map<String, Map<Integer, Map<String, String>>> sourcePulls = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The status a merge on a repository outside the organization answers instead, as a ruleset or an archive would. */
	public volatile Integer sourceMergeRefusal;

	/**
	 * Per organization repository, by name: the status a pull request merge answers instead of merging, such as
	 * 405 (not mergeable) or 422 (validation failed); never the 409 of a moved head branch, which the merge decides.
	 */
	public final Map<String, Integer> mergeRefusals = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The Source App's installations on Customers' accounts, by installation ID (the name is the retired App's). */
	public final Map<Long, MergeInstallation> mergeInstallations = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The installations removed through {@code DELETE /app/installations/{id}}. */
	public final List<Long> removedInstallations = Collections.synchronizedList(new ArrayList<>());

	/** Each installation token's installation. */
	private final Map<String, Long> tokenInstallations = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The {@code repository_ids} and {@code permissions} a token was minted with, or none for an unknown token. */
	public JsonNode grantOf(String token) {
		JsonNode grant = this.grants.get(token);
		return grant == null ? GitHubHttp.JSON.createObjectNode() : grant;
	}

	/** Every token minted from one Customer's installation, oldest first. */
	public List<String> tokensOf(long installationId) {
		synchronized (this.tokenInstallations) {
			return this.tokenInstallations.entrySet().stream().filter(entry -> entry.getValue() == installationId)
				.map(Map.Entry::getKey).toList();
		}
	}

	/** Merged pull requests, as {@code repository#number}. */
	public final java.util.Set<String> mergedPulls = Collections.synchronizedSet(new java.util.LinkedHashSet<>());

	/** Merged pull requests the stub shows with no merge commit, as {@code repository#number}. */
	public final java.util.Set<String> mergedWithoutCommit = Collections.synchronizedSet(new java.util.HashSet<>());

	/** The commit each merge left on the default branch, by {@code repository#number}. */
	private final Map<String, String> mergeCommits = new java.util.concurrent.ConcurrentHashMap<>();

	/** When the stub says a pull request was merged: a fixed time, so a test can tell it from the time of a record. */
	public static final String MERGED_AT = "2026-11-02T03:04:05Z";

	/** Per repository: each pull request's head branch, open or closed, by number. */
	public final Map<String, Map<Integer, String>> pullHeads = Collections.synchronizedMap(new LinkedHashMap<>());

	/** Each pull request the System opened, as {@code repository#number}, with its title now. */
	public final Map<String, String> pullTitles = Collections.synchronizedMap(new LinkedHashMap<>());

	/** The comments on each pull request's conversation, as {@code repository#number}, oldest first. */
	public final Map<String, List<String>> pullComments = Collections.synchronizedMap(new LinkedHashMap<>());

	private final AtomicInteger pullNumbers = new AtomicInteger(100);

	/** The repositories deleted, by name. */
	public final List<String> deleted = Collections.synchronizedList(new ArrayList<>());

	/** Invitation IDs by login, as the invitations list shows them. */
	private final Map<Long, String> invitationIds = Collections.synchronizedMap(new LinkedHashMap<>());

	private long invitationId(String login) {
		synchronized (this.invitationIds) {
			return this.invitationIds.entrySet()
				.stream()
				.filter(entry -> entry.getValue().equals(login))
				.map(Map.Entry::getKey)
				.findFirst()
				.orElseGet(() -> {
					long id = this.ids.incrementAndGet();
					this.invitationIds.put(id, login);
					return id;
				});
		}
	}

	/** The login of the GitHub account with this ID now. */
	public String loginOf(long id) {
		return this.logins.getOrDefault(id, "user-" + id);
	}

	/**
	 * The account with this ID renames itself on GitHub: its pending invitations, its collaborator places,
	 * its organization membership, and its two-factor listing follow it to the new login, as on GitHub.
	 */
	public void renameUser(long id, String login) {
		String old = loginOf(id);
		this.logins.put(id, login);
		synchronized (this.invitations) {
			this.invitations.values().forEach(pending -> move(pending, old, login));
		}
		synchronized (this.collaborators) {
			this.collaborators.values().forEach(placed -> move(placed, old, login));
		}
		synchronized (this.invitationIds) {
			this.invitationIds.replaceAll((invitation, invitee) -> invitee.equals(old) ? login : invitee);
		}
		if (this.members.remove(old)) {
			this.members.add(login);
		}
		if (this.withoutTwoFactor.remove(old.toLowerCase(java.util.Locale.ROOT))) {
			this.withoutTwoFactor.add(login.toLowerCase(java.util.Locale.ROOT));
		}
	}

	private static void move(Map<String, String> byLogin, String from, String to) {
		String value = byLogin.remove(from);
		if (value != null) {
			byLogin.put(to, value);
		}
	}

	/** A user as GitHub lists one: the login, and the ID of the account that carries it now, if any. */
	private Map<String, Object> user(String login) {
		Map<String, Object> user = new LinkedHashMap<>();
		user.put("login", login);
		Long id = idOf(login);
		if (id != null) {
			user.put("id", id);
		}
		return user;
	}

	private @org.jspecify.annotations.Nullable Long idOf(String login) {
		synchronized (this.logins) {
			for (Map.Entry<Long, String> entry : this.logins.entrySet()) {
				if (entry.getValue().equalsIgnoreCase(login)) {
					return entry.getKey();
				}
			}
		}
		Matcher matcher = Pattern.compile("user-(\\d+)", Pattern.CASE_INSENSITIVE).matcher(login);
		if (matcher.matches()) {
			long id = Long.parseLong(matcher.group(1));
			// Renamed away: the old login no longer names the account.
			return this.logins.containsKey(id) ? null : id;
		}
		return null;
	}

	/** A direct collaborator someone added outside vibefix. */
	public void addCollaborator(String repository, String login, String role) {
		collaboratorsOf(repository).put(login, role);
	}

	/** A pending invitation someone sent outside vibefix. */
	public void addInvitation(String repository, String login, String permission) {
		invitationsOf(repository).put(login, permission);
	}

	private Map<String, String> collaboratorsOf(String repository) {
		return this.collaborators.computeIfAbsent(repository, name -> Collections.synchronizedMap(new LinkedHashMap<>()));
	}

	private Map<String, String> invitationsOf(String repository) {
		return this.invitations.computeIfAbsent(repository, name -> Collections.synchronizedMap(new LinkedHashMap<>()));
	}

	/** The {@code repository_ids} and {@code permissions} of the request's token, or none for another credential. */
	JsonNode grant(HttpExchange exchange) {
		String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		JsonNode grant = authorization == null ? null : this.grants.get(authorization.replaceFirst("^Bearer ", ""));
		return grant == null ? GitHubHttp.JSON.createObjectNode() : grant;
	}

	/**
	 * Whether the request's credential reaches the repository: a token this stub minted with {@code repository_ids}
	 * reaches only those, as on GitHub (Story 23.6a); an unnarrowed one, a JWT, or a token of no installation here reaches
	 * any.
	 */
	private boolean reaches(HttpExchange exchange, long repositoryId) {
		JsonNode narrowed = grant(exchange).path("repository_ids");
		if (!narrowed.isArray() || narrowed.isEmpty()) {
			return true;
		}
		for (JsonNode id : narrowed) {
			if (id.asLong() == repositoryId) {
				return true;
			}
		}
		return false;
	}

	/** Whether the request's token reads contents, as a private repository's refs and pull requests need. */
	private boolean readsContents(HttpExchange exchange) {
		String contents = grant(exchange).path("permissions").path("contents").asString("");
		return contents.equals("read") || contents.equals("write");
	}

	/** Whether the request's token writes contents, as a commit or a moved branch needs. */
	private boolean writesContents(HttpExchange exchange) {
		return grant(exchange).path("permissions").path("contents").asString("").equals("write");
	}

	/**
	 * The time the contents endpoint stamps on the first commit it makes, one second later for each (Story 26.7): GitHub
	 * keeps no date it is asked for (Spike S7 part A), so two repositories seeded alike hold two commits.
	 */
	static final java.time.Instant SEED_EPOCH = java.time.Instant.parse("2026-12-22T00:00:00Z");

	private final AtomicInteger contentCommits = new AtomicInteger();

	/** Whether the contents endpoint keeps the date it is asked for, which GitHub does not: both seeds are then one commit. */
	public volatile boolean contentsHonourDates;

	/** Whether the Git database makes another commit than asked, as it would if GitHub signed it or changed a date. */
	public volatile boolean gitCommitsDiffer;

	private static org.eclipse.jgit.lib.PersonIdent person(JsonNode person, java.time.Instant when) {
		return new org.eclipse.jgit.lib.PersonIdent(person.path("name").asString(), person.path("email").asString(), when,
				java.time.ZoneOffset.UTC);
	}

	/** A commit as the contents and the Git database endpoints show it. */
	private static Map<String, Object> commitJson(Repository git, org.eclipse.jgit.lib.ObjectId id) throws IOException {
		try (RevWalk walk = new RevWalk(git)) {
			RevCommit commit = walk.parseCommit(id);
			Map<String, Object> shown = new LinkedHashMap<>();
			shown.put("sha", commit.getName());
			shown.put("tree", Map.of("sha", commit.getTree().getName()));
			List<Map<String, Object>> parents = new ArrayList<>();
			for (RevCommit parent : commit.getParents()) {
				parents.add(Map.of("sha", parent.getName()));
			}
			shown.put("parents", parents);
			shown.put("message", commit.getFullMessage());
			shown.put("author", personJson(commit.getAuthorIdent()));
			shown.put("committer", personJson(commit.getCommitterIdent()));
			shown.put("verification", Map.of("verified", false, "reason", "unsigned"));
			return shown;
		}
	}

	private static Map<String, Object> personJson(org.eclipse.jgit.lib.PersonIdent person) {
		return Map.of("name", person.getName(), "email", person.getEmailAddress(), "date",
				java.time.format.DateTimeFormatter.ISO_INSTANT.format(person.getWhenAsInstant()));
	}

	/** Whether the request's token reads metadata or contents, as reading a private repository needs. */
	private boolean readsMetadata(HttpExchange exchange) {
		String metadata = grant(exchange).path("permissions").path("metadata").asString("");
		return metadata.equals("read") || metadata.equals("write") || readsContents(exchange);
	}

	/** An organization repository as {@code GET /repos/{org}/{name}} shows it, with its settings. */
	private String organizationRepository(String name, long id) {
		Map<String, Object> shown = new LinkedHashMap<>();
		shown.put("id", id);
		shown.put("name", name);
		shown.put("full_name", ORGANIZATION + "/" + name);
		shown.put("default_branch", "main");
		shown.putAll(this.settings.getOrDefault(name, Map.of()));
		return GitHubHttp.JSON.writeValueAsString(shown);
	}

	/** A delivery as GitHub lists it: one attempt of one GUID. */
	static Map<String, Object> delivery(long id, String guid, String deliveredAt, String status) {
		return Map.of("id", id, "guid", guid, "delivered_at", deliveredAt, "status", status, "event", "push");
	}

	private static String parameter(String query, String name, String fallback) {
		if (query != null) {
			for (String pair : query.split("&")) {
				if (pair.startsWith(name + "=")) {
					return pair.substring(name.length() + 1);
				}
			}
		}
		return fallback;
	}

	static void send(HttpExchange exchange, int status, String body) throws IOException {
		send(exchange, status, body, null);
	}

	private static void send(HttpExchange exchange, int status, String body, String link) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		if (link != null) {
			exchange.getResponseHeaders().add("Link", link);
		}
		exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) {
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
		exchange.close();
	}

}
