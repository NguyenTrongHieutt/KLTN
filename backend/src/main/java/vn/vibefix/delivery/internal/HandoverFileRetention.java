package vn.vibefix.delivery.internal;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.vibefix.files.FileRetention;

/**
 * A handover file the Customer accepted stays after its uploader's erasure (the author's decision of 2026-12-10, Story
 * 26.4's review R4): what an accepted Milestone delivered is the Customer's, as merged code stays in the Customer's
 * repository. The Delivery Report then lists it with no uploader. A file of a handover not accepted (waiting, sent back
 * or voided), and a file no handover carries, goes with the uploader's other uploads.
 */
@Component
class HandoverFileRetention implements FileRetention {

	private final JdbcClient jdbc;

	HandoverFileRetention(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public String purpose() {
		return HandoverFiles.PURPOSE;
	}

	@Override
	public boolean keptAfterUploaderErasure(UUID fileId) {
		return this.jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM delivery.handover_file f JOIN delivery.handover h ON h.id = f.handover_id
				               WHERE f.file_id = :id AND h.status = 'ACCEPTED')
				""").param("id", fileId).query(Boolean.class).single();
	}

}
