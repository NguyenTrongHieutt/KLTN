package vn.vibefix.files.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MimeTypes;
import org.apache.tika.parser.ParseContext;

import org.jspecify.annotations.Nullable;

import vn.vibefix.files.FileKind;

/**
 * What a file is, from its bytes alone (AD-21): tika-core's magic patterns with its plain-text
 * fallback, never the name the client sent and never a container parser. Only the types below are
 * known; everything else, SVG, HTML, XML, WebP, HEIC and the older binary Office formats included, is not.
 * <p>
 * A ZIP container is one archive, whatever it holds (AD-50, Story 26.4). Tika's magic names an Office Open XML file
 * whose first entry is {@code [Content_Types].xml} or {@code _rels/.rels}, and an OpenDocument file by the
 * {@code mimetype} entry it opens with. Each is stored as the ZIP it is, and none is opened.
 */
final class FileTypes {

	/**
	 * @param extension what a stored name ends with
	 * @param imageFormat the image format the sandbox reads, for an image only
	 * @param keepable the extensions an uploaded name may keep on this content (Story 26.4); an image keeps none,
	 * since the sandbox decides what it is stored as
	 */
	record Detected(FileKind kind, String mediaType, String extension, @Nullable String imageFormat,
			Set<String> keepable) {
	}

	/** The names a ZIP container may keep: a ZIP, and the Office and OpenDocument formats built on one. */
	static final Set<String> ZIP_NAMES = Set.of("zip", "docx", "xlsx", "pptx", "odt", "ods", "odp");

	/** The names plain text may keep: Markdown and CSV are plain text (Story 26.4). */
	static final Set<String> TEXT_NAMES = Set.of("txt", "md", "csv");

	private static final Detected ZIP = new Detected(FileKind.ARCHIVE, "application/zip", "zip", null, ZIP_NAMES);

	private static final Map<String, Detected> KNOWN = Map.ofEntries(
			image("image/jpeg", "jpg", "jpeg"), image("image/png", "png", "png"), image("image/gif", "gif", "gif"),
			image("image/bmp", "bmp", "bmp"), image("image/x-ms-bmp", "bmp", "bmp"),
			Map.entry("application/pdf", new Detected(FileKind.PDF, "application/pdf", "pdf", null, Set.of("pdf"))),
			Map.entry("text/plain", new Detected(FileKind.TEXT, "text/plain", "txt", null, TEXT_NAMES)),
			Map.entry("application/zip", ZIP), Map.entry("application/x-tika-ooxml", ZIP),
			Map.entry("application/vnd.oasis.opendocument.text", ZIP),
			Map.entry("application/vnd.oasis.opendocument.spreadsheet", ZIP),
			Map.entry("application/vnd.oasis.opendocument.presentation", ZIP),
			other(FileKind.ARCHIVE, "application/x-7z-compressed", "7z"),
			other(FileKind.ARCHIVE, "application/x-rar-compressed", "rar"),
			other(FileKind.ARCHIVE, "application/vnd.rar", "rar"), other(FileKind.ARCHIVE, "application/gzip", "gz"),
			other(FileKind.ARCHIVE, "application/x-gzip", "gz"), other(FileKind.ARCHIVE, "application/x-tar", "tar"),
			other(FileKind.ARCHIVE, "application/x-gtar", "tar"), other(FileKind.ARCHIVE, "application/x-bzip2", "bz2"),
			other(FileKind.ARCHIVE, "application/x-xz", "xz"));

	private static final MimeTypes MAGIC = MimeTypes.getDefaultMimeTypes();

	private FileTypes() {
	}

	/** The known type of {@code content}, if it is one. */
	static Optional<Detected> detect(byte[] content) {
		if (content.length == 0) {
			return Optional.empty();
		}
		try (TikaInputStream stream = TikaInputStream.get(content)) {
			MediaType type = MAGIC.detect(stream, new Metadata(), new ParseContext());
			return Optional.ofNullable(KNOWN.get(type.getBaseType().toString()));
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	private static Map.Entry<String, Detected> image(String mediaType, String extension, String format) {
		return Map.entry(mediaType, new Detected(FileKind.IMAGE, mediaType, extension, format, Set.of()));
	}

	private static Map.Entry<String, Detected> other(FileKind kind, String mediaType, String extension) {
		return Map.entry(mediaType, new Detected(kind, mediaType, extension, null, Set.of(extension)));
	}

}
