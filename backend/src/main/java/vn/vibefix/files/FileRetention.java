package vn.vibefix.files;

import java.util.UUID;

/**
 * Which files of one purpose a record keeps after their uploader's erasure (AD-24, the author's decision of
 * 2026-12-10): the owning module answers from its own data. A kept file stays with its bytes and no longer names its
 * uploader; every other upload of an erased account is deleted. A purpose without a retention keeps nothing.
 */
public interface FileRetention {

	/** The purpose this retention answers for, for example {@code delivery.handover_file}. */
	String purpose();

	/** Whether the file stays after its uploader's erasure; asked inside the erasure's transaction. */
	boolean keptAfterUploaderErasure(UUID fileId);

}
