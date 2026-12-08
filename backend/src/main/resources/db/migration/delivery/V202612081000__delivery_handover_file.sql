-- Story 26.4 (AD-50, R91, R92): a handover carries the objects its Milestone names. "Tệp" is 1 to 5 files the
-- Mentor (or, in a Self-mentored Job, the member) uploads on "Tạo bàn giao": `files` stores the bytes under the
-- purpose `delivery.handover_file`, and this table keeps each upload, the uploader's alone until "Gửi bàn giao"
-- attaches it at a position, as `handover_screenshot` does for images. The file name is the one `files` stored, which
-- keeps a listed extension of the uploaded name (`.md`, `.csv`, `.docx`...). Retirement, Product deletion and an
-- erasure delete these rows and their files as they do the images (DeliveryPersonalData).
CREATE TABLE delivery.handover_file
(
    file_id     UUID PRIMARY KEY,
    job_id      UUID        NOT NULL,
    product_id  UUID        NOT NULL,
    account_id  UUID,
    file_name   TEXT        NOT NULL CHECK (char_length(file_name) BETWEEN 1 AND 255),
    size_bytes  BIGINT      NOT NULL CHECK (size_bytes > 0),
    handover_id UUID REFERENCES delivery.handover (id),
    position    INTEGER CHECK (position BETWEEN 0 AND 4),
    uploaded_at TIMESTAMPTZ NOT NULL,
    CHECK ((handover_id IS NULL) = (position IS NULL)),
    CHECK (handover_id IS NOT NULL OR account_id IS NOT NULL),
    UNIQUE (handover_id, position)
);

CREATE INDEX handover_file_job_idx ON delivery.handover_file (job_id);

CREATE INDEX handover_file_account_idx ON delivery.handover_file (account_id) WHERE account_id IS NOT NULL;

CREATE INDEX handover_file_product_idx ON delivery.handover_file (product_id);

GRANT SELECT, INSERT, UPDATE, DELETE ON delivery.handover_file TO ${runtime_role};

-- "Liên kết" (R91): at least one link of the new kind "Sản phẩm bàn giao", beside the recordings and documents.
ALTER TABLE delivery.handover_link DROP CONSTRAINT handover_link_kind_check;

ALTER TABLE delivery.handover_link
    ADD CONSTRAINT handover_link_kind_check CHECK (kind IN ('VIDEO', 'DOCUMENT', 'DELIVERABLE'));
