package vn.vibefix.files;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * One file to check and store (AD-21).
 * @param purpose what the file is for, {@code {owning module}.{kind}}, for example
 * {@code chat.attachment}; it names the {@link FileReadPolicy} that decides who may read it
 * @param accountId the uploader, whose hourly quota it counts against
 * @param fileName the name the client sent; it is normalized before it is kept
 * @param content the bytes as uploaded
 * @param allowed the kinds this upload accepts
 * @param keptExtensions the extensions, lowercase and without the dot, that the stored name may keep from
 * {@code fileName} (AD-50, Story 26.4). {@code files} keeps one only when the content it detected may carry it, such
 * as {@code md} on plain text or {@code docx} on a ZIP container, so the download opens in the right program. When it
 * is empty, the stored name ends in the detected type's own extension, as before
 */
public record FileUpload(String purpose, UUID accountId, String fileName, byte[] content, Set<FileKind> allowed,
		Set<String> keptExtensions) {

	private static final Pattern PURPOSE = Pattern.compile("[a-z]+\\.[a-z0-9_]+");

	private static final Pattern EXTENSION = Pattern.compile("[a-z0-9]{1,10}");

	public FileUpload {
		Objects.requireNonNull(purpose, "purpose");
		if (!PURPOSE.matcher(purpose).matches()) {
			throw new IllegalArgumentException("A file purpose looks like module.kind, not '" + purpose + "'");
		}
		Objects.requireNonNull(accountId, "accountId");
		Objects.requireNonNull(fileName, "fileName");
		Objects.requireNonNull(content, "content");
		allowed = Set.copyOf(allowed);
		if (allowed.isEmpty()) {
			throw new IllegalArgumentException("An upload accepts at least one kind of file");
		}
		keptExtensions = Set.copyOf(keptExtensions);
		for (String extension : keptExtensions) {
			if (!EXTENSION.matcher(extension).matches() || !extension.equals(extension.toLowerCase(Locale.ROOT))) {
				throw new IllegalArgumentException("A kept extension is lowercase letters and digits, not '" + extension + "'");
			}
		}
	}

	/** An upload whose stored name ends in the detected type's own extension. */
	public FileUpload(String purpose, UUID accountId, String fileName, byte[] content, Set<FileKind> allowed) {
		this(purpose, accountId, fileName, content, allowed, Set.of());
	}

}
