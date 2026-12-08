package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.authz.JobContent;
import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.product.AiTool;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestPeople;

/**
 * AD-49, R73, R74, R78, R80, R90 (Story 26.1): a Job Draft creates its one Product, with no repository and no GitHub
 * account; both are written or neither; the day's limit counts Drafts; discarding the Draft is the Product's deletion;
 * a normal Job is published with no GitHub account.
 */
class JobDraftProductIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private Jobs jobs;

	private UUID lan;

	@BeforeEach
	void aCustomerWithNoGitHubAccountAndNoProduct() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		IdentityTestSupport.unlinkGitHub(this.jdbc, this.lan);
	}

	@Test
	void aDraftCreatesItsProductWithNoRepository() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", "[\"FILE\",\"CODE\"]")).andExpect(status().isCreated()));

		Map<String, Object> product = this.jdbc.sql("""
				SELECT p.id, p.customer_account_id, p.name, p.description, p.demo_url, array_to_string(p.ai_tools, ',') AS tools,
				       p.repository_github_id, p.repository_full_name, p.repository_owner_type, p.repository_default_branch,
				       p.public_notice_version, p.copy_permission_version, p.detection_notice_version, p.acknowledged_at,
				       p.source_status
				FROM product.product p JOIN job.job j ON j.product_id = p.id WHERE j.id = :job
				""").param("job", job).query().singleRow();
		assertThat(product.get("customer_account_id")).isEqualTo(this.lan);
		assertThat(product.get("name")).isEqualTo("Sổ đặt bàn");
		assertThat(product.get("description")).isEqualTo("Ứng dụng đặt bàn cho quán ăn");
		assertThat(product.get("demo_url")).isEqualTo("https://so-dat-ban.example");
		assertThat(product.get("tools")).isEqualTo("LOVABLE,CURSOR");
		assertThat(product).as("no repository, no statement of the link step, no Source status")
			.extractingByKeys("repository_github_id", "repository_full_name", "repository_owner_type",
					"repository_default_branch", "public_notice_version", "copy_permission_version",
					"detection_notice_version", "acknowledged_at", "source_status")
			.containsOnlyNulls();
		assertThat(this.jdbc.sql("SELECT count(*) FROM product.product WHERE customer_account_id = :lan")
			.param("lan", this.lan).query(Long.class).single()).isOne();
		assertThat(this.jdbc.sql("SELECT count(*) FROM audit.audit_entry WHERE action IN ('product.created', 'job.drafted')")
			.query(Long.class).single()).as("the Draft and its Product are both audited").isEqualTo(2);

		this.mvc.perform(get("/api/v1/jobs/{id}", job).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.productId").value(product.get("id").toString()))
			.andExpect(jsonPath("$.productName").value("Sổ đặt bàn"))
			.andExpect(jsonPath("$.state").value("DRAFT"))
			.andExpect(jsonPath("$.wantedObjects[0]").value("CODE"))
			.andExpect(jsonPath("$.wantedObjects[1]").value("FILE"))
			.andExpect(jsonPath("$.wantedObjects.length()").value(2));
		this.mvc.perform(get("/api/v1/products/{id}", product.get("id")).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Sổ đặt bàn"))
			.andExpect(jsonPath("$.repositoryFullName").doesNotExist())
			.andExpect(jsonPath("$.repositoryUrl").doesNotExist())
			.andExpect(jsonPath("$.sourceStatus").doesNotExist());
		this.mvc.perform(get("/api/v1/products").with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].repositoryFullName").doesNotExist());
	}

	@Test
	void aDraftThatAnswersNothingAboutWhatItWantsIsSaved() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null)).andExpect(status().isCreated()));

		this.mvc.perform(get("/api/v1/jobs/{id}", job).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.wantedObjects.length()").value(0));
	}

	@Test
	void aRefusedDraftLeavesNoProductAndARefusedProductNoDraft() throws Exception {
		// The Job's own rule fails: no Product is created for it.
		create(draft("Sổ đặt bàn", "[\"ASSESSMENT\",\"BUG_FIX\"]", null)).andExpect(status().is4xxClientError())
			.andExpect(jsonPath("$.reason").value("ASSESSMENT_ALONE"));
		// The Product's step fails: no Job is created for it.
		create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null).replace("\"tools\":[\"LOVABLE\",\"CURSOR\"]", "\"tools\":[]"))
			.andExpect(status().is4xxClientError());
		create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null).replace("https://so-dat-ban.example", "http://so-dat-ban.example"))
			.andExpect(status().is4xxClientError());
		create("""
				{"title":"Thêm thanh toán online","jobTypes":["BUG_FIX"],"skillIds":[]}
				""").andExpect(status().is4xxClientError());

		assertThat(products()).isZero();
		assertThat(jobs()).isZero();
	}

	@Test
	void theDatabaseRefusesASecondJobOnAProductAndAHalfLinkedProduct() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null)).andExpect(status().isCreated()));
		UUID product = productOf(job);

		assertThatThrownBy(() -> this.jdbc.sql("""
				INSERT INTO job.job (id, product_id, customer_account_id, state, title, job_types, created_at, updated_at)
				VALUES (:id, :product, :lan, 'DRAFT', 'Việc thứ hai', ARRAY['BUG_FIX'], :now, :now)
				""")
			.param("id", UUID.randomUUID())
			.param("product", product)
			.param("lan", this.lan)
			.param("now", Timestamp.from(this.clock.instant()))
			.update()).isInstanceOf(DuplicateKeyException.class).hasMessageContaining("job_product_idx");
		assertThatThrownBy(() -> this.jdbc.sql("""
				UPDATE product.product SET repository_github_id = 77, repository_full_name = 'lan/so-dat-ban' WHERE id = :id
				""").param("id", product).update()).hasMessageContaining("product_repository_link_check");
	}

	@Test
	void savingTheDraftSavesItsProductToo() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", "[\"CODE\"]")).andExpect(status().isCreated()));
		UUID product = productOf(job);

		this.mvc.perform(put("/api/v1/jobs/{id}", job).with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"product":{"name":"Sổ đặt bàn Quán Mây","description":"Đặt bàn và gọi món","tools":["V0"]},
					 "title":"Thêm thanh toán online","jobTypes":["NEW_FEATURE"],"skillIds":[],"wantedObjects":["LINK"]}
					"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.productId").value(product.toString()))
			.andExpect(jsonPath("$.productName").value("Sổ đặt bàn Quán Mây"))
			.andExpect(jsonPath("$.wantedObjects[0]").value("LINK"))
			.andExpect(jsonPath("$.wantedObjects.length()").value(1));

		Map<String, Object> saved = this.jdbc.sql("""
				SELECT name, description, demo_url, array_to_string(ai_tools, ',') AS tools FROM product.product WHERE id = :id
				""").param("id", product).query().singleRow();
		assertThat(saved.get("name")).isEqualTo("Sổ đặt bàn Quán Mây");
		assertThat(saved.get("description")).isEqualTo("Đặt bàn và gọi món");
		assertThat(saved.get("demo_url")).as("the demo address was removed").isNull();
		assertThat(saved.get("tools")).isEqualTo("V0");
		assertThat(products()).as("a save creates no second Product").isOne();
	}

	@Test
	void theSixthDraftOfADayIsRefusedAndCreatesNothing() throws Exception {
		for (int i = 1; i <= 5; i++) {
			create(draft("Sản phẩm " + i, "[\"BUG_FIX\"]", null)).andExpect(status().isCreated());
		}

		create(draft("Sản phẩm 6", "[\"BUG_FIX\"]", null)).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.reason").value("PRODUCT_LIMIT"));
		assertThat(products()).isEqualTo(5);
		assertThat(jobs()).isEqualTo(5);

		// Discarding a Draft gives no place back: the limit counts the Drafts created, not the ones that are left.
		UUID discarded = this.jdbc.sql("SELECT id FROM product.product WHERE customer_account_id = :lan AND name = 'Sản phẩm 1'")
			.param("lan", this.lan).query(UUID.class).single();
		this.mvc.perform(delete("/api/v1/products/{id}", discarded).with(as(this.lan)).with(csrf()))
			.andExpect(status().isNoContent());
		create(draft("Sản phẩm 6", "[\"BUG_FIX\"]", null)).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.reason").value("PRODUCT_LIMIT"));
		assertThat(products()).isEqualTo(4);
		// A refused Draft, by its own rule, counts nothing either way.
		create(draft("Sản phẩm 6", "[\"ASSESSMENT\",\"BUG_FIX\"]", null)).andExpect(status().is4xxClientError());

		this.clock.advance(Duration.ofDays(1));
		for (int i = 6; i <= 10; i++) {
			create(draft("Sản phẩm " + i, "[\"BUG_FIX\"]", null)).andExpect(status().isCreated());
		}
		create(draft("Sản phẩm 11", "[\"BUG_FIX\"]", null)).andExpect(status().isTooManyRequests());
		assertThat(products()).isEqualTo(9);
	}

	/**
	 * The Product is written before the Job in the one transaction: a failure of the Job's write takes the Product, its
	 * audit entry and its count of the day back with it.
	 */
	@Test
	void aJobThatCannotBeWrittenTakesItsProductBack() {
		ProductDrafts.Details product = new ProductDrafts.Details("Sổ đặt bàn", "Ứng dụng đặt bàn", Set.of(AiTool.LOVABLE),
				null);
		// A Draft no request can carry (the title is required): the write fails after the Product was created.
		Jobs.Draft broken = new Jobs.Draft(null, null, null, null, null, Set.of(JobType.BUG_FIX), List.of(), null, null,
				false, Set.of());

		assertThatThrownBy(() -> this.jobs.create(this.lan, product, broken)).isInstanceOf(NullPointerException.class);

		assertThat(products()).isZero();
		assertThat(jobs()).isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM product.daily_creation WHERE customer_account_id = :lan")
			.param("lan", this.lan).query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM audit.audit_entry WHERE action = 'product.created'")
			.query(Long.class).single()).isZero();
	}

	@Test
	void discardingTheDraftDeletesItWithItsProduct() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null)).andExpect(status().isCreated()));
		UUID product = productOf(job);
		UUID kept = jobId(create(draft("Ứng dụng khác", "[\"BUG_FIX\"]", null)).andExpect(status().isCreated()));

		// Only the Draft's Customer discards it: anyone else finds nothing, and nothing is deleted.
		UUID stranger = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.mvc.perform(delete("/api/v1/products/{id}", product).with(as(stranger)).with(csrf()))
			.andExpect(status().isNotFound());
		this.mvc.perform(delete("/api/v1/products/{id}", product).with(csrf())).andExpect(status().isUnauthorized());
		assertThat(products()).isEqualTo(2);

		this.mvc.perform(delete("/api/v1/products/{id}", product).with(as(this.lan)).with(csrf()))
			.andExpect(status().isNoContent());

		assertThat(this.jdbc.sql("SELECT count(*) FROM job.job WHERE id = :id").param("id", job).query(Long.class).single())
			.isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM product.product WHERE id = :id").param("id", product)
			.query(Long.class).single()).isZero();
		assertThat(this.jdbc.sql("SELECT count(*) FROM job.job WHERE id = :id").param("id", kept).query(Long.class).single())
			.as("another Draft and its Product stay").isOne();
		assertThat(products()).isOne();
	}

	@Test
	void aFollowUpOfAClosedJobRecordsItAndOffersItsRepositoryWithoutLinkingIt() throws Exception {
		UUID hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		UUID earlierProduct = JobContent.product(this.jdbc, this.lan, "Sổ đặt bàn");
		UUID earlier = JobContent.job(this.jdbc, earlierProduct, this.lan, hung, "Sửa lỗi đặt trùng bàn", JobContent.SIGNED,
				"CLOSED");

		UUID job = jobId(create(followUp(earlier)).andExpect(status().isCreated()));

		UUID product = productOf(job);
		assertThat(product).as("a new Product of its own").isNotEqualTo(earlierProduct);
		assertThat(this.jdbc.sql("SELECT continues_from_job_id FROM job.job WHERE id = :id").param("id", job)
			.query(UUID.class).single()).isEqualTo(earlier);
		assertThat(this.jdbc.sql("SELECT repository_full_name FROM product.product WHERE id = :id").param("id", product)
			.query(String.class).optional()).as("the repository is never copied (R75)").isEmpty();
		assertThat(this.jdbc.sql("SELECT created FROM product.daily_creation WHERE customer_account_id = :lan")
			.param("lan", this.lan).query(Integer.class).single()).as("the Customer's own Draft counts (R80)").isOne();

		this.mvc.perform(get("/api/v1/jobs/{id}", job).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuesFrom.jobId").value(earlier.toString()))
			.andExpect(jsonPath("$.continuesFrom.title").value("Sửa lỗi đặt trùng bàn"))
			.andExpect(jsonPath("$.continuesFrom.state").value("CLOSED"))
			.andExpect(jsonPath("$.continuesFrom.productId").value(earlierProduct.toString()))
			.andExpect(jsonPath("$.continuesFrom.productName").value("Sổ đặt bàn"))
			.andExpect(jsonPath("$.continuesFrom.repositoryUrl").value("https://github.com/matrix/san-pham"))
			.andExpect(jsonPath("$.continuedBy.length()").value(0));
		this.mvc.perform(get("/api/v1/jobs/{id}", earlier).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuesFrom").doesNotExist())
			.andExpect(jsonPath("$.continuedBy.length()").value(1))
			.andExpect(jsonPath("$.continuedBy[0].jobId").value(job.toString()))
			.andExpect(jsonPath("$.continuedBy[0].title").value("Thêm thanh toán online"))
			.andExpect(jsonPath("$.continuedBy[0].state").value("DRAFT"))
			.andExpect(jsonPath("$.continuedBy[0].productId").value(product.toString()))
			.andExpect(jsonPath("$.continuedBy[0].productName").value("Sổ đặt bàn tiếp"))
			.andExpect(jsonPath("$.continuedBy[0].repositoryUrl").doesNotExist());

		// Saving the Draft again keeps the continuation, even when the form names another Closed Job.
		UUID another = JobContent.job(this.jdbc, JobContent.product(this.jdbc, this.lan, "Ứng dụng khác"), this.lan, hung,
				"Việc khác", JobContent.SIGNED, "CLOSED");
		this.mvc.perform(put("/api/v1/jobs/{id}", job).with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(followUp(another)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuesFrom.jobId").value(earlier.toString()));
		assertThat(this.jdbc.sql("SELECT continues_from_job_id FROM job.job WHERE id = :id").param("id", job)
			.query(UUID.class).single()).isEqualTo(earlier);
	}

	@Test
	void onlyTheCustomersOwnClosedJobIsContinued() throws Exception {
		UUID hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		UUID draft = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", null)).andExpect(status().isCreated()));
		UUID active = JobContent.job(this.jdbc, JobContent.product(this.jdbc, this.lan, "Ứng dụng đang chạy"), this.lan, hung,
				"Việc đang chạy", JobContent.SIGNED, "ACTIVE");
		UUID cancelled = JobContent.job(this.jdbc, JobContent.product(this.jdbc, this.lan, "Ứng dụng đã hủy"), this.lan,
				hung, "Việc đã hủy", JobContent.SIGNED, "CANCELLED");
		UUID other = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID othersClosed = JobContent.job(this.jdbc, JobContent.product(this.jdbc, other, "Ứng dụng của người khác"), other,
				hung, "Việc của người khác", JobContent.SIGNED, "CLOSED");
		long products = products();

		for (UUID notClosed : List.of(draft, active, cancelled)) {
			create(followUp(notClosed)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.reason").value("JOB_NOT_CLOSED"));
		}
		create(followUp(othersClosed)).andExpect(status().isNotFound());
		create(followUp(UUID.randomUUID())).andExpect(status().isNotFound());
		UUID closed = JobContent.job(this.jdbc, JobContent.product(this.jdbc, this.lan, "Ứng dụng đã xong"), this.lan, hung,
				"Việc đã xong", JobContent.SIGNED, "CLOSED");
		this.mvc.perform(post("/api/v1/jobs").with(IdentityTestSupport.signedIn(this.sessions, hung, Role.MENTOR,
				this.clock.instant())).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(followUp(closed)))
			.andExpect(status().isNotFound());
		assertThat(this.jdbc.sql("SELECT count(*) FROM job.job WHERE continues_from_job_id = :id").param("id", closed)
			.query(Long.class).single()).as("only the Job's Customer continues it").isZero();

		assertThat(products()).as("a refused follow-up creates nothing").isEqualTo(products);
		assertThat(this.jdbc.sql("SELECT created FROM product.daily_creation WHERE customer_account_id = :lan")
			.param("lan", this.lan).query(Integer.class).single()).as("and counts nothing").isOne();
	}

	@Test
	void deletingEitherProductTakesItsJobOutOfTheContinuation() throws Exception {
		UUID hung = TestPeople.mentor(this.jdbc, "Đỗ Mạnh Hùng", List.of(TestPeople.REACT), "React");
		UUID earlierProduct = JobContent.draftProduct(this.jdbc, this.lan, "Sổ đặt bàn");
		UUID earlier = JobContent.job(this.jdbc, earlierProduct, this.lan, hung, "Sửa lỗi đặt trùng bàn", JobContent.SIGNED,
				"CLOSED");
		UUID first = jobId(create(followUp(earlier)).andExpect(status().isCreated()));
		UUID second = jobId(create(followUp(earlier)).andExpect(status().isCreated()));

		this.mvc.perform(get("/api/v1/jobs/{id}", first).with(as(this.lan)))
			.andExpect(jsonPath("$.continuesFrom.repositoryUrl").doesNotExist());
		this.mvc.perform(delete("/api/v1/products/{id}", productOf(first)).with(as(this.lan)).with(csrf()))
			.andExpect(status().isNoContent());
		this.mvc.perform(get("/api/v1/jobs/{id}", earlier).with(as(this.lan)))
			.andExpect(jsonPath("$.continuedBy.length()").value(1))
			.andExpect(jsonPath("$.continuedBy[0].jobId").value(second.toString()));

		this.mvc.perform(delete("/api/v1/products/{id}", earlierProduct).with(as(this.lan)).with(csrf()))
			.andExpect(status().isNoContent());
		assertThat(this.jdbc.sql("SELECT continues_from_job_id IS NULL FROM job.job WHERE id = :id").param("id", second)
			.query(Boolean.class).single()).as("NFR-10: the deleted Job is no longer named").isTrue();
		this.mvc.perform(get("/api/v1/jobs/{id}", second).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.continuesFrom").doesNotExist());
	}

	@Test
	void aNormalJobIsPublishedWithNoGitHubAccount() throws Exception {
		UUID job = jobId(create(draft("Sổ đặt bàn", "[\"BUG_FIX\"]", "[\"CODE\"]")).andExpect(status().isCreated()));

		this.mvc.perform(post("/api/v1/jobs/{id}/publish", job).with(as(this.lan)).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.state").value("OPEN"));

		assertThat(this.jdbc.sql("SELECT github_user_id FROM identity.account WHERE id = :id").param("id", this.lan)
			.query(Long.class).optional()).as("the Customer has no GitHub account").isEmpty();
	}

	private ResultActions create(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/jobs").with(as(this.lan)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private static UUID jobId(ResultActions created) throws Exception {
		return UUID.fromString(com.jayway.jsonpath.JsonPath.read(created.andReturn().getResponse().getContentAsString(), "$.id"));
	}

	/** A Draft with every answer J1 asks for, and its Product's first step. */
	private static String draft(String productName, String types, String wanted) {
		return """
				{"product":{"name":"%s","description":"Ứng dụng đặt bàn cho quán ăn","tools":["LOVABLE","CURSOR"],
				            "demoUrl":"https://so-dat-ban.example"},
				 "title":"Thêm thanh toán online","problem":"Khách chưa trả tiền trước được.",
				 "expected":"Khách trả tiền cọc khi đặt bàn.","appUsers":"Khách đặt bàn trên điện thoại.",
				 "jobTypes":%s,"skillIds":[],"budget":"FROM_2M_TO_5M","deadline":"2026-11-15"%s}
				""".formatted(productName, types, wanted == null ? "" : ",\"wantedObjects\":" + wanted);
	}

	/** "Đăng công việc tiếp nối": a Draft that continues {@code earlier}, with its own Product's answers. */
	private static String followUp(UUID earlier) {
		String body = draft("Sổ đặt bàn tiếp", "[\"BUG_FIX\"]", null).strip();
		return body.substring(0, body.length() - 1) + ",\"continuesFromJobId\":\"" + earlier + "\"}";
	}

	private UUID productOf(UUID job) {
		return this.jdbc.sql("SELECT product_id FROM job.job WHERE id = :id").param("id", job).query(UUID.class).single();
	}

	private long products() {
		return this.jdbc.sql("SELECT count(*) FROM product.product WHERE customer_account_id = :lan").param("lan", this.lan)
			.query(Long.class).single();
	}

	private long jobs() {
		return this.jdbc.sql("SELECT count(*) FROM job.job WHERE customer_account_id = :lan").param("lan", this.lan)
			.query(Long.class).single();
	}

	private RequestPostProcessor as(UUID account) {
		return IdentityTestSupport.signedIn(this.sessions, account, Role.CUSTOMER, this.clock.instant());
	}

}
