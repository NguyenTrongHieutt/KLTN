package vn.vibefix.notification;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/**
 * The one test of an address vibefix writes email to (AD-27): one plain address, as RFC 822 strictly allows it. It is
 * stricter than Bean Validation's {@code @Email}, which lets through an underscore in the domain, for one.
 * {@link Emails} refuses any other address and fails its caller, so an address a person types is checked here before
 * it is stored, and {@link Notifications} treats a stored one that fails as no address: a recipient's own data never
 * fails whoever notifies them.
 */
public final class EmailAddresses {

	private EmailAddresses() {
	}

	/**
	 * The address email is written to, without the spaces around it.
	 * @throws IllegalArgumentException for a control character, a display name, a list, or anything that is not one
	 * address
	 */
	public static String plain(String given) {
		if (given.codePoints().anyMatch(Character::isISOControl)) {
			throw new IllegalArgumentException("An email address holds no control characters");
		}
		try {
			InternetAddress parsed = new InternetAddress(given.strip(), true);
			if (parsed.getPersonal() != null || parsed.isGroup()) {
				throw new IllegalArgumentException("An email goes to one plain address");
			}
			return parsed.getAddress();
		}
		catch (AddressException ex) {
			throw new IllegalArgumentException("Not an email address", ex);
		}
	}

	/** Whether email can be written to {@code given}, as {@link #plain} decides it. */
	public static boolean accepted(String given) {
		try {
			plain(given);
			return true;
		}
		catch (IllegalArgumentException refused) {
			return false;
		}
	}

}
