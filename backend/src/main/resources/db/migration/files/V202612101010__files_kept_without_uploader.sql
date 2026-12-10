-- AD-24, the author's decision of 2026-12-10 (Story 26.4, review R4): a file a record keeps after its uploader's
-- erasure, such as a handover file the Customer accepted, stays with its bytes and no longer names the uploader, so
-- account_id may be empty. The owning module says which files it keeps (files.FileRetention); every other upload of an
-- erased account is deleted as before. A kept file counts against nobody's hourly quota.
-- Personal data: none new; account_id is still exported and erased.

ALTER TABLE files.stored_file ALTER COLUMN account_id DROP NOT NULL;
