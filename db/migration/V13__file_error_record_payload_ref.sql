-- Phase 2.2：为 batch.file_error_record 增加显式坏行大字段外移列，彻底隔离用户业务 JSON 与存储指针元数据。
ALTER TABLE batch.file_error_record
    ADD COLUMN IF NOT EXISTS payload_storage_mode VARCHAR(32) NOT NULL DEFAULT 'INLINE',
    ADD COLUMN IF NOT EXISTS raw_record_object_key VARCHAR(512),
    ADD COLUMN IF NOT EXISTS raw_record_byte_length BIGINT,
    ADD COLUMN IF NOT EXISTS raw_record_sha256 VARCHAR(64);

ALTER TABLE batch.file_error_record
    ADD CONSTRAINT ck_file_error_record_payload_storage_mode
        CHECK (payload_storage_mode IN ('INLINE', 'OBJECT_STORE')) NOT VALID;

ALTER TABLE batch.file_error_record
    VALIDATE CONSTRAINT ck_file_error_record_payload_storage_mode;

CREATE INDEX IF NOT EXISTS idx_file_error_record_external_key
    ON batch.file_error_record (tenant_id, file_id, raw_record_object_key)
    WHERE payload_storage_mode = 'OBJECT_STORE';

COMMENT ON COLUMN batch.file_error_record.payload_storage_mode IS '坏行载荷存储模式：INLINE（内联在 raw_record）或 OBJECT_STORE（外移到对象存储）。';
COMMENT ON COLUMN batch.file_error_record.raw_record_object_key IS '外移模式下对象存储键，强绑定 tenant_id 与 file_id 前缀。';
COMMENT ON COLUMN batch.file_error_record.raw_record_byte_length IS '外移对象的 UTF-8 精确字节长度，用于回读完整性校验。';
COMMENT ON COLUMN batch.file_error_record.raw_record_sha256 IS '外移对象的 SHA-256 十六进制摘要，用于防篡改校验。';
