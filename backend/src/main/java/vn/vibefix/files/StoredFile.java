package vn.vibefix.files;

import java.time.Instant;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

/**
 * A stored file's metadata (AD-21).
 * @param accountId the uploader; empty once a record kept the file after the uploader's erasure ({@link FileRetention})
 * @param fileName the normalized name, served in {@code Content-Disposition}
 * @param size the stored size in bytes
 */
public record StoredFile(UUID id, String purpose, @Nullable UUID accountId, String fileName, String mediaType,
		FileKind kind, long size, Instant storedAt) {
}
