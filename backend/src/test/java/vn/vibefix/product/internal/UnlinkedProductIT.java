package vn.vibefix.product.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.product.AiTool;
import vn.vibefix.product.ProductDirectory;
import vn.vibefix.product.ProductDrafts;
import vn.vibefix.product.ProductSources;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.PersonalData;
import vn.vibefix.support.IntegrationTest;

/**
 * AD-49 (Story 26.1): a Product with no linked repository, as {@code product} serves it to its Customer and to the
 * other modules. Nothing reads GitHub for it: it has no Source to check, nobody is its contributor, and its Skills
 * come from the AI tools.
 */
class UnlinkedProductIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ProductDrafts drafts;

	@Autowired
	private ProductSources sources;

	@Autowired
	private ProductDirectory directory;

	@Autowired
	private PersonalData personalData;

	private UUID lan;

	private UUID product;

	@BeforeEach
	void aCustomerWithAProductThatHasNoRepository() {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.product = this.drafts.create(this.lan, new ProductDrafts.Details("  Sổ đặt bàn ", "Ứng dụng đặt bàn",
				Set.of(AiTool.LOVABLE), "  "));
	}

	@Test
	void otherModulesReadItAsAProductWithNoRepository() {
		ProductDirectory.ProductInfo info = this.directory.find(this.product).orElseThrow();
		assertThat(info.name()).isEqualTo("Sổ đặt bàn");
		assertThat(info.customerId()).isEqualTo(this.lan);
		assertThat(info.tools()).containsExactly("LOVABLE");
		assertThat(info.repositoryFullName()).isNull();
		assertThat(info.linked()).isFalse();

		assertThat(this.sources.registered(this.product)).as("no Source Repository is registered").isEmpty();
		assertThat(this.sources.contributors(this.product)).as("nobody is the contributor of a repository that is not linked")
			.isEqualTo(Optional.of(Set.of()));
		assertThatThrownBy(() -> this.sources.check(this.product)).isInstanceOf(ApiException.class);
	}

	@Test
	void itsCustomerReadsItAndFindsNoSourceToCheck() throws Exception {
		this.mvc.perform(get("/api/v1/products/{id}", this.product).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.name").value("Sổ đặt bàn"))
			.andExpect(jsonPath("$.demoUrl").doesNotExist())
			.andExpect(jsonPath("$.repositoryFullName").doesNotExist())
			.andExpect(jsonPath("$.sourceStatus").doesNotExist())
			.andExpect(jsonPath("$.sourceApp").doesNotExist());
		this.mvc.perform(post("/api/v1/products/{id}/source-check", this.product).with(as(this.lan)).with(csrf()))
			.andExpect(status().isNotFound());
		this.mvc.perform(get("/api/v1/products/{id}/skill-suggestions", this.product).with(as(this.lan)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$").isArray());
	}

	@Test
	void itsPersonalDataIsExportedWithNoRepositoryAndNoAcknowledgment() {
		assertThat(this.personalData.export(this.lan)).isNotEmpty();
	}

	@Test
	void aFollowUpsProductTakesItsAnswersAndNoRepository() {
		UUID followUp = this.drafts.createFrom(this.lan, this.product);

		assertThat(followUp).isNotEqualTo(this.product);
		Map<String, Object> row = this.jdbc.sql("""
				SELECT customer_account_id, name, description, array_to_string(ai_tools, ',') AS tools, repository_github_id,
				       source_status
				FROM product.product WHERE id = :id
				""").param("id", followUp).query().singleRow();
		assertThat(row.get("customer_account_id")).isEqualTo(this.lan);
		assertThat(row.get("name")).isEqualTo("Sổ đặt bàn");
		assertThat(row.get("description")).isEqualTo("Ứng dụng đặt bàn");
		assertThat(row.get("tools")).isEqualTo("LOVABLE");
		assertThat(row.get("repository_github_id")).isNull();
		assertThat(row.get("source_status")).isNull();

		UUID stranger = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		assertThatThrownBy(() -> this.drafts.createFrom(stranger, this.product)).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> this.drafts.update(stranger, this.product,
				new ProductDrafts.Details("Tên khác", "Mô tả khác", Set.of(AiTool.V0), null)))
			.isInstanceOf(ApiException.class);
		assertThat(this.jdbc.sql("SELECT name FROM product.product WHERE id = :id").param("id", this.product)
			.query(String.class).single()).as("a stranger's save changed nothing").isEqualTo("Sổ đặt bàn");
	}

	private RequestPostProcessor as(UUID account) {
		return IdentityTestSupport.signedIn(this.sessions, account, Role.CUSTOMER, this.clock.instant());
	}

}
