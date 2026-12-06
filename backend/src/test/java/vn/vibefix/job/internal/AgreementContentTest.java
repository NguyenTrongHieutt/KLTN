package vn.vibefix.job.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import vn.vibefix.job.HandoverObject;

/**
 * AD-50 (Story 26.2): an Agreement version stored before the story names no objects; it is read as it meant, code for a
 * Milestone, the report link for an Assessment's; one that names them keeps them in the enum's order.
 */
class AgreementContentTest {

	private static final String BEFORE = """
			{"scope":"Sửa lỗi","priceVnd":800000,"codeJob":true,"assessment":%s,"skills":[],"externalAccess":[],
			 "milestones":[{"id":"00000000-0000-7000-8000-00000000e001","title":"Sửa lỗi","priceVnd":800000,
			   "dueOn":"2026-11-30","revisionRounds":2,"criteria":[]%s}]}
			""";

	@Test
	void aVersionFromBeforeTheStoryReadsAsCodeOrAsTheReportLink() {
		Agreements.Content code = AgreementReviews.content(BEFORE.formatted("false", ""));
		assertThat(code.milestones().getFirst().objects()).containsExactly(HandoverObject.CODE);
		assertThat(code.milestones().getFirst().namesCode()).isTrue();

		Agreements.Content report = AgreementReviews.content(BEFORE.formatted("true", ""));
		assertThat(report.milestones().getFirst().objects()).containsExactly(HandoverObject.LINK);
		assertThat(report.milestones().getFirst().namesCode()).isFalse();
	}

	@Test
	void aVersionThatNamesItsObjectsKeepsThemInOrder() {
		Agreements.Content named = AgreementReviews.content(BEFORE.formatted("false", ",\"objects\":[\"LINK\",\"FILE\"]"));
		assertThat(named.milestones().getFirst().objects()).containsExactly(HandoverObject.FILE, HandoverObject.LINK);
		assertThat(named.milestones().getFirst().namesCode()).isFalse();
	}

}
