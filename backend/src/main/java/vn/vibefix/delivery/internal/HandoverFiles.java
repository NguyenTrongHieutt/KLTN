package vn.vibefix.delivery.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import vn.vibefix.delivery.internal.DeliveryAccess.Viewer;
import vn.vibefix.files.FileKind;
import vn.vibefix.files.FileUpload;
import vn.vibefix.files.PreparedFile;
import vn.vibefix.files.StoredFile;
import vn.vibefix.files.StoredFiles;
import vn.vibefix.job.JobUploads;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.ErrorCode;

/**
 * A handover's files, the object "Tệp" of its Milestone (AD-50, R91, R92, Story 26.4): what whoever hands over uploads
 * on "Tạo bàn giao", 1 to {@value #MAX} per handover and 10 MB each, of the kinds PDF, image, plain text (Markdown and
 * CSV among it) and archive (ZIP and the Office and OpenDocument formats built on one), recognized by {@code files}
 * from the bytes alone. Nothing opens, renders or scans them: {@code files} serves each as a download only. Each
 * counts toward the Job's {@value JobUploads#QUOTA_BYTES} bytes with its images. An upload is the uploader's alone
 * until "Gửi bàn giao" attaches it, and they may remove it before then, as an image.
 */
@Component
class HandoverFiles {

	static final String PURPOSE = "delivery.handover_file";

	/** Files per handover, and uploads waiting per uploader and Job: the sixth is refused {@code TOO_MANY_FILES}. */
	static final int MAX = 5;

	/** What a file of a handover may be (R92), by its content. */
	static final Set<FileKind> KINDS = Set.of(FileKind.PDF, FileKind.IMAGE, FileKind.TEXT, FileKind.ARCHIVE);

	/**
	 * The uploaded extensions a stored name keeps when the content may carry them (readiness J2), so the download opens
	 * in the right program: {@code files} decides from the content which of them apply.
	 */
	static final Set<String> KEPT_EXTENSIONS = Set.of("pdf", "txt", "md", "csv", "zip", "docx", "xlsx", "pptx", "odt",
			"ods", "odp");

	/**
	 * One file.
	 * @param accountId who uploaded it; {@code null} once that account was erased
	 * @param fileName the name {@code files} stored, with a listed extension of the uploaded name kept
	 * @param handoverId the handover that carries it; {@code null} while it waits for "Gửi bàn giao"
	 */
	record HandoverFile(UUID fileId, UUID jobId, @Nullable UUID accountId, String fileName, long size,
			@Nullable UUID handoverId) {
	}

	private static final String COLUMNS = "file_id, job_id, account_id, file_name, size_bytes, handover_id";

	private final JdbcClient jdbc;

	private final StoredFiles files;

	private final JobUploads uploads;

	private final Clock clock;

	HandoverFiles(JdbcClient jdbc, StoredFiles files, JobUploads uploads, Clock clock) {
		this.jdbc = jdbc;
		this.files = files;
		this.uploads = uploads;
		this.clock = clock;
	}

	/**
	 * Checks a file outside any transaction: an image goes through the sandbox (AD-21). The only archive a handover takes
	 * is a ZIP, the Office and OpenDocument formats built on one among them (R92): {@code files} knows 7z, RAR, gzip,
	 * tar, bzip2 and xz as archives too, and they are refused here.
	 * @throws ApiException {@code VALIDATION} with {@code files}' {@code FILE_TOO_LARGE} or {@code FILE_TYPE_NOT_ALLOWED},
	 * or with {@code delivery}'s {@code FILE_TYPE_NOT_ALLOWED} for an archive that is no ZIP; {@code RATE_LIMITED
	 * UPLOAD_QUOTA}
	 */
	PreparedFile prepare(UUID accountId, String fileName, byte[] content) {
		PreparedFile prepared = this.files
			.prepare(new FileUpload(PURPOSE, accountId, fileName, content, KINDS, KEPT_EXTENSIONS));
		if (prepared.kind() == FileKind.ARCHIVE && !ZIP.equals(prepared.mediaType())) {
			throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.FILE_TYPE_NOT_ALLOWED);
		}
		return prepared;
	}

	/** The media type {@code files} stores every ZIP container as. */
	private static final String ZIP = "application/zip";

	/**
	 * Keeps a checked file for the uploader's next handover of the Job.
	 * @throws ApiException {@code VALIDATION JOB_FILE_QUOTA} past the Job's quota; {@code VALIDATION TOO_MANY_FILES}
	 * with {@value #MAX} uploads already waiting
	 */
	@Transactional
	HandoverFile add(Viewer maker, PreparedFile file) {
		UUID jobId = maker.job().jobId();
		if (usedBytes(this.jdbc, this.uploads, jobId) + file.size() > JobUploads.QUOTA_BYTES) {
			throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.JOB_FILE_QUOTA);
		}
		if (pending(jobId, maker.accountId()).size() >= MAX) {
			throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.TOO_MANY_FILES);
		}
		StoredFile stored = this.files.store(file);
		this.jdbc.sql("""
				INSERT INTO delivery.handover_file (file_id, job_id, product_id, account_id, file_name, size_bytes, uploaded_at)
				VALUES (:file, :job, :product, :account, :name, :size, :now)
				""")
			.param("file", stored.id())
			.param("job", jobId)
			.param("product", maker.job().productId())
			.param("account", maker.accountId())
			.param("name", stored.fileName())
			.param("size", stored.size())
			.param("now", Timestamp.from(this.clock.instant()))
			.update();
		return new HandoverFile(stored.id(), jobId, maker.accountId(), stored.fileName(), stored.size(), null);
	}

	/**
	 * Removes an upload no handover carries yet, and its file. One that a handover of code being copied names stays until
	 * the copy ends: that handover attaches it then.
	 * @throws ApiException {@code NOT_FOUND} for anyone else's, or an attached one; {@code GUARD_FAILED HANDOVER_COPYING}
	 * for one a pending submission names
	 */
	@Transactional
	void remove(Viewer maker, UUID fileId) {
		boolean named = Boolean.TRUE.equals(this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM delivery.handover_submission
				               WHERE job_id = :job AND status = 'PENDING'
				                 AND draft -> 'fileIds' @> jsonb_build_array(CAST(:file AS TEXT)))
				""").param("job", maker.job().jobId()).param("file", fileId).query(Boolean.class).single());
		if (named) {
			throw new ApiException(ErrorCode.GUARD_FAILED, DeliveryReason.HANDOVER_COPYING);
		}
		int removed = this.jdbc.sql("""
				DELETE FROM delivery.handover_file
				WHERE file_id = :file AND job_id = :job AND account_id = :account AND handover_id IS NULL
				""").param("file", fileId).param("job", maker.job().jobId()).param("account", maker.accountId()).update();
		if (removed == 0) {
			throw new ApiException(ErrorCode.NOT_FOUND);
		}
		this.files.delete(fileId);
	}

	/** The uploads waiting for the uploader's next handover of the Job, oldest first. */
	@Transactional(readOnly = true)
	List<HandoverFile> pending(UUID jobId, UUID accountId) {
		return this.jdbc.sql("SELECT " + COLUMNS + """
				 FROM delivery.handover_file
				WHERE job_id = :job AND account_id = :account AND handover_id IS NULL ORDER BY uploaded_at, file_id
				""").param("job", jobId).param("account", accountId).query(HandoverFiles::file).list();
	}

	/**
	 * The uploads a handover would attach, checked before anything is written.
	 * @throws ApiException {@code VALIDATION TOO_MANY_FILES} past {@value #MAX}; {@code VALIDATION FILE_UNKNOWN} for one
	 * that is not the uploader's waiting upload on the Job, or one named twice
	 */
	void requireAttachable(UUID jobId, UUID accountId, List<UUID> fileIds) {
		if (fileIds.size() > MAX) {
			throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.TOO_MANY_FILES);
		}
		List<UUID> waiting = pending(jobId, accountId).stream().map(HandoverFile::fileId).toList();
		if (Set.copyOf(fileIds).size() != fileIds.size() || !waiting.containsAll(fileIds)) {
			throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.FILE_UNKNOWN);
		}
	}

	/** Attaches the uploads to the handover, in the caller's transaction, in their order. */
	void attach(UUID handoverId, UUID jobId, UUID accountId, List<UUID> fileIds) {
		for (int position = 0; position < fileIds.size(); position++) {
			int attached = this.jdbc.sql("""
					UPDATE delivery.handover_file SET handover_id = :handover, position = :position
					WHERE file_id = :file AND job_id = :job AND account_id = :account AND handover_id IS NULL
					""").param("handover", handoverId).param("position", position).param("file", fileIds.get(position))
				.param("job", jobId).param("account", accountId).update();
			if (attached == 0) {
				throw new ApiException(ErrorCode.VALIDATION, DeliveryReason.FILE_UNKNOWN);
			}
		}
	}

	/** The handover's files in their order; none for a handover that carries none. */
	@Transactional(readOnly = true)
	List<HandoverFile> of(UUID handoverId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM delivery.handover_file WHERE handover_id = :id ORDER BY position")
			.param("id", handoverId)
			.query(HandoverFiles::file)
			.list();
	}

	@Transactional(readOnly = true)
	Optional<HandoverFile> find(UUID fileId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM delivery.handover_file WHERE file_id = :id")
			.param("id", fileId)
			.query(HandoverFiles::file)
			.optional();
	}

	/**
	 * Whether the file's bytes are still kept: an erasure of the uploader's account deletes the files they stored (AD-24)
	 * but those of an accepted handover ({@link HandoverFileRetention}), and the handover's row stays with what the
	 * handover said.
	 */
	boolean available(UUID fileId) {
		return this.files.find(fileId).isPresent();
	}

	/**
	 * The bytes the Job's uploads take now (AD-34): its own screenshots, the handovers' images and the handovers'
	 * files, which share {@value JobUploads#QUOTA_BYTES} bytes.
	 */
	static long usedBytes(JdbcClient jdbc, JobUploads uploads, UUID jobId) {
		return uploads.screenshotBytes(jobId) + jdbc.sql("""
				SELECT coalesce((SELECT sum(size_bytes) FROM delivery.handover_screenshot WHERE job_id = :job), 0)
				     + coalesce((SELECT sum(size_bytes) FROM delivery.handover_file WHERE job_id = :job), 0)
				""").param("job", jobId).query(Long.class).single();
	}

	private static HandoverFile file(ResultSet rs, int n) throws SQLException {
		return new HandoverFile(rs.getObject("file_id", UUID.class), rs.getObject("job_id", UUID.class),
				rs.getObject("account_id", UUID.class), rs.getString("file_name"), rs.getLong("size_bytes"),
				rs.getObject("handover_id", UUID.class));
	}

}
