package vn.vibefix.chat.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;

import vn.vibefix.identity.internal.IdentityTestSupport;
import vn.vibefix.identity.internal.Role;
import vn.vibefix.job.JobTransitioned;
import vn.vibefix.support.IntegrationTest;
import vn.vibefix.support.TestFiles;
import vn.vibefix.support.TestPeople;

/**
 * FR-46, FR-3, AD-20: the Job Chat from J4, its history, and who reaches it. Since Story 24.4a nothing checks what a
 * message says: both Chats store it as written, and the Job's end rewrites none.
 */
class JobChatIT extends IntegrationTest {

	@Autowired
	private MockMvc mvc;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private SessionRepository<? extends Session> sessions;

	@Autowired
	private ChatListeners listeners;

	private UUID lan;

	private UUID hung;

	private UUID job;

	@BeforeEach
	void aJobThatReachedAgreement() throws Exception {
		this.lan = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.jdbc.sql("""
				INSERT INTO identity.profile (account_id, kind, display_name, contact_email, updated_at)
				VALUES (:id, 'INDIVIDUAL', 'Lan Nguyễn', 'lan@example.com', now())
				""").param("id", this.lan).update();
		UUID product = ChatTestSupport.product(this.jdbc, this.lan);
		this.job = ChatTestSupport.job(this.jdbc, product, this.lan, "OPEN", null, this.clock.instant());
		this.hung = ChatTestSupport.mentor(this.jdbc, "Đỗ Mạnh Hùng");
		UUID application = UUID.randomUUID();
		this.jdbc.sql("""
				INSERT INTO matching.application (id, job_id, product_id, customer_account_id, mentor_account_id, status,
				    price_vnd, timeline_days, approach, public_code_notice_version, submitted_at)
				VALUES (:id, :job, :product, :lan, :hung, 'SUBMITTED', 800000, 7, 'Cách làm', '1.0', :now)
				""")
			.param("id", application)
			.param("job", this.job)
			.param("product", product)
			.param("lan", this.lan)
			.param("hung", this.hung)
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/applications/" + application + "/select")
			.with(as(this.lan, Role.CUSTOMER)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"version\":1}")).andExpect(status().isOk());
		this.mvc.perform(post("/api/v1/mentor/jobs/" + this.job + "/nda").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"ndaVersion\":\"2.0\",\"commitEmailNoticeAcknowledged\":true}")).andExpect(status().isNoContent());
		await().atMost(Duration.ofSeconds(10)).until(() -> this.jdbc.sql("SELECT count(*) FROM chat.chat WHERE job_id = :job")
			.param("job", this.job).query(Long.class).single() == 2);
	}

	@Test
	void j4OpensTheChatTellsBothAndLetsTheMentorReadTheContact() throws Exception {
		await().atMost(Duration.ofSeconds(10)).until(() -> this.jdbc.sql("""
				SELECT count(*) FROM notification.notification WHERE type = 'chat.chat_opened' AND account_id IN (:lan, :hung)
				""").param("lan", this.lan).param("hung", this.hung).query(Long.class).single() == 2);
		this.mvc.perform(get("/api/v1/customers/" + this.lan + "/contact").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.contactEmail").value("lan@example.com"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.unread").value(false));
	}

	@Test
	void theTwoSidesTalkAndNobodyElseFindsTheChat() throws Exception {
		send(this.lan, Role.CUSTOMER, "Chào anh, mình bàn kế hoạch nhé", null).andExpect(status().isCreated())
			.andExpect(jsonPath("$.mine").value(true))
			.andExpect(jsonPath("$.author").value("Lan Nguyễn"));

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.unread").value(true));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(1))
			.andExpect(jsonPath("$.items[0].mine").value(false))
			.andExpect(jsonPath("$.items[0].body").value("Chào anh, mình bàn kế hoạch nhé"))
			.andExpect(jsonPath("$.hasOlder").value(false));
		this.mvc.perform(post("/api/v1/jobs/" + this.job + "/chat/read").with(as(this.hung, Role.MENTOR)).with(csrf()))
			.andExpect(status().isNoContent());
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.unread").value(false));
		assertThat(this.jdbc.sql("SELECT count(*) FROM notification.notification WHERE type LIKE 'chat.message%'")
			.query(Long.class).single()).as("a message sends no notification").isZero();

		UUID other = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		UUID student = IdentityTestSupport.insertAccount(this.jdbc, Role.STUDENT, null);
		UUID admin = IdentityTestSupport.insertAccount(this.jdbc, Role.ADMINISTRATOR, null);
		UUID otherMentor = ChatTestSupport.mentor(this.jdbc, "Phạm Thu Hà");
		for (RequestPostProcessor outsider : List.of(as(other, Role.CUSTOMER), as(student, Role.STUDENT),
				as(admin, Role.ADMINISTRATOR), as(otherMentor, Role.MENTOR))) {
			this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages").with(outsider)).andExpect(status().isNotFound());
		}
		send(other, Role.CUSTOMER, "Xin chào", null).andExpect(status().isNotFound());
	}

	/**
	 * Story 24.4a: a credential-like text is stored and shown exactly as typed in either Chat, with no warning and no
	 * masked count, and the choice an older client still sends ({@code sensitive}, in the JSON or the form) is ignored.
	 */
	@Test
	void aCredentialLikeTextIsStoredAndShownAsTypedInBothChats() throws Exception {
		String text = "Khóa thử của tôi là " + fakeToken();
		UUID vy = TestPeople.student(this.jdbc, "Trần Thảo Vy", true, List.of(TestPeople.REACT), "React",
				LocalDate.parse("2026-09-30"));
		this.jdbc.sql("""
				INSERT INTO job.crew_row (id, job_id, member_account_id, status, signed_at, activated_at, created_at)
				VALUES (:id, :job, :vy, 'ACTIVE', :now, :now, :now)
				""").param("id", UUID.randomUUID()).param("job", this.job).param("vy", vy)
			.param("now", Timestamp.from(this.clock.instant().minus(Duration.ofMinutes(5)))).update();

		send(this.lan, Role.CUSTOMER, text, "CHECK").andExpect(status().isCreated())
			.andExpect(jsonPath("$.body").value(text))
			.andExpect(jsonPath("$.maskedCredentials").doesNotExist());
		this.clock.advance(Duration.ofSeconds(1));
		this.mvc.perform(multipart("/api/v1/jobs/" + this.job + "/chat/attachments")
			.file(new MockMultipartFile("file", "ke-hoach.pdf", "application/pdf", TestFiles.pdf()))
			.param("body", text)
			.param("sensitive", "MASK")
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.body").value(text))
			.andExpect(jsonPath("$.attachment.name").value("ke-hoach.pdf"));
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].body").value(text))
			.andExpect(jsonPath("$.items[1].body").value(text))
			.andExpect(jsonPath("$.items[0].maskedCredentials").doesNotExist())
			.andExpect(jsonPath("$.items[0].maskedPersonal").doesNotExist());

		UUID crewChat = this.jdbc.sql("SELECT id FROM chat.chat WHERE job_id = :job AND kind = 'CREW'")
			.param("job", this.job)
			.query(UUID.class)
			.single();
		this.mvc.perform(post("/api/v1/crew-chats/" + crewChat + "/messages").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"" + text + "\",\"sensitive\":\"SEND\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.body").value(text));
		this.clock.advance(Duration.ofSeconds(1));
		this.mvc.perform(multipart("/api/v1/crew-chats/" + crewChat + "/attachments")
			.file(new MockMultipartFile("file", "cau-hinh.pdf", "application/pdf", TestFiles.pdf()))
			.param("body", text)
			.param("sensitive", "CHECK")
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.body").value(text))
			.andExpect(jsonPath("$.attachment.name").value("cau-hinh.pdf"));
		this.mvc.perform(get("/api/v1/crew-chats/" + crewChat + "/messages").with(as(vy, Role.STUDENT)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(2))
			.andExpect(jsonPath("$.items[0].author").value("Đỗ Mạnh Hùng"))
			.andExpect(jsonPath("$.items[0].body").value(text))
			.andExpect(jsonPath("$.items[1].body").value(text))
			.andExpect(jsonPath("$.items[1].attachment.name").value("cau-hinh.pdf"));

		assertThat(bodies()).as("every message of the Job is stored as written").containsExactly(text, text, text, text);
	}

	@Test
	void aMessageLongerThanFourThousandCharactersIsRefusedAsBefore() throws Exception {
		String tooLong = "a".repeat(Chats.MAX_BODY + 1);

		send(this.lan, Role.CUSTOMER, tooLong, null).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION"));
		this.mvc.perform(multipart("/api/v1/jobs/" + this.job + "/chat/attachments")
			.file(new MockMultipartFile("file", "ke-hoach.pdf", "application/pdf", TestFiles.pdf()))
			.param("body", tooLong)
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION"));
		UUID crewChat = this.jdbc.sql("SELECT id FROM chat.chat WHERE job_id = :job AND kind = 'CREW'")
			.param("job", this.job)
			.query(UUID.class)
			.single();
		this.mvc.perform(multipart("/api/v1/crew-chats/" + crewChat + "/attachments")
			.file(new MockMultipartFile("file", "ke-hoach.pdf", "application/pdf", TestFiles.pdf()))
			.param("body", tooLong)
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION"));
		send(this.lan, Role.CUSTOMER, "a".repeat(Chats.MAX_BODY), null).andExpect(status().isCreated());
		assertThat(messages()).as("only the message of 4,000 characters is stored").hasSize(1);
	}

	/**
	 * Story 24.4a: J9 (Closed) or J10 (Cancelled) makes both Chats read-only and rewrites no message; the Chats stay
	 * until the retention run.
	 */
	@ParameterizedTest
	@CsvSource({ "J9, SYSTEM, CLOSING, CLOSED", "J10, USER, ACTIVE, CANCELLED" })
	void theJobsEndLeavesEveryBodyAsWritten(String transition, String trigger, String from, String to) throws Exception {
		String text = "Khóa thử của tôi là " + fakeToken();
		UUID crewChat = this.jdbc.sql("SELECT id FROM chat.chat WHERE job_id = :job AND kind = 'CREW'")
			.param("job", this.job)
			.query(UUID.class)
			.single();
		send(this.lan, Role.CUSTOMER, text, null).andExpect(status().isCreated());
		this.clock.advance(Duration.ofSeconds(1));
		send(this.hung, Role.MENTOR, "Cảm ơn, đã nhận.", null).andExpect(status().isCreated());
		this.mvc.perform(post("/api/v1/crew-chats/" + crewChat + "/messages").with(as(this.hung, Role.MENTOR)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"" + text + "\"}"))
			.andExpect(status().isCreated());
		List<String> before = messages();

		this.listeners.onJobTransitioned(new JobTransitioned(UUID.randomUUID(), UUID.randomUUID(), this.job, transition,
				trigger, from, to, 9, 1, Map.of()));
		await().atMost(Duration.ofSeconds(10)).until(() -> this.jdbc.sql("""
				SELECT count(*) FROM chat.chat WHERE job_id = :job AND closed_at IS NOT NULL
				""").param("job", this.job).query(Long.class).single() == 2);

		assertThat(messages()).as("no message is rewritten or deleted").isEqualTo(before).hasSize(3);
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].body").value(text))
			.andExpect(jsonPath("$.items[1].body").value("Cảm ơn, đã nhận."));
		this.mvc.perform(get("/api/v1/crew-chats/" + crewChat + "/messages").with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].body").value(text));
		send(this.lan, Role.CUSTOMER, "Còn một việc nữa", null).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.reason").value("CHAT_READ_ONLY"));
	}

	@Test
	void theNewestFiftyComeFirstAndOlderOnesOnRequest() throws Exception {
		UUID chat = this.jdbc.sql("SELECT id FROM chat.chat WHERE job_id = :job AND kind = 'JOB'").param("job", this.job).query(UUID.class).single();
		for (int i = 0; i < 60; i++) {
			this.clock.advance(Duration.ofSeconds(1));
			this.jdbc.sql("""
					INSERT INTO chat.message (id, chat_id, author_account_id, body, sent_at) VALUES (:id, :chat, :lan, :body, :now)
					""")
				.param("id", UUID.randomUUID())
				.param("chat", chat)
				.param("lan", this.lan)
				.param("body", "Tin " + i)
				.param("now", Timestamp.from(this.clock.instant()))
				.update();
		}

		String newest = this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.items.length()").value(50))
			.andExpect(jsonPath("$.items[0].body").value("Tin 10"))
			.andExpect(jsonPath("$.items[49].body").value("Tin 59"))
			.andExpect(jsonPath("$.hasOlder").value(true))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String oldest = JsonPath.read(newest, "$.items[0].id");
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat/messages?before=" + oldest).with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.items.length()").value(10))
			.andExpect(jsonPath("$.items[0].body").value("Tin 0"))
			.andExpect(jsonPath("$.hasOlder").value(false));
	}

	@Test
	void anAttachmentIsReadOnlyByTheParticipants() throws Exception {
		String body = this.mvc.perform(multipart("/api/v1/jobs/" + this.job + "/chat/attachments")
			.file(new MockMultipartFile("file", "ke-hoach.pdf", "application/pdf", TestFiles.pdf()))
			.param("body", "Kế hoạch của em")
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.attachment.name").value("ke-hoach.pdf"))
			.andExpect(jsonPath("$.body").value("Kế hoạch của em"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String file = JsonPath.read(body, "$.attachment.fileId");

		this.mvc.perform(get("/api/v1/files/" + file).with(as(this.lan, Role.CUSTOMER))).andExpect(status().isOk());
		UUID other = IdentityTestSupport.insertAccount(this.jdbc, Role.CUSTOMER, null);
		this.mvc.perform(get("/api/v1/files/" + file).with(as(other, Role.CUSTOMER))).andExpect(status().isNotFound());
		this.mvc.perform(multipart("/api/v1/jobs/" + this.job + "/chat/attachments")
			.file(new MockMultipartFile("file", "trang.svg", "image/svg+xml", TestFiles.svg()))
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));
	}

	/**
	 * Story 26.7 (R87, AD-11): where the Job is no Assessment and its Product has no linked repository, the Customer
	 * gives the team existing code in the chat, so an archive is an attachment there, and only there. Like every file
	 * it is a download.
	 */
	@Test
	void anArchiveIsAnAttachmentOnlyWhereTheJobHasNoLinkedRepositoryAndIsNoAssessment() throws Exception {
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.archives").value(false));
		archive("/api/v1/jobs/" + this.job + "/chat/attachments", this.lan, Role.CUSTOMER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));

		vn.vibefix.support.TestProducts.unlink(this.jdbc, vn.vibefix.support.TestProducts.of(this.jdbc, this.job));

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.archives").value(true));
		String sent = archive("/api/v1/jobs/" + this.job + "/chat/attachments", this.lan, Role.CUSTOMER)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.attachment.name").value("ma-nguon.zip"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		this.mvc.perform(get("/api/v1/files/" + JsonPath.<String>read(sent, "$.attachment.fileId")).with(as(this.hung, Role.MENTOR)))
			.andExpect(status().isOk())
			.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
				.string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")));
		UUID crewChat = this.jdbc.sql("SELECT id FROM chat.chat WHERE job_id = :job AND kind = 'CREW'")
			.param("job", this.job)
			.query(UUID.class)
			.single();
		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/crew-chat").with(as(this.hung, Role.MENTOR)))
			.andExpect(jsonPath("$.archives").value(true));
		archive("/api/v1/crew-chats/" + crewChat + "/attachments", this.hung, Role.MENTOR).andExpect(status().isCreated());
		// Still no picture that can run a script, and nothing else new.
		this.mvc.perform(multipart("/api/v1/jobs/" + this.job + "/chat/attachments")
			.file(new MockMultipartFile("file", "trang.svg", "image/svg+xml", TestFiles.svg()))
			.with(as(this.hung, Role.MENTOR))
			.with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));

		this.jdbc.sql("UPDATE job.job SET job_types = ARRAY['ASSESSMENT']::TEXT[] WHERE id = :id").param("id", this.job).update();

		this.mvc.perform(get("/api/v1/jobs/" + this.job + "/chat").with(as(this.lan, Role.CUSTOMER)))
			.andExpect(jsonPath("$.archives").value(false));
		archive("/api/v1/jobs/" + this.job + "/chat/attachments", this.lan, Role.CUSTOMER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.reason").value("FILE_TYPE_NOT_ALLOWED"));
	}

	private ResultActions archive(String path, UUID account, Role role) throws Exception {
		return this.mvc.perform(multipart(path)
			.file(new MockMultipartFile("file", "ma-nguon.zip", "application/zip", TestFiles.zip()))
			.with(as(account, role))
			.with(csrf()));
	}

	/** Sends {@code body} to the Job Chat, with the {@code sensitive} field an older client sent when it is not null. */
	private ResultActions send(UUID account, Role role, String body, String sensitive) throws Exception {
		String content = "{\"body\":\"" + body + "\"" + (sensitive == null ? "" : ",\"sensitive\":\"" + sensitive + "\"") + "}";
		return this.mvc.perform(post("/api/v1/jobs/" + this.job + "/chat/messages").with(as(account, role)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content(content));
	}

	/** Every message of the Job's two Chats as {@code id:body}, oldest first. */
	private List<String> messages() {
		return this.jdbc.sql("""
				SELECT m.id || ':' || m.body FROM chat.message m JOIN chat.chat c ON c.id = m.chat_id
				WHERE c.job_id = :job ORDER BY m.sent_at, m.id
				""").param("job", this.job).query(String.class).list();
	}

	/** The body of every message of the Job's two Chats, oldest first. */
	private List<String> bodies() {
		return this.jdbc.sql("""
				SELECT m.body FROM chat.message m JOIN chat.chat c ON c.id = m.chat_id
				WHERE c.job_id = :job ORDER BY m.sent_at, m.id
				""").param("job", this.job).query(String.class).list();
	}

	/** A GitHub token shape built at run time, so no credential-shaped literal sits in the source. */
	private static String fakeToken() {
		String alphabet = "Q7mZ2xK9pL4vB8nR3tY6wC1dF5gH0jSaEuIoNcXbVk";
		StringBuilder token = new StringBuilder("ghp").append('_');
		for (int i = 0; i < 36; i++) {
			token.append(alphabet.charAt((i * 7 + 3) % alphabet.length()));
		}
		return token.toString();
	}

	private RequestPostProcessor as(UUID account, Role role) {
		return IdentityTestSupport.signedIn(this.sessions, account, role, this.clock.instant());
	}

}
