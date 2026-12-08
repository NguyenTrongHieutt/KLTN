package vn.vibefix.delivery.internal;

import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.delivery.HandoverEvidenceReaders;
import vn.vibefix.delivery.internal.HandoverFiles.HandoverFile;
import vn.vibefix.files.FileReadPolicy;
import vn.vibefix.shared.ApiException;
import vn.vibefix.shared.Caller;

/**
 * Who may download a handover's file (AD-20's row "Download a handover file", AD-50, R92, Story 26.4): before "Gửi
 * bàn giao" its uploader only; once attached, everyone who reads the Delivery Report, that is the Job's Customer (the
 * combined role of a Self-mentored Job included), its Mentor and its {@code ACTIVE} Crew members. An Administrator holds
 * no role in a Job, so the Job's readers refuse one; an attached file is then asked of {@link HandoverEvidenceReaders}
 * as a file, which answers for the assignee of a Dispute whose Evidence Package is readable now, and for no other case.
 * That answer is a check, not a grant. Everyone else, a former member and an applicant among them, finds nothing.
 * {@code files} serves the bytes as an attachment, never as a page (AD-35).
 */
@Component
class HandoverFileReadPolicy implements FileReadPolicy {

	/** Looked up on use: the access check reads {@code job}, which reads {@code files}. */
	private final ObjectProvider<HandoverFiles> files;

	private final ObjectProvider<DeliveryAccess> access;

	/** The port the cases' module answers, looked up on use; absent, it answers nobody. */
	private final ObjectProvider<HandoverEvidenceReaders> caseReaders;

	private final JdbcClient jdbc;

	HandoverFileReadPolicy(ObjectProvider<HandoverFiles> files, ObjectProvider<DeliveryAccess> access,
			ObjectProvider<HandoverEvidenceReaders> caseReaders, JdbcClient jdbc) {
		this.files = files;
		this.access = access;
		this.caseReaders = caseReaders;
		this.jdbc = jdbc;
	}

	@Override
	public String purpose() {
		return HandoverFiles.PURPOSE;
	}

	@Override
	public boolean mayRead(UUID fileId, Caller caller) {
		HandoverFile file = this.files.getObject().find(fileId).orElse(null);
		if (file == null || caller.accountId() == null) {
			return false;
		}
		UUID handoverId = file.handoverId();
		if (handoverId == null) {
			return Objects.equals(file.accountId(), caller.accountId());
		}
		try {
			this.access.getObject().reader(file.jobId(), caller);
			return true;
		}
		catch (ApiException refused) {
			return caller.isAdministrator() && caseReader(file.jobId(), handoverId, fileId, caller);
		}
	}

	/** Whether an Administrator's Dispute shows the handover now, asked with the handover's Job and Milestone. */
	private boolean caseReader(UUID jobId, UUID handoverId, UUID fileId, Caller caller) {
		HandoverEvidenceReaders readers = this.caseReaders.getIfAvailable();
		if (readers == null) {
			return false;
		}
		UUID milestone = this.jdbc.sql("SELECT milestone_id FROM delivery.handover WHERE id = :id AND job_id = :job")
			.param("id", handoverId)
			.param("job", jobId)
			.query(UUID.class)
			.optional()
			.orElse(null);
		return milestone != null && readers.mayReadFile(jobId, milestone, fileId, caller);
	}

}
