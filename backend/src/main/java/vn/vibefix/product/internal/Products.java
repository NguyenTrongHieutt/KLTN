package vn.vibefix.product.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.audit.AuditActor;
import vn.vibefix.audit.AuditEntry;
import vn.vibefix.audit.AuditLog;
import vn.vibefix.audit.AuditObject;
import vn.vibefix.github.GitHubRepositories.RepositoryMetadata;
import vn.vibefix.product.AiTool;
import vn.vibefix.product.ProductDeleted;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.product.ProductLinks;
import vn.vibefix.product.internal.RepositoryChecks.Passed;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;
import vn.vibefix.shared.IdGenerator;
import vn.vibefix.shared.PersonalData;
import vn.vibefix.shared.RateLimitedException;

/**
 * A Customer's Products (FR-7, AD-49): the Product a Job Draft creates, with no repository, at most 5 a day (AD-34,
 * the brake on posting); the link of a repository after every repository check, the Source App, the published
 * workflow, and the three acknowledgments, with no scan (vibefix scans no code, Story 23.1); the list; one Product's
 * detail; and its deletion while no Job pins it (AD-24).
 */
@Component
class Products implements ProductDrafts {

	static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

	/**
	 * {@code vibefix.product.*}.
	 * @param noticeVersion the version of N-1, N-1b, and N-2 the link step must acknowledge
	 * @param perDay Products a Customer may create per Vietnam day, each with its Job Draft (AD-34 seed limit, R80)
	 */
	@ConfigurationProperties("vibefix.product")
	record ProductProperties(String noticeVersion, int perDay) {

		ProductProperties {
			if (noticeVersion == null || noticeVersion.isBlank()) {
				noticeVersion = "1.0";
			}
			if (perDay < 1) {
				perDay = 5;
			}
		}

	}

	/**
	 * A Product as its row holds it. A Product with no linked repository (AD-49) has none of the repository's values,
	 * no acknowledgment and no Source status: they are all present or all absent.
	 * @param repositoryId the linked repository's permanent GitHub ID; none while no repository is linked
	 * @param sourceStatus its last known Source App and workflow status (Story 23.5c); none while no repository is linked
	 * @param sourceCheckedAt when a check last found it; none since the status migration until a check reads it
	 * @param workflowBlob the accepted {@code vibefix.yml} blob the file matched, while {@code READY}
	 */
	record Product(UUID id, UUID customerId, String name, String description, @Nullable String demoUrl, List<AiTool> tools,
			@Nullable Long repositoryId, @Nullable String repositoryFullName, @Nullable String repositoryOwnerType,
			@Nullable String defaultBranch, @Nullable String forkParent, @Nullable String noticeVersion,
			@Nullable Instant acknowledgedAt, Instant createdAt, SourceStatuses.@Nullable Status sourceStatus,
			@Nullable Instant sourceCheckedAt, @Nullable String workflowBlob) {

		/** Whether a GitHub repository is linked. */
		boolean linked() {
			return this.repositoryId != null;
		}

	}

	private static final String COLUMNS = """
			id, customer_account_id, name, description, demo_url, ai_tools, repository_github_id, repository_full_name,
			repository_owner_type, repository_default_branch, repository_fork_parent, copy_permission_version,
			acknowledged_at, created_at, source_status, source_checked_at, workflow_blob
			""";

	private final JdbcClient jdbc;

	private final RepositoryChecks checks;

	private final ProductProperties properties;

	private final AuditLog auditLog;

	private final PersonalData personalData;

	private final ApplicationEventPublisher events;

	private final IdGenerator ids;

	private final Clock clock;

	private final SourceAppBindings bindings;

	Products(JdbcClient jdbc, RepositoryChecks checks, ProductProperties properties, AuditLog auditLog,
			PersonalData personalData, ApplicationEventPublisher events, IdGenerator ids, Clock clock,
			SourceAppBindings bindings) {
		this.bindings = bindings;
		this.jdbc = jdbc;
		this.checks = checks;
		this.properties = properties;
		this.auditLog = auditLog;
		this.personalData = personalData;
		this.events = events;
		this.ids = ids;
		this.clock = clock;
	}

	/**
	 * The Product of a new Job Draft (AD-49, R73): the first step's answers and no repository, so none of the link
	 * step's statements either. The day's limit, which was the registration limit, is counted here (R80).
	 */
	@Override
	@Transactional
	public UUID create(UUID customerId, Details details) {
		Instant now = this.clock.instant();
		requireUnderLimit(customerId, now);
		UUID id = this.ids.newId();
		this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, demo_url, ai_tools, created_at,
				    source_status)
				VALUES (:id, :customer, :name, :description, :demo, CAST(:tools AS TEXT[]), :now, NULL)
				""")
			.param("id", id)
			.param("customer", customerId)
			.param("name", details.name().strip())
			.param("description", details.description().strip())
			.param("demo", demo(details.demoUrl()))
			.param("tools", tools(details.tools()))
			.param("now", Timestamp.from(now))
			.update();
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "product.created",
				AuditObject.of("product.product", id)));
		return id;
	}

	@Override
	@Transactional
	public UUID createFrom(UUID customerId, UUID sourceProductId) {
		UUID id = this.ids.newId();
		int created = this.jdbc.sql("""
				INSERT INTO product.product (id, customer_account_id, name, description, demo_url, ai_tools, created_at,
				    source_status)
				SELECT :id, customer_account_id, name, description, demo_url, ai_tools, :now, NULL
				FROM product.product
				WHERE id = :source AND customer_account_id = :customer AND deleted_at IS NULL
				""")
			.param("id", id)
			.param("source", sourceProductId)
			.param("customer", customerId)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		if (created == 0) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "product.created",
				AuditObject.of("product.product", id)));
		return id;
	}

	/**
	 * A Product an Administrator hid (FR-60) keeps the answers it was hidden with: the save is taken and changes
	 * nothing of it, so the Draft's own answers are still saved and the moderated text stays what was reported.
	 */
	@Override
	@Transactional
	public void update(UUID customerId, UUID productId, Details details) {
		int saved = this.jdbc.sql("""
				UPDATE product.product
				SET name = CASE WHEN hidden_at IS NULL THEN :name ELSE name END,
				    description = CASE WHEN hidden_at IS NULL THEN :description ELSE description END,
				    demo_url = CASE WHEN hidden_at IS NULL THEN :demo ELSE demo_url END,
				    ai_tools = CASE WHEN hidden_at IS NULL THEN CAST(:tools AS TEXT[]) ELSE ai_tools END
				WHERE id = :id AND customer_account_id = :customer AND deleted_at IS NULL
				""")
			.param("id", productId)
			.param("customer", customerId)
			.param("name", details.name().strip())
			.param("description", details.description().strip())
			.param("demo", demo(details.demoUrl()))
			.param("tools", tools(details.tools()))
			.update();
		if (saved == 0) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
	}

	/**
	 * Counts one more Product of the Customer's Vietnam day, in the caller's transaction. The count is the Customer's
	 * one row of {@code product.daily_creation}, which a deleted Product does not lower, and its row lock makes two
	 * requests at once count one after the other.
	 * @throws RateLimitedException {@code PRODUCT_LIMIT}, until the next Vietnam day
	 */
	private void requireUnderLimit(UUID customerId, Instant now) {
		LocalDate day = LocalDate.ofInstant(now, VIETNAM);
		int counted = this.jdbc.sql("""
				INSERT INTO product.daily_creation AS counted (customer_account_id, day, created)
				VALUES (:customer, :day, 1)
				ON CONFLICT (customer_account_id) DO UPDATE
				SET day = :day, created = CASE WHEN counted.day = :day THEN counted.created + 1 ELSE 1 END
				WHERE counted.day <> :day OR counted.created < :limit
				""")
			.param("customer", customerId)
			.param("day", java.sql.Date.valueOf(day))
			.param("limit", this.properties.perDay())
			.update();
		if (counted == 0) {
			throw new RateLimitedException(Duration.between(now, day.plusDays(1).atStartOfDay(VIETNAM).toInstant()),
					ProductReason.PRODUCT_LIMIT);
		}
	}

	private static @Nullable String demo(@Nullable String demoUrl) {
		return demoUrl == null || demoUrl.isBlank() ? null : demoUrl.strip();
	}

	private static String tools(Set<AiTool> tools) {
		return "{" + String.join(",", EnumSet.copyOf(tools).stream().map(Enum::name).toList()) + "}";
	}

	/**
	 * The link step's checks that read no GitHub (AD-49): the Product is the Customer's, live and with no repository,
	 * and every statement is of the current version. Takes no lock; {@link #recordLink} checks the repository again
	 * under the Product's lock.
	 * @throws ApiException {@code NOT_FOUND} for a Product that is not the Customer's; {@code GUARD_FAILED
	 * PRODUCT_HAS_REPOSITORY}; {@code VALIDATION NOTICE_REQUIRED}
	 */
	void requireLinkable(UUID customerId, UUID productId, ProductLinks.Link link) {
		requireUnlinked(customerId, productId, false);
		String version = this.properties.noticeVersion();
		if (!version.equals(link.publicNoticeVersion()) || !version.equals(link.copyPermissionVersion())
				|| !version.equals(link.detectionNoticeVersion())) {
			throw new ApiException(ErrorCode.VALIDATION, ProductReason.NOTICE_REQUIRED);
		}
	}

	/**
	 * Records a repository that passed every check, through the Source App and with the published workflow, as the
	 * Source Repository of the Customer's Product (AD-49's link step, which took over the registration's checks), in
	 * the caller's transaction, after the caller locked the Product's Job (AD-4: the Job row comes first). The Product's
	 * row is locked and checked again: two links of one Product at once run one after the other. The statements are
	 * recorded at the current version, which {@link #requireLinkable} checked; the status is {@code READY} with the blob
	 * the file matched, checked now (Story 23.5c); the draft's Source App binding becomes the Product's.
	 * @throws ApiException {@code NOT_FOUND}; {@code GUARD_FAILED PRODUCT_HAS_REPOSITORY}; {@code GUARD_FAILED
	 * REPO_ALREADY_LINKED} when another live Product took the repository meanwhile
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	ProductLinks.Linked recordLink(UUID customerId, UUID productId, Passed passed) {
		requireUnlinked(customerId, productId, true);
		Instant now = this.clock.instant();
		RepositoryMetadata repository = passed.repository();
		try {
			this.jdbc.sql("""
					UPDATE product.product
					SET repository_github_id = :repositoryId, repository_full_name = :fullName,
					    repository_owner_type = :ownerType, repository_default_branch = :branch,
					    repository_fork_parent = :parent, public_notice_version = :version,
					    copy_permission_version = :version, detection_notice_version = :version, acknowledged_at = :now,
					    source_status = 'READY', source_checked_at = :now, workflow_blob = :blob
					WHERE id = :id
					""")
				.param("id", productId)
				.param("repositoryId", repository.id())
				.param("fullName", repository.fullName())
				.param("ownerType", repository.ownerType())
				.param("branch", repository.defaultBranch())
				.param("parent", repository.forkParent())
				.param("version", this.properties.noticeVersion())
				.param("now", Timestamp.from(now))
				.param("blob", passed.workflowBlob())
				.update();
		}
		catch (DuplicateKeyException ex) {
			throw RepositoryChecks.refuse(ProductReason.REPO_ALREADY_LINKED, repository);
		}
		this.bindings.attach(passed.bound().bindingId(), productId, customerId, repository.id());
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "product.repository_linked",
				AuditObject.of("product.product", productId)));
		return new ProductLinks.Linked(productId, repository.fullName());
	}

	private void requireUnlinked(UUID customerId, UUID productId, boolean lock) {
		Boolean linked = this.jdbc.sql("""
				SELECT repository_github_id IS NOT NULL FROM product.product
				WHERE id = :id AND customer_account_id = :customer AND deleted_at IS NULL
				""" + (lock ? " FOR UPDATE" : ""))
			.param("id", productId)
			.param("customer", customerId)
			.query(Boolean.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		if (linked) {
			throw new ApiException(ErrorCode.GUARD_FAILED, ProductReason.PRODUCT_HAS_REPOSITORY);
		}
	}

	/**
	 * Deletes the Customer's Product (FR-7, AD-24): audited, every participant's data for it deleted, its Source App
	 * binding included, so the binding ends, and {@link ProductDeleted} published, in one transaction; the repository
	 * ID is free again. vibefix never uninstalls the Customer's Source App: CUS-4 tells them before and after how to
	 * deselect the repository or uninstall it (R23).
	 * @throws ApiException {@code NOT_FOUND} for a Product that is not the Customer's;
	 * {@code GUARD_FAILED PRODUCT_HAS_ACTIVE_JOB} while a Job pins it
	 */
	@Transactional
	void delete(UUID customerId, UUID productId) {
		this.jdbc.sql("""
				SELECT id FROM product.product
				WHERE id = :id AND customer_account_id = :customer AND deleted_at IS NULL FOR UPDATE
				""")
			.param("id", productId)
			.param("customer", customerId)
			.query(UUID.class)
			.optional()
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		boolean pinned = this.jdbc.sql("SELECT EXISTS (SELECT 1 FROM product.job_pin WHERE product_id = :id)")
			.param("id", productId)
			.query(Boolean.class)
			.single();
		if (pinned) {
			throw new ApiException(ErrorCode.GUARD_FAILED, ProductReason.PRODUCT_HAS_ACTIVE_JOB);
		}
		this.auditLog.record(AuditEntry.of(AuditActor.user(customerId), "product.deleted",
				AuditObject.of("product.product", productId)));
		this.personalData.deleteProduct(productId);
		this.events.publishEvent(new ProductDeleted(this.ids.newId(), productId, customerId));
	}

	/** The Customer's live Products, newest first. */
	@Transactional(readOnly = true)
	List<Product> list(UUID customerId) {
		return this.jdbc.sql("SELECT " + COLUMNS + """
				 FROM product.product WHERE customer_account_id = :customer AND deleted_at IS NULL
				ORDER BY created_at DESC, id
				""").param("customer", customerId).query(Products::product).list();
	}

	@Transactional(readOnly = true)
	Optional<Product> find(UUID productId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM product.product WHERE id = :id AND deleted_at IS NULL")
			.param("id", productId)
			.query(Products::product)
			.optional();
	}

	private static Product product(ResultSet rs, int n) throws SQLException {
		Array tools = rs.getArray("ai_tools");
		Timestamp acknowledged = rs.getTimestamp("acknowledged_at");
		Timestamp checked = rs.getTimestamp("source_checked_at");
		String status = rs.getString("source_status");
		return new Product(rs.getObject("id", UUID.class), rs.getObject("customer_account_id", UUID.class),
				rs.getString("name"), rs.getString("description"), rs.getString("demo_url"),
				Arrays.stream((String[]) tools.getArray()).map(AiTool::valueOf).toList(),
				rs.getObject("repository_github_id", Long.class), rs.getString("repository_full_name"),
				rs.getString("repository_owner_type"), rs.getString("repository_default_branch"),
				rs.getString("repository_fork_parent"), rs.getString("copy_permission_version"),
				acknowledged == null ? null : acknowledged.toInstant(), rs.getTimestamp("created_at").toInstant(),
				status == null ? null : SourceStatuses.Status.valueOf(status), checked == null ? null : checked.toInstant(),
				rs.getString("workflow_blob"));
	}

}
