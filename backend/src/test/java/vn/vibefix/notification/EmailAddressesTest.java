package vn.vibefix.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * AD-27: the one test of an address email is written to. It is the mailer's own, so what a profile stores and what a
 * notification is sent to can never be an address the mailer then refuses.
 */
class EmailAddressesTest {

	@ParameterizedTest
	@ValueSource(strings = { "lan@tiembanh.vn", "nguyen.van-a+viec@mail.truong.edu.vn", "  lan@tiembanh.vn " })
	void anAddressTheMailerWritesToIsAccepted(String address) {
		assertThat(EmailAddresses.accepted(address)).isTrue();
	}

	/** The first is what Bean Validation's {@code @Email} lets through and the mailer refuses. */
	@ParameterizedTest
	@ValueSource(strings = { "lan@cong_ty.vn", "not-an-email", "Lan <lan@truong.edu.vn>", "a@b.vn, c@d.vn",
			"lan@truong.edu.vn\r\nBcc: x@y.vn", "lan@", "" })
	void whatTheMailerWouldRefuseIsNotAccepted(String address) {
		assertThat(EmailAddresses.accepted(address)).isFalse();
		assertThatThrownBy(() -> EmailAddresses.plain(address)).isInstanceOf(IllegalArgumentException.class);
	}

	/** The refusal goes to an error log when nothing catches it, and an address is personal data. */
	@Test
	void aRefusalNeverCarriesTheAddress() {
		Throwable refusal = catchThrowable(() -> EmailAddresses.plain("lan@cong_ty.vn"));

		assertThat(refusal).isInstanceOf(IllegalArgumentException.class).hasNoCause();
		assertThat(refusal.toString()).doesNotContain("lan@").doesNotContain("cong_ty");
	}

	@Test
	void theAddressIsWrittenWithoutTheSpacesAroundIt() {
		assertThat(EmailAddresses.plain("  lan@tiembanh.vn ")).isEqualTo("lan@tiembanh.vn");
	}

}
