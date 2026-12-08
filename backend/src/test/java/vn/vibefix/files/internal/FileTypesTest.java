package vn.vibefix.files.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import vn.vibefix.files.FileKind;
import vn.vibefix.files.FileUpload;
import vn.vibefix.support.TestFiles;

/** AD-21: the type comes from the bytes alone, and only the listed types are known. */
class FileTypesTest {

	@Test
	void rasterImagesTheSandboxCanReencodeAreImages() {
		assertThat(FileTypes.detect(TestFiles.png(4, 4))).hasValueSatisfying(type -> {
			assertThat(type.kind()).isEqualTo(FileKind.IMAGE);
			assertThat(type.imageFormat()).isEqualTo("png");
		});
		assertThat(FileTypes.detect(TestFiles.jpeg(4, 4))).hasValueSatisfying(type -> {
			assertThat(type.mediaType()).isEqualTo("image/jpeg");
			assertThat(type.imageFormat()).isEqualTo("jpeg");
		});
		assertThat(FileTypes.detect(TestFiles.gif(4, 4))).map(FileTypes.Detected::imageFormat).hasValue("gif");
		assertThat(FileTypes.detect(TestFiles.bmp(4, 4))).map(FileTypes.Detected::imageFormat).hasValue("bmp");
	}

	@Test
	void pdfTextAndArchivesAreKnown() {
		assertThat(FileTypes.detect(TestFiles.pdf())).map(FileTypes.Detected::kind).hasValue(FileKind.PDF);
		assertThat(FileTypes.detect(TestFiles.text())).map(FileTypes.Detected::kind).hasValue(FileKind.TEXT);
		assertThat(FileTypes.detect(TestFiles.zip())).map(FileTypes.Detected::kind).hasValue(FileKind.ARCHIVE);
	}

	/** Story 26.4: a ZIP container is one archive, stored as the ZIP it is; Markdown and CSV are plain text. */
	@Test
	void officeAndOpenDocumentFilesAreZipArchivesAndMarkdownAndCsvAreText() {
		assertThat(FileTypes.detect(TestFiles.docx())).hasValueSatisfying(type -> {
			assertThat(type.kind()).isEqualTo(FileKind.ARCHIVE);
			assertThat(type.mediaType()).isEqualTo("application/zip");
			assertThat(type.keepable()).contains("docx", "xlsx", "pptx", "zip");
		});
		assertThat(FileTypes.detect(TestFiles.odt())).hasValueSatisfying(type -> {
			assertThat(type.kind()).isEqualTo(FileKind.ARCHIVE);
			assertThat(type.mediaType()).isEqualTo("application/zip");
		});
		assertThat(FileTypes.detect(TestFiles.markdown())).map(FileTypes.Detected::kind).hasValue(FileKind.TEXT);
		assertThat(FileTypes.detect(TestFiles.csv())).map(FileTypes.Detected::kind).hasValue(FileKind.TEXT);
	}

	/** Story 26.4: the older binary Office formats are not known, so every upload refuses them. */
	@Test
	void olderBinaryOfficeFilesAreUnknown() {
		assertThat(FileTypes.detect(TestFiles.oldOffice())).isEmpty();
	}

	/**
	 * Story 26.4: the stored name keeps the uploaded extension only when the upload lists it and the content may carry
	 * it; the name never makes the content something else.
	 */
	@Test
	void theStoredNameKeepsAListedExtensionTheContentMayCarry() {
		Set<String> listed = Set.of("md", "csv", "txt", "docx", "zip", "pdf");
		FileTypes.Detected text = FileTypes.detect(TestFiles.markdown()).orElseThrow();
		FileTypes.Detected zip = FileTypes.detect(TestFiles.docx()).orElseThrow();
		assertThat(JdbcStoredFiles.keptExtension(upload("Báo cáo.md", listed), text)).isEqualTo("md");
		assertThat(JdbcStoredFiles.keptExtension(upload("so-lieu.CSV", listed), text)).isEqualTo("csv");
		assertThat(JdbcStoredFiles.keptExtension(upload("Hợp đồng.docx", listed), zip)).isEqualTo("docx");
		// A Word name on plain text, or a Markdown name on a ZIP, is not what the bytes are.
		assertThat(JdbcStoredFiles.keptExtension(upload("gia.docx", listed), text)).isEqualTo("txt");
		assertThat(JdbcStoredFiles.keptExtension(upload("gia.md", listed), zip)).isEqualTo("zip");
		// An upload that lists nothing keeps the detected type's extension, as every upload did before.
		assertThat(JdbcStoredFiles.keptExtension(upload("Báo cáo.md", Set.of()), text)).isEqualTo("txt");
		assertThat(JdbcStoredFiles.keptExtension(upload("khong-duoi", listed), zip)).isEqualTo("zip");
		assertThat(JdbcStoredFiles.keptExtension(upload("cham-cuoi.", listed), zip)).isEqualTo("zip");
	}

	private static FileUpload upload(String name, Set<String> kept) {
		return new FileUpload("delivery.handover_file", UUID.randomUUID(), name, new byte[1],
				Set.of(FileKind.TEXT, FileKind.ARCHIVE), kept);
	}

	@Test
	void markupAndUnencodableImagesAreUnknown() {
		assertThat(FileTypes.detect(TestFiles.svg())).isEmpty();
		assertThat(FileTypes.detect(TestFiles.svgWithProlog())).isEmpty();
		assertThat(FileTypes.detect(TestFiles.html())).isEmpty();
		assertThat(FileTypes.detect(TestFiles.bareHtml())).isEmpty();
		assertThat(FileTypes.detect(TestFiles.webp())).isEmpty();
		assertThat(FileTypes.detect(new byte[0])).isEmpty();
	}

}
